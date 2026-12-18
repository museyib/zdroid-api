package az.inci.zdroid.api.orders;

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
 * Sale orders (SOR): header ORD_DOC (TRX_TYPE_ID 3), customer line OBP_TRX, item lines OINV_TRX.
 * REC_STATUS 2 = awaiting approval, 3 = approved, 5 = cancelled. Write methods run inside the
 * caller's transaction.
 */
@Repository
public class SaleOrderRepository {

    static final int TRX_TYPE = 3;
    static final int AWAITING_APPROVAL = 2;

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public SaleOrderRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Legacy {@code getSaleOrdersToConfirm}, without the BMS_FORM join that could repeat rows. */
    public List<OrderHeader> findAwaitingApproval() {
        return jdbc.sql(HEADER_SELECT + " WHERE OD.REC_STATUS = 2 AND OD.TRX_TYPE_ID = 3 ORDER BY OD.TRX_DATE DESC")
                .query((rs, n) -> header(rs))
                .list();
    }

    public Optional<OrderHeader> findHeader(String trxNo) {
        return jdbc.sql(HEADER_SELECT + " WHERE OD.TRX_NO = :trxNo AND OD.TRX_TYPE_ID = 3")
                .param("trxNo", trxNo)
                .query((rs, n) -> header(rs))
                .optional();
    }

    private static final String HEADER_SELECT = """
            SELECT OD.TRX_NO, OD.TRX_DATE, OD.BP_NAME, OD.SBE_CODE, OD.SBE_NAME, OD.WHS_CODE, OD.AMOUNT_OPR,
                   OD.DOC_DESC, OD.REC_STATUS, ISNULL(OD.PROBLEM_FLAG, 0)
            FROM ORD_DOC OD""";

    private static OrderHeader header(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new OrderHeader(rs.getString(1), Sql.localDate(rs, 2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getBigDecimal(7), rs.getString(8), rs.getInt(9),
                rs.getInt(10) == 1);
    }

    /**
     * Legacy {@code getSaleTrxForConfirm}. LEFT JOIN on the price list: legacy's inner join hid
     * lines of items without a P01 price.
     */
    public List<DocumentLine> findLines(String trxNo) {
        return jdbc.sql("""
                        SELECT OT.TRX_ID, OT.INV_CODE, OT.INV_NAME, OT.QTY, OT.UNIT_PRICE_ORG, OT.DISCOUNT_RATIO,
                               OT.DISCOUNT_ORG, OT.TAX_AMOUNT_OPR, OT.TAX_CODE, PL.MAX_DISCOUNT_RATIO,
                               DBO.FN_GET_LAST_SALE_PRICE(OT.BP_CODE, OT.INV_CODE),
                               DBO.FN_GET_LAST_PURCHASE_PRICE(OT.INV_CODE)
                        FROM OINV_TRX OT
                        LEFT JOIN PRICE_LIST PL ON PL.INV_CODE = OT.INV_CODE AND PL.PRICE_CODE = 'P01'
                        WHERE OT.TRX_NO = :trxNo
                        ORDER BY OT.TRX_ID""")
                .param("trxNo", trxNo)
                .query((rs, n) -> new DocumentLine(rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7),
                        rs.getBigDecimal(8), rs.getString(9), rs.getBigDecimal(10), rs.getBigDecimal(11),
                        rs.getBigDecimal(12)))
                .list();
    }

    /** Item code of the line, if the line belongs to the order. */
    public Optional<String> findLineItem(String trxNo, long lineId) {
        return jdbc.sql("SELECT INV_CODE FROM OINV_TRX WHERE TRX_NO = :trxNo AND TRX_ID = :lineId")
                .param("trxNo", trxNo)
                .param("lineId", lineId)
                .query(String.class)
                .optional();
    }

    public int countLines(String trxNo) {
        return jdbc.sql("SELECT COUNT(*) FROM OINV_TRX WHERE TRX_NO = :trxNo")
                .param("trxNo", trxNo)
                .query(Integer.class)
                .single();
    }

    /** Legacy {@code updateInvInSaleOrder}; the procedure recalculates line and document amounts. */
    public void updateLine(String trxNo, String itemCode, BigDecimal quantity, BigDecimal discount, long lineId,
                           String userId, String deviceId) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_UPDATE_INV_IN_SALE_ORDER ?, ?, ?, ?, ?, ?, ?",
                nvarchar(trxNo), nvarchar(itemCode), quantity, discount, lineId, nvarchar(userId), nvarchar(deviceId));
    }

    /**
     * Legacy {@code deleteInvFromSaleOrder}: delete the line and refresh the header and customer
     * line totals. The totals are summed over this order only (legacy summed the whole table).
     */
    public int deleteLine(String trxNo, long lineId, String userId, String deviceId) {
        int deleted = jdbc.sql("DELETE FROM OINV_TRX WHERE TRX_NO = :trxNo AND TRX_ID = :lineId")
                .param("trxNo", trxNo)
                .param("lineId", lineId)
                .update();
        jdbc.sql("""
                        UPDATE OD SET AMOUNT_LOC = OT.AMOUNT_LOC, AMOUNT_OPR = OT.AMOUNT_OPR, AMOUNT_ORG = OT.AMOUNT_ORG,
                               LAST_REC_USER = :userId, LAST_HOST_NAME = :deviceId,
                               LAST_REC_DATE = CONVERT(VARCHAR(50), GETDATE(), 120)
                        FROM ORD_DOC OD
                        JOIN (SELECT TRX_NO, SUM(AMOUNT_OPR + TAX_AMOUNT_OPR) AMOUNT_OPR,
                                     SUM(AMOUNT_ORG + TAX_AMOUNT_ORG) AMOUNT_ORG, SUM(AMOUNT_LOC + TAX_AMOUNT_LOC) AMOUNT_LOC
                              FROM OINV_TRX WHERE TRX_NO = :trxNo GROUP BY TRX_NO) OT ON OD.TRX_NO = OT.TRX_NO
                        WHERE OD.TRX_NO = :trxNo""")
                .param("userId", userId)
                .param("deviceId", deviceId)
                .param("trxNo", trxNo)
                .update();
        jdbc.sql("""
                        UPDATE OBP SET AMOUNT_LOC = OT.AMOUNT_LOC, AMOUNT_OPR = OT.AMOUNT_OPR, AMOUNT_ORG = OT.AMOUNT_ORG
                        FROM OBP_TRX OBP
                        JOIN (SELECT TRX_NO, SUM(AMOUNT_OPR + TAX_AMOUNT_OPR) AMOUNT_OPR,
                                     SUM(AMOUNT_ORG + TAX_AMOUNT_ORG) AMOUNT_ORG, SUM(AMOUNT_LOC + TAX_AMOUNT_LOC) AMOUNT_LOC
                              FROM OINV_TRX WHERE TRX_NO = :trxNo GROUP BY TRX_NO) OT ON OBP.TRX_NO = OT.TRX_NO
                        WHERE OBP.TRX_NO = :trxNo""")
                .param("trxNo", trxNo)
                .update();
        return deleted;
    }

    /**
     * Legacy {@code confirmSaleOrder}, only from "awaiting approval". The approved discount is
     * recorded in APPROVAL_TRX as legacy did (0 instead of a division error when the order has no amount).
     * Returns 0 if the order was no longer awaiting approval.
     */
    public int approve(String trxNo, String userId, String deviceId) {
        int updated = jdbc.sql("""
                        UPDATE ORD_DOC SET REC_STATUS = 3, LAST_REC_USER = :userId,
                               LAST_REC_DATE = CONVERT(VARCHAR(50), GETDATE(), 120), LAST_HOST_NAME = :deviceId
                        WHERE TRX_NO = :trxNo AND TRX_TYPE_ID = 3 AND REC_STATUS = 2""")
                .param("userId", userId)
                .param("deviceId", deviceId)
                .param("trxNo", trxNo)
                .update();
        if (updated > 0) {
            updateApproval(trxNo, userId);
        }
        return updated;
    }

    /** Legacy {@code cancelSaleOrder}: the ERP procedure closes the order with status 5. */
    public void cancel(String company, String trxNo, String userId, String deviceId) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_CLOSE_ORDER ?, ?, ?, ?, ?, ?",
                TRX_TYPE, nvarchar(company), nvarchar(trxNo), 5, nvarchar(userId), nvarchar(deviceId));
        updateApproval(trxNo, userId);
    }

    /**
     * Legacy wrote APPROVE_STATUS = 1 on both approve and cancel, and left APPROVE_USER_ID unset on
     * cancel; here the deciding user is recorded in both cases.
     */
    private void updateApproval(String trxNo, String userId) {
        jdbc.sql("""
                        UPDATE APPROVAL_TRX SET APPROVE_STATUS = 1,
                               APPROVE_VALUE = (SELECT ISNULL(SUM(DISCOUNT_ORG) / NULLIF(SUM(AMOUNT_ORG + DISCOUNT_ORG), 0) * 100, 0)
                                                FROM OINV_TRX WHERE TRX_NO = :trxNo),
                               APPROVE_USER_ID = :userId, REQUEST_DATE = CONVERT(VARCHAR(50), GETDATE(), 120)
                        WHERE TRX_NO = :trxNo""")
                .param("trxNo", trxNo)
                .param("userId", userId)
                .update();
    }

    /**
     * A sale order with what the refused-order cancel needs: owner unit and warehouse, record status
     * and the document's pick status as the ERP computes it ('C' = refused or cancelled in picking).
     */
    public Optional<OrderForCancel> findForCancel(String trxNo) {
        return jdbc.sql("""
                        SELECT TRX_NO, SBE_CODE, WHS_CODE, REC_STATUS, DBO.FN_GET_DOC_PICK_STATUS(3, TRX_NO)
                        FROM ORD_DOC WHERE TRX_NO = :trxNo AND TRX_TYPE_ID = 3""")
                .param("trxNo", trxNo)
                .query((rs, n) -> new OrderForCancel(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getString(5)))
                .optional();
    }

    public record OrderForCancel(String trxNo, String salesUnitCode, String warehouseCode, int recStatus,
                                 String pickStatus) {
    }

    /** BMS_FORM id of the sale order screen, written into BMS_FORM_LOCKS like the legacy app did. */
    public String formId() {
        return jdbc.sql("SELECT TOP 1 CAST(FORM_ID AS NVARCHAR(50)) FROM BMS_FORM WHERE TRX_TYPE_ID = 3 ORDER BY FORM_ID")
                .query(String.class)
                .optional()
                .orElse("");
    }

    /**
     * @param recStatus 2 awaiting approval, 3 approved, 5 cancelled
     */
    public record OrderHeader(String trxNo, LocalDate date, String customerName, String salesUnitCode,
                              String salesUnitName, String warehouseCode, BigDecimal amount, String description,
                              int recStatus, boolean problem) {
    }
}
