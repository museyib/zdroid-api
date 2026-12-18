package az.inci.zdroid.api.user;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Per-user terminal parameters kept by the ERP in BMS_USER_TERM_PARAMS. */
@Repository
public class UserParamsRepository {

    private final JdbcClient jdbc;

    public UserParamsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Same call as the legacy {@code config} action. The SP's columns are read by position, as the
     * legacy code did: name, description, value, read-only, display order, hidden.
     */
    public List<TerminalParam> findTerminalParams(String userId) {
        return jdbc.sql("EXEC DBO.SP_GET_USER_TERM_PARAMS ?")
                .param(userId)
                .query((rs, n) -> new TerminalParam(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getBoolean(4),
                        rs.getString(5),
                        rs.getBoolean(6)))
                .list();
    }

    /** Raw name/value pairs, used to work out the caller's data scope on the server. */
    public Map<String, String> findParamValues(String userId) {
        return jdbc.sql("SELECT PARAM_NAME, PARAM_VALUE FROM BMS_USER_TERM_PARAMS WHERE USER_ID = :userId")
                .param("userId", userId)
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2) == null ? "" : rs.getString(2)))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a));
    }

    public record TerminalParam(
            String name, String description, String value, boolean readOnly, String displayOrder, boolean hidden) {
    }
}
