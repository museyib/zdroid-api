package az.inci.zdroid.api.transfers;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import az.inci.zdroid.api.common.Sql;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Transfer documents for the transfer screens. Write methods run inside the caller's transaction.
 * REC_STATUS: 2 awaiting approval, 3 approved/open, 5 cancelled.
 */
@Repository
public class TransferDocumentRepository {

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public TransferDocumentRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    // --- transfer status report (legacy getTransferStatus) -------------------------------------

    /**
     * Legacy {@code getTransferStatus}: shipments coming into the warehouse, orders (from
     * WHS_TRANSFER_STATUS_VW) and requests going in or out of it, in that order. Company and
     * warehouse come from the user's settings. The joins legacy used for lock info and form ids
     * (which could repeat rows) are left out; a document's lock is asked for separately.
     */
    public List<TransferSummary> findForWarehouse(String company, String whs) {
        List<TransferSummary> result = new ArrayList<>();
        result.addAll(jdbc.sql("""
                        SELECT ID.TRX_NO, ID.FIRST_REC_DATE, UPPER(ID.SRC_WHS_CODE), WM_SRC.WHS_NAME,
                               UPPER(ID.TRG_WHS_CODE), WM_TRG.WHS_NAME, ID.REC_STATUS,
                               ISNULL(SHIP.SHIP_STATUS_DESC, N'Yükləməyə verilməyib')
                        FROM INV_DOC ID
                        JOIN WHS_MASTER WM_SRC ON WM_SRC.WHS_CODE = ID.SRC_WHS_CODE
                        JOIN WHS_MASTER WM_TRG ON WM_TRG.WHS_CODE = ID.TRG_WHS_CODE
                        OUTER APPLY (SELECT TOP 1 SS.SHIP_STATUS_DESC FROM SHIP_TRX ST
                                     JOIN SHIP_STATUS SS ON SS.SHIP_STATUS_CODE = ST.SHIP_STATUS
                                     WHERE ST.SRC_TRX_NO = ID.TRX_NO) SHIP
                        WHERE ID.TRX_TYPE_ID = 6 AND ID.REC_STATUS = 3 AND ID.CC = :cc AND ID.TRG_WHS_CODE = :whs
                        ORDER BY ID.FIRST_REC_DATE DESC""")
                .param("cc", company)
                .param("whs", whs)
                .query((rs, n) -> summary(rs, TransferStage.SHIPMENT, whs, rs.getString(8), null))
                .list());
        result.addAll(jdbc.sql("""
                        SELECT TSV.TRX_NO, TSV.TRX_DATE, UPPER(TSV.SRC_WHS_CODE), TSV.SRC_WHS_NAME,
                               UPPER(TSV.TRG_WHS_CODE), TSV.TRG_WHS_NAME, TSV.REC_STATUS,
                               TSV.ITEM_COUNT, TSV.ITEM_COUNT_N, TSV.ITEM_COUNT_R, TSV.ITEM_COUNT_I,
                               TSV.ITEM_COUNT_Q, TSV.ITEM_COUNT_P, TSV.ITEM_COUNT_C
                        FROM WHS_TRANSFER_STATUS_VW TSV
                        WHERE TSV.CC = :cc AND (TSV.TRG_WHS_CODE = :whs OR TSV.SRC_WHS_CODE = :whs)
                        ORDER BY TSV.TRX_DATE DESC""")
                .param("cc", company)
                .param("whs", whs)
                .query((rs, n) -> summary(rs, TransferStage.ORDER, whs, null, new ItemCounts(
                        rs.getInt(8), rs.getInt(9), rs.getInt(10), rs.getInt(11), rs.getInt(12), rs.getInt(13),
                        rs.getInt(14))))
                .list());
        result.addAll(jdbc.sql("""
                        SELECT RID.TRX_NO, RID.FIRST_REC_DATE, UPPER(RID.SRC_WHS_CODE), WM_SRC.WHS_NAME,
                               UPPER(RID.TRG_WHS_CODE), WM_TRG.WHS_NAME, RID.REC_STATUS
                        FROM RINV_DOC RID
                        JOIN WHS_MASTER WM_SRC ON WM_SRC.WHS_CODE = RID.SRC_WHS_CODE
                        JOIN WHS_MASTER WM_TRG ON WM_TRG.WHS_CODE = RID.TRG_WHS_CODE
                        WHERE RID.TRX_TYPE_ID = 53 AND RID.REC_STATUS = 3 AND RID.CC = :cc
                          AND (RID.TRG_WHS_CODE = :whs OR RID.SRC_WHS_CODE = :whs)
                        ORDER BY RID.FIRST_REC_DATE DESC""")
                .param("cc", company)
                .param("whs", whs)
                .query((rs, n) -> summary(rs, TransferStage.REQUEST, whs, null, null))
                .list());
        return result;
    }

    private static TransferSummary summary(ResultSet rs, TransferStage stage, String whs, String shipStatus,
                                           ItemCounts counts) throws SQLException {
        String target = rs.getString(5);
        Direction direction = whs.trim().equalsIgnoreCase(target == null ? "" : target.trim()) ? Direction.IN : Direction.OUT;
        return new TransferSummary(rs.getString(1), Sql.localDateTime(rs, 2), stage, direction, rs.getString(3),
                rs.getString(4), target, rs.getString(6), rs.getInt(7), shipStatus, counts);
    }

    /** The transfer document, if it is in the company and goes from or to the warehouse. */
    public Optional<TransferHeader> findForWarehouse(String trxNo, String company, String whs) {
        return jdbc.sql("""
                        SELECT D.TRX_NO, D.TRX_TYPE_ID, UPPER(D.SRC_WHS_CODE), UPPER(D.TRG_WHS_CODE), D.REC_STATUS
                        FROM (SELECT TRX_NO, TRX_TYPE_ID, SRC_WHS_CODE, TRG_WHS_CODE, REC_STATUS, CC FROM INV_DOC WHERE TRX_TYPE_ID = 6
                              UNION ALL
                              SELECT TRX_NO, TRX_TYPE_ID, SRC_WHS_CODE, TRG_WHS_CODE, REC_STATUS, CC FROM OINV_DOC WHERE TRX_TYPE_ID = 41
                              UNION ALL
                              SELECT TRX_NO, TRX_TYPE_ID, SRC_WHS_CODE, TRG_WHS_CODE, REC_STATUS, CC FROM RINV_DOC WHERE TRX_TYPE_ID = 53) D
                        WHERE D.TRX_NO = :trxNo AND D.CC = :cc AND (D.SRC_WHS_CODE = :whs OR D.TRG_WHS_CODE = :whs)""")
                .param("trxNo", trxNo)
                .param("cc", company)
                .param("whs", whs)
                .query((rs, n) -> new TransferHeader(rs.getString(1),
                        TransferStage.ofTrxType(rs.getInt(2)).orElseThrow(), rs.getString(3), rs.getString(4),
                        rs.getInt(5)))
                .optional();
    }

    /** Legacy {@code updateInvInTransferOut}: the receiving warehouse records what it counted on a shipment line. */
    public void updatePicked(String trxNo, String itemCode, BigDecimal picked, long lineId, String userId,
                             String deviceId) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_UPDATE_INV_IN_TRANSFER_OUT ?, ?, ?, ?, ?, ?",
                nvarchar(trxNo), nvarchar(itemCode), picked, lineId, nvarchar(userId), nvarchar(deviceId));
    }

    /**
     * Legacy {@code copyToIti} / {@code copyToIro} / {@code copyToIto}: the ERP creates the next
     * stage's document. Returns the procedure's @ERROR_MESSAGE; empty or null means success.
     */
    public String copyToNextStage(CopyStep step, String trxNo, String userId, String deviceId) {
        return Sql.executeForLastValue(jdbcTemplate, """
                        SET NOCOUNT ON;
                        DECLARE @msg NVARCHAR(MAX);
                        EXEC %s @SYSTEM_NO = ?, @USER = ?, @HOST = ?, @ERROR_MESSAGE = @msg OUTPUT;
                        SELECT @msg;""".formatted(step.procedure()),
                nvarchar(trxNo), nvarchar(userId), nvarchar(deviceId));
    }

    // --- transfer order approval (legacy getTransferOrdersToConfirm ...) ------------------------

    private static final String ORDER_SELECT = """
            SELECT OID.TRX_NO, OID.TRX_DATE, UPPER(OID.SRC_WHS_CODE), WM_SRC.WHS_NAME, UPPER(OID.TRG_WHS_CODE),
                   WM_TRG.WHS_NAME, OID.AMOUNT_OPR, OID.DOC_DESC, OID.REC_STATUS, ISNULL(OID.PROBLEM_FLAG, 0)
            FROM OINV_DOC OID
            JOIN WHS_MASTER WM_SRC ON WM_SRC.WHS_CODE = OID.SRC_WHS_CODE
            JOIN WHS_MASTER WM_TRG ON WM_TRG.WHS_CODE = OID.TRG_WHS_CODE""";

    public List<TransferOrderHeader> findOrdersAwaitingApproval() {
        return jdbc.sql(ORDER_SELECT + " WHERE OID.REC_STATUS = 2 AND OID.TRX_TYPE_ID = 41 ORDER BY OID.TRX_ID DESC")
                .query((rs, n) -> orderHeader(rs))
                .list();
    }

    public Optional<TransferOrderHeader> findOrder(String trxNo) {
        return jdbc.sql(ORDER_SELECT + " WHERE OID.TRX_NO = :trxNo AND OID.TRX_TYPE_ID = 41")
                .param("trxNo", trxNo)
                .query((rs, n) -> orderHeader(rs))
                .optional();
    }

    private static TransferOrderHeader orderHeader(ResultSet rs) throws SQLException {
        return new TransferOrderHeader(rs.getString(1), Sql.localDate(rs, 2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getBigDecimal(7), rs.getString(8), rs.getInt(9),
                rs.getInt(10) == 1);
    }

    /** Legacy {@code updateInvInTransferOrder}. */
    public void updateOrderLine(String trxNo, String itemCode, BigDecimal quantity, long lineId, String userId,
                                String deviceId) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_UPDATE_INV_IN_TRANSFER_ORDER ?, ?, ?, ?, ?, ?",
                nvarchar(trxNo), nvarchar(itemCode), quantity, lineId, nvarchar(userId), nvarchar(deviceId));
    }

    /** Legacy {@code deleteInvFromTransferOrder}: delete the line and refresh the header totals. */
    public int deleteOrderLine(String trxNo, long lineId, String userId, String deviceId) {
        int deleted = jdbc.sql("DELETE FROM OINV_TRX WHERE TRX_NO = :trxNo AND TRX_ID = :lineId")
                .param("trxNo", trxNo)
                .param("lineId", lineId)
                .update();
        jdbc.sql("""
                        UPDATE OD SET AMOUNT_LOC = OT.AMOUNT_LOC, AMOUNT_OPR = OT.AMOUNT_OPR, AMOUNT_ORG = OT.AMOUNT_ORG,
                               LAST_REC_USER = :userId, LAST_HOST_NAME = :deviceId,
                               LAST_REC_DATE = CONVERT(VARCHAR(50), GETDATE(), 120)
                        FROM OINV_DOC OD
                        JOIN (SELECT TRX_NO, SUM(AMOUNT_OPR) AMOUNT_OPR, SUM(AMOUNT_ORG) AMOUNT_ORG, SUM(AMOUNT_LOC) AMOUNT_LOC
                              FROM OINV_TRX WHERE TRX_NO = :trxNo GROUP BY TRX_NO) OT ON OD.TRX_NO = OT.TRX_NO
                        WHERE OD.TRX_NO = :trxNo""")
                .param("userId", userId)
                .param("deviceId", deviceId)
                .param("trxNo", trxNo)
                .update();
        return deleted;
    }

    /** Legacy {@code confirmTransferOrder}, only from "awaiting approval". Returns rows changed. */
    public int approveOrder(String trxNo, String userId, String deviceId) {
        return jdbc.sql("""
                        UPDATE OINV_DOC SET REC_STATUS = 3, LAST_REC_USER = :userId,
                               LAST_REC_DATE = CONVERT(VARCHAR(50), GETDATE(), 120), LAST_HOST_NAME = :deviceId
                        WHERE TRX_NO = :trxNo AND TRX_TYPE_ID = 41 AND REC_STATUS = 2""")
                .param("userId", userId)
                .param("deviceId", deviceId)
                .param("trxNo", trxNo)
                .update();
    }

    /**
     * Legacy {@code cancelTransferOrder}: SP_CLOSE_ORDER with status 5, then the same APPROVAL_TRX
     * update legacy ran (it updates nothing when the order has no approval row). Division by zero
     * is avoided and the cancelling user recorded, as for sale orders.
     */
    public void cancelOrder(String company, String trxNo, String userId, String deviceId) {
        Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_CLOSE_ORDER ?, ?, ?, ?, ?, ?",
                TransferStage.ORDER.trxTypeId(), nvarchar(company), nvarchar(trxNo), 5, nvarchar(userId),
                nvarchar(deviceId));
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

    /** BMS_FORM id of the stage's screen, for BMS_FORM_LOCKS (legacy sent 0 for shipments by mistake). */
    public String formId(TransferStage stage) {
        return jdbc.sql("""
                        SELECT TOP 1 CAST(FORM_ID AS NVARCHAR(50)) FROM BMS_FORM
                        WHERE TRX_TYPE_ID = :type ORDER BY FORM_ID""")
                .param("type", stage.trxTypeId())
                .query(String.class)
                .optional()
                .orElse("");
    }

    public enum Direction { IN, OUT }

    public enum CopyStep {
        /** Shipment → receipt into the target warehouse ("Mədaxil et"). */
        RECEIVE("DBO.SP_COPY_TO_ITI"),
        /** Request → order ("Sifarişə çevir"). */
        TO_ORDER("DBO.SP_COPY_TO_IRO"),
        /** Approved order → shipment out of the source warehouse ("Məxaricə çevir"). */
        SHIP("DBO.SP_COPY_TO_ITO");

        private final String procedure;

        CopyStep(String procedure) {
            this.procedure = procedure;
        }

        public String procedure() {
            return procedure;
        }
    }

    /**
     * Line counts per picking state of an order, from WHS_TRANSFER_STATUS_VW (legacy labels in
     * brackets): not picked (Yığılmayıb), to pick (Yığılmalıdır), in process (Prosesdə), partly
     * picked (Qismən yığılıb), picked (Yığılıb), cancelled (Ləğv/İmt. edilib).
     */
    public record ItemCounts(int total, int notPicked, int toPick, int inProcess, int partlyPicked, int picked,
                             int cancelled) {
    }

    /**
     * @param direction  IN when the user's warehouse is the target
     * @param shipStatus loading status of a shipment (SHIPMENT only)
     * @param itemCounts picking progress of an order (ORDER only)
     */
    public record TransferSummary(String trxNo, LocalDateTime date, TransferStage stage, Direction direction,
                                  String sourceWarehouseCode, String sourceWarehouseName, String targetWarehouseCode,
                                  String targetWarehouseName, int recStatus, String shipStatus,
                                  ItemCounts itemCounts) {
    }

    public record TransferHeader(String trxNo, TransferStage stage, String sourceWarehouseCode,
                                 String targetWarehouseCode, int recStatus) {
    }

    public record TransferOrderHeader(String trxNo, java.time.LocalDate date, String sourceWarehouseCode,
                                      String sourceWarehouseName, String targetWarehouseCode,
                                      String targetWarehouseName, BigDecimal amount, String description,
                                      int recStatus, boolean problem) {
    }
}
