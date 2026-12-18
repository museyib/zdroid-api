package az.inci.zdroid.api.dbcheck;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * A DataSource for checking write SQL against a real database without running it. Every statement
 * the code tries to execute is instead compiled by SQL Server ({@code sp_describe_undeclared_parameters}
 * with all parameters declared, which binds tables and columns but executes nothing), and every
 * procedure it calls is looked up in {@code sys.parameters}. Executions then report "no rows".
 */
final class CompileOnlyDataSource extends DelegatingDataSource {

    private static final Pattern EXEC = Pattern.compile(
            "\\bEXEC(?:UTE)?\\s+(?:@\\w+\\s*=\\s*)?((?:\\[?\\w+\\]?\\.)?\\[?\\w+\\]?)([^;]*)", Pattern.CASE_INSENSITIVE);

    private final List<Finding> findings = new ArrayList<>();

    CompileOnlyDataSource(DataSource target) {
        super(target);
    }

    /** What was compiled since the last call, and empties the list. */
    synchronized List<Finding> drain() {
        List<Finding> copy = List.copyOf(findings);
        findings.clear();
        return copy;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection real = super.getConnection();
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, m, args) -> {
                    if ((m.getName().equals("prepareStatement") || m.getName().equals("prepareCall"))
                            && args != null && args[0] instanceof String sql) {
                        return statement(real, sql, m.getName().equals("prepareCall"));
                    }
                    if (m.getName().equals("createStatement")) {
                        throw new SQLException("compile-only data source: plain statements are not supported");
                    }
                    return invoke(real, m, args);
                });
    }

    private Object statement(Connection real, String sql, boolean callable) throws SQLException {
        PreparedStatement delegate = callable ? real.prepareCall(sql) : real.prepareStatement(sql);
        Map<Integer, String> types = new TreeMap<>();
        int[] batch = {0};
        InvocationHandler h = (proxy, m, args) -> {
            String name = m.getName();
            if (name.startsWith("set") && args != null && args.length >= 2 && args[0] instanceof Integer i) {
                types.put(i, sqlType(name, args));
                return null;
            }
            switch (name) {
                case "addBatch":
                    batch[0]++;
                    return null;
                case "executeUpdate", "executeLargeUpdate":
                    compile(real, sql, types);
                    return name.equals("executeUpdate") ? (Object) 0 : (Object) 0L;
                case "executeBatch":
                    compile(real, sql, types);
                    return new int[batch[0]];
                case "execute":
                    compile(real, sql, types);
                    return false;
                case "executeQuery":
                    compile(real, sql, types);
                    return emptyResult(real);
                case "getUpdateCount":
                    return -1;
                case "getMoreResults":
                    return false;
                case "getResultSet":
                    return null;
                case "getConnection":
                    return real;
                default:
                    return invoke(delegate, m, args);
            }
        };
        Class<?> type = callable ? CallableStatement.class : PreparedStatement.class;
        return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{type}, h);
    }

    private static ResultSet emptyResult(Connection real) throws SQLException {
        return real.prepareStatement("SELECT CAST(NULL AS NVARCHAR(1)) X WHERE 1 = 0").executeQuery();
    }

    private synchronized void compile(Connection real, String sql, Map<Integer, String> types) {
        String tsql = namedParameters(sql);
        StringBuilder decl = new StringBuilder();
        int count = countParameters(sql);
        for (int i = 1; i <= count; i++) {
            decl.append(i > 1 ? ", " : "").append("@P").append(i).append(' ')
                    .append(types.getOrDefault(i, "NVARCHAR(4000)"));
        }
        String error = null;
        try (PreparedStatement ps = real.prepareStatement(
                "EXEC sys.sp_describe_undeclared_parameters @tsql = ?, @params = ?")) {
            ps.setNString(1, tsql);
            ps.setNString(2, count == 0 ? null : decl.toString());
            drainResults(ps, ps.execute());
        } catch (SQLException e) {
            error = e.getMessage();
        }
        findings.add(new Finding(sql, error, procedures(real, sql)));
    }

    private static List<String> procedures(Connection real, String sql) {
        List<String> notes = new ArrayList<>();
        Matcher m = EXEC.matcher(sql);
        while (m.find()) {
            String proc = m.group(1);
            if (proc.equalsIgnoreCase("sp_getapplock") || proc.equalsIgnoreCase("sp_releaseapplock")
                    || proc.equalsIgnoreCase("sys.sp_describe_undeclared_parameters")) {
                continue;
            }
            List<String[]> params = new ArrayList<>();
            try (PreparedStatement ps = real.prepareStatement("""
                    SELECT P.NAME, TYPE_NAME(P.USER_TYPE_ID), P.IS_OUTPUT FROM SYS.PARAMETERS P
                    WHERE P.OBJECT_ID = OBJECT_ID(?) ORDER BY P.PARAMETER_ID""");
                 PreparedStatement exists = real.prepareStatement("SELECT OBJECT_ID(?)")) {
                exists.setString(1, proc);
                try (ResultSet rs = exists.executeQuery()) {
                    rs.next();
                    if (rs.getObject(1) == null) {
                        notes.add("MISSING procedure " + proc);
                        continue;
                    }
                }
                ps.setString(1, proc);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        params.add(new String[]{rs.getString(1), rs.getString(2), rs.getBoolean(3) ? " OUTPUT" : ""});
                    }
                }
            } catch (SQLException e) {
                notes.add("lookup of " + proc + " failed: " + e.getMessage());
                continue;
            }
            List<String> args = splitArgs(m.group(2));
            StringBuilder sig = new StringBuilder(proc).append('(');
            for (int i = 0; i < params.size(); i++) {
                sig.append(i > 0 ? ", " : "").append(params.get(i)[0]).append(' ').append(params.get(i)[1]).append(params.get(i)[2]);
            }
            sig.append(")");
            boolean named = !args.isEmpty() && args.get(0).contains("=");
            if (named) {
                for (String a : args) {
                    String n = a.substring(0, a.indexOf('=')).trim();
                    if (params.stream().noneMatch(p -> p[0].equalsIgnoreCase(n))) {
                        notes.add("PARAM " + n + " does not exist: " + sig);
                    }
                }
            } else if (args.size() > params.size()) {
                notes.add("TOO MANY ARGUMENTS (" + args.size() + "): " + sig);
            }
            notes.add("called with " + args.size() + " argument(s): " + sig);
        }
        return notes;
    }

    private static List<String> splitArgs(String text) {
        String t = text.strip();
        int nl = t.indexOf("\n");
        if (nl >= 0 && !t.substring(0, nl).strip().endsWith(",")) {
            t = t.substring(0, nl);
        }
        List<String> args = new ArrayList<>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (char c : t.toCharArray()) {
            if (c == '(') depth++;
            if (c == ')') depth--;
            if (c == ',' && depth == 0) {
                args.add(cur.toString().strip());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (!cur.toString().isBlank()) {
            args.add(cur.toString().strip());
        }
        return args;
    }

    private static void drainResults(PreparedStatement ps, boolean isResult) throws SQLException {
        while (true) {
            if (isResult) {
                try (ResultSet rs = ps.getResultSet()) {
                    while (rs.next()) {
                        // metadata only
                    }
                }
            } else if (ps.getUpdateCount() == -1) {
                return;
            }
            isResult = ps.getMoreResults();
        }
    }

    /** Replaces JDBC '?' markers outside literals and comments by @P1, @P2, ... */
    static String namedParameters(String sql) {
        StringBuilder out = new StringBuilder();
        int n = 0;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            int skip = skipLiteralOrComment(sql, i);
            if (skip > i) {
                out.append(sql, i, skip);
                i = skip - 1;
            } else if (c == '?') {
                out.append("@P").append(++n);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    static int countParameters(String sql) {
        int n = 0;
        for (int i = 0; i < sql.length(); i++) {
            int skip = skipLiteralOrComment(sql, i);
            if (skip > i) {
                i = skip - 1;
            } else if (sql.charAt(i) == '?') {
                n++;
            }
        }
        return n;
    }

    /** End index of a literal or comment starting at i, or i if none starts there. */
    private static int skipLiteralOrComment(String sql, int i) {
        char c = sql.charAt(i);
        if (c == '\'') {
            int j = i + 1;
            while (j < sql.length()) {
                if (sql.charAt(j) == '\'') {
                    if (j + 1 < sql.length() && sql.charAt(j + 1) == '\'') {
                        j += 2;
                        continue;
                    }
                    return j + 1;
                }
                j++;
            }
            return sql.length();
        }
        if (c == '[') {
            int j = sql.indexOf(']', i);
            return j < 0 ? sql.length() : j + 1;
        }
        if (sql.startsWith("--", i)) {
            int j = sql.indexOf('\n', i);
            return j < 0 ? sql.length() : j + 1;
        }
        if (sql.startsWith("/*", i)) {
            int j = sql.indexOf("*/", i);
            return j < 0 ? sql.length() : j + 2;
        }
        return i;
    }

    private static String sqlType(String setter, Object[] args) {
        if (setter.equals("setNull") || (setter.equals("setObject") && args.length >= 3 && args[2] instanceof Integer)) {
            int t = (Integer) args[setter.equals("setNull") ? 1 : 2];
            return switch (t) {
                case Types.INTEGER, Types.SMALLINT, Types.TINYINT -> "INT";
                case Types.BIGINT -> "BIGINT";
                case Types.DECIMAL, Types.NUMERIC, Types.DOUBLE, Types.FLOAT -> "DECIMAL(38, 10)";
                case Types.DATE -> "DATE";
                case Types.TIMESTAMP -> "DATETIME2";
                case Types.BIT, Types.BOOLEAN -> "BIT";
                default -> setter.equals("setObject") ? javaType(args[1]) : "NVARCHAR(4000)";
            };
        }
        return switch (setter) {
            case "setInt", "setShort", "setByte" -> "INT";
            case "setLong" -> "BIGINT";
            case "setBigDecimal", "setDouble", "setFloat" -> "DECIMAL(38, 10)";
            case "setDate" -> "DATE";
            case "setTimestamp" -> "DATETIME2";
            case "setBoolean" -> "BIT";
            case "setObject" -> javaType(args[1]);
            default -> "NVARCHAR(4000)";
        };
    }

    private static String javaType(Object v) {
        if (v instanceof Integer || v instanceof Short) return "INT";
        if (v instanceof Long) return "BIGINT";
        if (v instanceof BigDecimal || v instanceof Double) return "DECIMAL(38, 10)";
        if (v instanceof LocalDate || v instanceof java.sql.Date) return "DATE";
        if (v instanceof LocalDateTime || v instanceof java.sql.Timestamp) return "DATETIME2";
        if (v instanceof Boolean) return "BIT";
        return "NVARCHAR(4000)";
    }

    private static Object invoke(Object target, Method m, Object[] args) throws Throwable {
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * @param error      SQL Server's compile error, or null if the statement compiled
     * @param procedures notes on the procedures called; entries starting with an upper-case word are problems
     */
    record Finding(String sql, String error, List<String> procedures) {

        boolean ok() {
            return error == null && procedures.stream().noneMatch(n ->
                    n.startsWith("MISSING") || n.startsWith("PARAM") || n.startsWith("TOO MANY") || n.startsWith("lookup"));
        }

        String firstLine() {
            return sql.strip().lines().findFirst().orElse("").strip().toUpperCase(Locale.ROOT);
        }
    }
}
