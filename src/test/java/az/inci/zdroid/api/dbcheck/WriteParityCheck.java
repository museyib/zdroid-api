package az.inci.zdroid.api.dbcheck;

import static org.assertj.core.api.Assertions.assertThat;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.common.AppVersionFilter;
import az.inci.zdroid.api.dbcheck.DbChanges.TableChanges;
import az.inci.zdroid.api.sales.PricingRepository;
import az.inci.zdroid.api.user.UserParamsRepository;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.json.JsonMapper;

/**
 * Characterization of the writes: each scenario is done once through the legacy service and once
 * through the new API, both times starting from the same database state, and what each changed in
 * the database is compared table by table, row by row.
 *
 * <p>How the database is kept safe (local test database {@value ErpSandbox#DATABASE} only, see
 * {@link ErpSandbox}): a full COPY_ONLY backup is taken first; all writes happen after a database
 * snapshot, and the database is reverted to it before every run and at the end; finally every table
 * is compared with its state before the check, and the backup is restored if anything is left.
 * Reverting disconnects every other session on the test database.
 *
 * <p>A scenario that needs a document in a given state (an order awaiting approval, an open request)
 * first creates one through the new API; that setup is the same before both runs and is not part of
 * the comparison. Scenario inputs are found in the data through the new API's own read endpoints.
 *
 * <p>Opt-in, with the legacy test copy running (tools/start-legacy-copy.ps1):
 * {@code mvnw test "-Dtest=WriteParityCheck" "-Dzdroid.writes=true"}. Report: target/write-parity.txt.
 * Users: -Dzdroid.writes.sales (default S091), .van (RET017), .manager (ADMIN), .warehouse (PK05),
 * .counter (default: the user the first open stock count is assigned to).
 */
@SpringBootTest(properties = "spring.flyway.enabled=false")
@AutoConfigureMockMvc
@EnabledIfSystemProperty(named = "zdroid.writes", matches = "true")
class WriteParityCheck {

    private static final int SHOW = 8;
    private static final String NOTE = "write parity";

    @Autowired MockMvc mvc;
    @Autowired DataSource dataSource;
    @Autowired JdbcClient jdbc;
    @Autowired TokenService tokens;
    @Autowired UserParamsRepository userParams;
    @Autowired PricingRepository pricing;
    @Autowired JsonMapper json;
    @Autowired Environment env;

    private final List<String> report = new ArrayList<>();
    private final Map<String, String> summary = new LinkedHashMap<>();
    private LegacyClient legacy;
    private ErpSandbox box;
    private DbChanges db;

    private final String sales = System.getProperty("zdroid.writes.sales", "S091");
    private final String van = System.getProperty("zdroid.writes.van", "RET017");
    private final String manager = System.getProperty("zdroid.writes.manager", "ADMIN");
    private final String warehouseUser = System.getProperty("zdroid.writes.warehouse", "PK05");
    private final LocalDate today = LocalDate.now();

    // --- scenario model ----------------------------------------------------------------------

    /** Skips a scenario, with the reason. */
    private static final class Skip extends Exception {
        Skip(String reason) {
            super(reason);
        }
    }

    private record LegacyCall(String action, Map<String, String> params, Object body) {
    }

    private record Action(String user, List<LegacyCall> legacy, HttpMethod method, String path, Object body) {
    }

    private interface Setup {
        void run() throws Exception;
    }

    private interface Plan {
        Action make() throws Exception;
    }

    private record Scenario(String name, Setup setup, Plan plan) {
    }

    private record Result(String answer, Map<String, TableChanges> changes) {
    }

    // --- the check ---------------------------------------------------------------------------

    @Test
    void compare() throws Exception {
        String url = env.getRequiredProperty("spring.datasource.url");
        String user = env.getRequiredProperty("spring.datasource.username");
        String password = env.getRequiredProperty("spring.datasource.password");
        legacy = new LegacyClient(System.getProperty("zdroid.legacy.url", "http://localhost:8091/zdroid.aspx"));
        db = new DbChanges(url, user, password);
        line("Write parity check, " + LocalDateTime.now() + "   users: sales " + sales + ", van " + van
                + ", manager " + manager + ", warehouse " + warehouseUser);
        line("Each scenario: database reverted to the snapshot, (setup through the new API,) the write done once");
        line("through legacy and once through the new API, and the database changes compared.");

        try (ErpSandbox sandbox = new ErpSandbox(url, user, password, report)) {
            box = sandbox;
            DbChanges.State initial = db.read();
            sandbox.backup();
            sandbox.snapshot();
            boolean reverted = false;
            try {
                for (Scenario s : scenarios()) {
                    run(s);
                }
                reset();
                reverted = true;
            } finally {
                if (!reverted) {
                    try {
                        reset();
                        reverted = true;
                    } catch (Exception e) {
                        line("Reverting the snapshot failed: " + e);
                    }
                }
                if (!reverted) {
                    sandbox.restoreBackup();
                }
                sandbox.dropSnapshot();
                evictPool();
            }
            Map<String, TableChanges> left = DbChanges.diff(initial, db.read(), LocalDateTime.now());
            if (!left.isEmpty()) {
                line("Database differs from before the check in " + left.keySet() + ": restoring the backup.");
                sandbox.restoreBackup();
                evictPool();
                left = DbChanges.diff(initial, db.read(), LocalDateTime.now());
            }
            line("");
            line("Database after the check: " + (left.isEmpty()
                    ? "identical to before, every table compared row by row" : "STILL DIFFERENT in " + left.keySet()));
            line("Backup kept at " + sandbox.backupFile());
            line("");
            line("== Summary ==");
            summary.forEach((k, v) -> line(String.format("%-44s %s", k, v)));
            write();
            assertThat(left).as("database left as it was").isEmpty();
        } finally {
            write();
        }
    }

    private void write() throws Exception {
        Path out = Path.of("target", "write-parity.txt");
        Files.createDirectories(out.getParent());
        Files.write(out, report, StandardCharsets.UTF_8);
    }

    private void run(Scenario s) {
        line("");
        line("-- " + s.name());
        try {
            Result l = side(s, true);
            Result n = side(s, false);
            compare(s.name(), l, n);
        } catch (Skip skip) {
            line("   skipped: " + skip.getMessage());
            summary.put(s.name(), "skipped (" + skip.getMessage() + ")");
        } catch (Exception e) {
            line("   ERROR: " + e);
            summary.put(s.name(), "error: " + e.getClass().getSimpleName());
        }
    }

    private Result side(Scenario s, boolean legacySide) throws Exception {
        reset();
        if (s.setup() != null) {
            s.setup().run();
        }
        Action a = s.plan().make();
        DbChanges.State before = db.read();
        LocalDateTime start = LocalDateTime.now();
        String answer = legacySide ? callLegacy(a) : callNew(a);
        DbChanges.State after = db.read();
        return new Result(answer, DbChanges.diff(before, after, start));
    }

    private void reset() throws Exception {
        box.revert();
        evictPool();
    }

    /** The revert disconnected the pool's connections: drop them. */
    private void evictPool() throws Exception {
        if (dataSource.isWrapperFor(HikariDataSource.class)) {
            HikariDataSource h = dataSource.unwrap(HikariDataSource.class);
            if (h.getHikariPoolMXBean() != null) {
                h.getHikariPoolMXBean().softEvictConnections();
            }
        }
    }

    private String callLegacy(Action a) throws Exception {
        List<String> answers = new ArrayList<>();
        for (LegacyCall c : a.legacy()) {
            Map<String, String> p = new LinkedHashMap<>(c.params());
            p.putIfAbsent("deviceId", device(a.user()));
            String body = c.body() == null ? null : json.writeValueAsString(c.body());
            answers.add(c.action() + ": " + cut(body == null ? legacy.call(c.action(), a.user(), p)
                    : legacy.post(c.action(), a.user(), p, body)));
        }
        return String.join(" | ", answers);
    }

    private String callNew(Action a) throws Exception {
        return newCall(a.user(), a.method(), a.path(), a.body());
    }

    private String newCall(String user, HttpMethod method, String path, Object body) throws Exception {
        MockHttpServletRequestBuilder r = MockMvcRequestBuilders.request(method, path)
                .header("Authorization", "Bearer " + tokens.issue(user, device(user)).accessToken())
                .header(AppVersionFilter.HEADER, "999999")
                .header("Idempotency-Key", UUID.randomUUID().toString());
        if (body != null) {
            r.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        MvcResult res = mvc.perform(r).andReturn();
        return res.getResponse().getStatus() + " " + cut(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /** A setup step through the new API; it must succeed. */
    private void must(String user, HttpMethod method, String path, Object body) throws Exception {
        String answer = newCall(user, method, path, body);
        if (!answer.startsWith("2")) {
            throw new Skip("setup " + method + " " + path + " failed: " + answer);
        }
    }

    private static String device(String user) {
        return "wpc-" + user;
    }

    // --- comparison --------------------------------------------------------------------------

    private void compare(String name, Result l, Result n) {
        line("   legacy: " + l.answer());
        line("   new:    " + n.answer());
        TreeSet<String> tables = new TreeSet<>(l.changes().keySet());
        tables.addAll(n.changes().keySet());
        boolean same = true;
        List<String> counts = new ArrayList<>();
        for (String t : tables) {
            TableChanges a = l.changes().get(t);
            TableChanges b = n.changes().get(t);
            if (t.startsWith("ZDROID.")) {
                line("   (new API bookkeeping: " + t + " " + count(b) + ")");
                continue;
            }
            if (Objects.equals(a, b)) {
                counts.add(t + " " + count(a));
                continue;
            }
            same = false;
            line("   " + t + ": legacy " + count(a) + ", new " + count(b));
            diffList("inserted", a == null ? List.of() : a.inserted(), b == null ? List.of() : b.inserted());
            diffList("deleted", a == null ? List.of() : a.deleted(), b == null ? List.of() : b.deleted());
            diffList("updated", a == null ? List.of() : a.updated(), b == null ? List.of() : b.updated());
        }
        if (!counts.isEmpty()) {
            line("   identical changes: " + String.join(", ", counts));
        }
        boolean legacyFailed = l.answer().contains("\"code\":-");
        boolean newFailed = !n.answer().startsWith("2");
        String outcome;
        if (legacyFailed && newFailed) {
            // Both rejected the write. The new API rolls its staging rows back; legacy commits them
            // before calling the ERP procedure and leaves them behind.
            List<String> leftovers = l.changes().keySet().stream().filter(t -> !n.changes().containsKey(t)).toList();
            outcome = "both failed" + (same ? "" : leftovers.isEmpty() ? " (changes differ)"
                    : " (legacy left rows in " + String.join(", ", leftovers) + ")");
            line("   both sides failed; compare the errors above");
        } else if (legacyFailed != newFailed) {
            outcome = "DIFFERENT (" + (legacyFailed ? "only legacy failed" : "only the new API failed") + ")";
        } else if (!same) {
            outcome = "DIFFERENT";
        } else if (counts.isEmpty()) {
            outcome = "same (neither changed anything)";
        } else {
            outcome = "same";
        }
        summary.put(name, outcome);
    }

    private void diffList(String what, List<String> legacyRows, List<String> newRows) {
        List<String> onlyLegacy = legacyRows.stream().filter(r -> !newRows.contains(r)).toList();
        List<String> onlyNew = newRows.stream().filter(r -> !legacyRows.contains(r)).toList();
        show("only legacy " + what, onlyLegacy);
        show("only new " + what, onlyNew);
    }

    private static String count(TableChanges c) {
        if (c == null) {
            return "-";
        }
        List<String> parts = new ArrayList<>();
        if (!c.inserted().isEmpty()) {
            parts.add("+" + c.inserted().size());
        }
        if (!c.deleted().isEmpty()) {
            parts.add("-" + c.deleted().size());
        }
        if (!c.updated().isEmpty()) {
            parts.add("~" + c.updated().size());
        }
        return String.join("/", parts);
    }

    private void show(String label, List<String> rows) {
        if (rows.isEmpty()) {
            return;
        }
        line("      " + label + " (" + rows.size() + "):");
        rows.stream().limit(SHOW).forEach(r -> line("        " + (r.length() > 600 ? r.substring(0, 600) + " ..." : r)));
        if (rows.size() > SHOW) {
            line("        ...");
        }
    }

    // --- scenarios ---------------------------------------------------------------------------

    private List<Scenario> scenarios() {
        List<Scenario> l = new ArrayList<>();
        // Sales documents (createSaleDoc)
        l.add(new Scenario("sales: order", null, () -> salesDocument(sales, "ORDER", 1, orderWarehouse(sales), false, "WPC-ORD-1")));
        l.add(new Scenario("sales: return", null, () -> salesDocument(sales, "RETURN", 5, orderWarehouse(sales), false, "WPC-RET-1")));
        l.add(new Scenario("sales: van sale", null, () -> salesDocument(van, "SALE", 2, ownWarehouse(van), false, "WPC-SAL-1")));
        l.add(new Scenario("sales: van sale over discount", null,
                () -> salesDocument(van, "SALE_OVER_DISCOUNT", 6, ownWarehouse(van), true, "WPC-SOD-1")));
        // Payments
        l.add(new Scenario("payment: invoice", null, this::invoicePayment));
        l.add(new Scenario("payment: deposit", null, this::deposit));
        // Warehouse
        l.add(new Scenario("warehouse transfer", null, this::warehouseTransfer));
        l.add(new Scenario("label print list", null, this::labelPrint));
        l.add(new Scenario("price check", null, this::priceCheck));
        // Customers
        l.add(new Scenario("customer location", null, this::location));
        l.add(new Scenario("credit limit", null, () -> accountValue("credit-limit", "updateCreditLimit", "creditLimit")));
        l.add(new Scenario("sale target", null, () -> accountValue("sale-target", "updateSaleTarget", "saleTarget")));
        l.add(new Scenario("payment target", null, () -> accountValue("payment-target", "updatePaymentTarget", "paymentTarget")));
        l.add(new Scenario("e-invoice request", null, this::eInvoice));
        // Stock counts
        l.add(new Scenario("stock count: start", null, () -> countStatus("start", "wait")));
        l.add(new Scenario("stock count: release", this::startCount, () -> countStatus("release", "reverse")));
        l.add(new Scenario("stock count: result", this::startCount, this::countResult));
        // Sale orders awaiting approval: the order comes from a van sale over the allowed discount
        Setup overDiscountOrder = () -> mustCreate(van, "SALE_OVER_DISCOUNT", ownWarehouse(van), true, "WPC-SOD-9");
        Setup lockedOrder = () -> {
            overDiscountOrder.run();
            must(manager, HttpMethod.POST, "/api/v1/sale-orders/" + awaitingOrder() + "/lock", null);
        };
        l.add(new Scenario("sale order: lock", overDiscountOrder, () -> {
            String trx = awaitingOrder();
            return new Action(manager, List.of(new LegacyCall("lockDocument", Map.of("trxno", trx, "formId", saleOrderFormId()), null)),
                    HttpMethod.POST, "/api/v1/sale-orders/" + trx + "/lock", null);
        }));
        l.add(new Scenario("sale order: unlock", lockedOrder, () -> {
            String trx = awaitingOrder();
            return new Action(manager, List.of(new LegacyCall("unlockDocument", Map.of("trxno", trx, "formId", saleOrderFormId()), null)),
                    HttpMethod.DELETE, "/api/v1/sale-orders/" + trx + "/lock", null);
        }));
        l.add(new Scenario("sale order: change line", lockedOrder, () -> changeLine("/api/v1/sale-orders/", awaitingOrder(), "updateInvInSaleOrder", true)));
        l.add(new Scenario("sale order: delete line", lockedOrder, () -> deleteLine("/api/v1/sale-orders/", awaitingOrder(), "deleteInvFromSaleOrder")));
        l.add(new Scenario("sale order: approve", lockedOrder, () -> simple(manager, "confirmSaleOrder", "/api/v1/sale-orders/" + awaitingOrder() + "/approve")));
        l.add(new Scenario("sale order: cancel", lockedOrder, () -> simple(manager, "cancelSaleOrder", "/api/v1/sale-orders/" + awaitingOrder() + "/cancel")));
        // Sale requests: the request comes from an order
        Setup openRequest = () -> mustCreate(sales, "ORDER", orderWarehouse(sales), false, "WPC-ORD-9");
        Setup lockedRequest = () -> {
            openRequest.run();
            must(manager, HttpMethod.POST, "/api/v1/sale-requests/" + openRequest() + "/lock", null);
        };
        l.add(new Scenario("sale request: lock", openRequest, () -> {
            String trx = openRequest();
            return new Action(manager, List.of(new LegacyCall("lockDocument", Map.of("trxno", trx, "formId", "3030"), null)),
                    HttpMethod.POST, "/api/v1/sale-requests/" + trx + "/lock", null);
        }));
        l.add(new Scenario("sale request: change line", lockedRequest, () -> changeLine("/api/v1/sale-requests/", openRequest(), "updateInvInSaleRequest", true)));
        l.add(new Scenario("sale request: delete line", lockedRequest, () -> deleteLine("/api/v1/sale-requests/", openRequest(), "deleteInvFromSaleRequest")));
        l.add(new Scenario("sale request: cancel", lockedRequest, () -> simple(manager, "cancelRequest", "/api/v1/sale-requests/" + openRequest() + "/cancel")));
        l.add(new Scenario("sale request: convert to order", lockedRequest, () -> simple(manager, "copyToSor", "/api/v1/sale-requests/" + openRequest() + "/convert-to-order")));
        return l;
    }

    // --- sales documents ---------------------------------------------------------------------

    private record Customer(String code, String salesUnit, String priceCode, String taxCode) {
    }

    private record Item(String code, String barcode, BigDecimal price) {
    }

    private Action salesDocument(String user, String type, int trxMode, String whs, boolean overDiscount, String docNo) throws Exception {
        Customer c = customer(user);
        List<Item> items = items(user, c.priceCode(), 2);
        Map<String, String> p = userParams.findParamValues(user);
        BigDecimal discount = overDiscount ? new BigDecimal("99") : BigDecimal.ZERO;
        BigDecimal qty = new BigDecimal("2");
        Map<String, BigDecimal> unitCosts = unitCosts(items, c.priceCode());

        List<Map<String, Object>> newLines = new ArrayList<>();
        List<Map<String, Object>> legacyLines = new ArrayList<>();
        for (Item i : items) {
            newLines.add(map("itemCode", i.code(), "quantity", qty, "price", i.price(), "discount", discount));
            legacyLines.add(map("invCode", i.code(), "quantity", qty, "price", 0, "amount", i.price().multiply(qty),
                    "discount", discount, "prevTrxId", 0, "prevTrxNo", "", "unitCost",
                    unitCosts.getOrDefault(i.code().toUpperCase(), BigDecimal.ZERO)));
        }
        Map<String, Object> newBody = map("type", type, "documentNo", docNo, "date", today + "T10:00:00",
                "customerCode", c.code(), "salesUnitCode", c.salesUnit(), "warehouseCode", whs, "note", NOTE,
                "taxCode", c.taxCode(), "lines", newLines);
        Map<String, Object> legacyDoc = map("trxNo", docNo, "trxDate", today + " 10:00:00", "bpCode", c.code(),
                "sbeCode", c.salesUnit(), "whsCode", whs, "description", NOTE, "payMethodCode", "",
                "taxCode", c.taxCode(), "details", legacyLines);
        return new Action(user, List.of(new LegacyCall("createSaleDoc", Map.of("company", p.getOrDefault("PARAM_COMPANY", ""),
                "branch", p.getOrDefault("PARAM_BRANCH", ""), "trxMode", String.valueOf(trxMode)), List.of(legacyDoc))),
                HttpMethod.POST, "/api/v1/sales-documents", newBody);
    }

    private void mustCreate(String user, String type, String whs, boolean overDiscount, String docNo) throws Exception {
        Action a = salesDocument(user, type, 0, whs, overDiscount, docNo);
        must(user, HttpMethod.POST, a.path(), a.body());
    }

    private Map<String, BigDecimal> unitCosts(List<Item> items, String priceCode) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        pricing.findPrices(items.stream().map(Item::code).toList(), priceCode).forEach((code, p) -> {
            if (p.unitCost() != null) {
                out.put(code.toUpperCase(), p.unitCost());
            }
        });
        return out;
    }

    /** The user's first customer (by code and sales unit) with a price code, a tax code and priced items. */
    private Customer customer(String user) throws Exception {
        List<Customer> all = new ArrayList<>();
        for (Object r : list(user, "/api/v1/customers")) {
            if (s(r, "salesUnitCode") != null && s(r, "priceCode") != null && s(r, "taxCode") != null) {
                all.add(new Customer(s(r, "code"), s(r, "salesUnitCode"), s(r, "priceCode"), s(r, "taxCode")));
            }
        }
        all.sort(Comparator.comparing(Customer::code).thenComparing(Customer::salesUnit));
        for (Customer c : all) {
            if (!items(user, c.priceCode(), 0).isEmpty()) {
                return c;
            }
        }
        throw new Skip(user + " has no customer with a price code, tax code and priced items");
    }

    /** Up to {@code max} items priced for the price code (all when 0), by code. */
    private List<Item> items(String user, String priceCode, int max) throws Exception {
        List<Item> out = new ArrayList<>();
        for (Object r : catalogItems(user)) {
            if (!(((Map<?, ?>) r).get("prices") instanceof List<?> prices)) {
                continue;
            }
            for (Object p : prices) {
                BigDecimal price = n(p, "price");
                if (priceCode.equalsIgnoreCase(s(p, "priceCode")) && price != null && price.signum() > 0) {
                    out.add(new Item(s(r, "code"), s(r, "barcode"), price));
                }
            }
        }
        out.sort(Comparator.comparing(Item::code));
        if (max > 0 && out.isEmpty()) {
            throw new Skip("no item priced for price code " + priceCode);
        }
        return max > 0 ? out.subList(0, Math.min(max, out.size())) : out;
    }

    private String orderWarehouse(String user) throws Exception {
        String preferred = System.getProperty("zdroid.writes.order-warehouse", "01");
        List<String> codes = list(user, "/api/v1/warehouses").stream().map(r -> s(r, "code")).sorted().toList();
        if (codes.isEmpty()) {
            throw new Skip(user + " sees no warehouses");
        }
        return codes.contains(preferred) ? preferred : codes.getFirst();
    }

    private String ownWarehouse(String user) throws Exception {
        String whs = userParams.findParamValues(user).getOrDefault("PARAM_WHS", "").trim();
        if (whs.isEmpty()) {
            throw new Skip(user + " has no own warehouse (PARAM_WHS)");
        }
        return whs;
    }

    // --- payments ----------------------------------------------------------------------------

    private Action invoicePayment() throws Exception {
        Object inv = firstOpenInvoice(sales);
        String customer = s(inv, "customerCode");
        String unit = unitOf(sales, customer);
        BigDecimal amount = n(inv, "openAmount").min(BigDecimal.ONE).setScale(2, RoundingMode.HALF_UP);
        Map<String, Object> allocation = map("trxId", Long.valueOf(s(inv, "trxId")), "trxNo", s(inv, "trxNo"),
                "trxDate", s(inv, "trxDate"), "trxTypeId", Integer.valueOf(s(inv, "trxTypeId")),
                "openAmount", n(inv, "openAmount"), "currency", s(inv, "currency"), "exchangeRate", n(inv, "exchangeRate"),
                "exchangeRateCode", s(inv, "exchangeRateCode"), "amount", amount);
        Map<String, Object> newBody = map("kind", "INVOICE", "customerCode", customer, "salesUnitCode", unit,
                "date", today.toString(), "currency", s(inv, "currency"), "exchangeRate", n(inv, "exchangeRate"),
                "exchangeRateCode", s(inv, "exchangeRateCode"), "invoices", List.of(allocation));
        Map<String, Object> invoiceData = map("trxId", Long.valueOf(s(inv, "trxId")), "trxNo", s(inv, "trxNo"),
                "trxDate", s(inv, "trxDate"), "trxTypeId", Integer.valueOf(s(inv, "trxTypeId")),
                "openAmount", n(inv, "openAmount"), "currCode", s(inv, "currency"), "exRate", n(inv, "exchangeRate"),
                "exRateCode", s(inv, "exchangeRateCode"), "bpCode", customer);
        Map<String, Object> legacyBody = map("bpCode", customer, "sbeCode", unit, "amount", amount.toPlainString(),
                "currCode", s(inv, "currency"), "exRate", n(inv, "exchangeRate").toPlainString(),
                "exRateCode", s(inv, "exchangeRateCode"), "date", today.toString(), "invoiceData", invoiceData);
        return new Action(sales, List.of(new LegacyCall("sendInvoicePayments", Map.of(), List.of(legacyBody))),
                HttpMethod.POST, "/api/v1/payments", newBody);
    }

    private Action deposit() throws Exception {
        Customer c = customer(sales);
        Object inv = list(sales, "/api/v1/open-invoices").stream().findFirst().orElse(null);
        String currency = inv != null ? s(inv, "currency") : "AZN";
        BigDecimal rate = inv != null ? n(inv, "exchangeRate") : BigDecimal.ONE;
        String rateCode = inv != null ? s(inv, "exchangeRateCode") : "";
        BigDecimal amount = new BigDecimal("10.00");
        Map<String, Object> newBody = map("kind", "DEPOSIT", "customerCode", c.code(), "salesUnitCode", c.salesUnit(),
                "date", today.toString(), "currency", currency, "exchangeRate", rate, "exchangeRateCode", rateCode,
                "amount", amount);
        Map<String, Object> legacyBody = map("bpCode", c.code(), "sbeCode", c.salesUnit(), "amount", amount.toPlainString(),
                "currCode", currency, "exRate", rate.toPlainString(), "exRateCode", rateCode, "date", today.toString());
        return new Action(sales, List.of(new LegacyCall("sendDepositPayments", Map.of(), List.of(legacyBody))),
                HttpMethod.POST, "/api/v1/payments", newBody);
    }

    private Object firstOpenInvoice(String user) throws Exception {
        return list(user, "/api/v1/open-invoices").stream().sorted(Comparator.comparing(r -> s(r, "trxNo")))
                .filter(r -> n(r, "openAmount") != null && n(r, "openAmount").signum() > 0)
                .findFirst().orElseThrow(() -> new Skip(user + " sees no open invoice"));
    }

    private String unitOf(String user, String customer) throws Exception {
        return list(user, "/api/v1/customers").stream().filter(r -> customer.equals(s(r, "code")))
                .map(r -> s(r, "salesUnitCode")).filter(Objects::nonNull).sorted().findFirst()
                .orElseThrow(() -> new Skip("customer " + customer + " has no sales unit for " + user));
    }

    // --- warehouse ---------------------------------------------------------------------------

    private Action warehouseTransfer() throws Exception {
        String from = ownWarehouse(warehouseUser);
        String to = list(warehouseUser, "/api/v1/warehouses").stream().map(r -> s(r, "code"))
                .filter(c -> !c.equalsIgnoreCase(from)).sorted().findFirst()
                .orElseThrow(() -> new Skip("no other warehouse"));
        Item item = anyItem(warehouseUser);
        Map<String, Object> newBody = map("fromWarehouse", from, "toWarehouse", to,
                "lines", List.of(map("itemCode", item.code(), "quantity", BigDecimal.ONE)));
        Map<String, Object> legacyLine = map("whsCodeFrom", from, "whsCodeTo", to, "invCode", item.code(), "quantity", "1");
        return new Action(warehouseUser, List.of(new LegacyCall("sendWhsTransfer", Map.of(), List.of(legacyLine)),
                new LegacyCall("commitWhsTransfer", Map.of(), null)),
                HttpMethod.POST, "/api/v1/warehouse-transfers", newBody);
    }

    private Action labelPrint() throws Exception {
        Item item = anyItem(warehouseUser);
        return new Action(warehouseUser, List.of(new LegacyCall("sendBarcodePrintInfo", Map.of(),
                List.of(map("barcode", item.barcode(), "printQty", "2")))),
                HttpMethod.PUT, "/api/v1/label-print-list", List.of(map("barcode", item.barcode(), "quantity", 2)));
    }

    private Action priceCheck() throws Exception {
        Item item = anyItem(van);
        String priceCode = userParams.findParamValues(van).getOrDefault("PARAM_PRICE_CODE", "");
        return new Action(van, List.of(new LegacyCall("checkPrice",
                Map.of("barcode", item.barcode(), "price", "1.23", "price_code", priceCode), null)),
                HttpMethod.POST, "/api/v1/price-checks", map("barcode", item.barcode(), "price", new BigDecimal("1.23")));
    }

    /** The first catalog item (by code) that has a barcode. */
    private Item anyItem(String user) throws Exception {
        return catalogItems(user).stream().filter(r -> s(r, "barcode") != null)
                .map(r -> new Item(s(r, "code"), s(r, "barcode"), null)).min(Comparator.comparing(Item::code))
                .orElseThrow(() -> new Skip(user + " sees no item with a barcode"));
    }

    // --- customers ---------------------------------------------------------------------------

    private Action location() throws Exception {
        Customer c = customer(sales);
        return new Action(sales, List.of(new LegacyCall("addLocation",
                Map.of("bpcode", c.code(), "latitude", "40.4093", "longitude", "49.8671"), null)),
                HttpMethod.PUT, "/api/v1/customers/" + c.code() + "/location",
                map("latitude", new BigDecimal("40.4093"), "longitude", new BigDecimal("49.8671")));
    }

    private Action accountValue(String path, String action, String param) throws Exception {
        Customer c = customer(manager);
        return new Action(manager, List.of(new LegacyCall(action,
                Map.of("bpcode", c.code(), "manager", c.salesUnit(), param, "1234.5"), null)),
                HttpMethod.PUT, "/api/v1/customers/" + c.code() + "/accounts/" + c.salesUnit() + "/" + path,
                map("amount", new BigDecimal("1234.5")));
    }

    private Action eInvoice() throws Exception {
        String trx = s(firstOpenInvoice(sales), "trxNo");
        return simple(sales, "copyToVhf", "/api/v1/invoices/" + trx + "/e-invoice-request");
    }

    // --- stock counts ------------------------------------------------------------------------

    /** Counts are assigned to one user (WHS_DOC.PICK_USER_ID): the user of the first open count, unless set. */
    private String counter() throws Exception {
        String fixed = System.getProperty("zdroid.writes.counter");
        if (fixed != null && !fixed.isBlank()) {
            return fixed;
        }
        return jdbc.sql("""
                        SELECT TOP 1 PICK_USER_ID FROM WHS_DOC
                        WHERE TRX_TYPE_ID = 7 AND REC_STATUS = 3 AND TERMINAL_FLAG = 1 AND PICK_STATUS IN ('N', 'I')
                          AND PICK_USER_ID IS NOT NULL
                        ORDER BY TRX_NO""")
                .query(String.class).optional().orElseThrow(() -> new Skip("no open stock count assigned to anyone"));
    }

    private String stockCount() throws Exception {
        String user = counter();
        return list(user, "/api/v1/stock-counts?from=" + today.minusYears(1) + "&to=" + today.plusDays(1)).stream()
                .map(r -> s(r, "trxNo")).sorted().findFirst()
                .orElseThrow(() -> new Skip(user + " has no stock counts"));
    }

    private void startCount() throws Exception {
        must(counter(), HttpMethod.POST, "/api/v1/stock-counts/" + stockCount() + "/start", null);
    }

    private Action countStatus(String path, String status) throws Exception {
        String trx = stockCount();
        return new Action(counter(), List.of(new LegacyCall("fiziki_inventarlasma_change_status",
                Map.of("trxno", trx, "status", status), null)),
                HttpMethod.POST, "/api/v1/stock-counts/" + trx + "/" + path, null);
    }

    private Action countResult() throws Exception {
        String user = counter();
        String trx = stockCount();
        Object count = object(user, "/api/v1/stock-counts/" + trx);
        List<String> codes = new ArrayList<>();
        if (((Map<?, ?>) count).get("lines") instanceof List<?> lines) {
            lines.stream().map(l -> s(l, "itemCode")).filter(Objects::nonNull).sorted().limit(3).forEach(codes::add);
        }
        if (codes.isEmpty()) {
            // A count without expected lines (e.g. blind): the counter records what is found.
            catalogItems(user).stream().map(r -> s(r, "code")).filter(Objects::nonNull).sorted().limit(3).forEach(codes::add);
        }
        if (codes.isEmpty()) {
            throw new Skip("no items to count");
        }
        Map<String, String> p = userParams.findParamValues(user);
        List<Map<String, Object>> newLines = new ArrayList<>();
        List<Map<String, Object>> legacyLines = new ArrayList<>();
        for (String code : codes) {
            newLines.add(map("itemCode", code, "quantity", new BigDecimal("3")));
            legacyLines.add(map("trxNo", trx, "invCode", code, "postedQty", "3",
                    "branchCode", p.getOrDefault("PARAM_BRANCH", ""), "whsCode", s(count, "warehouseCode"),
                    "isBlind", Boolean.parseBoolean(s(count, "blind"))));
        }
        return new Action(user, List.of(new LegacyCall("uploadInventorizations",
                Map.of("company", p.getOrDefault("PARAM_COMPANY", "")), legacyLines)),
                HttpMethod.PUT, "/api/v1/stock-counts/" + trx + "/result", map("lines", newLines));
    }
    // --- document workflows ------------------------------------------------------------------

    private String awaitingOrder() throws Exception {
        return list(manager, "/api/v1/sale-orders/awaiting-approval").stream().map(r -> s(r, "trxNo"))
                .max(Comparator.naturalOrder()).orElseThrow(() -> new Skip("no sale order awaiting approval after the setup"));
    }

    private String openRequest() throws Exception {
        return list(manager, "/api/v1/sale-requests/open").stream().map(r -> s(r, "trxNo"))
                .max(Comparator.naturalOrder()).orElseThrow(() -> new Skip("no open sale request after the setup"));
    }

    private String saleOrderFormId() {
        return jdbc.sql("SELECT TOP 1 CAST(FORM_ID AS NVARCHAR(50)) FROM BMS_FORM WHERE TRX_TYPE_ID = 3 ORDER BY FORM_ID")
                .query(String.class).optional().orElse("");
    }

    private Action changeLine(String base, String trx, String action, boolean withDiscount) throws Exception {
        Object line = firstLine(base, trx);
        Map<String, String> p = new LinkedHashMap<>();
        p.put("trxno", trx);
        p.put("kod", s(line, "itemCode"));
        p.put("qty", "1");
        if (withDiscount) {
            p.put("discount", "5");
        }
        p.put("trxId", s(line, "lineId"));
        return new Action(manager, List.of(new LegacyCall(action, p, null)), HttpMethod.PUT,
                base + trx + "/lines/" + s(line, "lineId"), map("quantity", BigDecimal.ONE, "discount", new BigDecimal("5")));
    }

    private Action deleteLine(String base, String trx, String action) throws Exception {
        Object line = firstLine(base, trx);
        return new Action(manager, List.of(new LegacyCall(action, Map.of("trxno", trx, "trxId", s(line, "lineId")), null)),
                HttpMethod.DELETE, base + trx + "/lines/" + s(line, "lineId"), null);
    }

    private Object firstLine(String base, String trx) throws Exception {
        Object doc = object(manager, base + trx);
        List<?> lines = ((Map<?, ?>) doc).get("lines") instanceof List<?> l ? l : List.of();
        return lines.stream().min(Comparator.comparing(r -> Long.parseLong(s(r, "lineId"))))
                .orElseThrow(() -> new Skip(trx + " has no lines"));
    }

    private Action simple(String user, String action, String path) throws Exception {
        String trx = path.replaceAll("^.*/(sale-orders|sale-requests|invoices)/([^/]+)/.*$", "$2");
        return new Action(user, List.of(new LegacyCall(action, Map.of("trxno", trx), null)), HttpMethod.POST, path, null);
    }

    // --- helpers -----------------------------------------------------------------------------

    /** The catalog's items (the endpoint answers {warehouse, syncedAt, priceCodes, items}). */
    private List<?> catalogItems(String user) throws Exception {
        return ((Map<?, ?>) object(user, "/api/v1/catalog")).get("items") instanceof List<?> l ? l : List.of();
    }

    private List<?> list(String user, String path) throws Exception {
        Object o = object(user, path);
        return o instanceof List<?> l ? l : List.of();
    }

    private Object object(String user, String path) throws Exception {
        MvcResult r = mvc.perform(MockMvcRequestBuilders.get(path)
                .header("Authorization", "Bearer " + tokens.issue(user, device(user)).accessToken())
                .header(AppVersionFilter.HEADER, "999999")).andReturn();
        if (r.getResponse().getStatus() != 200) {
            throw new Skip("GET " + path + " as " + user + " answered " + r.getResponse().getStatus());
        }
        return json.readValue(r.getResponse().getContentAsString(StandardCharsets.UTF_8), Object.class);
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static String s(Object row, String field) {
        Object v = row instanceof Map<?, ?> m ? m.get(field) : null;
        return v == null ? null : v.toString();
    }

    private static BigDecimal n(Object row, String field) {
        String v = s(row, field);
        return v == null || v.isBlank() ? null : new BigDecimal(v);
    }

    private static String cut(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 300) + " ..." : t;
    }

    private void line(String text) {
        report.add(text);
    }
}
