package az.inci.zdroid.api.dbcheck;

import static org.assertj.core.api.Assertions.assertThat;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.common.AppVersionFilter;
import az.inci.zdroid.api.user.UserParamsRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Characterization: asks the legacy service and the new API the same read questions, as the same
 * users, against the same database, and compares the answers row by row. Both read the same data,
 * so a difference is a difference in code, even where the data itself is inconsistent.
 *
 * <p>The legacy side is a local copy of {@code service/} under IIS Express, pointed at the test
 * database (see README). Only legacy actions whose code and procedures were checked to be pure
 * reads are called. The new API runs with rollback-only connections, as in {@link RealDataSmokeCheck}.
 *
 * <p>Opt-in: {@code mvnw test "-Dtest=LegacyParityCheck" "-Dzdroid.parity=true"
 * ["-Dzdroid.legacy.url=http://localhost:8091/zdroid.aspx"] ["-Dzdroid.parity.users=S091,PK05"]}.
 * The report goes to target/legacy-parity.txt. Differences are reported, not failed on: each one
 * needs a decision (legacy bug, intended change, or API bug).
 */
@SpringBootTest(properties = "spring.flyway.enabled=false")
@AutoConfigureMockMvc
@Import(RealDataSmokeCheck.RollbackOnly.class)
@EnabledIfSystemProperty(named = "zdroid.parity", matches = "true")
class LegacyParityCheck {

    private static final BigDecimal TOLERANCE = new BigDecimal("0.005");
    private static final int SHOW = 6;

    @Autowired MockMvc mvc;
    @Autowired DataSource dataSource;
    @Autowired JdbcClient jdbc;
    @Autowired TokenService tokens;
    @Autowired UserParamsRepository userParams;
    @Autowired JsonMapper json;

    private final List<String> report = new ArrayList<>();
    private final Map<String, String> summary = new LinkedHashMap<>();
    private LegacyClient legacy;
    private String legacyUrl;
    private String from;
    private String to;

    /** One row: canonical field name to text value. "key" holds the row's identity. */
    private record Row(String key, Map<String, String> values) {
    }

    @Test
    void compare() throws Exception {
        assertThat(dataSource).isInstanceOf(RollbackOnlyDataSource.class);
        legacyUrl = System.getProperty("zdroid.legacy.url", "http://localhost:8091/zdroid.aspx");
        legacy = new LegacyClient(legacyUrl);
        LocalDate last = jdbc.sql("SELECT MAX(TRX_DATE) FROM ACC_DOC").query(LocalDate.class).optional().orElse(LocalDate.now());
        from = last.minusDays(60).toString();
        to = last.plusDays(1).toString();
        line("Legacy parity check, " + LocalDateTime.now() + "   legacy: " + legacyUrl + "   period " + from + " .. " + to);
        line("Differences are listed for review; legacy is not assumed to be right.");

        for (String user : users()) {
            compareUser(user);
        }

        line("");
        line("== Summary ==");
        summary.forEach((k, v) -> line(String.format("%-46s %s", k, v)));
        Path out = Path.of("target", "legacy-parity.txt");
        Files.createDirectories(out.getParent());
        Files.write(out, report, StandardCharsets.UTF_8);
        System.out.println(String.join(System.lineSeparator(), report));
    }

    private List<String> users() {
        String fixed = System.getProperty("zdroid.parity.users", "S091,RET017,PK05,ADMIN");
        return Arrays.stream(fixed.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    private void compareUser(String user) throws Exception {
        Map<String, String> p = userParams.findParamValues(user);
        String company = p.getOrDefault("PARAM_COMPANY", "");
        String branch = p.getOrDefault("PARAM_BRANCH", "");
        String manager = p.getOrDefault("PARAM_MANAGER", "");
        String whs = p.getOrDefault("PARAM_WHS", "").trim();
        String token = tokens.issue(user, "parity-" + user).accessToken();
        line("");
        line("######## " + user + "   company=" + company + " branch=" + branch + " manager=" + manager + " whs=" + whs);

        pair(user, token, "warehouses", "getWhsList", Map.of(), "/api/v1/warehouses", Map.of(),
                list(r -> row(s(r, "whsCode"), "name", s(r, "whsName"))),
                list(r -> row(s(r, "code"), "name", s(r, "name"))));
        pair(user, token, "sales units", "sbelist", Map.of(), "/api/v1/sales-units", Map.of(),
                list(r -> row(s(r, "itemCode"))),
                list(r -> row(s(r, "code"))));
        pair(user, token, "customers", "customer", Map.of("company", company, "manager", manager), "/api/v1/customers", Map.of(),
                list(r -> row(s(r, "_id"), "balance", s(r, "_debt"), "creditLimit", s(r, "_limit"),
                        "priceCode", s(r, "_priceCode"), "taxCode", s(r, "_taxCode"))),
                list(r -> row(s(r, "code"), "balance", s(r, "balance"), "creditLimit", s(r, "creditLimit"),
                        "priceCode", s(r, "priceCode"), "taxCode", s(r, "taxCode"))));
        uniqueCustomerRows(token);
        pair(user, token, "barcodes", "getBarcodes", Map.of(), "/api/v1/barcodes", Map.of(),
                list(r -> row(s(r, "code") + " " + s(r, "barcode"))),
                list(r -> row(s(r, "itemCode") + " " + s(r, "barcode"))));
        pair(user, token, "open invoices", "getOpenInvoices", Map.of("manager", manager), "/api/v1/open-invoices", Map.of(),
                list(r -> row(s(r, "trxNo"), "amount", s(r, "openAmount"), "customer", s(r, "bpCode"), "date", s(r, "trxDate"),
                        "currency", s(r, "currCode"))),
                list(r -> row(s(r, "trxNo"), "amount", s(r, "openAmount"), "customer", s(r, "customerCode"), "date", s(r, "trxDate"),
                        "currency", s(r, "currency"))));
        pair(user, token, "customer balances", "bpbalance",
                Map.of("company", company, "branch", branch, "datefrom", from, "dateto", to, "manager", manager),
                "/api/v1/reports/customer-balances", Map.of("from", from, "to", to),
                list(r -> row(s(r, "bpCode") + " " + s(r, "sbeCode"), "opening", s(r, "openingBalance"),
                        "closing", s(r, "closingBalance"), "credit", s(r, "turnoverCredit"), "debit", s(r, "turnoverDebit"),
                        "saleTarget", s(r, "saleTarget"), "paymentTarget", s(r, "paymentTarget"),
                        "openCreditMemo", s(r, "openCreditMemo"))),
                list(r -> row(s(r, "customerCode") + " " + s(r, "salesUnitCode"), "opening", s(r, "openingBalance"),
                        "closing", s(r, "closingBalance"), "credit", s(r, "credit"), "debit", s(r, "debit"),
                        "saleTarget", s(r, "saleTarget"), "paymentTarget", s(r, "paymentTarget"),
                        "openCreditMemo", s(r, "openCreditMemoRequests"))));
        pair(user, token, "order status", "bporderstatus", Map.of("company", company, "branch", branch, "manager", manager),
                "/api/v1/reports/order-status", Map.of(),
                list(r -> row(s(r, "bpCode") + " " + s(r, "whsCode"), "orders", s(r, "rs"), "lines", s(r, "itemCount"),
                        "deliveries", s(r, "dlv"))),
                list(r -> row(s(r, "customerCode") + " " + s(r, "warehouseCode"), "orders", s(r, "orders"),
                        "lines", s(r, "lines"), "deliveries", s(r, "deliveries"))));
        pair(user, token, "delivery status", "sbeDelivers", Map.of("company", company, "branch", branch, "manager", manager),
                "/api/v1/reports/delivery-status", Map.of(),
                list(r -> row(s(r, "bpCode") + " " + s(r, "whsCode"))),
                list(r -> row(s(r, "customerCode") + " " + s(r, "warehouseCode"))));
        pair(user, token, "sales unit turnover (per unit)", "sbeturnover",
                Map.of("datefrom", from, "dateto", to, "manager", manager),
                "/api/v1/reports/sales-unit-turnover", Map.of("from", from, "to", to),
                legacyTurnover(), newTurnover());
        pair(user, token, "catalog prices", "goodsn", Map.of("company", company, "whs", whs.isEmpty() ? p.getOrDefault("PARAM_OWHS", "") : whs, "manager", manager),
                "/api/v1/catalog", Map.of(), catalog(false), catalog(true));
        pair(user, token, "open requests", "openRequests", Map.of("whsCode", whs), "/api/v1/sale-requests/open", Map.of(),
                list(r -> row(s(r, "trxNo"), "amount", s(r, "amount"))),
                list(r -> row(s(r, "trxNo"), "amount", s(r, "amount"))));
        pair(user, token, "orders awaiting approval", "getSaleOrdersToConfirm", Map.of(), "/api/v1/sale-orders/awaiting-approval", Map.of(),
                list(r -> row(s(r, "trxNo"), "amount", s(r, "amount"))),
                list(r -> row(s(r, "trxNo"), "amount", s(r, "amount"))));
        pair(user, token, "payments summary", "getPaymentInfo", Map.of("datefrom", from, "dateto", to),
                "/api/v1/payments/summary", Map.of("from", from, "to", to),
                list(r -> row(s(r, "bpCode"))), list(r -> row(s(r, "customerCode"))));
        if (!whs.isEmpty()) {
            pair(user, token, "transfers", "getTransferStatus", Map.of("company", company, "branch", branch, "whs", whs),
                    "/api/v1/transfers", Map.of(),
                    list(r -> row(s(r, "trxNo"))), list(r -> row(s(r, "trxNo"))));
        }

        for (String bp : customersFor(manager)) {
            String path = "/api/v1/reports/customers/" + bp;
            pair(user, token, "open orders", "bpOpenDocs", Map.of("bpcode", bp), path + "/open-orders", Map.of(),
                    list(r -> row(s(r, "trxNo"), "amount", s(r, "amount"), "status", s(r, "recStatus"), "unit", s(r, "sbeCode"),
                            "date", s(r, "trxDate"))),
                    list(r -> row(s(r, "trxNo"), "amount", s(r, "amount"), "status", s(r, "status"), "unit", s(r, "salesUnitCode"),
                            "date", s(r, "date"))));
            pair(user, token, "deliveries", "bpDelivers", Map.of("bpcode", bp), path + "/deliveries", Map.of(),
                    list(r -> row(s(r, "trxNo"), "amount", s(r, "amount"), "status", s(r, "recStatus"))),
                    list(r -> row(s(r, "trxNo"), "amount", s(r, "amount"), "status", s(r, "status"))));
            // The app sends the one sales unit of the balance-report row it opened; legacy returns one object.
            String unit = jdbc.sql("""
                            SELECT TOP 1 S.SBE_CODE FROM SBE_BP S WHERE S.BP_CODE = :bp
                            ORDER BY CASE WHEN S.SBE_CODE IN (SELECT SBE_CODE FROM DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:m, ''))) THEN 0 ELSE 1 END, S.SBE_CODE""")
                    .param("bp", bp).param("m", manager).query(String.class).optional().orElse("");
            pair(user, token, "account (credit-limit screen)", "bpTurnoverData",
                    Map.of("company", company, "branch", branch, "datefrom", from, "dateto", to, "bpcode", bp, "manager", unit),
                    path + "/account", Map.of("from", from, "to", to, "salesUnit", unit),
                    r -> r instanceof Map<?, ?> ? List.of(row(s(r, "sbeCode"), "opening", s(r, "openingBalance"),
                            "closing", s(r, "closingBalance"), "credit", s(r, "turnoverCredit"), "debit", s(r, "turnoverDebit"),
                            "creditLimit", s(r, "creditLimit"), "saleTarget", s(r, "saleTarget"), "paymentTarget", s(r, "paymentTarget")))
                            : List.of(),
                    r -> {
                        List<Row> rows = new ArrayList<>();
                        Object accounts = r instanceof Map<?, ?> m ? m.get("accounts") : null;
                        if (accounts instanceof List<?> l) {
                            for (Object a : l) {
                                rows.add(row(s(a, "salesUnitCode"), "opening", s(a, "openingBalance"), "closing", s(a, "closingBalance"),
                                        "credit", s(a, "credit"), "debit", s(a, "debit"), "creditLimit", s(a, "creditLimit"),
                                        "saleTarget", s(a, "saleTarget"), "paymentTarget", s(a, "paymentTarget")));
                            }
                        }
                        return rows;
                    });
            pair(user, token, "transactions", "getBpTrxList",
                    Map.of("company", company, "branch", branch, "datefrom", from, "dateto", to, "bpcode", bp, "manager", manager,
                            "trxtypeid", ""),
                    path + "/transactions", Map.of("from", from, "to", to),
                    list(r -> row(s(r, "trxNo"), "amount", s(r, "amount"))),
                    list(r -> row(s(r, "trxNo"), "amount", s(r, "amount"))));
        }
    }

    /** The new customer list has one row per customer and sales unit, never two for the same pair. */
    private void uniqueCustomerRows(String token) throws Exception {
        MvcResult r = mvc.perform(MockMvcRequestBuilders.get("/api/v1/customers")
                .header("Authorization", "Bearer " + token).header(AppVersionFilter.HEADER, "999999")).andReturn();
        Object body = json.readValue(r.getResponse().getContentAsString(StandardCharsets.UTF_8), Object.class);
        Map<String, Integer> seen = new TreeMap<>();
        int missingUnit = 0;
        if (body instanceof List<?> l) {
            for (Object c : l) {
                if (s(c, "salesUnitCode") == null) {
                    missingUnit++;
                }
                seen.merge(s(c, "code") + " " + s(c, "salesUnitCode"), 1, Integer::sum);
            }
        }
        List<String> dups = seen.entrySet().stream().filter(e -> e.getValue() > 1).map(e -> e.getKey() + " x" + e.getValue()).toList();
        line("");
        line("-- customers: one row per customer and sales unit (new API only)");
        line("   " + seen.size() + " customer/unit pairs; rows without a sales unit " + missingUnit + "; repeated pairs " + dups.size());
        show("repeated", dups);
        tally("customers: unique per sales unit", dups.isEmpty() && missingUnit == 0 ? "yes" : "NO");
    }
    /** Customers worth asking about: those with open orders, deliveries or transactions, in this manager's units first. */
    private List<String> customersFor(String manager) {
        return jdbc.sql("""
                        SELECT TOP 4 X.BP_CODE FROM (
                            SELECT BP_CODE FROM ORD_DOC WHERE BP_CODE IS NOT NULL
                            UNION ALL SELECT BP_CODE FROM ACC_DOC WHERE BP_CODE IS NOT NULL
                            UNION ALL SELECT BP_CODE FROM BP_TRX) X
                        LEFT JOIN SBE_BP S ON S.BP_CODE = X.BP_CODE
                             AND S.SBE_CODE IN (SELECT SBE_CODE FROM DBO.FN_GET_SBE_HIERARCHY_FROM_LIST(NULLIF(:m, '')))
                        GROUP BY X.BP_CODE ORDER BY MAX(CASE WHEN S.BP_CODE IS NULL THEN 0 ELSE 1 END) DESC, COUNT(*) DESC, X.BP_CODE""")
                .param("m", manager)
                .query(String.class).list();
    }

    // --- mappers -----------------------------------------------------------------------------

    private Function<Object, List<Row>> legacyTurnover() {
        return body -> {
            Map<String, Row> byUnit = new TreeMap<>();
            if (body instanceof List<?> l) {
                for (Object r : l) {
                    String name = s(r, "sbeName");
                    String unit = name == null ? null : name.split(" - ", 2)[0].trim();
                    Row acc = byUnit.computeIfAbsent(unit, u -> row(u, "sales", "0", "discount", "0", "profit", "0", "cash", "0", "bank", "0"));
                    add(acc, "sales", s(r, "salesAmount"));
                    add(acc, "discount", s(r, "discAmount"));
                    add(acc, "profit", s(r, "profitAmount"));
                    add(acc, "cash", s(r, "cashAmount"));
                    add(acc, "bank", s(r, "bankAmount"));
                }
            }
            return new ArrayList<>(byUnit.values());
        };
    }

    private Function<Object, List<Row>> newTurnover() {
        return body -> {
            List<Row> rows = new ArrayList<>();
            Object units = body instanceof Map<?, ?> m ? m.get("salesUnits") : null;
            if (units instanceof List<?> l) {
                for (Object u : l) {
                    rows.add(row(s(u, "salesUnitCode"), "sales", s(u, "sales"), "discount", s(u, "discount"), "profit", s(u, "profit"),
                            "cash", s(u, "cash"), "bank", s(u, "bank")));
                }
            }
            return rows;
        };
    }

    /** One row per item and price code: price and discount; plus one per item for barcode and stock. */
    private Function<Object, List<Row>> catalog(boolean isNew) {
        return body -> {
            List<Row> rows = new ArrayList<>();
            Object items = isNew ? (body instanceof Map<?, ?> m ? m.get("items") : null) : body;
            if (items instanceof List<?> l) {
                for (Object it : l) {
                    String code = s(it, "code");
                    rows.add(row(code, "barcode", s(it, "barcode"), "quantity", s(it, "quantity")));
                    Object prices = it instanceof Map<?, ?> m ? m.get("prices") : null;
                    if (prices instanceof List<?> pl) {
                        for (Object pr : pl) {
                            rows.add(row(code + " " + s(pr, "priceCode"), "price", s(pr, "price"), "discount", s(pr, "discount")));
                        }
                    }
                }
            }
            return rows;
        };
    }

    private static Function<Object, List<Row>> list(Function<Object, Row> perRow) {
        return body -> {
            List<Row> rows = new ArrayList<>();
            if (body instanceof List<?> l) {
                for (Object r : l) {
                    rows.add(perRow.apply(r));
                }
            }
            return rows;
        };
    }

    private static Row row(String key, String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return new Row(key == null ? "<null>" : key.trim(), m);
    }

    private static void add(Row row, String field, String value) {
        BigDecimal v = num(value);
        if (v != null) {
            row.values().merge(field, v.toPlainString(), (a, b) -> num(a).add(num(b)).toPlainString());
        }
    }

    private static String s(Object row, String field) {
        if (!(row instanceof Map<?, ?> m)) {
            return null;
        }
        Object v = m.get(field);
        return v == null ? null : String.valueOf(v);
    }

    // --- comparing ---------------------------------------------------------------------------

    private void pair(String user, String token, String name, String action, Map<String, String> legacyParams,
                      String path, Map<String, String> newParams, Function<Object, List<Row>> legacyRows,
                      Function<Object, List<Row>> newRows) {
        String title = name + "  [" + action + " | GET " + path + "]";
        Object legacyBody;
        Object newBody;
        String legacyError = null;
        String newError = null;
        try {
            String text = callLegacy(action, user, legacyParams);
            legacyBody = text.isBlank() ? List.of() : json.readValue(text, Object.class);
            if (legacyBody instanceof Map<?, ?> m && m.containsKey("msgtext") && m.containsKey("code")) {
                legacyError = "legacy error " + m.get("code") + ": " + m.get("msgtext");
            }
        } catch (Exception e) {
            legacyBody = null;
            legacyError = "legacy call failed: " + e.getMessage();
        }
        try {
            UriComponentsBuilder b = UriComponentsBuilder.fromPath(path);
            newParams.forEach(b::queryParam);
            MvcResult r = mvc.perform(MockMvcRequestBuilders.get(b.encode().build().toUri())
                    .header("Authorization", "Bearer " + token)
                    .header(AppVersionFilter.HEADER, "999999")).andReturn();
            String text = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
            newBody = text.isBlank() ? null : json.readValue(text, Object.class);
            if (r.getResponse().getStatus() >= 400) {
                newError = "new API " + r.getResponse().getStatus() + " " + s(newBody, "code") + ": " + s(newBody, "detail");
            }
        } catch (Exception e) {
            newBody = null;
            newError = "new API call failed: " + e.getMessage();
        }

        line("");
        line("-- " + title);
        if (legacyError != null || newError != null) {
            if (legacyError != null) {
                line("   " + legacyError);
            }
            if (newError != null) {
                line("   " + newError);
            }
            tally(name, legacyError != null && newError != null ? "both refused" : legacyError != null ? "legacy error" : "new refused");
            return;
        }
        List<Row> legacy = legacyRows.apply(legacyBody);
        List<Row> fresh = newRows.apply(newBody);
        Map<String, List<Row>> l = group(legacy);
        Map<String, List<Row>> n = group(fresh);
        List<String> onlyLegacy = l.keySet().stream().filter(k -> !n.containsKey(k)).toList();
        List<String> onlyNew = n.keySet().stream().filter(k -> !l.containsKey(k)).toList();
        List<String> dupLegacy = l.entrySet().stream().filter(e -> e.getValue().size() > 1).map(e -> e.getKey() + " x" + e.getValue().size()).toList();
        List<String> dupNew = n.entrySet().stream().filter(e -> e.getValue().size() > 1).map(e -> e.getKey() + " x" + e.getValue().size()).toList();
        List<String> diffs = new ArrayList<>();
        int same = 0;
        for (Map.Entry<String, List<Row>> e : l.entrySet()) {
            List<Row> other = n.get(e.getKey());
            if (other == null) {
                continue;
            }
            if (e.getValue().size() > 1 || other.size() > 1) {
                // A repeated key: compare all its rows, in any order.
                if (canonical(e.getValue()).equals(canonical(other))) {
                    same++;
                } else {
                    diffs.add(e.getKey() + ": rows " + canonical(e.getValue()) + " -> " + canonical(other));
                }
                continue;
            }
            Map<String, String> a = e.getValue().getFirst().values();
            Map<String, String> b = other.getFirst().values();
            List<String> fields = new ArrayList<>();
            for (String f : a.keySet()) {
                if (!equal(a.get(f), b.get(f))) {
                    fields.add(f + " " + a.get(f) + " -> " + b.get(f));
                }
            }
            if (fields.isEmpty()) {
                same++;
            } else {
                diffs.add(e.getKey() + ": " + String.join(", ", fields));
            }
        }
        line("   legacy " + legacy.size() + " rows, new " + fresh.size() + " rows; identical " + same
                + ", only legacy " + onlyLegacy.size() + ", only new " + onlyNew.size() + ", different " + diffs.size());
        show("only in legacy", onlyLegacy);
        show("only in new", onlyNew);
        if (!dupLegacy.equals(dupNew)) {   // the same repeats on both sides are the same answer
            show("duplicates in legacy", dupLegacy);
            show("duplicates in new", dupNew);
        } else if (!dupLegacy.isEmpty()) {
            line("   repeated keys, the same on both sides: " + dupLegacy.size());
        }
        show("different", diffs);
        boolean match = onlyLegacy.isEmpty() && onlyNew.isEmpty() && diffs.isEmpty() && dupLegacy.equals(dupNew);
        tally(name, match ? (legacy.isEmpty() ? "same (both empty)" : "same") : "DIFFERENT");
    }

    private void tally(String name, String outcome) {
        summary.merge(name, outcome, (a, b) -> a.equals(b) ? a : a + " / " + b);
    }

    private void show(String label, List<String> items) {
        if (!items.isEmpty()) {
            line("   " + label + ": " + String.join("; ", items.stream().limit(SHOW).toList())
                    + (items.size() > SHOW ? "; ... (" + items.size() + ")" : ""));
        }
    }

    private static Map<String, List<Row>> group(List<Row> rows) {
        Map<String, List<Row>> m = new TreeMap<>();
        for (Row r : rows) {
            m.computeIfAbsent(r.key(), k -> new ArrayList<>()).add(r);
        }
        return m;
    }

    /** The rows' values as sorted text, numbers normalised (rounded to 2 decimals), for order-free comparison. */
    private static List<String> canonical(List<Row> rows) {
        return rows.stream().map(r -> {
            StringBuilder b = new StringBuilder();
            r.values().forEach((k, v) -> {
                BigDecimal x = num(v);
                b.append(k).append('=').append(x != null ? x.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                        : blank(v) ? "" : v.trim()).append(' ');
            });
            return b.toString().trim();
        }).sorted().toList();
    }
    private static boolean equal(String a, String b) {
        BigDecimal x = num(a);
        BigDecimal y = num(b);
        if (x != null || y != null) {
            if (x == null) {
                x = blank(a) ? BigDecimal.ZERO : null;
            }
            if (y == null) {
                y = blank(b) ? BigDecimal.ZERO : null;
            }
            if (x != null && y != null) {
                return x.subtract(y).abs().compareTo(TOLERANCE) <= 0;
            }
        }
        String p = a == null ? "" : a.trim();
        String q = b == null ? "" : b.trim();
        return p.equals(q) || ("false".equals(p) && "0".equals(q)) || ("0".equals(p) && "false".equals(q));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank() || "null".equals(s);
    }

    private static BigDecimal num(String s) {
        if (s == null) {
            return null;
        }
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // --- legacy protocol ---------------------------------------------------------------------

    private String callLegacy(String action, String user, Map<String, String> params) throws Exception {
        return legacy.call(action, user, params);
    }

    private void line(String text) {
        report.add(text);
    }

}
