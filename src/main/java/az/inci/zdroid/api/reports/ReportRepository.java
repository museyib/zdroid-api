package az.inci.zdroid.api.reports;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import az.inci.zdroid.api.common.Sql;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Report queries of the legacy service, with every value bound as a parameter. Date filters stay
 * {@code BETWEEN from AND to} on dates, as in legacy, so the figures match the ERP's own functions
 * (which take the same DATETIME bounds). Callers have already checked sales units and customers.
 */
@Repository
public class ReportRepository {

    private final JdbcClient jdbc;

    public ReportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Legacy {@code sbeturnover}: per sales unit and item category, cash and bank collections,
     * sales and discounts, with the ERP's profit figures. Payments have no item lines, so they come
     * in the row without a category.
     */
    public List<TurnoverRow> turnoverByCategory(String salesUnit, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        SELECT T.SBE_CODE, T.SBE_NAME, T.CASH, T.BANK, T.SALES, T.DISC,
                               ISNULL(P.PROFIT_AMOUNT, 0), ISNULL(P.PROFIT_PERCENT, 0),
                               (SELECT CASE WHEN SUM(AMOUNT) != 0 THEN SUM(PROFIT_AMOUNT) / SUM(AMOUNT) * 100 ELSE 0 END
                                FROM DBO.FN_SBE_SALE_PROFIT_HIER_BY_BP(:from, :to, :sbe)),
                               T.INV_CATEGORY_NAME
                        FROM (SELECT B.SBE_CODE, H.SBE_NAME,
                                     -SUM(CASE WHEN B.TRX_TYPE_ID IN (8, 9) THEN B.DBT_CRD * B.AMOUNT_OPR ELSE 0 END) AS CASH,
                                     -SUM(CASE WHEN B.TRX_TYPE_ID IN (19, 35) THEN B.DBT_CRD * (B.AMOUNT_OPR + B.TAX_AMOUNT_OPR) ELSE 0 END) AS BANK,
                                     -SUM(I.DBT_CRD * (I.AMOUNT_OPR + I.TAX_AMOUNT_OPR)) AS SALES,
                                     -SUM(I.DBT_CRD * I.DISCOUNT_ORG) AS DISC,
                                     CT.INV_CATEGORY_NAME
                              FROM BP_TRX B
                              JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = B.SBE_CODE
                              LEFT JOIN IVC_TRX I ON I.TRX_NO = B.TRX_NO
                              LEFT JOIN INV_MASTER M ON M.INV_CODE = I.INV_CODE
                              LEFT JOIN INV_CATEGORY CT ON M.INV_CATEGORY_ID = CT.INV_CATEGORY_ID
                              WHERE B.TRX_DATE BETWEEN :from AND :to
                                AND B.TRX_TYPE_ID IN (8, 9, 19, 35, 17, 22, 27)
                              GROUP BY B.SBE_CODE, CT.INV_CATEGORY_NAME, H.SBE_NAME) T
                        LEFT JOIN (SELECT SBE_CODE, SUM(PROFIT_AMOUNT) AS PROFIT_AMOUNT,
                                          CASE WHEN SUM(AMOUNT) != 0 THEN SUM(PROFIT_AMOUNT) / SUM(AMOUNT) * 100 ELSE 0 END AS PROFIT_PERCENT
                                   FROM DBO.FN_SBE_SALE_PROFIT_HIER_BY_BP(:from, :to, :sbe)
                                   GROUP BY SBE_CODE) P ON T.SBE_CODE = P.SBE_CODE
                        ORDER BY T.SBE_NAME, T.SBE_CODE, T.INV_CATEGORY_NAME""")
                .param("from", from)
                .param("to", to)
                .param("sbe", salesUnit)
                .query((rs, n) -> new TurnoverRow(rs.getString(1), rs.getString(2), zero(rs.getBigDecimal(3)),
                        zero(rs.getBigDecimal(4)), zero(rs.getBigDecimal(5)), zero(rs.getBigDecimal(6)),
                        zero(rs.getBigDecimal(7)), zero(rs.getBigDecimal(8)), zero(rs.getBigDecimal(9)),
                        rs.getString(10)))
                .list();
    }

    /** Legacy {@code sbeturnoverextended}: sales per sales unit, producer and brand (types 17, 22, 27). */
    public List<BrandTurnoverRow> turnoverByBrand(String salesUnit, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        SELECT IT.SBE_CODE, SH.SBE_NAME, P.PRODUCER_CODE, P.PRODUCER_NAME, IM.INV_BRAND_CODE,
                               -SUM(IT.DBT_CRD * (IT.AMOUNT_OPR + IT.TAX_AMOUNT_OPR))
                        FROM IVC_TRX IT
                        JOIN INV_MASTER IM ON IT.INV_CODE = IM.INV_CODE
                        JOIN DBO.FN_GET_SBE_HIERARCHY(:sbe) SH ON IT.SBE_CODE = SH.SBE_CODE
                        LEFT JOIN INV_PRODUCER P ON IM.PRODUCER_CODE = P.PRODUCER_CODE
                        WHERE IT.TRX_TYPE_ID IN (17, 22, 27) AND IT.TRX_DATE BETWEEN :from AND :to
                        GROUP BY IT.SBE_CODE, SH.SBE_NAME, P.PRODUCER_CODE, P.PRODUCER_NAME, IM.INV_BRAND_CODE
                        ORDER BY IT.SBE_CODE, P.PRODUCER_NAME, IM.INV_BRAND_CODE""")
                .param("sbe", salesUnit)
                .param("from", from)
                .param("to", to)
                .query((rs, n) -> new BrandTurnoverRow(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), zero(rs.getBigDecimal(6))))
                .list();
    }

    /**
     * Legacy {@code bpCategorySale}: a customer's sales (types 17, 27) per item category. Legacy
     * matched the user's sales unit exactly; here the user's whole hierarchy (or the chosen unit's).
     */
    public List<CategorySalesRow> customerSalesByCategory(String customer, String salesUnits, LocalDate from,
                                                          LocalDate to) {
        return jdbc.sql("""
                        SELECT IM.INV_CATEGORY_ID, CT.INV_CATEGORY_NAME, -SUM(IT.DBT_CRD * (IT.AMOUNT_OPR + IT.TAX_AMOUNT_OPR))
                        FROM IVC_TRX IT
                        JOIN INV_MASTER IM ON IT.INV_CODE = IM.INV_CODE
                        LEFT JOIN INV_CATEGORY CT ON CT.INV_CATEGORY_ID = IM.INV_CATEGORY_ID
                        JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = IT.SBE_CODE
                        WHERE IT.TRX_TYPE_ID IN (17, 27) AND IT.TRX_DATE BETWEEN :from AND :to AND IT.BP_CODE = :bp
                        GROUP BY IM.INV_CATEGORY_ID, CT.INV_CATEGORY_NAME
                        ORDER BY 3 DESC""")
                .param("sbe", salesUnits)
                .param("from", from)
                .param("to", to)
                .param("bp", customer)
                .query((rs, n) -> new CategorySalesRow(rs.getString(1), rs.getString(2), zero(rs.getBigDecimal(3))))
                .list();
    }

    /** The ERP's profit percent of the customer's sales in the period (all sales units, as in legacy). */
    public BigDecimal customerProfitPercent(String customer, LocalDate from, LocalDate to) {
        return zero(jdbc.sql("SELECT DBO.FN_BP_SALE_PROFIT_PERCENT(:from, :to, :bp)")
                .param("from", from)
                .param("to", to)
                .param("bp", customer)
                .query(BigDecimal.class)
                .optional()
                .orElse(null));
    }

    /** Legacy {@code getSbeTargetReport}: collections against targets per sales unit for one month. */
    public List<MonthlyTargetRow> monthlyTargets(String salesUnits, int year, int month) {
        return jdbc.sql("""
                        SELECT M.SBE_CODE, M.SBE_NAME, ABS(ISNULL(V.CASH_AMOUNT, 0) + ISNULL(V.BANK_AMOUNT, 0)),
                               ISNULL(T.AMOUNT, 0)
                        FROM SBE_COLLECTED_AMOUNTS_VW V
                        FULL JOIN SBE_TARGETS T ON T.SBE_CODE = V.SBE_CODE AND T.YEAR_ = V.YEAR_ AND T.MONTH_ = V.MONTH_
                        INNER JOIN SBE_MASTER M ON M.SBE_CODE = ISNULL(V.SBE_CODE, T.SBE_CODE)
                        INNER JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = ISNULL(V.SBE_CODE, T.SBE_CODE)
                        WHERE ISNULL(V.YEAR_, T.YEAR_) = :year AND ISNULL(V.MONTH_, T.MONTH_) = :month
                        ORDER BY M.SBE_NAME""")
                .param("sbe", salesUnits)
                .param("year", year)
                .param("month", month)
                .query((rs, n) -> new MonthlyTargetRow(rs.getString(1), rs.getString(2), zero(rs.getBigDecimal(3)),
                        zero(rs.getBigDecimal(4))))
                .list();
    }

    /** Legacy {@code getSingleSbeTargetReport}: collections against targets per month of a year. */
    public List<YearlyTargetRow> yearlyTargets(String salesUnits, int year) {
        return jdbc.sql("""
                        SELECT ISNULL(V.MONTH_, T.MONTH_), SUM(ABS(ISNULL(V.CASH_AMOUNT, 0) + ISNULL(V.BANK_AMOUNT, 0))),
                               SUM(ISNULL(T.AMOUNT, 0))
                        FROM SBE_COLLECTED_AMOUNTS_VW V
                        FULL JOIN SBE_TARGETS T ON T.SBE_CODE = V.SBE_CODE AND T.YEAR_ = V.YEAR_ AND T.MONTH_ = V.MONTH_
                        INNER JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = ISNULL(V.SBE_CODE, T.SBE_CODE)
                        WHERE ISNULL(V.YEAR_, T.YEAR_) = :year
                        GROUP BY ISNULL(V.MONTH_, T.MONTH_)
                        ORDER BY ISNULL(V.MONTH_, T.MONTH_)""")
                .param("sbe", salesUnits)
                .param("year", year)
                .query((rs, n) -> new YearlyTargetRow(rs.getInt(1), zero(rs.getBigDecimal(2)), zero(rs.getBigDecimal(3))))
                .list();
    }

    /**
     * Legacy {@code invMvmnt} (SP_INV_MVMNT_BY_TRX). The procedure names its columns in
     * Azerbaijani, so they are read by position: id, date (text), document, before, change, after,
     * counterpart code, counterpart name.
     */
    public List<StockMovementRow> stockMovement(String itemCode, String warehouse, LocalDate from, LocalDate to) {
        return jdbc.sql("EXEC DBO.SP_INV_MVMNT_BY_TRX ?, ?, ?, ?")
                .params(from, to, nvarchar(itemCode), nvarchar(warehouse))
                .query((rs, n) -> new StockMovementRow(date(rs.getString(2)), rs.getString(3), rs.getBigDecimal(4),
                        rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getString(7), rs.getString(8)))
                .list();
    }

    /** Legacy {@code getDeletedInvPickReport} (SP_DELETED_INVENTORY_BY_DETAILS_FOR_STORE, takes a unit list). */
    public List<DeletedPickRow> deletedPicks(String salesUnits, LocalDate from, LocalDate to) {
        return jdbc.sql("SET NOCOUNT ON; EXEC DBO.SP_DELETED_INVENTORY_BY_DETAILS_FOR_STORE ?, ?, ?")
                .params(from, to, nvarchar(salesUnits))
                .query((rs, n) -> new DeletedPickRow(rs.getString("TRX_NO"), Sql.localDate(rs, rs.findColumn("TRX_DATE")),
                        rs.getString("INV_CODE"), rs.getString("INV_NAME"), rs.getString("INV_BRAND_CODE"),
                        rs.getBigDecimal("ORDERED_QTY"), rs.getBigDecimal("DELETED_QTY"), rs.getString("PICK_STATUS"),
                        rs.getString("WHS_CODE"), rs.getString("BP_CODE"), rs.getString("BP_NAME"),
                        rs.getString("SBE_CODE"), rs.getString("SBE_NAME"), rs.getString("TARGET"),
                        rs.getString("REASON_DESC")))
                .list();
    }

    /** Legacy {@code getsalesactivity}: a customer's invoiced items (type 17) in the period. */
    public List<CustomerItemSalesRow> customerItemSales(String customer, String salesUnits, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        SELECT L.INV_CODE, L.INV_NAME, SUM(L.UOM_FACTOR * L.QTY), SUM(L.AMOUNT_OPR)
                        FROM ACC_DOC A
                        INNER JOIN BP_TRX B ON B.TRX_NO = A.TRX_NO AND B.BP_CODE = :bp
                        INNER JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbe, '')) H ON H.SBE_CODE = A.SBE_CODE
                        INNER JOIN IVC_TRX L ON L.TRX_NO = A.TRX_NO
                        WHERE A.TRX_TYPE_ID = 17 AND A.TRX_DATE >= :from AND A.TRX_DATE <= :to
                        GROUP BY L.INV_CODE, L.INV_NAME
                        ORDER BY L.INV_CODE""")
                .param("bp", customer)
                .param("sbe", salesUnits)
                .param("from", from)
                .param("to", to)
                .query((rs, n) -> new CustomerItemSalesRow(rs.getString(1), rs.getString(2), zero(rs.getBigDecimal(3)),
                        zero(rs.getBigDecimal(4))))
                .list();
    }

    private static BigDecimal zero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static LocalDate date(String text) {
        if (text == null || text.length() < 10) {
            return null;
        }
        try {
            return LocalDate.parse(text.substring(0, 10));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    public record TurnoverRow(String salesUnitCode, String salesUnitName, BigDecimal cash, BigDecimal bank,
                              BigDecimal sales, BigDecimal discount, BigDecimal profit, BigDecimal profitPercent,
                              BigDecimal totalProfitPercent, String category) {
    }

    /** @param producerName null when the item has no producer (legacy showed "&lt;Təyin edilməyib&gt;") */
    public record BrandTurnoverRow(String salesUnitCode, String salesUnitName, String producerCode,
                                   String producerName, String brand, BigDecimal amount) {
    }

    public record CategorySalesRow(String categoryId, String categoryName, BigDecimal amount) {
    }

    public record MonthlyTargetRow(String salesUnitCode, String salesUnitName, BigDecimal collected,
                                   BigDecimal target) {
    }

    public record YearlyTargetRow(int month, BigDecimal collected, BigDecimal target) {
    }

    /** @param quantity signed: positive in, negative out */
    public record StockMovementRow(LocalDate date, String documentNo, BigDecimal quantityBefore, BigDecimal quantity,
                                   BigDecimal quantityAfter, String counterpartCode, String counterpartName) {
    }

    public record DeletedPickRow(String trxNo, LocalDate date, String itemCode, String itemName, String brand,
                                 BigDecimal orderedQuantity, BigDecimal deletedQuantity, String pickStatus,
                                 String warehouseCode, String customerCode, String customerName,
                                 String salesUnitCode, String salesUnitName, String target, String reason) {
    }

    public record CustomerItemSalesRow(String itemCode, String itemName, BigDecimal quantity, BigDecimal amount) {
    }
}
