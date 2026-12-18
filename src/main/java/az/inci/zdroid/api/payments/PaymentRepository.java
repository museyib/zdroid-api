package az.inci.zdroid.api.payments;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import az.inci.zdroid.api.common.Sql;
import az.inci.zdroid.api.payments.PaymentDtos.InvoiceAllocation;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentDetail;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentKind;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentRequest;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentSummary;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Payment staging and history. ANDROID_PAYMENTS and ANDROID_DIRECT_PAYMENTS are permanent logs:
 * rows are never deleted; the ERP procedure sets STATUS = 1 and NEXT_TRX_NO (the cash document)
 * on the rows it processes. Write methods must run inside the caller's transaction, holding the
 * {@code UserStagingLock}.
 */
@Repository
public class PaymentRepository {

    /**
     * Rows whose cash document was cancelled in the ERP (OCSH_DOC.REC_STATUS = 5) are not shown;
     * neither are rows without a cash document, as in the legacy {@code NOT IN} query. The column is
     * qualified with the staging table's alias so it can never bind to an OCSH_DOC column of the same name.
     */
    private static String notCancelled(String alias) {
        return """
                %1$s.NEXT_TRX_NO IS NOT NULL
                AND NOT EXISTS (SELECT 1 FROM OCSH_DOC D WHERE D.TRX_NO = %1$s.NEXT_TRX_NO AND D.REC_STATUS = 5)"""
                .formatted(alias);
    }

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public PaymentRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Legacy {@code saveInvoicePayments}: one ANDROID_PAYMENTS row per invoice the payment is applied to. */
    public void stageInvoicePayment(String userId, String deviceId, PaymentRequest p) {
        for (InvoiceAllocation inv : p.invoices()) {
            jdbc.sql("""
                            INSERT INTO ANDROID_PAYMENTS (INVOICE_TRX_ID, INVOICE_TRX_NO, INVOICE_TRX_DATE,
                                INVOICE_TRX_TYPE_ID, INVOICE_OPEN_AMOUNT_ORG, INVOICE_CURR_CODE, INVOICE_EX_RATE_CODE,
                                INVOICE_EX_RATE, INVOICE_BP_CODE, PAYMENT_AMOUNT_ORG, PAYMENT_CURR_CODE,
                                PAYMENT_EX_RATE_CODE, PAYMENT_EX_RATE, PAYMENT_DATE, SBE_CODE, USER_ID, TERMINAL)
                            VALUES (:trxId, :trxNo, :trxDate, :trxTypeId, :openAmount, :invCurr, :invRateCode,
                                :invRate, :bp, :amount, :curr, :rateCode, :rate, :date, :sbe, :userId, :terminal)""")
                    .param("trxId", inv.trxId())
                    .param("trxNo", inv.trxNo())
                    .param("trxDate", inv.trxDate())
                    .param("trxTypeId", inv.trxTypeId())
                    .param("openAmount", inv.openAmount())
                    .param("invCurr", inv.currency())
                    .param("invRateCode", inv.exchangeRateCode())
                    .param("invRate", inv.exchangeRate())
                    .param("bp", p.customerCode())
                    .param("amount", inv.amount())
                    .param("curr", p.currency())
                    .param("rateCode", p.exchangeRateCode())
                    .param("rate", p.exchangeRate())
                    .param("date", p.date())
                    .param("sbe", p.salesUnitCode())
                    .param("userId", userId)
                    .param("terminal", deviceId)
                    .update();
        }
    }

    /** Legacy {@code saveDepositPayments}: one ANDROID_DIRECT_PAYMENTS row. */
    public void stageDeposit(String userId, String deviceId, PaymentRequest p) {
        jdbc.sql("""
                        INSERT INTO ANDROID_DIRECT_PAYMENTS (BP_CODE, SBE_CODE, PAYMENT_AMOUNT_ORG, PAYMENT_CURR_CODE,
                            PAYMENT_EX_RATE_CODE, PAYMENT_EX_RATE, PAYMENT_DATE, USER_ID, TERMINAL)
                        VALUES (:bp, :sbe, :amount, :curr, :rateCode, :rate, :date, :userId, :terminal)""")
                .param("bp", p.customerCode())
                .param("sbe", p.salesUnitCode())
                .param("amount", p.amount())
                .param("curr", p.currency())
                .param("rateCode", p.exchangeRateCode())
                .param("rate", p.exchangeRate())
                .param("date", p.date())
                .param("userId", userId)
                .param("terminal", deviceId)
                .update();
    }

    /** Runs the ERP procedure that turns the user's pending staged rows into cash documents (OCSH_DOC). */
    public void createCashDocuments(String userId, PaymentKind kind) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO." + kind.procedure() + " ?", nvarchar(userId));
    }

    /** Legacy {@code getPaymentInfo}: what this user collected, per customer, kind and currency. */
    public List<PaymentSummary> findSummary(String userId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        SELECT BP_CODE, BP_NAME, KIND, SUM(PAYMENT_AMOUNT_ORG) AS AMOUNT, PAYMENT_CURR_CODE FROM (
                            SELECT AP.INVOICE_BP_CODE AS BP_CODE, BM.BP_NAME, 'INVOICE' AS KIND,
                                   AP.PAYMENT_AMOUNT_ORG, AP.PAYMENT_CURR_CODE
                            FROM ANDROID_PAYMENTS AP JOIN BP_MASTER BM ON AP.INVOICE_BP_CODE = BM.BP_CODE
                            WHERE AP.STATUS = 1 AND AP.USER_ID = :userId
                              AND AP.PAYMENT_DATE >= :from AND AP.PAYMENT_DATE < :toExclusive AND %1$s
                            UNION ALL
                            SELECT AP.BP_CODE, BM.BP_NAME, 'DEPOSIT',
                                   AP.PAYMENT_AMOUNT_ORG, AP.PAYMENT_CURR_CODE
                            FROM ANDROID_DIRECT_PAYMENTS AP JOIN BP_MASTER BM ON AP.BP_CODE = BM.BP_CODE
                            WHERE AP.STATUS = 1 AND AP.USER_ID = :userId
                              AND AP.PAYMENT_DATE >= :from AND AP.PAYMENT_DATE < :toExclusive AND %1$s
                        ) X
                        GROUP BY BP_CODE, BP_NAME, KIND, PAYMENT_CURR_CODE
                        ORDER BY BP_CODE, KIND, PAYMENT_CURR_CODE""".formatted(notCancelled("AP")))
                .param("userId", userId)
                .param("from", from)
                .param("toExclusive", to.plusDays(1))
                .query((rs, n) -> new PaymentSummary(rs.getString(1), rs.getString(2),
                        PaymentKind.valueOf(rs.getString(3)), rs.getBigDecimal(4), rs.getString(5)))
                .list();
    }

    /** Legacy {@code getPaymentInfoDetail}: this user's individual payments from one customer in one currency. */
    public List<PaymentDetail> findDetails(String userId, LocalDate from, LocalDate to, String customerCode,
                                           String currency) {
        return jdbc.sql("""
                        SELECT KIND, PAYMENT_AMOUNT_ORG, PAYMENT_CURR_CODE, SERVER_DATE, NEXT_TRX_NO FROM (
                            SELECT 'INVOICE' AS KIND, AP.PAYMENT_AMOUNT_ORG, AP.PAYMENT_CURR_CODE, AP.SERVER_DATE,
                                   AP.NEXT_TRX_NO
                            FROM ANDROID_PAYMENTS AP
                            WHERE AP.STATUS = 1 AND AP.USER_ID = :userId AND AP.INVOICE_BP_CODE = :bp
                              AND AP.PAYMENT_CURR_CODE = :curr
                              AND AP.PAYMENT_DATE >= :from AND AP.PAYMENT_DATE < :toExclusive AND %1$s
                            UNION ALL
                            SELECT 'DEPOSIT', AP.PAYMENT_AMOUNT_ORG, AP.PAYMENT_CURR_CODE, AP.SERVER_DATE, AP.NEXT_TRX_NO
                            FROM ANDROID_DIRECT_PAYMENTS AP
                            WHERE AP.STATUS = 1 AND AP.USER_ID = :userId AND AP.BP_CODE = :bp
                              AND AP.PAYMENT_CURR_CODE = :curr
                              AND AP.PAYMENT_DATE >= :from AND AP.PAYMENT_DATE < :toExclusive AND %1$s
                        ) X
                        ORDER BY KIND, SERVER_DATE""".formatted(notCancelled("AP")))
                .param("userId", userId)
                .param("bp", customerCode)
                .param("curr", currency)
                .param("from", from)
                .param("toExclusive", to.plusDays(1))
                .query((rs, n) -> new PaymentDetail(PaymentKind.valueOf(rs.getString(1)), rs.getBigDecimal(2),
                        rs.getString(3), Sql.localDateTime(rs, 4), rs.getString(5)))
                .list();
    }
}
