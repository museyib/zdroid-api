package az.inci.zdroid.api.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.config.ZdroidProperties;
import az.inci.zdroid.api.user.UserScope;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The report page is narrowed to the user's units. The page has units Z9, A1 and B; S1's hierarchy
 * holds A, A1 and B, S2's A and A1, OUT's only units the report does not have.
 */
class SalesRatioReportTest {

    static final String URL = "https://report.example/#report";

    /** A page in the published layout, with every unit's data. */
    static String page(String format) {
        return """
                <!doctype html><html><head><title>İNCİ · İİİ</title></head><body>
                <div id="audit-panel"><p>x <strong id="audit-excluded">—</strong></p></div>
                <script type="application/json" id="structure-data">{"Z9":{"name":"Other rep","path":["Bakı topdan"]},\
                "A1":{"name":"Rep <A1>","path":["Bakı topdan"]},"B":{"name":"Rep B","path":["Region topdan"]}}</script>
                <script type="application/json" id="mapping-data">{"Kağız":"Dəftərxana"}</script>
                <script type="application/json" id="sales-data">{"catalog":{"reps":["Z9","A1","B"],"groups":["G"],\
                "brands":["X"],"makers":["M"],"format":"%s","months":2},\
                "chunks":["ratios-0.json","ratios-1.json"],\
                "products":{"files":{"Z9":"products-z9.json","A1":"products-a1.json","B":"products-b.json"}}}</script>
                <script type="application/json" id="payments-data">{"records":{"Z9":[1000,2000],"A1":[10,20],"B":[1,2]},\
                "audit":{"source":"p.xlsx","availableMonths":[0,1],"included_by_month":[1011,2022],\
                "missing_codes_by_month":{"yanvar":["Z9"]}}}</script>
                <script type="application/json" id="source-audit">{"months":[{"month":0,"excluded_qardashlar":5,\
                "outside_amount":7}],"oba_exception":{"representative":"Z9"}}</script>
                <script type="application/json" id="initial-config">{"version":1}</script>
                <script>/* report code */</script>
                </body></html>
                """.formatted(format);
    }

    SalesRatioSource source;
    ReportScopes scopes;
    SalesRatioReport report;
    final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void setUp() {
        source = mock(SalesRatioSource.class);
        scopes = mock(ReportScopes.class);
        when(source.page(URL)).thenReturn(page("amount-ratio-sparse-v2"));
        when(source.file(URL, "ratios-0.json")).thenReturn("[[0,1,0,0,0,1.2,0,0,999.5],[1,1,0,0,0,1.3,0,0,55.0,1,44.0]]");
        when(source.file(URL, "ratios-1.json")).thenReturn("[[2,1,0,0,0,1.4,0,1,7.5]]");
        when(source.file(URL, "products-a1.json")).thenReturn("{\"products\":{\"1\":[\"a1\",\"Dəftər\"]},\"records\":[]}");
        user("S1", "A, B", Set.of("A", "A1", "B"));
        user("S2", "A", Set.of("A", "a1 "));
        user("OUT", "Q", Set.of("Q"));
        report = new SalesRatioReport(source, scopes, props(URL), json);
    }

    private void user(String id, String roots, Set<String> codes) {
        UserScope s = UserScope.fromParams(Map.of("PARAM_MANAGER", roots));
        when(scopes.withUnits(new CurrentUser(id, "dev"))).thenReturn(s);
        when(scopes.unitCodes(s)).thenReturn(codes);
    }

    static ZdroidProperties props(String url) {
        return new ZdroidProperties(null, null, null, null, null, new ZdroidProperties.WebReports(null, url, null), null);
    }

    private static CurrentUser as(String id) {
        return new CurrentUser(id, "dev");
    }

    private JsonNode block(String html, String id) {
        return json.readTree(SalesRatioReport.PageBlocks.read(html, id));
    }

    @Test
    void pageHoldsOnlyTheUsersUnits() {
        String html = report.page(as("S1"));

        JsonNode structure = block(html, "structure-data");
        assertThat(structure.propertyNames()).containsExactly("A1", "B");
        assertThat(structure.get("A1").get("name").asString()).isEqualTo("Rep <A1>");

        JsonNode sales = block(html, "sales-data");
        assertThat(sales.has("chunks")).isFalse();
        assertThat(sales.get("catalog").get("reps").toString()).isEqualTo("[\"\",\"A1\",\"B\"]");
        assertThat(sales.get("catalog").get("format").asString()).isEqualTo("amount-ratio-sparse-v2");
        assertThat(sales.get("records").toString())
                .isEqualTo("[[1,1,0,0,0,1.3,0,0,55.0,1,44.0],[2,1,0,0,0,1.4,0,1,7.5]]");
        assertThat(sales.get("products").get("files").toString())
                .isEqualTo("{\"A1\":\"sales-ratio/products/A1\",\"B\":\"sales-ratio/products/B\"}");

        JsonNode payments = block(html, "payments-data");
        assertThat(payments.get("records").propertyNames()).containsExactly("A1", "B");
        assertThat(payments.get("audit").get("included_by_month").toString()).isEqualTo("[11.0,22.0]");
        assertThat(payments.get("audit").get("availableMonths").toString()).isEqualTo("[0,1]");
        assertThat(payments.get("audit").has("missing_codes_by_month")).isFalse();

        assertThat(SalesRatioReport.PageBlocks.read(html, "source-audit")).isEqualTo("{\"months\":[]}");
        // The rest of the page is as published.
        assertThat(SalesRatioReport.PageBlocks.read(html, "mapping-data")).isEqualTo("{\"Kağız\":\"Dəftərxana\"}");
        assertThat(html).contains("<script>/* report code */</script>");
        assertThat(html).doesNotContain("Z9").doesNotContain("Other rep").doesNotContain("999.5");
        // '<' inside the data cannot end the script element.
        assertThat(html).contains("Rep \\u003cA1>").doesNotContain("Rep <A1>");
        // The style goes right before </head>, even after characters that change length when lower-cased.
        assertThat(html).contains("<title>İNCİ · İİİ</title><style>#audit-panel").contains("{display:none}@media (max-height:640px){.wrap{max-height:none!important}}</style></head><body>");
    }

    @Test
    void codesAreMatchedIgnoringCaseAndSpaces() {
        String html = report.page(as("S2"));
        assertThat(block(html, "structure-data").propertyNames()).containsExactly("A1");
    }

    @Test
    void userWithNoUnitInTheReportIsRefused() {
        assertThatThrownBy(() -> report.page(as("OUT")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("not_in_report"));
    }

    @Test
    void productDetailsOnlyForTheUsersUnits() {
        assertThat(report.products(as("S1"), "A1")).contains("Dəftər");
        assertThat(report.products(as("S1"), "A1")).contains("Dəftər");
        verify(source, times(1)).file(URL, "products-a1.json");
        assertThatThrownBy(() -> report.products(as("S1"), "Z9"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("sales_unit_not_allowed"));
        verify(source, never()).file(URL, "products-z9.json");
    }

    @Test
    void publishedDataIsReadOnceForManyRequests() {
        report.page(as("S1"));
        report.page(as("S2"));
        verify(source, times(1)).page(URL);
        verify(source, times(1)).file(URL, "ratios-0.json");
    }

    @Test
    void aChangedLayoutIsRefusedNotServedUnfiltered() {
        when(source.page(URL)).thenReturn(page("something-new"));
        assertThatThrownBy(() -> report.page(as("S1")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("report_format_changed");
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_GATEWAY);
                });
        when(source.page(URL)).thenReturn(page("amount-ratio-sparse-v2").replace("id=\"structure-data\"", "id=\"x\""));
        assertThatThrownBy(() -> report.page(as("S1")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("report_format_changed"));
    }

    @Test
    void unreachableSourceGivesBadGateway() {
        when(source.page(anyString())).thenThrow(new IllegalStateException("GET -> 503"));
        assertThatThrownBy(() -> report.page(as("S1")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("report_unavailable"));
    }

    @Test
    void notConfiguredMeansNoReport() {
        SalesRatioReport off = new SalesRatioReport(source, scopes, props(" "), json);
        assertThat(off.enabled()).isFalse();
        assertThatThrownBy(() -> off.page(as("S1")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("report_not_configured"));
        verify(source, never()).page(any());
    }

    @Test
    void onlyPlainFileNamesAreRead() {
        assertThat(SalesRatioSource.validFileName("ratios-aa08712714fd-0.json")).isTrue();
        assertThat(SalesRatioSource.validFileName("../secret.json")).isFalse();
        assertThat(SalesRatioSource.validFileName("https://evil.example/x.json")).isFalse();
        assertThat(SalesRatioSource.validFileName("a/b.json")).isFalse();
    }
}
