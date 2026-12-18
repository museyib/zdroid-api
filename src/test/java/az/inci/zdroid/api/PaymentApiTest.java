package az.inci.zdroid.api;

import static org.mockito.ArgumentMatchers.any;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.common.IdempotencyStore;
import az.inci.zdroid.api.common.IdempotencyStore.StoredResponse;
import az.inci.zdroid.api.common.UserStagingLock;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentKind;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentRequest;
import az.inci.zdroid.api.payments.PaymentDtos.PaymentSummary;
import az.inci.zdroid.api.payments.PaymentRepository;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserParamsRepository;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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

/** Payment upload and history with the ERP mocked; same test setup as {@link SalesDocumentApiTest}. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class PaymentApiTest {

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
    PaymentRepository payments;

    @MockitoBean
    UserStagingLock lock;

    @MockitoSpyBean
    IdempotencyStore idempotency;

    final Map<String, StoredResponse> storedResponses = new HashMap<>();

    static final String INVOICE_PAYMENT = """
            {"kind":"INVOICE","customerCode":"C1","salesUnitCode":"S01","date":"2026-12-16",
             "currency":"AZN","exchangeRate":1,"exchangeRateCode":"STD",
             "invoices":[
               {"trxId":101,"trxNo":"INV-101","trxDate":"2026-11-30","trxTypeId":2,"openAmount":150.00,
                "currency":"AZN","exchangeRate":1,"exchangeRateCode":"STD","amount":100.00},
               {"trxId":102,"trxNo":"INV-102","trxDate":"2026-12-05","trxTypeId":2,"openAmount":40.50,
                "currency":"AZN","exchangeRate":1,"exchangeRateCode":"STD","amount":40.50}]}""";

    static final String DEPOSIT = """
            {"kind":"DEPOSIT","customerCode":"C1","salesUnitCode":"S01","date":"2026-12-16",
             "currency":"AZN","exchangeRate":1,"exchangeRateCode":"STD","amount":250.00}""";

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        when(params.findParamValues("U1")).thenReturn(Map.of(
                "PARAM_COMPANY", "1000", "PARAM_BRANCH", "B1", "PARAM_MANAGER", "S01", "PARAM_WHS", "V1"));
        when(scope.salesUnitInScope("S01", "S01")).thenReturn(true);
        when(scope.customerInScope("S01", "C1")).thenReturn(true);

        doAnswer(inv -> Optional.ofNullable(storedResponses.get(inv.getArgument(0) + "|" + inv.getArgument(1))))
                .when(idempotency).find(anyString(), anyString());
        doAnswer(inv -> {
            storedResponses.put(inv.getArgument(0) + "|" + inv.getArgument(1), new StoredResponse(
                    inv.getArgument(2), inv.getArgument(3), inv.getArgument(4), inv.getArgument(5)));
            return null;
        }).when(idempotency).save(anyString(), anyString(), anyString(), anyString(), anyInt(), anyString());
    }

    private String bearer() {
        return "Bearer " + tokens.issue("U1", "dev-1").accessToken();
    }

    private MockHttpServletRequestBuilder upload(String body, String key) {
        return post("/api/v1/payments")
                .header("Authorization", bearer())
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    @Test
    void invoicePaymentIsStagedAndTurnedIntoACashDocumentInOneTransaction() throws Exception {
        mvc.perform(upload(INVOICE_PAYMENT, "pay-00000001"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(jsonPath("$.kind").value("INVOICE"))
                .andExpect(jsonPath("$.amount").value(140.50))
                .andExpect(jsonPath("$.status").value("SUBMITTED"));

        InOrder order = inOrder(lock, payments, idempotency);
        order.verify(lock).lock("U1");
        ArgumentCaptor<PaymentRequest> staged = ArgumentCaptor.forClass(PaymentRequest.class);
        order.verify(payments).stageInvoicePayment(eq("U1"), eq("dev-1"), staged.capture());
        order.verify(payments).createCashDocuments("U1", PaymentKind.INVOICE);
        order.verify(idempotency).save(eq("U1"), eq("pay-00000001"), eq("payment"), anyString(), eq(201), anyString());
        verify(payments, never()).stageDeposit(any(), any(), any());
        verify(transactionManager).commit(any());

        assertEquals(2, staged.getValue().invoices().size());
        assertEquals(LocalDate.of(2026, 12, 16), staged.getValue().date());
    }

    @Test
    void depositUsesTheDirectPaymentStaging() throws Exception {
        mvc.perform(upload(DEPOSIT, "pay-00000002"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("DEPOSIT"))
                .andExpect(jsonPath("$.amount").value(250.00));

        verify(payments).stageDeposit(eq("U1"), eq("dev-1"), any(PaymentRequest.class));
        verify(payments).createCashDocuments("U1", PaymentKind.DEPOSIT);
        verify(payments, never()).stageInvoicePayment(any(), any(), any());
    }

    @Test
    void retryDoesNotRecordTheMoneyTwice() throws Exception {
        mvc.perform(upload(DEPOSIT, "pay-00000003")).andExpect(status().isCreated());
        mvc.perform(upload(DEPOSIT, "pay-00000003"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.amount").value(250.00));

        verify(payments, times(1)).stageDeposit(any(), any(), any());
        verify(payments, times(1)).createCashDocuments(any(), any());
    }

    @Test
    void sameKeyForADifferentKindOfUploadIsRejected() throws Exception {
        // A sales document and a payment share the key space; the operation name tells them apart.
        storedResponses.put("U1|pay-00000004", new StoredResponse("sales-document", "x", 201, "{}"));

        mvc.perform(upload(DEPOSIT, "pay-00000004"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("idempotency_key_reused"));
        verify(payments, never()).stageDeposit(any(), any(), any());
    }

    @Test
    void erpBusinessErrorIsShownAndNothingIsKept() throws Exception {
        doThrow(new UncategorizedSQLException("create", "EXEC ...",
                new SQLException("Kassa bağlıdır", "S0001", 50001)))
                .when(payments).createCashDocuments(any(), any());

        mvc.perform(upload(DEPOSIT, "pay-00000005"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("erp_rejected"))
                .andExpect(jsonPath("$.detail").value("Kassa bağlıdır"));

        verify(transactionManager).rollback(any());
        verify(idempotency, never()).save(any(), any(), any(), any(), anyInt(), any());
    }

    @Test
    void customerOutsideScopeIsForbidden() throws Exception {
        when(scope.customerInScope("S01", "C1")).thenReturn(false);

        mvc.perform(upload(DEPOSIT, "pay-00000006"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("customer_not_allowed"));
        verify(payments, never()).stageDeposit(any(), any(), any());
    }

    @Test
    void shapeRulesPerKind() throws Exception {
        mvc.perform(upload(DEPOSIT.replace(",\"amount\":250.00", ""), "pay-00000007"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("amount_required"));
        mvc.perform(upload(INVOICE_PAYMENT.replace("\"currency\":\"AZN\",\"exchangeRate\":1,\"exchangeRateCode\":\"STD\",\n",
                        "\"currency\":\"AZN\",\"exchangeRate\":1,\"exchangeRateCode\":\"STD\",\"amount\":5,\n"), "pay-00000008"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("amount_not_allowed"));
        mvc.perform(upload(INVOICE_PAYMENT.replace("\"trxId\":102", "\"trxId\":101"), "pay-00000009"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("duplicate_invoice"));
        mvc.perform(upload(DEPOSIT.replace("250.00", "-5"), "pay-00000010"))
                .andExpect(status().isBadRequest());

        // Shape errors are found before any lock or database work.
        verify(lock, never()).lock(any());
        verify(transactionManager, never()).getTransaction(any());
    }

    @Test
    void summaryShowsOnlyTheCallersOwnPayments() throws Exception {
        when(payments.findSummary("U1", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 16))).thenReturn(List.of(
                new PaymentSummary("C1", "Customer One", PaymentKind.INVOICE, new BigDecimal("140.50"), "AZN")));

        mvc.perform(get("/api/v1/payments/summary?from=2026-12-01&to=2026-12-16").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].customerName").value("Customer One"))
                .andExpect(jsonPath("$[0].kind").value("INVOICE"))
                .andExpect(jsonPath("$[0].amount").value(140.50));
    }

    @Test
    void historyDateRangeIsChecked() throws Exception {
        mvc.perform(get("/api/v1/payments/summary?from=2026-12-16&to=2026-12-01").header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_date_range"));
        mvc.perform(get("/api/v1/payments?from=2024-01-01&to=2026-12-01&customer=C1&currency=AZN")
                        .header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("date_range_too_long"));
    }

    private static void assertEquals(Object expected, Object actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }
}
