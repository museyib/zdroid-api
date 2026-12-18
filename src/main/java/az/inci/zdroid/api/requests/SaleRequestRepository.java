package az.inci.zdroid.api.requests;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import az.inci.zdroid.api.common.Sql;
import az.inci.zdroid.api.documents.DocumentDtos.DocumentLine;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Sale requests (SRQ): header REQ_DOC (TRX_TYPE_ID 31), customer line RBP_TRX, item lines RINV_TRX.
 * A request line whose NEXT_TRX_NO is set has already been copied into an order. REC_STATUS 3 = open.
 *
 * <p>A user sees the open requests of their own warehouse (PARAM_WHS) and of their sales-unit
 * hierarchy (PARAM_MANAGER), as in legacy; both now come from the server, not the device.
 */
@Repository
public class SaleRequestRepository {

    /** Legacy {@code openRequests} also hid web-shop requests of sales unit ST007. */
    private static final String VISIBLE = """
            RD.TRX_TYPE_ID = 31
            AND NOT (RD.SBE_CODE = 'ST007' AND RD.FIRST_REC_USER = 'ECOMMERCE')
            AND (RD.WHS_CODE = :whs OR RD.SBE_CODE IN (SELECT SBE_CODE FROM DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:roots, ''))))""";

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public SaleRequestRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Legacy {@code openRequests}, with the customer's balance and remaining credit limit. The limit
     * is joined on the request's customer (legacy joined it on the balance row, so a customer without
     * a balance row showed a limit of 0); null means no limit is set.
     */
    public List<RequestSummary> findOpen(String whs, String roots) {
        return jdbc.sql("""
                        SELECT RD.TRX_NO, RD.TRX_DATE, RD.AMOUNT_OPR, RD.WHS_CODE, WM.WHS_NAME, RD.BP_CODE, RD.BP_NAME,
                               RD.SBE_CODE, RD.SBE_NAME, ISNULL(BD.BALANCE_TODAY_OPR, 0),
                               CL.CREDIT_LIMIT_OPR - ISNULL(BD.BALANCE_TODAY_OPR, 0) - CL.BALANCE_CLOSE_OPR_TO_BE_INVOICED,
                               ISNULL(RD.INTERNET_FLAG, 0)
                        FROM REQ_DOC RD
                        JOIN WHS_MASTER WM ON WM.WHS_CODE = RD.WHS_CODE
                        LEFT JOIN DBO.FN_GET_BP_BALANCE_DATA(NULL, NULL, NULL, GETDATE(), GETDATE()) BD
                               ON BD.BP_CODE = RD.BP_CODE AND BD.SBE_CODE = RD.SBE_CODE
                        LEFT JOIN DBO.FN_GET_BP_CREDIT_LIMIT(NULL, NULL, NULL, GETDATE(), GETDATE()) CL
                               ON CL.BP_CODE = RD.BP_CODE AND CL.SBE_CODE = RD.SBE_CODE
                        WHERE RD.REC_STATUS = 3 AND %s
                        ORDER BY RD.TRX_NO DESC""".formatted(VISIBLE))
                .param("whs", whs)
                .param("roots", roots)
                .query((rs, n) -> new RequestSummary(rs.getString(1), Sql.localDate(rs, 2), rs.getBigDecimal(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                        rs.getString(9), rs.getBigDecimal(10), rs.getBigDecimal(11), rs.getInt(12) == 1))
                .list();
    }

    /**
     * The request, if the user may see it (any status). REQ_DOC has no price list: each line keeps
     * the one it was priced from (RINV_TRX.PRICE_CODE). The request's price list is the one its lines
     * use (on BMSB1_T they never differ within a request), else the customer's general price list.
     */
    public Optional<RequestHeader> findVisible(String trxNo, String whs, String roots) {
        return jdbc.sql("""
                        SELECT RD.TRX_NO, RD.TRX_DATE, RD.BP_CODE, RD.BP_NAME, RD.SBE_CODE, RD.WHS_CODE,
                               RD.AMOUNT_OPR, RD.REC_STATUS,
                               COALESCE((SELECT TOP 1 L.PRICE_CODE FROM RINV_TRX L
                                         WHERE L.TRX_NO = RD.TRX_NO AND NULLIF(L.PRICE_CODE, '') IS NOT NULL
                                         GROUP BY L.PRICE_CODE ORDER BY COUNT(*) DESC, L.PRICE_CODE),
                                        (SELECT TOP 1 BP.PRICE_CODE FROM BP_PRICE BP
                                         WHERE BP.BP_CODE = RD.BP_CODE AND BP.INV_CODE IS NULL AND BP.INV_QUOTA_CODE IS NULL
                                           AND BP.INV_CATEGORY_ID IS NULL AND BP.INV_GROUP_ID IS NULL
                                           AND BP.INV_BRAND_CODE IS NULL
                                         ORDER BY BP.PRICE_CODE))
                        FROM REQ_DOC RD
                        WHERE RD.TRX_NO = :trxNo AND %s""".formatted(VISIBLE))
                .param("trxNo", trxNo)
                .param("whs", whs)
                .param("roots", roots)
                .query((rs, n) -> new RequestHeader(rs.getString(1), Sql.localDate(rs, 2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getBigDecimal(7), rs.getInt(8),
                        Optional.ofNullable(rs.getString(9)).map(String::trim).filter(s -> !s.isEmpty()).orElse(null)))
                .optional();
    }

    /** True if any line of the request (copied into an order or not) is for the item. */
    public boolean hasItem(String trxNo, String itemCode) {
        return jdbc.sql("SELECT COUNT(*) FROM RINV_TRX WHERE TRX_NO = :trxNo AND INV_CODE = :itemCode")
                .param("trxNo", trxNo)
                .param("itemCode", itemCode)
                .query(Integer.class)
                .single() > 0;
    }

    /**
     * Legacy {@code insertInvIntoSaleRequest}: the procedure adds the line with the customer, sales
     * unit, warehouse, currency and tax code of the request's other lines, and refreshes the header and
     * customer line totals. It does not fill the line's price list, which the request's other lines
     * carry, so that is written afterwards in the same transaction.
     *
     * @param price the price list's price before discount (the procedure applies the discount)
     */
    public void addLine(String trxNo, String itemCode, BigDecimal quantity, BigDecimal price, BigDecimal discount,
                        String priceCode, String userId, String deviceId) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_INSERT_INV_INTO_SALE_REQUEST ?, ?, ?, ?, ?, ?, ?",
                nvarchar(trxNo), nvarchar(itemCode), quantity, price, discount, nvarchar(userId), nvarchar(deviceId));
        jdbc.sql("""
                        UPDATE RINV_TRX SET PRICE_CODE = :priceCode, LIST_PRICE = :price
                        WHERE TRX_NO = :trxNo AND INV_CODE = :itemCode AND PRICE_CODE IS NULL""")
                .param("priceCode", priceCode)
                .param("price", price)
                .param("trxNo", trxNo)
                .param("itemCode", itemCode)
                .update();
    }

    /** Lines not yet copied into an order (legacy {@code getOrderForStatsByNo} for SRQ), with the allowed discount. */
    public List<DocumentLine> findOpenLines(String trxNo) {
        return jdbc.sql("""
                        SELECT L.TRX_ID, L.INV_CODE, L.INV_NAME, L.QTY, L.UNIT_PRICE_ORG, L.DISCOUNT_RATIO,
                               L.DISCOUNT_ORG, L.TAX_AMOUNT_OPR, NULL, PL.MAX_DISCOUNT_RATIO
                        FROM RINV_TRX L
                        LEFT JOIN PRICE_LIST PL ON PL.INV_CODE = L.INV_CODE AND PL.PRICE_CODE = 'P01'
                        WHERE L.TRX_NO = :trxNo AND L.NEXT_TRX_NO IS NULL
                        ORDER BY L.TRX_ID""")
                .param("trxNo", trxNo)
                .query((rs, n) -> new DocumentLine(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7),
                        rs.getBigDecimal(8), rs.getString(9), rs.getBigDecimal(10), null, null))
                .list();
    }

    /** Item code of the line, if it belongs to the request and is not yet copied into an order. */
    public Optional<String> findOpenLineItem(String trxNo, long lineId) {
        return jdbc.sql("""
                        SELECT INV_CODE FROM RINV_TRX
                        WHERE TRX_NO = :trxNo AND TRX_ID = :lineId AND NEXT_TRX_NO IS NULL""")
                .param("trxNo", trxNo)
                .param("lineId", lineId)
                .query(String.class)
                .optional();
    }

    public int countOpenLines(String trxNo) {
        return jdbc.sql("SELECT COUNT(*) FROM RINV_TRX WHERE TRX_NO = :trxNo AND NEXT_TRX_NO IS NULL")
                .param("trxNo", trxNo)
                .query(Integer.class)
                .single();
    }

    /** Legacy {@code updateInvInSaleRequest}; the procedure recalculates the amounts. */
    public void updateLine(String trxNo, String itemCode, BigDecimal quantity, BigDecimal discount, long lineId,
                           String userId, String deviceId) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_UPDATE_INV_IN_SALE_REQUEST ?, ?, ?, ?, ?, ?, ?",
                nvarchar(trxNo), nvarchar(itemCode), quantity, discount, lineId, nvarchar(userId), nvarchar(deviceId));
    }

    /**
     * Legacy {@code deleteInvFromSaleRequest}: delete an open line and refresh the header and
     * customer line totals (summed over this request only, all lines included, as legacy did).
     */
    public int deleteLine(String trxNo, long lineId, String userId, String deviceId) {
        int deleted = jdbc.sql("DELETE FROM RINV_TRX WHERE TRX_NO = :trxNo AND TRX_ID = :lineId AND NEXT_TRX_NO IS NULL")
                .param("trxNo", trxNo)
                .param("lineId", lineId)
                .update();
        jdbc.sql("""
                        UPDATE RD SET AMOUNT_LOC = RT.AMOUNT_LOC, AMOUNT_OPR = RT.AMOUNT_OPR, AMOUNT_ORG = RT.AMOUNT_ORG,
                               LAST_REC_USER = :userId, LAST_HOST_NAME = :deviceId,
                               LAST_REC_DATE = CONVERT(VARCHAR(50), GETDATE(), 120)
                        FROM REQ_DOC RD
                        JOIN (SELECT TRX_NO, SUM(AMOUNT_OPR + TAX_AMOUNT_OPR) AMOUNT_OPR,
                                     SUM(AMOUNT_ORG + TAX_AMOUNT_ORG) AMOUNT_ORG, SUM(AMOUNT_LOC + TAX_AMOUNT_LOC) AMOUNT_LOC
                              FROM RINV_TRX WHERE TRX_NO = :trxNo GROUP BY TRX_NO) RT ON RD.TRX_NO = RT.TRX_NO
                        WHERE RD.TRX_NO = :trxNo""")
                .param("userId", userId)
                .param("deviceId", deviceId)
                .param("trxNo", trxNo)
                .update();
        jdbc.sql("""
                        UPDATE RBP SET AMOUNT_LOC = RT.AMOUNT_LOC, AMOUNT_OPR = RT.AMOUNT_OPR, AMOUNT_ORG = RT.AMOUNT_ORG
                        FROM RBP_TRX RBP
                        JOIN (SELECT TRX_NO, SUM(AMOUNT_OPR + TAX_AMOUNT_OPR) AMOUNT_OPR,
                                     SUM(AMOUNT_ORG + TAX_AMOUNT_ORG) AMOUNT_ORG, SUM(AMOUNT_LOC + TAX_AMOUNT_LOC) AMOUNT_LOC
                              FROM RINV_TRX WHERE TRX_NO = :trxNo GROUP BY TRX_NO) RT ON RBP.TRX_NO = RT.TRX_NO
                        WHERE RBP.TRX_NO = :trxNo""")
                .param("trxNo", trxNo)
                .update();
        return deleted;
    }

    /** Legacy {@code cancelRequest}, only for an open request. Returns 0 if it was not open any more. */
    public int cancel(String trxNo, String userId, String deviceId) {
        return jdbc.sql("""
                        UPDATE REQ_DOC SET REC_STATUS = 5, CLOSED_FLAG = 1, LAST_REC_USER = :userId,
                               LAST_REC_DATE = CONVERT(DATETIME2(0), GETDATE()), LAST_HOST_NAME = :deviceId
                        WHERE TRX_NO = :trxNo AND TRX_TYPE_ID = 31 AND REC_STATUS = 3""")
                .param("userId", userId)
                .param("deviceId", deviceId)
                .param("trxNo", trxNo)
                .update();
    }

    /**
     * Legacy {@code copyToSor}: the ERP turns the request into a sale order. Returns the
     * procedure's @ERROR_MESSAGE; empty or null means success.
     */
    public String convertToOrder(String trxNo, String userId, String deviceId) {
        return Sql.executeForLastValue(jdbcTemplate, """
                        SET NOCOUNT ON;
                        DECLARE @msg NVARCHAR(MAX);
                        EXEC DBO.SP_SRQ_TO_SOR @PREV_TRX_NO = ?, @USER_ID = ?, @DEVICE = ?, @ERROR_MESSAGE = @msg OUTPUT;
                        SELECT @msg;""",
                nvarchar(trxNo), nvarchar(userId), nvarchar(deviceId));
    }

    /**
     * @param remainingCreditLimit credit limit minus balance minus what is still to be invoiced; null if no limit is set
     * @param fromWebShop          INTERNET_FLAG: the request came from the web shop
     */
    public record RequestSummary(String trxNo, LocalDate date, BigDecimal amount, String warehouseCode,
                                 String warehouseName, String customerCode, String customerName, String salesUnitCode,
                                 String salesUnitName, BigDecimal customerBalance, BigDecimal remainingCreditLimit,
                                 boolean fromWebShop) {
    }

    /**
     * @param recStatus 3 open, 5 cancelled
     * @param priceCode the price list new lines are priced from; null if neither the lines nor the customer name one
     */
    public record RequestHeader(String trxNo, LocalDate date, String customerCode, String customerName,
                                String salesUnitCode, String warehouseCode, BigDecimal amount, int recStatus,
                                String priceCode) {
    }
}
