package az.inci.zdroid.api.common;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import java.time.Duration;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The ERP staging tables (TERMINAL_REQ, ANDROID_PAYMENTS, ...) and the procedures that read them
 * work per USER_ID, so two uploads by the same user must never overlap. A SQL Server application
 * lock held until the current transaction ends serialises them. One lock per user covers all
 * staging tables, which keeps the rule simple. Note: the legacy service does not take this lock.
 */
@Repository
public class UserStagingLock {

    static final Duration TIMEOUT = Duration.ofSeconds(30);
    /** sp_getapplock's answer when the lock stayed taken for the whole timeout. */
    static final int TIMED_OUT = -1;

    private final JdbcClient jdbc;

    public UserStagingLock(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Must be called inside a transaction; the lock is released when it commits or rolls back. */
    public void lock(String userId) {
        lockResource("zdroid:staging:" + userId);
    }

    /**
     * The same kind of lock on any name, for staging keyed by something other than the user
     * (e.g. a stock count document). Same transaction rule as {@link #lock(String)}.
     */
    public void lockResource(String resource) {
        Integer result = jdbc.sql("""
                        SET NOCOUNT ON;
                        DECLARE @r INT, @x INT;
                        -- With autocommit off the JDBC driver uses implicit transactions, which open only
                        -- at the first statement that reads or writes a table. sp_getapplock alone opens
                        -- none, and then refuses a transaction-owned lock (-999). This read opens it.
                        -- (BEGIN TRAN would nest a second transaction that the driver never commits.)
                        SELECT TOP (0) @x = 1 FROM sys.objects;
                        EXEC @r = sp_getapplock @Resource = ?, @LockMode = 'Exclusive',
                                                @LockOwner = 'Transaction', @LockTimeout = ?;
                        SELECT @r;""")
                .params(nvarchar(resource), (int) TIMEOUT.toMillis())
                .query(Integer.class)
                .single();
        if (result != null && result == TIMED_OUT) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "upload_in_progress",
                    "Another upload for this document or user is still running. Try again shortly.");
        }
        if (result == null || result < 0) {
            // -999 and the like: a call error (e.g. no open transaction), not a busy user.
            throw new IllegalStateException("sp_getapplock on " + resource + " returned " + result);
        }
    }
}
