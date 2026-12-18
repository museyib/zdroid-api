package az.inci.zdroid.api.reports;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.util.RawValue;

/**
 * "Satış əmsal hesabatı": a web report published elsewhere, served to each user with only the rows
 * of their own sales units. The page is left as it is; only the data blocks embedded in it are
 * rewritten:
 * <ul>
 *   <li>{@code structure-data} (the report's units, keyed by SBE code) keeps the user's units;</li>
 *   <li>{@code sales-data} gets the user's units' sales rows inline, in place of the data files the
 *       page would fetch with every unit's rows; other units' codes in its catalog are blanked;</li>
 *   <li>{@code payments-data} keeps the user's units, with its monthly total recomputed;</li>
 *   <li>{@code source-audit} (company-wide totals) is emptied.</li>
 * </ul>
 * Product details are fetched by the page per unit from {@code /reports/sales-ratio/products/{code}},
 * which refuses other units. Other units' data never reaches the device. If the page no longer has
 * the layout this relies on, the report is refused (502 {@code report_format_changed}) rather than
 * served unfiltered.
 * <p>
 * The page and its data files are read at most once per {@code zdroid.web-reports.sales-ratio-cache}.
 */
@Service
public class SalesRatioReport {

    static final String KEY = "sales-ratio";
    static final String TITLE = "Satış əmsal hesabatı";
    static final String FORMAT = "amount-ratio-sparse-v2";
    /** Product details path, relative to the page (served at /api/v1/reports/sales-ratio). */
    static final String PRODUCTS_PATH = "sales-ratio/products/";
    /** Payment audit fields the page reads or that only describe the source; the rest are company-wide figures. */
    private static final Set<String> PAYMENT_AUDIT_KEPT = Set.of("source", "sheets", "column", "year", "availableMonths");
    /**
     * Hides the audit lines that describe the whole company's sales, which this view no longer has. And on a short
     * screen (a phone in landscape, under the app's title bar) lets the table grow with the page: the page caps the
     * table's box at the screen height minus 190-275px, which there is nothing or less, so no row would show.
     */
    private static final String STYLE = "<style>#audit-panel p:has(#audit-excluded),#audit-panel p:has(#audit-outside)"
            + "{display:none}@media (max-height:640px){.wrap{max-height:none!important}}</style>";
    private static final Duration RETRY_AFTER_FAILURE = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(SalesRatioReport.class);

    private final SalesRatioSource source;
    private final ReportScopes scopes;
    private final ZdroidProperties props;
    private final JsonMapper json;
    private final Object loading = new Object();
    private volatile Snapshot snapshot;

    SalesRatioReport(SalesRatioSource source, ReportScopes scopes, ZdroidProperties props, JsonMapper json) {
        this.source = source;
        this.scopes = scopes;
        this.props = props;
        this.json = json;
    }

    /** The report is configured. */
    public boolean enabled() {
        return props.webReports().salesRatioOrNull() != null;
    }

    /** The page with only the user's units' data. */
    public String page(CurrentUser user) {
        String url = url();
        Snapshot s = current(url);
        Set<String> codes = allowedCodes(user, s);

        ObjectNode structure = json.createObjectNode();
        for (String code : codes) {
            structure.set(code, s.structure().get(code).deepCopy());
        }

        ObjectNode sales = s.sales().deepCopy();
        ArrayNode reps = (ArrayNode) sales.get("catalog").get("reps");
        for (int i = 0; i < reps.size(); i++) {
            if (!codes.contains(reps.get(i).asString())) {
                reps.set(i, json.getNodeFactory().stringNode(""));
            }
        }
        StringJoiner records = new StringJoiner(",", "[", "]");
        for (String code : codes) {
            String rows = s.records().get(code);
            if (rows != null && !rows.isEmpty()) {
                records.add(rows);
            }
        }
        sales.putRawValue("records", new RawValue(records.toString()));
        ObjectNode files = sales.putObject("products").putObject("files");
        for (String code : codes) {
            if (s.productFiles().containsKey(code)) {
                files.put(code, PRODUCTS_PATH + URLEncoder.encode(code, StandardCharsets.UTF_8).replace("+", "%20"));
            }
        }

        String html = s.html();
        html = PageBlocks.replace(html, "structure-data", write(structure));
        html = PageBlocks.replace(html, "sales-data", write(sales));
        html = PageBlocks.replace(html, "payments-data", write(payments(s, codes)));
        html = PageBlocks.replace(html, "source-audit", "{\"months\":[]}");
        return PageBlocks.addStyle(html, STYLE);
    }

    /** One unit's product details, which the page loads when a brand is opened. */
    public String products(CurrentUser user, String code) {
        String url = url();
        Snapshot s = current(url);
        if (code == null || !allowedCodes(user, s).contains(code)) {
            throw ApiException.forbidden("sales_unit_not_allowed", "This sales unit is not one of yours.");
        }
        String file = s.productFiles().get(code);
        if (file == null) {
            return "{\"products\":{},\"records\":[]}";
        }
        try {
            return s.products().computeIfAbsent(code, c -> {
                String body = source.file(url, file);
                if (!json.readTree(body).isObject()) {
                    throw new IllegalStateException("Product file " + file + " is not a JSON object");
                }
                return body;
            });
        } catch (RuntimeException e) {
            log.warn("Sales ratio report: product file {} not read: {}", file, e.getMessage());
            throw unavailable();
        }
    }

    private ObjectNode payments(Snapshot s, Set<String> codes) {
        JsonNode all = s.payments().get("records");
        ObjectNode result = json.createObjectNode();
        ObjectNode records = result.putObject("records");
        double[] byMonth = new double[s.months()];
        for (String code : codes) {
            JsonNode amounts = all.get(code);
            if (amounts == null) {
                continue;
            }
            records.set(code, amounts.deepCopy());
            for (int m = 0; m < byMonth.length && m < amounts.size(); m++) {
                byMonth[m] += amounts.get(m).asDouble(0);
            }
        }
        ObjectNode audit = result.putObject("audit");
        JsonNode sourceAudit = s.payments().get("audit");
        if (sourceAudit != null && sourceAudit.isObject()) {
            for (String key : PAYMENT_AUDIT_KEPT) {
                if (sourceAudit.has(key)) {
                    audit.set(key, sourceAudit.get(key).deepCopy());
                }
            }
        }
        ArrayNode included = audit.putArray("included_by_month");
        for (double v : byMonth) {
            included.add(Math.round(v * 100.0) / 100.0);
        }
        return result;
    }

    /** The report's codes that are among the user's sales units (the whole hierarchy), in the report's order. */
    private Set<String> allowedCodes(CurrentUser user, Snapshot s) {
        Set<String> units = scopes.unitCodes(scopes.withUnits(user)).stream()
                .map(SalesRatioReport::norm)
                .collect(Collectors.toSet());
        Set<String> codes = new LinkedHashSet<>();
        for (String code : s.structure().propertyNames()) {
            if (units.contains(norm(code))) {
                codes.add(code);
            }
        }
        if (codes.isEmpty()) {
            throw ApiException.forbidden("not_in_report", "None of your sales units are in this report.");
        }
        return codes;
    }

    private String url() {
        String url = props.webReports().salesRatioOrNull();
        if (url == null) {
            throw ApiException.notFound("report_not_configured", "This report is not set up on the server.");
        }
        return url;
    }

    private Snapshot current(String url) {
        Duration ttl = props.webReports().salesRatioCache();
        Snapshot s = snapshot;
        if (s != null && s.fresh(ttl)) {
            return s;
        }
        synchronized (loading) {
            s = snapshot;
            if (s != null && s.fresh(ttl)) {
                return s;
            }
            try {
                Snapshot loaded = load(url);
                snapshot = loaded;
                log.info("Sales ratio report read: {} units, {} sales units with rows", loaded.structure().size(),
                        loaded.records().size());
                return loaded;
            } catch (ApiException e) {
                throw e;
            } catch (RuntimeException e) {
                log.warn("Sales ratio report not read from {}: {}", url, e.getMessage());
                if (s != null) {
                    // Keep serving the last good copy; try again in a minute rather than on every request.
                    snapshot = s.retryAt(Instant.now().minus(ttl).plus(RETRY_AFTER_FAILURE));
                    return s;
                }
                throw unavailable();
            }
        }
    }

    private Snapshot load(String url) {
        String html = source.page(url);
        ObjectNode structure = object(PageBlocks.read(html, "structure-data"), "structure-data");
        ObjectNode sales = object(PageBlocks.read(html, "sales-data"), "sales-data");
        ObjectNode payments = object(PageBlocks.read(html, "payments-data"), "payments-data");
        if (PageBlocks.read(html, "source-audit") == null) {
            throw formatChanged("source-audit block missing");
        }
        JsonNode catalog = sales.get("catalog");
        if (catalog == null || !FORMAT.equals(catalog.path("format").asString(""))
                || !catalog.path("reps").isArray() || !catalog.path("months").isNumber()) {
            throw formatChanged("sales-data is not " + FORMAT);
        }
        if (!payments.path("records").isObject()) {
            throw formatChanged("payments-data has no records");
        }
        for (JsonNode unit : structure) {
            if (!unit.isObject()) {
                throw formatChanged("structure-data entries are not objects");
            }
        }
        List<String> reps = new ArrayList<>();
        for (JsonNode r : catalog.get("reps")) {
            reps.add(r.asString(""));
        }

        Map<String, StringJoiner> rows = new HashMap<>();
        JsonNode inline = sales.get("records");
        JsonNode chunks = sales.get("chunks");
        if (inline != null && inline.isArray()) {
            addRows(rows, inline, reps);
        } else if (chunks != null && chunks.isArray()) {
            for (JsonNode chunk : chunks) {
                String name = chunk.asString("");
                if (!SalesRatioSource.validFileName(name)) {
                    throw formatChanged("unexpected data file name " + name);
                }
                addRows(rows, json.readTree(source.file(url, name)), reps);
            }
        } else {
            throw formatChanged("sales-data has neither records nor chunks");
        }

        Map<String, String> productFiles = new HashMap<>();
        ConcurrentMap<String, String> products = new ConcurrentHashMap<>();
        JsonNode productInfo = sales.path("products");
        for (Map.Entry<String, JsonNode> e : productInfo.path("files").properties()) {
            String name = e.getValue().asString("");
            if (!SalesRatioSource.validFileName(name)) {
                throw formatChanged("unexpected product file name " + name);
            }
            productFiles.put(e.getKey(), name);
        }
        for (Map.Entry<String, JsonNode> e : productInfo.path("embedded").properties()) {
            productFiles.put(e.getKey(), "(embedded)");
            products.put(e.getKey(), write(e.getValue()));
        }

        ObjectNode salesBase = sales.deepCopy();
        salesBase.remove(List.of("records", "chunks", "products"));
        Map<String, String> joined = new LinkedHashMap<>();
        rows.forEach((code, j) -> joined.put(code, j.toString()));
        return new Snapshot(Instant.now(), html, structure, salesBase, catalog.get("months").asInt(), joined,
                productFiles, products, payments);
    }

    /** Groups sales rows by unit code; each row starts with the unit's index in the catalog. */
    private void addRows(Map<String, StringJoiner> rows, JsonNode records, List<String> reps) {
        if (!records.isArray()) {
            throw formatChanged("a sales data file is not an array");
        }
        for (JsonNode r : records) {
            if (!r.isArray() || r.isEmpty() || !r.get(0).isIntegralNumber()) {
                throw formatChanged("unexpected sales row");
            }
            int index = r.get(0).asInt();
            if (index < 0 || index >= reps.size()) {
                throw formatChanged("sales row with unknown unit index " + index);
            }
            rows.computeIfAbsent(reps.get(index), k -> new StringJoiner(",")).add(write(r));
        }
    }

    private ObjectNode object(String text, String block) {
        if (text == null) {
            throw formatChanged(block + " block missing");
        }
        JsonNode node = json.readTree(text);
        if (!node.isObject()) {
            throw formatChanged(block + " is not an object");
        }
        return (ObjectNode) node;
    }

    /** JSON safe to place inside a script element: no '<', so no "</script>". */
    private String write(JsonNode node) {
        return json.writeValueAsString(node).replace("<", "\\u003c");
    }

    private static String norm(String code) {
        return code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
    }

    private static ApiException formatChanged(String detail) {
        log.warn("Sales ratio report layout not recognised: {}", detail);
        return new ApiException(HttpStatus.BAD_GATEWAY, "report_format_changed",
                "The report page has changed and can no longer be filtered by sales unit.");
    }

    private static ApiException unavailable() {
        return new ApiException(HttpStatus.BAD_GATEWAY, "report_unavailable",
                "The report could not be read from where it is published. Try again later.");
    }

    /**
     * The report as last read. {@code records}: each unit's sales rows, as JSON arrays joined by commas.
     * {@code productFiles}: unit code to data file name; {@code products}: product files already read.
     */
    record Snapshot(Instant loadedAt, String html, ObjectNode structure, ObjectNode sales, int months,
                    Map<String, String> records, Map<String, String> productFiles,
                    ConcurrentMap<String, String> products, ObjectNode payments) {

        boolean fresh(Duration ttl) {
            return loadedAt.plus(ttl).isAfter(Instant.now());
        }

        Snapshot retryAt(Instant loaded) {
            return new Snapshot(loaded, html, structure, sales, months, records, productFiles, products, payments);
        }
    }

    /** The JSON blocks a page embeds as {@code <script type="application/json" id="...">}. */
    static final class PageBlocks {

        private static final java.util.regex.Pattern HEAD_END =
                java.util.regex.Pattern.compile("</head\\s*>", java.util.regex.Pattern.CASE_INSENSITIVE);

        private PageBlocks() {
        }

        static String read(String html, String id) {
            int[] at = find(html, id);
            return at == null ? null : html.substring(at[0], at[1]);
        }

        static String replace(String html, String id, String content) {
            int[] at = find(html, id);
            if (at == null) {
                throw formatChanged(id + " block missing");
            }
            return html.substring(0, at[0]) + content + html.substring(at[1]);
        }

        static String addStyle(String html, String style) {
            // Searched without lower-casing the page: "İ" lower-cases to two characters and would shift the position.
            java.util.regex.Matcher head = HEAD_END.matcher(html);
            return head.find() ? html.substring(0, head.start()) + style + html.substring(head.start()) : style + html;
        }

        private static int[] find(String html, String id) {
            String open = "<script type=\"application/json\" id=\"" + id + "\">";
            int start = html.indexOf(open);
            if (start < 0 || html.indexOf(open, start + open.length()) >= 0) {
                return null;   // missing, or not unique
            }
            start += open.length();
            int end = html.indexOf("</script>", start);
            return end < 0 ? null : new int[] {start, end};
        }
    }
}
