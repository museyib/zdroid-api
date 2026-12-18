package az.inci.zdroid.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.BmsUserRepository;
import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.reports.CustomerReportRepository;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerAccount;
import az.inci.zdroid.api.reports.CustomerReportRepository.DocumentHeader;
import az.inci.zdroid.api.reports.CustomerReportRepository.CustomerDocument;
import az.inci.zdroid.api.reports.CustomerReportRepository.DocumentKind;
import az.inci.zdroid.api.reports.CustomerReportRepository.DocumentLine;
import az.inci.zdroid.api.reports.PriceCheckRepository;
import az.inci.zdroid.api.reports.PriceCheckRepository.PriceCheckResult;
import az.inci.zdroid.api.reports.ReportRepository;
import az.inci.zdroid.api.reports.ReportRepository.TurnoverRow;
import az.inci.zdroid.api.reports.SalesRatioSource;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserParamsRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Reports with the ERP mocked. S1 has sales units A and B (with child A1); S2 has only A; NOSBE has
 * none; F008 is an order approver and credit-limit editor; S027 edits credit limits only; RET1 is a
 * store user with price list P05 and warehouses V1 (own), 01 (order) and 07 (list).
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ReportApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenService tokens;

    @MockitoBean
    UserParamsRepository params;

    @MockitoBean
    BmsUserRepository users;

    @MockitoBean
    ScopeRepository scope;

    @MockitoBean
    ReportRepository reports;

    @MockitoBean
    CustomerReportRepository customers;

    @MockitoBean
    PriceCheckRepository priceChecks;

    @MockitoBean
    SalesRatioSource salesRatioSource;

    static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    static final LocalDate TO = LocalDate.of(2026, 12, 15);

    @BeforeEach
    void setUp() {
        when(params.findParamValues("S1")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_MANAGER", "A, B"));
        when(params.findParamValues("S2")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_MANAGER", "A"));
        when(params.findParamValues("NOSBE")).thenReturn(Map.of("PARAM_COMPANY", "1000"));
        when(params.findParamValues("F008")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_MANAGER", "A"));
        when(params.findParamValues("S027")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_MANAGER", "A"));
        when(params.findParamValues("RET1")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_WHS", "V1",
                "PARAM_OWHS", "01", "PARAM_WHS_LIST", "07, 08", "PARAM_PRICE_CODE", "P05"));
        when(scope.salesUnitInScope(anyString(), anyString())).thenReturn(false);
        for (String unit : List.of("A", "B", "A1")) {
            when(scope.salesUnitInScope("A, B", unit)).thenReturn(true);
        }
        when(scope.salesUnitInScope("A", "A")).thenReturn(true);
        when(scope.salesUnitInScope("A", "A1")).thenReturn(true);
        when(scope.customerInScope(anyString(), anyString())).thenReturn(false);
        when(scope.customerInScope("A, B", "C1")).thenReturn(true);
        when(scope.customerInScope("A", "C1")).thenReturn(true);
    }

    private String bearer(String user) {
        return "Bearer " + tokens.issue(user, "dev-" + user).accessToken();
    }

    // --- menu ---------------------------------------------------------------------------------

    @Test
    void menuDependsOnPermissions() throws Exception {
        mvc.perform(get("/api/v1/reports").header("Authorization", bearer("S1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(13))
                .andExpect(jsonPath("$[12].key").value("sales-ratio"));
        mvc.perform(get("/api/v1/reports").header("Authorization", bearer("F008")))
                .andExpect(jsonPath("$.length()").value(17))
                .andExpect(jsonPath("$[15].key").value("comparative-growth"))
                .andExpect(jsonPath("$[15].url").value("https://report.zyklenservices.info:8030/reports/comparative/report"))
                .andExpect(jsonPath("$[16].key").value("credit-limits"));
        mvc.perform(get("/api/v1/reports").header("Authorization", bearer("S027")))
                .andExpect(jsonPath("$.length()").value(14))
                .andExpect(jsonPath("$[13].key").value("credit-limits"));
        // A user without sales units would only get an error from it.
        mvc.perform(get("/api/v1/reports").header("Authorization", bearer("NOSBE")))
                .andExpect(jsonPath("$.length()").value(12));
        when(users.isActiveTerminalUser(any())).thenReturn(true);
        mvc.perform(get("/api/v1/me").header("Authorization", bearer("S027")))
                .andExpect(jsonPath("$.permissions[0]").value("credit-limit-editor"));
    }

    // --- sales ratio web report ---------------------------------------------------------------

    @Test
    void salesRatioPageIsHtmlForTheUsersUnits() throws Exception {
        String page = """
                <html><head></head><body>
                <script type="application/json" id="structure-data">{"Z9":{"name":"Other","path":["X"]},\
                "A1":{"name":"Mine","path":["X"]}}</script>
                <script type="application/json" id="sales-data">{"catalog":{"reps":["Z9","A1"],"format":"amount-ratio-sparse-v2",\
                "months":1},"records":[[0,0,0,0,0,1.2,0,0,5],[1,0,0,0,0,1.2,0,0,6]]}</script>
                <script type="application/json" id="payments-data">{"records":{"Z9":[1],"A1":[2]},"audit":{}}</script>
                <script type="application/json" id="source-audit">{"months":[]}</script>
                </body></html>""";
        when(salesRatioSource.page(anyString())).thenReturn(page);
        when(scope.salesUnitCodes("A, B")).thenReturn(Set.of("A", "B", "A1"));

        mvc.perform(get("/api/v1/reports/sales-ratio")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/reports/sales-ratio").header("Authorization", bearer("S1")))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Cache-Control", "no-store"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("Mine"),
                                org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Other")))));
        mvc.perform(get("/api/v1/reports/sales-ratio/products/Z9").header("Authorization", bearer("S1")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("sales_unit_not_allowed"));
        mvc.perform(get("/api/v1/reports/sales-ratio").header("Authorization", bearer("NOSBE")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("no_sales_units"));
    }

    // --- sales-unit scope ---------------------------------------------------------------------

    @Test
    void salesUnitMustBeInTheUsersHierarchy() throws Exception {
        mvc.perform(get("/api/v1/reports/customer-balances").param("salesUnit", "Z").param("from", "2026-12-01")
                        .param("to", "2026-12-15").header("Authorization", bearer("S1")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("sales_unit_not_allowed"));
        verifyNoInteractions(customers);

        mvc.perform(get("/api/v1/reports/customer-balances").param("salesUnit", "A1").param("from", "2026-12-01")
                        .param("to", "2026-12-15").header("Authorization", bearer("S1")))
                .andExpect(status().isOk());
        verify(customers).balances("A1", FROM, TO);
    }

    @Test
    void withoutASalesUnitTheWholeHierarchyIsUsed() throws Exception {
        mvc.perform(get("/api/v1/reports/order-status").header("Authorization", bearer("S1")))
                .andExpect(status().isOk());
        verify(customers).orderStatus("1000", "A,B");
    }

    /** FN_GET_SBE_HIERARCHY_FROM_LIST('') returns every sales unit: such users must never reach SQL. */
    @Test
    void userWithoutSalesUnitsIsRefused() throws Exception {
        mvc.perform(get("/api/v1/reports/order-status").header("Authorization", bearer("NOSBE")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("no_sales_units"));
        mvc.perform(get("/api/v1/customers/locations").header("Authorization", bearer("NOSBE")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/reports/sales-targets/monthly").param("year", "2026").param("month", "12")
                        .header("Authorization", bearer("NOSBE")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(customers, reports);
    }

    @Test
    void singleUnitReportNeedsAChoiceWhenUserHasSeveralRoots() throws Exception {
        mvc.perform(get("/api/v1/reports/sales-unit-turnover").param("from", "2026-12-01").param("to", "2026-12-15")
                        .header("Authorization", bearer("S1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("sales_unit_required"))
                .andExpect(jsonPath("$.salesUnits[1]").value("B"));

        mvc.perform(get("/api/v1/reports/sales-unit-turnover").param("from", "2026-12-01").param("to", "2026-12-15")
                        .header("Authorization", bearer("S2")))
                .andExpect(status().isOk());
        verify(reports).turnoverByCategory("A", FROM, TO);
    }

    @Test
    void periodIsValidated() throws Exception {
        mvc.perform(get("/api/v1/reports/customer-balances").param("from", "2026-12-15").param("to", "2026-12-01")
                        .header("Authorization", bearer("S1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_period"));
        mvc.perform(get("/api/v1/reports/customer-balances").param("from", "2025-01-01").param("to", "2026-12-01")
                        .header("Authorization", bearer("S1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("period_too_long"));
        mvc.perform(get("/api/v1/reports/sales-targets/monthly").param("year", "2026").param("month", "13")
                        .header("Authorization", bearer("S1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_month"));
    }

    @Test
    void turnoverIsGroupedPerSalesUnitWithTotals() throws Exception {
        when(reports.turnoverByCategory("A", FROM, TO)).thenReturn(List.of(
                new TurnoverRow("A", "Unit A", new BigDecimal("100"), new BigDecimal("50"), BigDecimal.ZERO,
                        BigDecimal.ZERO, new BigDecimal("30"), new BigDecimal("12.5"), new BigDecimal("11"), null),
                new TurnoverRow("A", "Unit A", BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("200"),
                        new BigDecimal("5"), new BigDecimal("30"), new BigDecimal("12.5"), new BigDecimal("11"), "Food"),
                new TurnoverRow("A1", "Unit A1", new BigDecimal("10"), BigDecimal.ZERO, new BigDecimal("40"),
                        BigDecimal.ONE, new BigDecimal("4"), new BigDecimal("10"), new BigDecimal("11"), "Drinks")));

        mvc.perform(get("/api/v1/reports/sales-unit-turnover").param("from", "2026-12-01").param("to", "2026-12-15")
                        .header("Authorization", bearer("S2")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.salesUnits.length()").value(2))
                .andExpect(jsonPath("$.salesUnits[0].cash").value(100))
                .andExpect(jsonPath("$.salesUnits[0].sales").value(200))
                .andExpect(jsonPath("$.salesUnits[0].categories.length()").value(1))
                .andExpect(jsonPath("$.salesUnits[0].categories[0].category").value("Food"))
                .andExpect(jsonPath("$.totals.cash").value(110))
                .andExpect(jsonPath("$.totals.sales").value(240))
                .andExpect(jsonPath("$.totals.profit").value(34))
                .andExpect(jsonPath("$.totals.profitPercent").value(11));
    }

    // --- customers ----------------------------------------------------------------------------

    @Test
    void customerReportsNeedTheCustomerInScope() throws Exception {
        mvc.perform(get("/api/v1/reports/customers/X9/transactions").param("from", "2026-12-01")
                        .param("to", "2026-12-15").header("Authorization", bearer("S1")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("customer_not_allowed"));
        mvc.perform(get("/api/v1/customers/X9/returnable-sales").param("item", "I1").param("quantity", "2")
                        .header("Authorization", bearer("S1")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/customers/X9/location").header("Authorization", bearer("S1")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(customers);
    }

    @Test
    void transactionsUseTheUsersHierarchyAndBoundFilters() throws Exception {
        mvc.perform(get("/api/v1/reports/customers/C1/transactions").param("from", "2026-12-01").param("to", "2026-12-15")
                        .param("item", " 50% ").param("type", "17", "19", "17")
                        .header("Authorization", bearer("S1")))
                .andExpect(status().isOk());
        verify(customers).transactions("1000", "A,B", "C1", FROM, TO, "50%", List.of(17, 19));
    }

    @Test
    void allCustomersTransactionsNeedAnItemOrAType() throws Exception {
        mvc.perform(get("/api/v1/reports/customer-transactions").param("from", "2026-12-01").param("to", "2026-12-15")
                        .header("Authorization", bearer("S1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("filter_required"));
        verifyNoInteractions(customers);

        mvc.perform(get("/api/v1/reports/customer-transactions").param("from", "2026-12-01").param("to", "2026-12-15")
                        .param("type", "17").header("Authorization", bearer("S1")))
                .andExpect(status().isOk());
        verify(customers).transactions("1000", "A,B", null, FROM, TO, null, List.of(17));

        mvc.perform(get("/api/v1/reports/customer-transactions").param("from", "2026-12-01").param("to", "2026-12-15")
                        .param("item", "I1").header("Authorization", bearer("S1")))
                .andExpect(status().isOk());
        verify(customers).transactions("1000", "A,B", null, FROM, TO, "I1", List.of());
    }

    @Test
    void accountShowsWhetherTheUserMayEditCreditLimits() throws Exception {
        CustomerAccount acc = new CustomerAccount("C1", "Shop", "A", "Unit A", BigDecimal.ZERO, BigDecimal.ONE,
                BigDecimal.TEN, new BigDecimal("9"), new BigDecimal("1000"), BigDecimal.ZERO, BigDecimal.ZERO);
        when(customers.accounts(eq("1000"), eq("C1"), any(), eq(FROM), eq(TO))).thenReturn(List.of(acc));

        mvc.perform(get("/api/v1/reports/customers/C1/account").param("from", "2026-12-01").param("to", "2026-12-15")
                        .header("Authorization", bearer("S2")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.canEditCreditLimit").value(false))
                .andExpect(jsonPath("$.accounts[0].creditLimit").value(1000));
        mvc.perform(get("/api/v1/reports/customers/C1/account").param("from", "2026-12-01").param("to", "2026-12-15")
                        .header("Authorization", bearer("S027")))
                .andExpect(jsonPath("$.canEditCreditLimit").value(true));
    }

    @Test
    void openOrdersPassTheSignedInUserToTheProcedure() throws Exception {
        mvc.perform(get("/api/v1/reports/customers/C7/open-orders").header("Authorization", bearer("S1")))
                .andExpect(status().isOk());
        verify(customers).openOrders("C7", "S1");
    }

    @Test
    void openOrdersAndDeliveriesShowOnlyTheUsersUnitsAndWarehouse() throws Exception {
        // The procedures treat an empty PARAM_MANAGER as "every unit"; the API filters their rows again.
        when(scope.salesUnitCodes("A, B")).thenReturn(Set.of("A", "B", "A1"));
        List<CustomerDocument> rows = List.of(doc("SOR1", "A1", "01"), doc("SOR2", "Z", "01"), doc("SOR3", "Z", "V1"),
                doc("SOR4", null, null));
        when(customers.openOrders("C7", "S1")).thenReturn(rows);
        when(customers.deliveries("C7", "RET1")).thenReturn(rows);

        mvc.perform(get("/api/v1/reports/customers/C7/open-orders").header("Authorization", bearer("S1")))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].trxNo").value("SOR1"));
        mvc.perform(get("/api/v1/reports/customers/C7/deliveries").header("Authorization", bearer("RET1")))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].trxNo").value("SOR3"));
        verify(scope, never()).salesUnitCodes("");
    }

    private static CustomerDocument doc(String trxNo, String salesUnit, String warehouse) {
        return new CustomerDocument(trxNo, TO, 3, 3, "Open", BigDecimal.TEN, warehouse, "W", salesUnit, "U", 1,
                null, null, null, false);
    }

    @Test
    void exchangeItemsAreForOrderApprovers() throws Exception {
        mvc.perform(get("/api/v1/reports/exchange-items").header("Authorization", bearer("S1")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/reports/exchange-items").header("Authorization", bearer("F008")))
                .andExpect(status().isOk());
        verify(customers).exchangeItems("A");
    }

    // --- documents ----------------------------------------------------------------------------

    static DocumentHeader header(String salesUnit, String warehouse) {
        return new DocumentHeader("SIN-1", TO, 17, 3, "C1", "Shop", salesUnit, "Unit", warehouse, "CASH", null,
                false, new BigDecimal("90"), "Main store");
    }

    @Test
    void documentIsShownWithTotalsWhenItsSalesUnitIsInScope() throws Exception {
        when(customers.documentHeader(DocumentKind.INVOICE, "SIN-1")).thenReturn(Optional.of(header("A1", "01")));
        when(customers.documentLines(DocumentKind.INVOICE, "SIN-1")).thenReturn(List.of(
                new DocumentLine(1, "I1", "Item", "123", "BR", "01", "PCS", BigDecimal.ONE, new BigDecimal("2"),
                        new BigDecimal("50"), "AZN", BigDecimal.TEN, BigDecimal.TEN, new BigDecimal("90"),
                        new BigDecimal("16.2"), true)));

        mvc.perform(get("/api/v1/reports/documents/SIN-1").header("Authorization", bearer("S1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("INVOICE"))
                .andExpect(jsonPath("$.header.warehouseName").value("Main store"))
                .andExpect(jsonPath("$.totals.gross").value(100))
                .andExpect(jsonPath("$.totals.net").value(90))
                .andExpect(jsonPath("$.totals.total").value(106.2));
    }

    @Test
    void documentOutsideScopeLooksMissing() throws Exception {
        when(customers.documentHeader(DocumentKind.INVOICE, "SIN-1")).thenReturn(Optional.of(header("Z", "99")));
        mvc.perform(get("/api/v1/reports/documents/SIN-1").header("Authorization", bearer("S1")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("document_not_found"));
        mvc.perform(get("/api/v1/reports/documents/ABC-1").header("Authorization", bearer("S1")))
                .andExpect(status().isNotFound());
        verify(customers, never()).documentLines(any(), any());
    }

    @Test
    void documentOfTheUsersWarehouseIsShownWithoutSalesUnits() throws Exception {
        when(customers.documentHeader(DocumentKind.DELIVERY, "DLV-1")).thenReturn(Optional.of(header("Z", "07")));
        mvc.perform(get("/api/v1/reports/documents/DLV-1").header("Authorization", bearer("RET1")))
                .andExpect(status().isOk());
    }

    // --- stock and prices ---------------------------------------------------------------------

    @Test
    void stockMovementOnlyForTheUsersWarehouses() throws Exception {
        mvc.perform(get("/api/v1/reports/stock-movement").param("item", "I1").param("warehouse", "02")
                        .param("from", "2026-12-01").param("to", "2026-12-15").header("Authorization", bearer("RET1")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("warehouse_not_allowed"));
        mvc.perform(get("/api/v1/reports/stock-movement").param("item", "I1").param("warehouse", "08")
                        .param("from", "2026-12-01").param("to", "2026-12-15").header("Authorization", bearer("RET1")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/reports/stock-movement").param("item", "I1")
                        .param("from", "2026-12-01").param("to", "2026-12-15").header("Authorization", bearer("RET1")))
                .andExpect(status().isOk());
        verify(reports).stockMovement("I1", "08", FROM, TO);
        verify(reports).stockMovement("I1", "V1", FROM, TO);
    }

    @Test
    void priceCheckUsesTheUsersPriceCode() throws Exception {
        when(priceChecks.check("4760001", "P05", new BigDecimal("2.50"), "RET1", "dev-RET1"))
                .thenReturn(new PriceCheckResult(false, "Qiymət fərqlidir"));
        mvc.perform(post("/api/v1/price-checks").header("Authorization", bearer("RET1"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"barcode\":\" 4760001 \",\"price\":2.50}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matches").value(false))
                .andExpect(jsonPath("$.message").value("Qiymət fərqlidir"));

        mvc.perform(post("/api/v1/price-checks").header("Authorization", bearer("S1"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"barcode\":\"4760001\",\"price\":2.50}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("no_price_code_configured"));
        mvc.perform(post("/api/v1/price-checks").header("Authorization", bearer("RET1"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"barcode\":\"\",\"price\":-1}"))
                .andExpect(status().isBadRequest());
    }
}
