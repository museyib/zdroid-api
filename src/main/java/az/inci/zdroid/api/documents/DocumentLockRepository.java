package az.inci.zdroid.api.documents;

import az.inci.zdroid.api.common.Sql;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * BMS_FORM_LOCKS is the ERP's own table of open documents; the desktop ERP uses it too, so this
 * API writes rows exactly as the legacy service did (LOCK_TYPE 1, LOCK_DATE as yyyy-MM-dd HH:mm:ss).
 */
@Repository
public class DocumentLockRepository {

    private final JdbcClient jdbc;

    public DocumentLockRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Current lock rows of the document, oldest first. {@code forUpdate} keeps the rows (and the
     * gap where a new row would go) locked until the transaction ends, so that two callers, or the
     * desktop ERP, cannot both see "unlocked" and insert a lock each.
     */
    public List<LockRow> findLocks(String trxNo, boolean forUpdate) {
        return jdbc.sql("""
                        SELECT BFL.USER_ID, BU.USER_NAME, CONVERT(DATETIME2(0), BFL.LOCK_DATE)
                        FROM BMS_FORM_LOCKS BFL %s
                        LEFT JOIN BMS_USER BU ON BU.USER_ID = BFL.USER_ID
                        WHERE BFL.FORM_VALUE = :trxNo
                        ORDER BY 3""".formatted(forUpdate ? "WITH (UPDLOCK, HOLDLOCK)" : ""))
                .param("trxNo", trxNo)
                .query((rs, n) -> new LockRow(rs.getString(1), rs.getString(2), Sql.localDateTime(rs, 3)))
                .list();
    }

    public void insert(String trxNo, String formId, String userId) {
        jdbc.sql("""
                        INSERT INTO BMS_FORM_LOCKS (FORM_VALUE, FORM_ID, LOCK_TYPE, USER_ID, LOCK_DATE)
                        VALUES (:trxNo, :formId, 1, :userId, CONVERT(VARCHAR(50), GETDATE(), 120))""")
                .param("trxNo", trxNo)
                .param("formId", formId)
                .param("userId", userId)
                .update();
    }

    /** Removes every lock row this user holds on the document (legacy re-locking left duplicates). */
    public int deleteOwn(String trxNo, String userId) {
        return jdbc.sql("DELETE FROM BMS_FORM_LOCKS WHERE FORM_VALUE = :trxNo AND USER_ID = :userId")
                .param("trxNo", trxNo)
                .param("userId", userId)
                .update();
    }

    public record LockRow(String userId, String userName, LocalDateTime lockedAt) {
    }
}
