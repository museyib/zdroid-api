package az.inci.zdroid.api.common;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCallback;
import org.springframework.jdbc.core.SqlParameterValue;

/** Small JDBC helpers shared by the repositories. */
public final class Sql {

    /** SQL Server error numbers from 50000 up are raised by stored procedures (RAISERROR/THROW). */
    private static final int FIRST_USER_DEFINED_ERROR = 50000;

    private Sql() {
    }

    /** NVARCHAR parameter that may be null (plain nulls have no type, which SQL Server EXEC dislikes). */
    public static SqlParameterValue nvarchar(String value) {
        return new SqlParameterValue(Types.NVARCHAR, value);
    }

    /**
     * Reads DATE/DATETIME/DATETIME2 columns safely, whatever the driver's native mapping is. Some
     * ERP views return dates as text instead (OPEN_INVOICES_VW uses fnFormatDate(..., 'yyyy-MM-dd')),
     * so ISO text is accepted too.
     */
    public static LocalDate localDate(ResultSet rs, int column) throws SQLException {
        LocalDateTime value = localDateTime(rs, column);
        return value == null ? null : value.toLocalDate();
    }

    public static LocalDateTime localDateTime(ResultSet rs, int column) throws SQLException {
        Object value = rs.getObject(column);
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return parseDateTime(text, rs.getMetaData().getColumnLabel(column));
        }
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toLocalDateTime();
    }

    /** "yyyy-MM-dd", optionally followed by a time ("yyyy-MM-dd HH:mm[:ss[.fff]]" or with 'T'). */
    static LocalDateTime parseDateTime(String text, String column) throws SQLException {
        String s = text.trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            if (s.length() == 10) {
                return LocalDate.parse(s).atStartOfDay();
            }
            return LocalDateTime.parse(s.replace(' ', 'T'));
        } catch (java.time.format.DateTimeParseException e) {
            throw new SQLException("Column " + column + " holds '" + s + "', which is not an ISO date", e);
        }
    }

    /**
     * Runs an ERP stored procedure the way ADO.NET's ExecuteNonQuery did: whatever mix of result
     * sets and update counts it produces is read to the end and discarded. Reading to the end
     * matters on SQL Server, where an error raised after the first result only surfaces then.
     */
    public static void executeProcedure(JdbcTemplate jdbc, String sql, Object... args) {
        executeForLastValue(jdbc, sql, args);
    }

    /**
     * Like {@link #executeProcedure}, and returns the first column of the first row of the last
     * result set, or null. Used with a batch that ends in {@code SELECT @output_parameter}, since
     * the procedure's own result sets (if any) come first.
     */
    public static String executeForLastValue(JdbcTemplate jdbc, String sql, Object... args) {
        return jdbc.execute(sql, (PreparedStatementCallback<String>) ps -> {
            new ArgumentPreparedStatementSetter(args).setValues(ps);
            String last = null;
            boolean isResultSet = ps.execute();
            while (true) {
                if (isResultSet) {
                    try (ResultSet rs = ps.getResultSet()) {
                        last = null;
                        boolean first = true;
                        while (rs.next()) {
                            if (first) {
                                last = rs.getString(1);
                                first = false;
                            }
                        }
                    }
                } else if (ps.getUpdateCount() == -1) {
                    break;
                }
                isResultSet = ps.getMoreResults();
            }
            return last;
        });
    }

    /**
     * The message of an error a stored procedure raised on purpose (a business rule such as
     * "credit limit exceeded"), if that is what failed. Such messages are meant for the user;
     * any other database error is not, and stays in the server log.
     */
    public static Optional<String> businessErrorMessage(DataAccessException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql) {
                for (SQLException s = sql; s != null; s = s.getNextException()) {
                    if (s.getErrorCode() >= FIRST_USER_DEFINED_ERROR) {
                        return Optional.ofNullable(s.getMessage());
                    }
                }
            }
        }
        return Optional.empty();
    }
}
