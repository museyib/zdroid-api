package az.inci.zdroid.api.sales;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import az.inci.zdroid.api.common.Sql;
import az.inci.zdroid.api.sales.SalesDocumentDtos.Line;
import az.inci.zdroid.api.sales.SalesDocumentDtos.SalesDocumentRequest;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Writes a device document into the ERP the way the legacy {@code createSaleDoc} did: stage the
 * lines in TERMINAL_REQ, then call the ERP procedure that builds the document from them. Every
 * method must run inside the caller's transaction, holding the {@code UserStagingLock}.
 */
@Repository
public class SalesDocumentRepository {

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public SalesDocumentRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Same columns and values as the legacy insert, as bound parameters.
     *
     * @param type      the type decided on the server (may differ from {@code doc.type()})
     * @param unitCosts unit cost per item code in upper case (M01 price); missing means 0, as on the legacy device
     */
    public void stage(String userId, String company, String branch, String deviceId, SalesDocumentRequest doc,
                      SalesDocumentType type, Map<String, BigDecimal> unitCosts) {
        jdbc.sql("DELETE FROM TERMINAL_REQ WHERE USER_ID = :userId").param("userId", userId).update();
        for (Line line : doc.lines()) {
            jdbc.sql("""
                            INSERT INTO TERMINAL_REQ (SYSTEM_NO, SYSTEM_DATE, USER_ID, CC, BRANCH_CODE, WHS_CODE,
                                SBE_CODE, INV_CODE, INV_QTY, PRICE, AMOUNT, DISCOUNT, BP_CODE, REQ_TYPE, NOTES,
                                TERMINAL, PREV_TRX_ID, PREV_TRX_NO, RETURN_WHS_CODE, PAY_METHOD_CODE, TAX_CODE,
                                UNIT_COST)
                            VALUES (:systemNo, :systemDate, :userId, :cc, :branch, :whs,
                                :sbe, :inv, :qty, :price, :amount, :discount, :bp, :reqType, :notes,
                                :terminal, :prevTrxId, :prevTrxNo, :returnWhs, :payMethod, :taxCode,
                                :unitCost)""")
                    .param("systemNo", doc.documentNo())
                    .param("systemDate", doc.date())
                    .param("userId", userId)
                    .param("cc", company)
                    .param("branch", branch)
                    .param("whs", doc.warehouseCode())
                    .param("sbe", doc.salesUnitCode())
                    .param("inv", line.itemCode())
                    .param("qty", line.quantity())
                    // Legacy parity: the legacy client never sent a unit price, so PRICE was always 0
                    // and the ERP procedures take the price from AMOUNT / INV_QTY. Change this only
                    // after reading the SP source.
                    .param("price", BigDecimal.ZERO)
                    // Gross amount before discount, exactly as the legacy client computed it (price x qty).
                    .param("amount", line.price().multiply(line.quantity()))
                    .param("discount", line.discount())
                    .param("bp", doc.customerCode())
                    .param("reqType", type.legacyCode())
                    .param("notes", doc.note() == null ? "" : doc.note())
                    .param("terminal", deviceId)
                    // Legacy wrote 0 and '' when the line is not a return.
                    .param("prevTrxId", line.prevTrxId() == null ? 0 : line.prevTrxId())
                    .param("prevTrxNo", line.prevTrxNo() == null ? "" : line.prevTrxNo())
                    .param("returnWhs", doc.warehouseCode())
                    .param("payMethod", doc.payMethod() == null ? "" : doc.payMethod().name())
                    .param("taxCode", doc.taxCode())
                    .param("unitCost", unitCosts.getOrDefault(line.itemCode().toUpperCase(Locale.ROOT), BigDecimal.ZERO))
                    .update();
        }
    }

    /** Runs the ERP procedure for this document type over the staged rows. */
    public void createDocument(String userId, SalesDocumentType type) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO." + type.procedure() + " ?, ?",
                nvarchar(userId), type.legacyCode());
    }
}
