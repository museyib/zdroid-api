package az.inci.zdroid.api.auth;

import static az.inci.zdroid.api.common.Sql.nvarchar;

import az.inci.zdroid.api.common.Sql;
import org.springframework.jdbc.core.JdbcTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Access to the ERP user table {@code BMS_USER}. Same rules as the legacy {@code login()}:
 * the user must have TERMINAL_FLAG=1 and INACTIVE_FLAG=0. All values are bound parameters.
 *
 * <p>Note: the ERP stores PASS_WORD in plain text, so the comparison happens in SQL under the
 * column's collation, exactly as before. Replacing that is a later ERP-side change.
 */
@Repository
public class BmsUserRepository {

    private static final Logger log = LoggerFactory.getLogger(BmsUserRepository.class);

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;

    public BmsUserRepository(JdbcClient jdbc, JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean credentialsValid(String userId, String password) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM BMS_USER
                        WHERE USER_ID = :userId AND PASS_WORD = :password
                          AND TERMINAL_FLAG = 1 AND INACTIVE_FLAG = 0""")
                .param("userId", userId)
                .param("password", password)
                .query(Integer.class)
                .single() > 0;
    }

    /** Used on token refresh, so a user disabled in the ERP loses access within one access-token lifetime. */
    public boolean isActiveTerminalUser(String userId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM BMS_USER
                        WHERE USER_ID = :userId AND TERMINAL_FLAG = 1 AND INACTIVE_FLAG = 0""")
                .param("userId", userId)
                .query(Integer.class)
                .single() > 0;
    }

    /**
     * Writes the logon audit row the ERP already keeps for the legacy app. Parameters are passed
     * positionally in the same order the legacy service used. A failure here must not block login
     * (the legacy service swallowed it too), but unlike before it is logged.
     */
    public void recordLogon(String userId, String deviceId, String deviceType, String appVersion, String appName) {
        try {
            Sql.executeProcedure(jdbcTemplate, "EXEC DBO.SP_CREATE_USER_LOGON_DATA ?, ?, ?, ?, ?, ?",
                    nvarchar(userId), nvarchar(""), nvarchar(deviceId), nvarchar(deviceType),
                    nvarchar(appVersion), nvarchar(appName));
        } catch (DataAccessException e) {
            log.warn("SP_CREATE_USER_LOGON_DATA failed for user {}", userId, e);
        }
    }
}
