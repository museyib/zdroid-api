package az.inci.zdroid.api.dbcheck;

import static org.assertj.core.api.Assertions.assertThat;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.common.AppVersionFilter;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.user.UserParamsRepository;
import az.inci.zdroid.api.user.UserScope;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls every read endpoint of the API, as several real users, against whatever data is in the
 * configured ERP database, and reports any request that ends in a server error (5xx). Business data
 * in the test database is not guaranteed to be consistent (documents without sales units, lines
 * without headers, ...), so this is about the API surviving bad data, not about the numbers.
 *
 * <p>Nothing is changed: every connection is {@link RollbackOnlyDataSource rollback-only}, so even
 * reads that insert rows in the ERP (SP_GET_USER_TERM_PARAMS) are undone.
 *
 * <p>Opt-in: {@code mvnw test "-Dtest=RealDataSmokeCheck" "-Dzdroid.smoke=true"}, optionally
 * {@code "-Dzdroid.smoke.users=U1,U2"}. The report goes to target/real-data-smoke.txt.
 */
@SpringBootTest(properties = "spring.flyway.enabled=false")
@AutoConfigureMockMvc
@Import(RealDataSmokeCheck.RollbackOnly.class)
@EnabledIfSystemProperty(named = "zdroid.smoke", matches = "true")
class RealDataSmokeCheck {

    private static final String NONE = "__SMOKE_NONE__";
    private static final Pattern CODE = Pattern.compile("\"code\"\\s*:\\s*\"([^\"]*)\"");

    @TestConfiguration(proxyBeanMethods = false)
    static class RollbackOnly {
        @Bean
        static BeanPostProcessor rollbackOnlyDataSource() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    return bean instanceof DataSource ds && !(bean instanceof RollbackOnlyDataSource)
                            ? new RollbackOnlyDataSource(ds) : bean;
                }
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired DataSource dataSource;
    @Autowired JdbcClient jdbc;
    @Autowired TokenService tokens;
    @Autowired UserParamsRepository userParams;
    @Autowired ZdroidProperties props;
    @Autowired JsonMapper json;

    private final List<String> report = new ArrayList<>();
    private final Map<String, Stats> stats = new TreeMap<>();
    private final List<String> failures = new ArrayList<>();

    @Test
    void smoke() throws IOException {
        assertThat(dataSource).as("the application must only see the rollback-only data source")
                .isInstanceOf(RollbackOnlyDataSource.class);

        line("Real-data smoke check, " + LocalDateTime.now());
        line("Database: " + one("SELECT DB_NAME() + ' on ' + @@SERVERNAME"));
        Samples s = samples();
        line("Period: " + s.from + " .. " + s.to + "   items: " + s.items + "   documents: " + s.documents.size());

        List<String> users = users();
        line("Users: " + users);
        line("");
        long started = System.nanoTime();
        int calls = 0;
        for (String user : users) {
            calls += callAll(user, s);
        }
        long seconds = (System.nanoTime() - started) / 1_000_000_000L;

        line("");
        line("== Per endpoint (status: count; 200 lists: how many were empty / non-empty) ==");
        stats.forEach((endpoint, st) -> line(String.format("%-58s %s", endpoint, st)));
        line("");
        line("== Server errors ==");
        if (failures.isEmpty()) {
            line("none");
        }
        failures.forEach(this::line);
        line("");
        line(calls + " requests in " + seconds + " s; commits blocked: "
                + ((RollbackOnlyDataSource) dataSource).blockedCommits());
        line(failures.isEmpty() ? "RESULT: no server errors" : "RESULT: " + failures.size() + " server error(s)");

        Path out = Path.of("target", "real-data-smoke.txt");
        Files.createDirectories(out.getParent());
        Files.write(out, report, StandardCharsets.UTF_8);
        System.out.println(String.join(System.lineSeparator(), report));
        assertThat(failures).as("server errors, see " + out.toAbsolutePath()).isEmpty();
    }

    // --- what to call ------------------------------------------------------------------------

    private int callAll(String user, Samples s) {
        UserScope scope = UserScope.fromParams(userParams.findParamValues(user));
        String token = tokens.issue(user, "smoke-" + user).accessToken();
        Caller c = new Caller(user, token);
        String from = s.from.toString();
        String to = s.to.toString();
        List<String> units = new ArrayList<>(scope.salesUnits().stream().limit(2).toList());
        units.add(null);
        List<String> warehouses = new ArrayList<>(scope.warehouses().stream().limit(2).toList());
        if (!scope.warehouse().isBlank()) {
            warehouses.add(scope.warehouse().trim());
        }
        warehouses = new ArrayList<>(new LinkedHashSet<>(warehouses));
        warehouses.add(NONE);
        List<String> customers = new ArrayList<>(scopedCustomers(scope));
        s.customers.stream().filter(cu -> !customers.contains(cu)).forEach(customers::add);

        c.get("/api/v1/me");
        c.get("/api/v1/app/releases/latest");
        c.get("/api/v1/catalog");
        c.get("/api/v1/sync/status", "since", s.from.atStartOfDay().toString());
        c.get("/api/v1/barcodes");
        for (String w : warehouses) {
            c.get("/api/v1/stock", "warehouse", w);
        }
        for (String item : s.items) {
            c.get("/api/v1/items/{code}/stock", item, "warehouse", warehouses.getFirst());
            c.get("/api/v1/items/{code}/image", item);
            c.get("/api/v1/reports/stock-movement", "item", item, "warehouse", warehouses.getFirst(), "from", from, "to", to);
            c.get("/api/v1/reports/stock-movement", "item", item, "from", from, "to", to);
        }
        c.get("/api/v1/warehouses");
        c.get("/api/v1/sales-units");
        c.get("/api/v1/exchange-rates", "from", from, "to", to);
        c.get("/api/v1/customers");
        c.get("/api/v1/open-invoices");
        c.get("/api/v1/stock-counts", "from", from, "to", to);
        c.get("/api/v1/payments/summary", "from", from, "to", to);
        c.get("/api/v1/sale-orders/awaiting-approval");
        c.get("/api/v1/sale-requests/open");
        c.get("/api/v1/transfers");
        c.get("/api/v1/transfer-orders/awaiting-approval");
        c.get("/api/v1/warehouse-transfers/amount-limit");
        c.get("/api/v1/reports");
        c.get("/api/v1/reports/order-status");
        c.get("/api/v1/reports/delivery-status");
        c.get("/api/v1/reports/exchange-items");
        c.get("/api/v1/customers/locations");
        c.get("/api/v1/reports/sales-targets/monthly", "year", s.year, "month", s.month);
        for (String unit : units) {
            c.get("/api/v1/reports/sales-unit-turnover", "salesUnit", unit, "from", from, "to", to);
            c.get("/api/v1/reports/sales-unit-turnover/by-brand", "salesUnit", unit, "from", from, "to", to);
            c.get("/api/v1/reports/sales-targets/yearly", "year", s.year, "salesUnit", unit);
            c.get("/api/v1/reports/deleted-picks", "salesUnit", unit, "from", from, "to", to);
            c.get("/api/v1/reports/customer-balances", "salesUnit", unit, "from", from, "to", to);
            c.get("/api/v1/reports/order-status", "salesUnit", unit);
            c.get("/api/v1/reports/delivery-status", "salesUnit", unit);
            c.get("/api/v1/reports/customer-transactions", "from", from, "to", to, "type", "17");
            c.get("/api/v1/reports/customer-transactions", "from", from, "to", to, "item", s.items.getFirst());
        }
        for (String cu : customers) {
            for (String currency : s.currencies) {
                c.get("/api/v1/payments", "from", from, "to", to, "customer", cu, "currency", currency);
            }
            c.get("/api/v1/reports/customers/{code}/account", cu, "salesUnit", units.getFirst(), "from", from, "to", to);
            c.get("/api/v1/reports/customers/{code}/transactions", cu, "from", from, "to", to);
            c.get("/api/v1/reports/customers/{code}/transactions", cu, "from", from, "to", to,
                    "item", s.items.getFirst(), "type", "17");
            c.get("/api/v1/reports/customers/{code}/category-sales", cu, "salesUnit", units.getFirst(), "from", from, "to", to);
            c.get("/api/v1/reports/customers/{code}/item-sales", cu, "salesUnit", units.getFirst(), "from", from, "to", to);
            c.get("/api/v1/reports/customers/{code}/open-credit-memo-requests", cu, "salesUnit", units.getFirst());
            c.get("/api/v1/reports/customers/{code}/open-orders", cu);
            c.get("/api/v1/reports/customers/{code}/deliveries", cu);
            c.get("/api/v1/customers/{code}/location", cu);
            c.get("/api/v1/customers/{code}/returnable-sales", cu, "item", s.items.getFirst(), "quantity", "1");
        }
        // Every document number on every document endpoint: a number of the wrong kind must be a
        // 4xx, never a crash.
        for (String trx : s.documents) {
            c.get("/api/v1/sale-orders/{trxNo}", trx);
            c.get("/api/v1/sale-orders/{trxNo}/lock", trx);
            c.get("/api/v1/sale-requests/{trxNo}", trx);
            c.get("/api/v1/sale-requests/{trxNo}/lock", trx);
            c.get("/api/v1/transfers/{trxNo}", trx);
            c.get("/api/v1/transfers/{trxNo}/lock", trx);
            c.get("/api/v1/transfer-orders/{trxNo}", trx);
            c.get("/api/v1/transfer-orders/{trxNo}/lock", trx);
            c.get("/api/v1/stock-counts/{trxNo}", trx);
            c.get("/api/v1/refused-orders/{trxNo}/lock", trx);
            c.get("/api/v1/reports/documents/{trxNo}", trx);
        }
        return c.calls;
    }

    // --- samples -----------------------------------------------------------------------------

    private record Samples(LocalDate from, LocalDate to, String year, String month, List<String> items,
                           List<String> customers, List<String> currencies, List<String> documents) {
    }

    private Samples samples() {
        LocalDate last = Optional.ofNullable(jdbc.sql("""
                        SELECT MAX(D) FROM (SELECT MAX(TRX_DATE) D FROM ORD_DOC UNION ALL SELECT MAX(TRX_DATE) FROM ACC_DOC
                                            UNION ALL SELECT MAX(TRX_DATE) FROM REQ_DOC UNION ALL SELECT MAX(TRX_DATE) FROM INV_DOC) X""")
                        .query(LocalDate.class).optional().orElse(null))
                .orElse(LocalDate.now());
        LocalDate from = last.minusDays(60);
        LocalDate to = last.plusDays(1);
        List<String> items = new ArrayList<>(list("SELECT TOP 4 INV_CODE FROM INV_MASTER ORDER BY INV_CODE"));
        items.add(NONE);
        List<String> customers = new ArrayList<>(list("""
                SELECT TOP 3 BP_CODE FROM (SELECT BP_CODE, COUNT(*) N FROM ACC_DOC WHERE BP_CODE IS NOT NULL GROUP BY BP_CODE) X
                ORDER BY N DESC"""));
        list("SELECT TOP 2 BP_CODE FROM BP_MASTER ORDER BY BP_CODE").stream()
                .filter(b -> !customers.contains(b)).forEach(customers::add);
        customers.add(NONE);
        List<String> currencies = new ArrayList<>(list("SELECT DISTINCT TOP 2 CURR_CODE FROM ACC_DOC WHERE CURR_CODE IS NOT NULL"));
        if (currencies.isEmpty()) {
            currencies.add("AZN");
        }
        Set<String> docs = new LinkedHashSet<>();
        for (String table : List.of("ORD_DOC", "REQ_DOC", "INV_DOC", "OINV_DOC", "RINV_DOC", "WHS_DOC")) {
            docs.addAll(list("SELECT TOP 40 TRX_NO FROM " + table + " ORDER BY TRX_ID DESC"));
        }
        docs.addAll(list("SELECT TOP 10 TRX_NO FROM ACC_DOC ORDER BY TRX_ID DESC"));
        docs.addAll(list("SELECT TOP 5 TRX_NO FROM SHIP_DOC ORDER BY TRX_NO DESC"));
        // Lines whose header is missing, if any: the API must cope with those numbers too.
        docs.addAll(list("SELECT DISTINCT TOP 5 T.TRX_NO FROM OINV_TRX T WHERE NOT EXISTS (SELECT 1 FROM OINV_DOC D WHERE D.TRX_NO = T.TRX_NO)"));
        docs.addAll(list("SELECT DISTINCT TOP 5 T.TRX_NO FROM RINV_TRX T WHERE NOT EXISTS (SELECT 1 FROM RINV_DOC D WHERE D.TRX_NO = T.TRX_NO)"));
        docs.add(NONE);
        return new Samples(from, to, String.valueOf(last.getYear()), String.valueOf(last.getMonthValue()),
                items, customers, currencies, List.copyOf(docs));
    }

    /**
     * Who to call as: users whose sales units reach the most documents, warehouse users, a branch
     * manager, configured approvers and editors, and a user with no settings at all.
     */
    private List<String> users() {
        String fixed = System.getProperty("zdroid.smoke.users", "");
        if (!fixed.isBlank()) {
            return Arrays.stream(fixed.split(",")).map(String::trim).filter(u -> !u.isEmpty()).toList();
        }
        Set<String> users = new LinkedHashSet<>(list("""
                SELECT TOP 3 P.USER_ID FROM BMS_USER_TERM_PARAMS P
                CROSS APPLY DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(P.PARAM_VALUE) H
                JOIN (SELECT SBE_CODE FROM REQ_DOC UNION ALL SELECT SBE_CODE FROM ORD_DOC
                      UNION ALL SELECT SBE_CODE FROM SBE_BP) D ON D.SBE_CODE = H.SBE_CODE
                WHERE P.PARAM_NAME = 'PARAM_MANAGER' AND ISNULL(P.PARAM_VALUE, '') <> ''
                GROUP BY P.USER_ID ORDER BY COUNT(*) DESC, P.USER_ID"""));
        users.addAll(list("""
                SELECT TOP 1 P.USER_ID FROM BMS_USER_TERM_PARAMS P
                JOIN BMS_USER_TERM_PARAMS B ON B.USER_ID = P.USER_ID AND B.PARAM_NAME = 'PARAM_BRANCH_MANAGER' AND B.PARAM_VALUE = '1'
                CROSS APPLY DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(P.PARAM_VALUE) H
                JOIN SBE_BP D ON D.SBE_CODE = H.SBE_CODE
                WHERE P.PARAM_NAME = 'PARAM_MANAGER' AND ISNULL(P.PARAM_VALUE, '') <> ''
                GROUP BY P.USER_ID ORDER BY COUNT(*) DESC, P.USER_ID"""));
        users.addAll(list("""
                SELECT TOP 2 P.USER_ID FROM BMS_USER_TERM_PARAMS P
                WHERE P.PARAM_NAME = 'PARAM_WHS' AND ISNULL(P.PARAM_VALUE, '') <> ''
                  AND P.PARAM_VALUE IN (SELECT WHS_CODE FROM REQ_DOC UNION SELECT WHS_CODE FROM ORD_DOC
                                        UNION SELECT SRC_WHS_CODE FROM INV_DOC UNION SELECT TRG_WHS_CODE FROM INV_DOC)
                ORDER BY P.USER_ID"""));
        List<String> privileged = new ArrayList<>(props.permissions().orderApprovers());
        privileged.addAll(props.permissions().creditLimitEditors());
        privileged.stream().filter(u -> !list("SELECT USER_ID FROM BMS_USER WHERE USER_ID = '" + u.replace("'", "''") + "'").isEmpty())
                .limit(2).forEach(users::add);
        users.add(NONE);   // no settings at all: every endpoint must refuse cleanly
        return List.copyOf(users);
    }

    private List<String> scopedCustomers(UserScope scope) {
        if (!scope.hasSalesUnits()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT TOP 4 S.BP_CODE FROM SBE_BP S
                        JOIN DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(:roots) H ON H.SBE_CODE = S.SBE_CODE
                        GROUP BY S.BP_CODE ORDER BY S.BP_CODE""")
                .param("roots", scope.salesUnitList())
                .query(String.class).list();
    }

    // --- calling and recording ---------------------------------------------------------------

    private final class Caller {
        final String user;
        final String token;
        int calls;

        Caller(String user, String token) {
            this.user = user;
            this.token = token;
        }

        /** Path, then path variables (as many as the path has), then query name/value pairs; null values are left out. */
        void get(String path, Object... rest) {
            int vars = (int) Pattern.compile("\\{[^}]+}").matcher(path).results().count();
            UriComponentsBuilder b = UriComponentsBuilder.fromPath(path);
            for (int i = vars; i + 1 < rest.length; i += 2) {
                if (rest[i + 1] != null) {
                    b.queryParam(String.valueOf(rest[i]), rest[i + 1]);
                }
            }
            URI uri = b.encode().buildAndExpand(Arrays.copyOf(rest, vars)).toUri();
            Stats st = stats.computeIfAbsent(path, k -> new Stats());
            calls++;
            try {
                MvcResult r = mvc.perform(MockMvcRequestBuilders.get(uri)
                        .header("Authorization", "Bearer " + token)
                        .header(AppVersionFilter.HEADER, "999999")).andReturn();
                int status = r.getResponse().getStatus();
                String body = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
                if (status >= 500) {
                    Throwable e = r.getResolvedException();
                    st.count("5xx");
                    failures.add(status + "  " + user + "  GET " + uri + "\n      " + describe(e, body));
                } else if (status >= 400) {
                    Matcher m = CODE.matcher(body);
                    st.count(status + (m.find() ? " " + m.group(1) : ""));
                } else {
                    st.count(String.valueOf(status));
                    st.size(body);
                }
            } catch (Exception e) {
                st.count("exception");
                failures.add("EXCEPTION  " + user + "  GET " + uri + "\n      " + describe(e, null));
            }
        }
    }

    private final class Stats {
        final Map<String, Integer> statuses = new TreeMap<>();
        int empty;
        int nonEmpty;

        void count(String key) {
            statuses.merge(key, 1, Integer::sum);
        }

        void size(String body) {
            if (body.isEmpty() || !(body.startsWith("[") || body.startsWith("{"))) {
                return;
            }
            try {
                JsonNode n = json.readTree(body);
                if (n.isArray()) {
                    if (n.isEmpty()) {
                        empty++;
                    } else {
                        nonEmpty++;
                    }
                }
            } catch (RuntimeException ignored) {
                // not JSON: nothing to count
            }
        }

        @Override
        public String toString() {
            StringBuilder b = new StringBuilder();
            statuses.forEach((k, v) -> b.append(k).append(": ").append(v).append("   "));
            if (empty + nonEmpty > 0) {
                b.append("[lists ").append(empty).append(" empty / ").append(nonEmpty).append(" with rows]");
            }
            return b.toString().trim();
        }
    }

    private static String describe(Throwable e, String body) {
        if (e == null) {
            return body == null ? "" : body;
        }
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        StackTraceElement where = Arrays.stream(e.getStackTrace())
                .filter(f -> f.getClassName().startsWith("az.inci.zdroid")).findFirst().orElse(null);
        return e.getClass().getSimpleName() + ": " + e.getMessage()
                + (root != e ? "\n      cause " + root.getClass().getSimpleName() + ": " + root.getMessage() : "")
                + (where != null ? "\n      at " + where : "");
    }

    private List<String> list(String sql) {
        try {
            return jdbc.sql(sql).query(String.class).list();
        } catch (RuntimeException e) {
            line("(sample query failed: " + e.getMessage().lines().findFirst().orElse("") + ")");
            return List.of();
        }
    }

    private String one(String sql) {
        List<String> l = list(sql);
        return l.isEmpty() ? "?" : l.getFirst();
    }

    private void line(String text) {
        report.add(text);
    }
}
