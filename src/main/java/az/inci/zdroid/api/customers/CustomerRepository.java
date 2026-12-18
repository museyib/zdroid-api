package az.inci.zdroid.api.customers;

import az.inci.zdroid.api.common.Sql;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Customers (business partners) and their open invoices, scoped by the user's sales-unit hierarchy. */
@Repository
public class CustomerRepository {

    private final JdbcClient jdbc;

    public CustomerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Legacy {@code customer} action: one row per customer and sales unit the customer is assigned to
     * under the user's hierarchy (legacy returned the same rows without saying which unit each was for).
     * Figures as in legacy: the credit limit is the row's unit's (default 50000); the balance is per
     * sales unit only when the user's list is that one unit, otherwise the customer's company-wide balance.
     *
     * <p>The hierarchy filter is always applied. (The legacy service dropped it for manager "0",
     * but its SQL then still referenced the missing {@code SH} alias and failed, so that path
     * never returned data.)
     */
    public List<Customer> findCustomers(String company, String salesUnitList) {
        String sql = """
                SELECT M.BP_CODE, M.BP_NAME, SH.SBE_CODE AS SALES_UNIT_CODE, SM.SBE_NAME AS SALES_UNIT_NAME,
                       CASE WHEN EXISTS (SELECT SBE_CODE FROM SBE_BP WHERE BP_CODE = M.BP_CODE AND SBE_CODE = L.SBE_CODE)
                            THEN DBO.FN_BP_BLN_OPR_FOR_SBE(:cc, M.BP_CODE, L.SBE_CODE, NULL, GETDATE(), NULL)
                            ELSE DBO.FN_BP_BLN_OPR(:cc, M.BP_CODE, NULL, GETDATE(), NULL) END AS BP_BALANCE,
                       P.PRICE_CODE,
                       ISNULL(DBO.FN_GET_BP_CREDIT_LIMIT_OPR_DEF(:cc, M.BP_CODE, SH.SBE_CODE, NULL), 50000) AS CREDIT_LIMIT_OPR,
                       ISNULL(BC.SALE_TAX_CODE, '') AS SALE_TAX_CODE
                FROM BP_MASTER M
                LEFT JOIN BP_COMPANY BC ON BC.BP_CODE = M.BP_CODE AND BC.CC = :cc
                LEFT JOIN SBE_BP L ON L.BP_CODE = M.BP_CODE AND L.SBE_CODE = :sbeList
                INNER JOIN (SELECT S.BP_CODE, S.SBE_CODE FROM SBE_BP S
                            INNER JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbeList, '')) H ON H.SBE_CODE = S.SBE_CODE) SH
                        ON SH.BP_CODE = M.BP_CODE
                LEFT JOIN SBE_MASTER SM ON SM.SBE_CODE = SH.SBE_CODE
                INNER JOIN BP_PRICE P ON P.BP_CODE = M.BP_CODE
                       AND P.INV_CODE IS NULL AND P.INV_QUOTA_CODE IS NULL AND P.INV_CATEGORY_ID IS NULL
                       AND P.INV_GROUP_ID IS NULL AND P.INV_BRAND_CODE IS NULL
                ORDER BY M.BP_NAME, M.BP_CODE, SM.SBE_NAME""";
        return jdbc.sql(sql)
                .param("cc", company)
                .param("sbeList", salesUnitList)
                .query((rs, n) -> new Customer(
                        rs.getString("BP_CODE"),
                        rs.getString("BP_NAME"),
                        rs.getString("SALES_UNIT_CODE"),
                        rs.getString("SALES_UNIT_NAME"),
                        rs.getString("SALE_TAX_CODE"),
                        rs.getString("PRICE_CODE"),
                        rs.getBigDecimal("BP_BALANCE"),
                        rs.getBigDecimal("CREDIT_LIMIT_OPR")))
                .list();
    }

    /** Legacy {@code getOpenInvoices}. The view's first nine columns, read by position as before. */
    public List<OpenInvoice> findOpenInvoices(String salesUnitList) {
        return jdbc.sql("""
                        SELECT O.* FROM OPEN_INVOICES_VW O
                        JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:sbeList, '')) SH ON O.SBE_CODE = SH.SBE_CODE""")
                .param("sbeList", salesUnitList)
                .query((rs, n) -> new OpenInvoice(
                        rs.getLong(1),
                        rs.getString(2),
                        rs.getInt(3),
                        Sql.localDate(rs, 4),
                        rs.getBigDecimal(5),
                        rs.getString(6),
                        rs.getBigDecimal(7),
                        rs.getString(8),
                        rs.getString(9)))
                .list();
    }

    /**
     * @param balance     current balance in the operational currency (positive = customer owes)
     * @param creditLimit credit limit in the operational currency
     */
    /** One row per customer and sales unit: a customer appears once for each of the user's units it is assigned to. */
    public record Customer(String code, String name, String salesUnitCode, String salesUnitName, String taxCode, String priceCode,
                           BigDecimal balance, BigDecimal creditLimit) {
    }

    public record OpenInvoice(long trxId, String trxNo, int trxTypeId, LocalDate trxDate, BigDecimal openAmount,
                              String currency, BigDecimal exchangeRate, String exchangeRateCode, String customerCode) {
    }
}
