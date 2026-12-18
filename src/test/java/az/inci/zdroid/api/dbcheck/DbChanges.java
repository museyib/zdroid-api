package az.inci.zdroid.api.dbcheck;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeMap;

/**
 * What a write changed in the database: every table (dbo, and the API's own ZDROID schema) is read before and after (fine for a
 * small test database), rows are matched by primary key (or by their full content when a table has
 * none), and the differences are kept per table.
 */
final class DbChanges {

    /** All rows of all tables: table (dbo tables by name, others as SCHEMA.NAME) -> row key -> column -> value. */
    record State(Map<String, Map<String, Map<String, String>>> tables, Map<String, Integer> dateColumns) {
    }

    /** One table's changes; each row is "column=value" text, already normalised. */
    record TableChanges(List<String> inserted, List<String> deleted, List<String> updated) {
        boolean isEmpty() {
            return inserted.isEmpty() && deleted.isEmpty() && updated.isEmpty();
        }
    }

    private final String url;
    private final Properties credentials = new Properties();

    DbChanges(String url, String user, String password) {
        this.url = url;
        credentials.setProperty("user", user);
        credentials.setProperty("password", password);
    }

    State read() throws SQLException {
        Map<String, Map<String, Map<String, String>>> tables = new TreeMap<>();
        Map<String, Integer> dateColumns = new TreeMap<>();
        try (Connection c = DriverManager.getConnection(url, credentials)) {
            Map<String, List<String>> keys = primaryKeys(c);
            List<String> names = new ArrayList<>();
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("SELECT SCHEMA_NAME(schema_id), name FROM sys.tables WHERE is_ms_shipped = 0 ORDER BY 1, 2")) {
                while (rs.next()) {
                    names.add("dbo".equals(rs.getString(1)) ? rs.getString(2) : rs.getString(1) + "." + rs.getString(2));
                }
            }
            for (String table : names) {
                Map<String, Map<String, String>> rows = new LinkedHashMap<>();
                try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT * FROM " + quoted(table))) {
                    ResultSetMetaData md = rs.getMetaData();
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        int t = md.getColumnType(i);
                        if (t == Types.TIMESTAMP || t == Types.DATE || t == microsoft.sql.Types.DATETIME
                                || t == microsoft.sql.Types.SMALLDATETIME || t == microsoft.sql.Types.DATETIMEOFFSET) {
                            dateColumns.put(table + "." + md.getColumnLabel(i), t);
                        }
                    }
                    List<String> pk = keys.getOrDefault(table, List.of());
                    int dup = 0;
                    while (rs.next()) {
                        Map<String, String> row = new LinkedHashMap<>();
                        for (int i = 1; i <= md.getColumnCount(); i++) {
                            row.put(md.getColumnLabel(i), value(rs, i, md.getColumnType(i)));
                        }
                        String key = pk.isEmpty() ? row.toString() : pk.stream().map(row::get).toList().toString();
                        if (rows.containsKey(key)) {
                            key = key + "#" + (++dup);   // identical rows in a table without a key
                        }
                        rows.put(key, row);
                    }
                }
                tables.put(table, rows);
            }
        }
        return new State(tables, dateColumns);
    }

    /** Changes from {@code before} to {@code after}; dates set during the run read as {@code <now>}. */
    static Map<String, TableChanges> diff(State before, State after, LocalDateTime runStart) {
        Map<String, TableChanges> out = new TreeMap<>();
        for (String table : after.tables().keySet()) {
            Map<String, Map<String, String>> a = before.tables().getOrDefault(table, Map.of());
            Map<String, Map<String, String>> b = after.tables().get(table);
            List<String> inserted = new ArrayList<>();
            List<String> deleted = new ArrayList<>();
            List<String> updated = new ArrayList<>();
            for (Map.Entry<String, Map<String, String>> e : b.entrySet()) {
                Map<String, String> old = a.get(e.getKey());
                if (old == null) {
                    inserted.add(text(table, e.getValue(), after, runStart));
                } else if (!old.equals(e.getValue())) {
                    StringBuilder ch = new StringBuilder(e.getKey()).append(": ");
                    for (String col : e.getValue().keySet()) {
                        if (!Objects.equals(old.get(col), e.getValue().get(col))) {
                            ch.append(col).append(' ').append(norm(table, col, old.get(col), after, runStart)).append(" -> ")
                                    .append(norm(table, col, e.getValue().get(col), after, runStart)).append("; ");
                        }
                    }
                    updated.add(ch.toString().trim());
                }
            }
            for (Map.Entry<String, Map<String, String>> e : a.entrySet()) {
                if (!b.containsKey(e.getKey())) {
                    deleted.add(text(table, e.getValue(), before, runStart));
                }
            }
            inserted.sort(null);
            deleted.sort(null);
            updated.sort(null);
            TableChanges t = new TableChanges(inserted, deleted, updated);
            if (!t.isEmpty()) {
                out.put(table, t);
            }
        }
        return out;
    }

    private static String text(String table, Map<String, String> row, State s, LocalDateTime runStart) {
        StringBuilder b = new StringBuilder();
        row.forEach((col, v) -> {
            if (v != null) {
                b.append(col).append('=').append(norm(table, col, v, s, runStart)).append(' ');
            }
        });
        return b.toString().trim();
    }

    private static String norm(String table, String col, String v, State s, LocalDateTime runStart) {
        if (v == null || !s.dateColumns().containsKey(table + "." + col)) {
            return v;
        }
        try {
            LocalDateTime t = Timestamp.valueOf(v.length() == 10 ? v + " 00:00:00" : v).toLocalDateTime();
            if (!t.isBefore(runStart.minusSeconds(5)) && t.isBefore(LocalDateTime.now().plusMinutes(1))) {
                return "<now>";
            }
        } catch (IllegalArgumentException ignored) {
            // not a plain timestamp: keep as is
        }
        return v;
    }

    private static String value(ResultSet rs, int i, int type) throws SQLException {
        if (type == Types.BINARY || type == Types.VARBINARY || type == Types.LONGVARBINARY || type == Types.BLOB) {
            byte[] b = rs.getBytes(i);
            return b == null ? null : "0x" + HexFormat.of().formatHex(b, 0, Math.min(b.length, 16)) + "(" + b.length + ")";
        }
        if (type == Types.TIMESTAMP || type == microsoft.sql.Types.DATETIME || type == microsoft.sql.Types.SMALLDATETIME) {
            Timestamp t = rs.getTimestamp(i);
            return t == null ? null : t.toString();
        }
        return rs.getString(i);
    }

    private static String quoted(String table) {
        String[] p = table.contains(".") ? table.split("\\.", 2) : new String[] {"dbo", table};
        return "[" + p[0] + "].[" + p[1] + "]";
    }

    private static Map<String, List<String>> primaryKeys(Connection c) throws SQLException {
        Map<String, List<String>> keys = new TreeMap<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("""
                SELECT CASE WHEN SCHEMA_NAME(t.schema_id) = 'dbo' THEN t.name ELSE SCHEMA_NAME(t.schema_id) + '.' + t.name END,
                       col.name FROM sys.indexes i
                JOIN sys.tables t ON t.object_id = i.object_id
                JOIN sys.index_columns ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id
                JOIN sys.columns col ON col.object_id = ic.object_id AND col.column_id = ic.column_id
                WHERE i.is_primary_key = 1 ORDER BY t.name, ic.key_ordinal""")) {
            while (rs.next()) {
                keys.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
            }
        }
        return keys;
    }
}
