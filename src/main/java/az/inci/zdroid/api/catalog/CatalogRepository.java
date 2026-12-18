package az.inci.zdroid.api.catalog;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import az.inci.zdroid.api.common.Sql;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Item catalog, prices, barcodes and stock, read from the ERP. */
@Repository
public class CatalogRepository {

    /** Fixed leading columns of SP_TRANSFORM_PRICE_LIST_ALL: barcode, code, name, brand, qty, notes. */
    private static final int FIXED_COLUMNS = 6;

    private final JdbcClient jdbc;

    public CatalogRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Current ERP server time; used as the sync watermark so device clocks never matter. */
    public LocalDateTime databaseNow() {
        return jdbc.sql("SELECT SYSDATETIME()").query((rs, n) -> Sql.localDateTime(rs, 1)).single();
    }

    /**
     * The five checks the legacy {@code goodsn} action ran before allowing a van warehouse to
     * reload its catalog. Same tables, statuses and type ids; only parameterised.
     */
    public List<BlockingDocument> findDocumentsBlockingCatalog(String whs) {
        List<BlockingDocument> result = new ArrayList<>();
        result.addAll(jdbc.sql("""
                        SELECT TRX_NO, TRX_DATE FROM REQ_DOC
                        WHERE WHS_CODE = :whs AND REC_STATUS = 3 AND TRX_TYPE_ID = 31""")
                .param("whs", whs)
                .query((rs, n) -> doc(BlockingDocument.Type.SALE_REQUEST_OPEN, rs, null))
                .list());
        result.addAll(jdbc.sql("""
                        SELECT TRX_NO, TRX_DATE, TRG_WHS_CODE FROM RINV_DOC
                        WHERE SRC_WHS_CODE = :whs AND REC_STATUS = 3 AND TRX_TYPE_ID = 53""")
                .param("whs", whs)
                .query((rs, n) -> doc(BlockingDocument.Type.TRANSFER_REQUEST_OPEN, rs, rs.getString(3)))
                .list());
        result.addAll(jdbc.sql("""
                        SELECT TRX_NO, TRX_DATE, TRG_WHS_CODE FROM OINV_DOC
                        WHERE SRC_WHS_CODE = :whs AND REC_STATUS IN (2, 3) AND TRX_TYPE_ID = 41""")
                .param("whs", whs)
                .query((rs, n) -> doc(BlockingDocument.Type.TRANSFER_ORDER_NOT_SHIPPED, rs, rs.getString(3)))
                .list());
        // Transfers into this warehouse older than 5 days and not yet received. From the central
        // warehouses ('01', '11') only once the delivery has actually arrived (ship status AC/YC/MC).
        result.addAll(jdbc.sql("""
                        SELECT TRX_NO, TRX_DATE, SRC_WHS_CODE FROM INV_DOC
                        WHERE TRG_WHS_CODE = :whs AND REC_STATUS = 3 AND TRX_TYPE_ID = 6
                          AND ((SRC_WHS_CODE IN ('01', '11')
                                AND DBO.FN_GET_SHIP_STATUS_BY_DELIVERY(TRX_NO) IN ('AC', 'YC', 'MC'))
                               OR SRC_WHS_CODE NOT IN ('01', '11'))
                          AND TRX_DATE < DATEADD(DAY, -5, GETDATE())""")
                .param("whs", whs)
                .query((rs, n) -> doc(BlockingDocument.Type.TRANSFER_NOT_RECEIVED, rs, rs.getString(3)))
                .list());
        result.addAll(jdbc.sql("""
                        SELECT TRX_NO, TRX_DATE FROM OINV_DOC
                        WHERE WHS_CODE = :whs AND REC_STATUS IN (2, 3) AND TRX_TYPE_ID = 73""")
                .param("whs", whs)
                .query((rs, n) -> doc(BlockingDocument.Type.INTERNAL_USE_ORDER_OPEN, rs, null))
                .list());
        return result;
    }

    private static BlockingDocument doc(BlockingDocument.Type type, ResultSet rs, String otherWarehouse)
            throws SQLException {
        return new BlockingDocument(type, rs.getString(1), Sql.localDate(rs, 2), otherWarehouse);
    }

    /**
     * Legacy {@code goodsn}: the ERP pivots every price list into columns. After the six fixed
     * columns come N price columns (named by price code) followed by N discount columns in the
     * same order.
     *
     * @param itemClassFilter SP argument for item classes, already in the SP's expected format, or null
     * @param brandFilter     SP argument for brands, already in the SP's expected format, or null
     */
    public CatalogRows loadCatalog(String salesUnits, String company, String whs,
                                   String itemClassFilter, String brandFilter) {
        return jdbc.sql("EXEC DBO.SP_TRANSFORM_PRICE_LIST_ALL ?, ?, ?, ?, ?")
                .params(nvarchar(salesUnits), nvarchar(company), nvarchar(whs),
                        nvarchar(itemClassFilter), nvarchar(brandFilter))
                .query(this::readCatalog);
    }

    private CatalogRows readCatalog(ResultSet rs) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        int priceCount = (md.getColumnCount() - FIXED_COLUMNS) / 2;
        List<String> priceCodes = new ArrayList<>(priceCount);
        for (int k = 0; k < priceCount; k++) {
            priceCodes.add(md.getColumnLabel(FIXED_COLUMNS + 1 + k));
        }
        List<CatalogRow> rows = new ArrayList<>();
        while (rs.next()) {
            List<BigDecimal> prices = new ArrayList<>(priceCount);
            List<BigDecimal> discounts = new ArrayList<>(priceCount);
            for (int k = 0; k < priceCount; k++) {
                prices.add(rs.getBigDecimal(FIXED_COLUMNS + 1 + k));
                discounts.add(rs.getBigDecimal(FIXED_COLUMNS + 1 + priceCount + k));
            }
            rows.add(new CatalogRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getBigDecimal(5), rs.getString(6), prices, discounts));
        }
        return new CatalogRows(priceCodes, rows);
    }

    /** Legacy {@code getBarcodes}. */
    public List<Barcode> findAllBarcodes() {
        return jdbc.sql("SELECT INV_CODE, BAR_CODE FROM INV_BARCODE")
                .query((rs, n) -> new Barcode(rs.getString(1), rs.getString(2)))
                .list();
    }

    /** Legacy {@code getWhsListQuantity}: free quantity of one item in the given warehouses. */
    public List<WarehouseStock> findItemStock(String itemCode, List<String> warehouses) {
        return jdbc.sql("""
                        SELECT WHS_CODE, WHS_NAME, FREE_QTY FROM WHS_SUM_VW
                        WHERE INV_CODE = :code AND WHS_CODE IN (:whs)
                        ORDER BY WHS_CODE""")
                .param("code", itemCode)
                .param("whs", warehouses)
                .query((rs, n) -> new WarehouseStock(rs.getString(1), rs.getString(2), rs.getBigDecimal(3)))
                .list();
    }

    /** Legacy {@code getWhsInvListQuantity}: free quantity of every item in the given warehouses. */
    public List<StockLine> findStock(List<String> warehouses) {
        return jdbc.sql("""
                        SELECT WHS_CODE, INV_CODE, INV_NAME + ' - ' + INV_CATEGORY_ID AS INV_NAME, FREE_QTY
                        FROM WHS_SUM_VW
                        WHERE WHS_CODE IN (:whs)""")
                .param("whs", warehouses)
                .query((rs, n) -> new StockLine(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4)))
                .list();
    }

    /** Legacy {@code checkPriceChanges}, first half: any price-list change since the watermark. */
    public boolean pricesChangedSince(LocalDateTime since) {
        return jdbc.sql("SELECT COUNT(*) FROM (SELECT TOP 1 1 X FROM PRICE_LIST_LOG WHERE FIRST_REC_DATE > :since) T")
                .param("since", since)
                .query(Integer.class)
                .single() > 0;
    }

    /** Legacy {@code checkPriceChanges}, second half: stock adjustment (type 42) in the warehouse since the watermark. */
    public boolean stockAdjustedSince(String whs, LocalDateTime since) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM (SELECT TOP 1 1 X FROM INV_DOC
                        WHERE WHS_CODE = :whs AND TRX_TYPE_ID = 42 AND FIRST_REC_DATE > :since) T""")
                .param("whs", whs)
                .param("since", since)
                .query(Integer.class)
                .single() > 0;
    }

    public record BlockingDocument(Type type, String trxNo, LocalDate date, String otherWarehouse) {
        public enum Type {
            SALE_REQUEST_OPEN,
            TRANSFER_REQUEST_OPEN,
            TRANSFER_ORDER_NOT_SHIPPED,
            TRANSFER_NOT_RECEIVED,
            INTERNAL_USE_ORDER_OPEN
        }
    }

    public record CatalogRows(List<String> priceCodes, List<CatalogRow> rows) {
    }

    public record CatalogRow(String barcode, String code, String name, String brand, BigDecimal quantity,
                             String notes, List<BigDecimal> prices, List<BigDecimal> discounts) {
    }

    public record Barcode(String itemCode, String barcode) {
    }

    public record WarehouseStock(String warehouseCode, String warehouseName, BigDecimal quantity) {
    }

    public record StockLine(String warehouseCode, String itemCode, String itemName, BigDecimal quantity) {
    }
}
