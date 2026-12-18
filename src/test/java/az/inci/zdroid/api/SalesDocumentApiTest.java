package az.inci.zdroid.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.common.IdempotencyStore;
import az.inci.zdroid.api.common.IdempotencyStore.StoredResponse;
import az.inci.zdroid.api.common.UserStagingLock;
import az.inci.zdroid.api.sales.PricingRepository;
import az.inci.zdroid.api.sales.PricingRepository.ItemPrice;
import az.inci.zdroid.api.sales.SalesDocumentDtos.SalesDocumentRequest;
import az.inci.zdroid.api.sales.SalesDocumentRepository;
import az.inci.zdroid.api.sales.SalesDocumentType;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserParamsRepository;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * Sales document upload with the ERP mocked. The transaction manager is a mock too, which lets the
 * tests check that ERP failures roll back and successes commit. The idempotency store runs its
 * real logic over an in-memory map instead of the ZDROID table.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class SalesDocumentApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenService tokens;

    @MockitoBean
    PlatformTransactionManager transactionManager;

    @MockitoBean
    UserParamsRepository params;

    @MockitoBean
    ScopeRepository scope;

    @MockitoBean
    SalesDocumentRepository sales;

    @MockitoBean
    UserStagingLock lock;

    @MockitoBean
    PricingRepository pricing;

    @MockitoSpyBean
    IdempotencyStore idempotency;

    final Map<String, StoredResponse> storedResponses = new HashMap<>();

    static final String SALE = """
            {"type":"SALE","documentNo":"DEV1-20261216101500","date":"2026-12-16T10:15:00",
             "customerCode":"C1","salesUnitCode":"S01","warehouseCode":"V1","note":"",
             "payMethod":"CSH","taxCode":"V18",
             "lines":[{"itemCode":"INV1","quantity":2,"price":2.50,"discount":5,"unitCost":1.80},
                      {"itemCode":"INV2","quantity":1,"price":9.99,"discount":0}]}""";

    @BeforeEach
    void setUp() {
        // Without a status Spring would skip commit/rollback, and the tests could not observe them.
        when(transactionManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        when(params.findParamValues("U1")).thenReturn(Map.of(
                "PARAM_COMPANY", "1000", "PARAM_BRANCH", "B1", "PARAM_MANAGER", "S01",
                "PARAM_WHS", "V1", "PARAM_OWHS", "01"));
        when(scope.salesUnitInScope("S01", "S01")).thenReturn(true);
        when(scope.customerInScope("S01", "C1")).thenReturn(true);
        when(scope.warehouseActive(anyString())).thenReturn(true);
        when(scope.existingItemCodes(anyCollection())).thenReturn(Set.of("INV1", "INV2"));
        // Customer C1 buys at P01: INV1 2.50 with up to 10% discount, INV2 9.99 with none.
        when(pricing.customerPriceCode("C1")).thenReturn(Optional.of("P01"));
        when(pricing.findPrices(any(), eq("P01"))).thenReturn(Map.of(
                "INV1", new ItemPrice("INV1", new BigDecimal("2.50"), new BigDecimal("10"), new BigDecimal("1.80")),
                "INV2", new ItemPrice("INV2", new BigDecimal("9.99"), null, new BigDecimal("7.00"))));

        // The real replay()/requireValidKey() logic over an in-memory table.
        doAnswer(inv -> Optional.ofNullable(storedResponses.get(inv.getArgument(0) + "|" + inv.getArgument(1))))
                .when(idempotency).find(anyString(), anyString());
        doAnswer(inv -> {
            storedResponses.put(inv.getArgument(0) + "|" + inv.getArgument(1), new StoredResponse(
                    inv.getArgument(2), inv.getArgument(3), inv.getArgument(4), inv.getArgument(5)));
            return null;
        }).when(idempotency).save(anyString(), anyString(), anyString(), anyString(), anyInt(), anyString());
    }

    private MockHttpServletRequestBuilder upload(String body, String key) {
        MockHttpServletRequestBuilder req = post("/api/v1/sales-documents")
                .header("Authorization", "Bearer " + tokens.issue("U1", "dev-1").accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        return key == null ? req : req.header("Idempotency-Key", key);
    }

    @Test
    void submitsStagesAndCreatesTheDocumentInOneTransaction() throws Exception {
        mvc.perform(upload(SALE, "key-00000001"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(jsonPath("$.documentNo").value("DEV1-20261216101500"))
                .andExpect(jsonPath("$.type").value("SALE"))
                .andExpect(jsonPath("$.status").value("SUBMITTED"));

        InOrder order = inOrder(lock, sales, idempotency);
        order.verify(lock).lock("U1");
        // Company and branch from the user's ERP settings, terminal from the token.
        order.verify(sales).stage(eq("U1"), eq("1000"), eq("B1"), eq("dev-1"), any(SalesDocumentRequest.class),
                eq(SalesDocumentType.SALE), eq(Map.of("INV1", new BigDecimal("1.80"), "INV2", new BigDecimal("7.00"))));
        order.verify(sales).createDocument("U1", SalesDocumentType.SALE);
        order.verify(idempotency).save(eq("U1"), eq("key-00000001"), eq("sales-document"), anyString(), eq(201), anyString());
        verify(transactionManager).commit(any());
        verify(transactionManager, never()).rollback(any());
    }

    @Test
    void retryWithSameKeyReturnsTheOriginalAnswerWithoutASecondDocument() throws Exception {
        mvc.perform(upload(SALE, "key-00000002")).andExpect(status().isCreated());

        mvc.perform(upload(SALE, "key-00000002"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.documentNo").value("DEV1-20261216101500"));

        verify(sales, times(1)).createDocument(any(), any());
    }

    @Test
    void sameKeyWithDifferentBodyIsRejected() throws Exception {
        mvc.perform(upload(SALE, "key-00000003")).andExpect(status().isCreated());

        mvc.perform(upload(SALE.replace("\"quantity\":2", "\"quantity\":3"), "key-00000003"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("idempotency_key_reused"));

        verify(sales, times(1)).createDocument(any(), any());
    }

    @Test
    void erpBusinessErrorIsShownToTheUserAndRolledBack() throws Exception {
        doThrow(new UncategorizedSQLException("create", "EXEC ...",
                new SQLException("Kredit limiti aşılıb", "S0001", 50000)))
                .when(sales).createDocument(any(), any());

        mvc.perform(upload(SALE, "key-00000004"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("erp_rejected"))
                .andExpect(jsonPath("$.detail").value("Kredit limiti aşılıb"));

        verify(transactionManager).rollback(any());
        verify(idempotency, never()).save(any(), any(), any(), any(), anyInt(), any());
    }

    @Test
    void otherDatabaseErrorsAreNotLeaked() throws Exception {
        doThrow(new UncategorizedSQLException("stage", "INSERT INTO TERMINAL_REQ ...",
                new SQLException("Invalid column name 'X'", "S0001", 207)))
                .when(sales).stage(any(), any(), any(), any(), any(), any(), any());

        mvc.perform(upload(SALE, "key-00000005"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("database_error"))
                .andExpect(jsonPath("$.detail").value("A database error occurred."));

        verify(transactionManager).rollback(any());
    }

    @Test
    void customerOutsideTheUsersSalesUnitsIsForbidden() throws Exception {
        when(scope.customerInScope("S01", "C1")).thenReturn(false);

        mvc.perform(upload(SALE, "key-00000006"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("customer_not_allowed"));

        verify(sales, never()).stage(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void vanSaleMustUseTheUsersOwnWarehouse() throws Exception {
        mvc.perform(upload(SALE.replace("\"warehouseCode\":\"V1\"", "\"warehouseCode\":\"01\""), "key-00000007"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("warehouse_not_allowed"));
    }

    @Test
    void orderMayUseAnyActiveWarehouse() throws Exception {
        String order = SALE.replace("\"type\":\"SALE\"", "\"type\":\"ORDER\"")
                .replace("\"warehouseCode\":\"V1\"", "\"warehouseCode\":\"01\"");

        mvc.perform(upload(order, "key-00000008")).andExpect(status().isCreated());

        verify(sales).createDocument("U1", SalesDocumentType.ORDER);
    }

    @Test
    void unknownItemsAreListed() throws Exception {
        when(scope.existingItemCodes(anyCollection())).thenReturn(Set.of("inv1"));

        mvc.perform(upload(SALE, "key-00000009"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("unknown_items"))
                .andExpect(jsonPath("$.items[0]").value("INV2"));
    }

    // --- server-side discount check ------------------------------------------------------------

    @Test
    void discountAboveThePriceListMaximumNeedsApproval() throws Exception {
        mvc.perform(upload(SALE.replace("\"discount\":5", "\"discount\":12"), "key-00000020"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("SALE_OVER_DISCOUNT"))
                .andExpect(jsonPath("$.overDiscountItems[0]").value("INV1"))
                .andExpect(jsonPath("$.overDiscountItems.length()").value(1));

        verify(sales).stage(any(), any(), any(), any(), any(), eq(SalesDocumentType.SALE_OVER_DISCOUNT), any());
        verify(sales).createDocument("U1", SalesDocumentType.SALE_OVER_DISCOUNT);
    }

    @Test
    void loweredPriceWithoutDiscountIsCaughtToo() throws Exception {
        // 9.00 for an item listed at 9.99 with no discount allowed.
        mvc.perform(upload(SALE.replace("\"price\":9.99", "\"price\":9.00"), "key-00000021"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("SALE_OVER_DISCOUNT"))
                .andExpect(jsonPath("$.overDiscountItems[0]").value("INV2"));
    }

    @Test
    void deviceCannotChooseTheTypeOfAVanSale() throws Exception {
        // Sent as needing approval, but within the limits: created as a normal sale.
        mvc.perform(upload(SALE.replace("\"type\":\"SALE\"", "\"type\":\"SALE_OVER_DISCOUNT\""), "key-00000022"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("SALE"))
                .andExpect(jsonPath("$.overDiscountItems.length()").value(0));

        verify(sales).createDocument("U1", SalesDocumentType.SALE);
    }

    @Test
    void itemWithoutAListPriceForTheCustomerNeedsApproval() throws Exception {
        when(pricing.findPrices(any(), eq("P01"))).thenReturn(Map.of(
                "INV1", new ItemPrice("INV1", new BigDecimal("2.50"), new BigDecimal("10"), new BigDecimal("1.80")),
                "INV2", new ItemPrice("INV2", null, null, null)));

        mvc.perform(upload(SALE, "key-00000023"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("SALE_OVER_DISCOUNT"))
                .andExpect(jsonPath("$.overDiscountItems[0]").value("INV2"));
        // No M01 price: unit cost 0, as on the legacy device.
        verify(sales).stage(any(), any(), any(), any(), any(), any(),
                eq(Map.of("INV1", new BigDecimal("1.80"))));
    }

    @Test
    void ordersAreNotReclassified() throws Exception {
        String order = SALE.replace("\"type\":\"SALE\"", "\"type\":\"ORDER\"")
                .replace("\"warehouseCode\":\"V1\"", "\"warehouseCode\":\"01\"")
                .replace("\"discount\":5", "\"discount\":50");

        mvc.perform(upload(order, "key-00000024"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("ORDER"));
        verify(sales).createDocument("U1", SalesDocumentType.ORDER);
    }

    @Test
    void idempotencyKeyIsRequiredAndChecked() throws Exception {
        mvc.perform(upload(SALE, null)).andExpect(status().isBadRequest());
        mvc.perform(upload(SALE, "short"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_idempotency_key"));

        verify(lock, never()).lock(any());
    }

    @Test
    void invalidDocumentsAreRejectedBeforeTouchingTheErp() throws Exception {
        mvc.perform(upload(SALE.replace("\"discount\":5", "\"discount\":150"), "key-00000010"))
                .andExpect(status().isBadRequest());
        mvc.perform(upload(SALE.replaceAll("(?s)\"lines\":\\[.*]", "\"lines\":[]"), "key-00000011"))
                .andExpect(status().isBadRequest());
        mvc.perform(upload(SALE.replace("\"quantity\":2", "\"quantity\":0"), "key-00000012"))
                .andExpect(status().isBadRequest());

        verify(lock, never()).lock(any());
    }
}
