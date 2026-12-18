package az.inci.zdroid.api.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.UncategorizedSQLException;

class SqlTest {

    @Test
    void errorsRaisedByProceduresAreBusinessErrors() {
        var e = new UncategorizedSQLException("t", "EXEC", new SQLException("Limit exceeded", "S0001", 50000));
        assertThat(Sql.businessErrorMessage(e)).contains("Limit exceeded");
    }

    @Test
    void systemErrorsAreNot() {
        var e = new UncategorizedSQLException("t", "SELECT", new SQLException("Invalid object name 'X'", "S0002", 208));
        assertThat(Sql.businessErrorMessage(e)).isEmpty();
    }

    @Test
    void chainedProcedureErrorIsFound() {
        SQLException first = new SQLException("Statement terminated", "S0001", 3621);
        first.setNextException(new SQLException("Stock is not enough", "S0001", 50001));
        var e = new UncategorizedSQLException("t", "EXEC", first);
        assertThat(Sql.businessErrorMessage(e)).contains("Stock is not enough");
    }

    @Test
    void textDatesFromViewsAreRead() throws SQLException {
        // OPEN_INVOICES_VW returns TRX_DATE as fnFormatDate(..., 'yyyy-MM-dd') text.
        assertThat(Sql.parseDateTime("2026-12-15", "TRX_DATE")).isEqualTo(LocalDate.of(2026, 12, 15).atStartOfDay());
        assertThat(Sql.parseDateTime(" 2026-12-15 08:30:05.123 ", "D")).isEqualTo(LocalDateTime.of(2026, 12, 15, 8, 30, 5, 123_000_000));
        assertThat(Sql.parseDateTime("2026-12-15T08:30", "D")).isEqualTo(LocalDateTime.of(2026, 12, 15, 8, 30));
        assertThat(Sql.parseDateTime("  ", "D")).isNull();
    }

    @Test
    void nonIsoTextDateNamesTheColumn() {
        assertThatThrownBy(() -> Sql.parseDateTime("15.12.2026", "TRX_DATE"))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("TRX_DATE")
                .hasMessageContaining("15.12.2026");
    }
}