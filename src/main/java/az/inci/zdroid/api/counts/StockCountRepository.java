package az.inci.zdroid.api.counts;

import az.inci.zdroid.api.common.Sql;
import az.inci.zdroid.api.counts.StockCountDtos.CountStatus;
import az.inci.zdroid.api.counts.StockCountDtos.CountedItem;
import az.inci.zdroid.api.counts.StockCountDtos.StockCountLine;
import az.inci.zdroid.api.counts.StockCountDtos.StockCountSummary;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Stock counts are WHS_DOC rows with TRX_TYPE_ID 7, assigned to a user through PICK_USER_ID and
 * released to terminals with TERMINAL_FLAG = 1. Their expected lines are in WHS_COUNT; the counted
 * result goes to TERMINAL_SAYILMIS_MALLAR, which the ERP reads.
 */
@Repository
public class StockCountRepository {

    /** Counts this user may see; REC_STATUS 3 is the ERP's "approved" state, as in legacy. */
    private static final String ASSIGNED = """
            O.TRX_TYPE_ID = 7 AND O.REC_STATUS = 3 AND O.TERMINAL_FLAG = 1 AND O.PICK_USER_ID = :userId""";

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public StockCountRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Legacy {@code getInventorizations}, plus counts already in progress (so a reinstalled device
     * can resume) and a contains-search. ROW_NUMBER paging works on every SQL Server version.
     */
    public List<StockCountSummary> findAssigned(String userId, LocalDate from, LocalDate to, String search,
                                                int offset, int limit) {
        boolean searching = search != null && !search.isBlank();
        return jdbc.sql("""
                        WITH C AS (
                            SELECT ROW_NUMBER() OVER (ORDER BY O.DOC_DATE DESC, O.TRX_NO) AS RN,
                                   O.TRX_NO, O.DOC_DATE, O.DOC_DESC, O.WHS_CODE, O.BLIND_FLAG, O.PICK_STATUS
                            FROM WHS_DOC O
                            WHERE %s AND O.PICK_STATUS IN ('N', 'I')
                              AND O.DOC_DATE >= :from AND O.DOC_DATE < :toExclusive
                              %s)
                        SELECT TRX_NO, DOC_DATE, DOC_DESC, WHS_CODE, BLIND_FLAG, PICK_STATUS
                        FROM C WHERE RN > :offset AND RN <= :end ORDER BY RN"""
                        .formatted(ASSIGNED, searching ? """
                                AND (O.TRX_NO LIKE :search ESCAPE '\\' OR O.DOC_DESC LIKE :search ESCAPE '\\'
                                     OR O.WHS_CODE LIKE :search ESCAPE '\\')""" : ""))
                .param("userId", userId)
                .param("from", from)
                .param("toExclusive", to.plusDays(1))
                .param("search", searching ? "%" + escapeLike(search.trim()) + "%" : "")
                .param("offset", offset)
                .param("end", offset + limit)
                .query((rs, n) -> new StockCountSummary(rs.getString(1), Sql.localDate(rs, 2), rs.getString(3),
                        rs.getString(4), rs.getInt(5) == 1, CountStatus.fromPickStatus(rs.getString(6))))
                .list();
    }

    /** The count, if it exists and is assigned to this user (any status). */
    public Optional<CountHeader> findHeader(String userId, String trxNo) {
        return jdbc.sql("""
                        SELECT O.TRX_NO, O.DOC_DATE, O.DOC_DESC, O.WHS_CODE, O.CC, O.BRANCH_CODE,
                               O.BLIND_FLAG, O.PICK_STATUS
                        FROM WHS_DOC O
                        WHERE %s AND O.TRX_NO = :trxNo""".formatted(ASSIGNED))
                .param("userId", userId)
                .param("trxNo", trxNo)
                .query((rs, n) -> new CountHeader(rs.getString(1), Sql.localDate(rs, 2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getInt(7) == 1,
                        CountStatus.fromPickStatus(rs.getString(8))))
                .optional();
    }

    /** Legacy {@code getInventorization} lines. */
    public List<StockCountLine> findLines(String trxNo) {
        return jdbc.sql("""
                        SELECT DISTINCT I.INV_CODE, I.INV_NAME, IM.BARCODE,
                               ISNULL(I.WHS_QTY, 0), ISNULL(I.POSTED_QTY, 0)
                        FROM WHS_COUNT I
                        LEFT JOIN INV_MASTER IM ON IM.INV_CODE = I.INV_CODE
                        WHERE I.TRX_NO = :trxNo
                        ORDER BY I.INV_CODE""")
                .param("trxNo", trxNo)
                .query((rs, n) -> new StockCountLine(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getBigDecimal(4), rs.getBigDecimal(5)))
                .list();
    }

    /**
     * Legacy {@code fiziki_inventarlasma_change_status}, but only from the expected status, so a
     * count the ERP has already closed cannot be reopened from a device. Returns rows changed.
     */
    public int changePickStatus(String userId, String trxNo, String from, String to) {
        return jdbc.sql("""
                        UPDATE WHS_DOC SET PICK_STATUS = :to
                        WHERE TRX_TYPE_ID = 7 AND TRX_NO = :trxNo AND PICK_USER_ID = :userId AND PICK_STATUS = :from""")
                .param("to", to)
                .param("trxNo", trxNo)
                .param("userId", userId)
                .param("from", from)
                .update();
    }

    /**
     * Legacy {@code uploadInventorizations}: replace the count's rows in TERMINAL_SAYILMIS_MALLAR.
     * Company, branch, warehouse and the blind flag come from the count document, not the device.
     */
    public void replaceResult(String userId, CountHeader count, List<CountedItem> lines) {
        jdbc.sql("DELETE FROM TERMINAL_SAYILMIS_MALLAR WHERE TRX_NO = :trxNo")
                .param("trxNo", count.trxNo())
                .update();
        jdbcTemplate.batchUpdate("""
                        INSERT INTO TERMINAL_SAYILMIS_MALLAR (TRX_NO, INV_CODE, POSTED_QTY, USER_ID, TRX_DATE,
                            TRX_TYPE_ID, CC, BRANCH_CODE, WHS_CODE, IS_BLIND)
                        VALUES (?, ?, ?, ?, SYSDATETIME(), 7, ?, ?, ?, ?)""",
                lines, 500, (ps, line) -> {
                    ps.setString(1, count.trxNo());
                    ps.setString(2, line.itemCode());
                    ps.setBigDecimal(3, line.quantity());
                    ps.setString(4, userId);
                    ps.setString(5, count.company());
                    ps.setString(6, count.branch());
                    ps.setString(7, count.warehouseCode());
                    ps.setInt(8, count.blind() ? 1 : 0);
                });
    }

    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_").replace("[", "\\[");
    }

    public record CountHeader(String trxNo, LocalDate date, String description, String warehouseCode, String company,
                              String branch, boolean blind, CountStatus status) {
    }
}
