package az.inci.zdroid.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.common.UserStagingLock;
import az.inci.zdroid.api.customers.CustomerAccountRepository;
import az.inci.zdroid.api.documents.DocumentLockRepository;
import az.inci.zdroid.api.documents.DocumentLockRepository.LockRow;
import az.inci.zdroid.api.invoices.EInvoiceRequestRepository;
import az.inci.zdroid.api.invoices.EInvoiceRequestRepository.CopyResult;
import az.inci.zdroid.api.invoices.EInvoiceRequestRepository.Invoice;
import az.inci.zdroid.api.labels.LabelPrintRepository;
import az.inci.zdroid.api.orders.SaleOrderRepository;
import az.inci.zdroid.api.orders.SaleOrderRepository.OrderForCancel;
import az.inci.zdroid.api.user.ScopeRepository;
import az.inci.zdroid.api.user.UserParamsRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * Milestone 10 writes with the ERP mocked. S1: sales units A, B, branch manager, warehouse V1. S2:
 * unit A, not a branch manager. W1: no sales units, warehouse 05. S027: credit-limit editor, no units.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class WriteActionsApiTest {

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
    UserStagingLock stagingLock;

    @MockitoBean
    CustomerAccountRepository accounts;

    @MockitoBean
    SaleOrderRepository orders;

    @MockitoBean
    DocumentLockRepository lockRows;

    @MockitoBean
    EInvoiceRequestRepository eInvoices;

    @MockitoBean
    LabelPrintRepository labels;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        when(params.findParamValues("S1")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_MANAGER", "A,B",
                "PARAM_BRANCH_MANAGER", "1", "PARAM_WHS", "V1"));
        when(params.findParamValues("S2")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_MANAGER", "A"));
        when(params.findParamValues("W1")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_WHS", "05"));
        when(params.findParamValues("S027")).thenReturn(Map.of("PARAM_COMPANY", "1000"));
        when(scope.customerInScope(anyString(), anyString())).thenReturn(false);
        when(scope.customerInScope(anyString(), eq("C1"))).thenReturn(true);
        when(scope.salesUnitInScope(anyString(), anyString())).thenReturn(false);
        when(scope.salesUnitInScope("A,B", "A")).thenReturn(true);
        when(scope.salesUnitInScope("A", "A")).thenReturn(true);
        when(accounts.accountExists("C1", "A")).thenReturn(true);
        when(accounts.accountExists("C9", "A")).thenReturn(true);
        when(orders.formId()).thenReturn("3000");
    }

    private String bearer(String user) {
        return "Bearer " + tokens.issue(user, "dev-" + user).accessToken();
    }

    private void lockedBy(String trxNo, String user) {
        when(lockRows.findLocks(eq(trxNo), anyBoolean()))
                .thenReturn(List.of(new LockRow(user, user, LocalDateTime.of(2026, 12, 16, 9, 0))));
    }

    // --- location -----------------------------------------------------------------------------

    @Test
    void locationForOwnCustomerRestoresCreditLimit() throws Exception {
        mvc.perform(put("/api/v1/customers/C1/location").header("Authorization", bearer("S2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":40.4093,\"longitude\":49.8671}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.latitude").value(40.4093));
        verify(accounts).saveLocation("C1", new BigDecimal("40.4093"), new BigDecimal("49.8671"), "S2");
    }

    @Test
    void aPhonesReadingIsTakenWithItsManyDecimalsAndKeptToSeven() throws Exception {
        mvc.perform(put("/api/v1/customers/C1/location").header("Authorization", bearer("S2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":40.40931234567891,\"longitude\":49.86710000000004}"))
                .andExpect(status().isOk());
        verify(accounts).saveLocation("C1", new BigDecimal("40.4093123"), new BigDecimal("49.8671"), "S2");
    }

    @Test
    void locationIsRefusedForOtherCustomersAndBadCoordinates() throws Exception {
        mvc.perform(put("/api/v1/customers/X9/location").header("Authorization", bearer("S2"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"latitude\":40.1,\"longitude\":49.8}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("customer_not_allowed"));
        mvc.perform(put("/api/v1/customers/C1/location").header("Authorization", bearer("W1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"latitude\":40.1,\"longitude\":49.8}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("no_sales_units"));
        mvc.perform(put("/api/v1/customers/C1/location").header("Authorization", bearer("S2"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"latitude\":0,\"longitude\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_location"));
        mvc.perform(put("/api/v1/customers/C1/location").header("Authorization", bearer("S2"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"latitude\":91,\"longitude\":49.8}"))
                .andExpect(status().isBadRequest());
        verify(accounts, never()).saveLocation(any(), any(), any(), any());
    }

    // --- credit limit and targets -------------------------------------------------------------

    @Test
    void creditLimitOnlyForEditorsCompanyWide() throws Exception {
        mvc.perform(put("/api/v1/customers/C1/accounts/A/credit-limit").header("Authorization", bearer("S1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":500}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not_credit_limit_editor"));
        mvc.perform(put("/api/v1/customers/C9/accounts/A/credit-limit").header("Authorization", bearer("S027"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":500}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.value").value(500));
        verify(accounts).updateCreditLimit("C9", "A", new BigDecimal("500"), "S027", "dev-S027");
        mvc.perform(put("/api/v1/customers/C9/accounts/Z/credit-limit").header("Authorization", bearer("S027"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":500}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("account_not_found"));
        mvc.perform(put("/api/v1/customers/C9/accounts/A/credit-limit").header("Authorization", bearer("S027"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":-1}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void targetsOnlyForBranchManagersOwnCustomerAndUnit() throws Exception {
        mvc.perform(put("/api/v1/customers/C1/accounts/A/sale-target").header("Authorization", bearer("S2"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1000}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not_branch_manager"));
        mvc.perform(put("/api/v1/customers/C9/accounts/A/sale-target").header("Authorization", bearer("S1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1000}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("customer_not_allowed"));
        mvc.perform(put("/api/v1/customers/C1/accounts/Z/payment-target").header("Authorization", bearer("S1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1000}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("sales_unit_not_allowed"));

        mvc.perform(put("/api/v1/customers/C1/accounts/A/sale-target").header("Authorization", bearer("S1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1000}"))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/customers/C1/accounts/A/payment-target").header("Authorization", bearer("S1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":800.50}"))
                .andExpect(status().isOk());
        verify(accounts).updateSaleTarget("C1", "A", new BigDecimal("1000"));
        verify(accounts).updatePaymentTarget("C1", "A", new BigDecimal("800.50"));
    }

    // --- refused orders -----------------------------------------------------------------------

    @Test
    void refusedOrderIsCancelledByItsOwnerWithTheLock() throws Exception {
        when(orders.findForCancel("SOR-1")).thenReturn(Optional.of(new OrderForCancel("SOR-1", "A", "01", 3, "C")));
        mvc.perform(post("/api/v1/refused-orders/SOR-1/cancel").header("Authorization", bearer("S1")))
                .andExpect(status().isConflict());
        lockedBy("SOR-1", "S1");
        mvc.perform(post("/api/v1/refused-orders/SOR-1/cancel").header("Authorization", bearer("S1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        verify(orders).cancel("1000", "SOR-1", "S1", "dev-S1");
    }

    @Test
    void refusedOrderCancelChecksScopeAndPickStatus() throws Exception {
        when(orders.findForCancel("SOR-2")).thenReturn(Optional.of(new OrderForCancel("SOR-2", "Z", "09", 3, "C")));
        mvc.perform(post("/api/v1/refused-orders/SOR-2/lock").header("Authorization", bearer("S1")))
                .andExpect(status().isNotFound());

        when(orders.findForCancel("SOR-3")).thenReturn(Optional.of(new OrderForCancel("SOR-3", "A", "01", 3, "P")));
        lockedBy("SOR-3", "S1");
        mvc.perform(post("/api/v1/refused-orders/SOR-3/cancel").header("Authorization", bearer("S1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order_not_refused"));

        when(orders.findForCancel("SOR-4")).thenReturn(Optional.of(new OrderForCancel("SOR-4", "A", "01", 5, "C")));
        lockedBy("SOR-4", "S1");
        mvc.perform(post("/api/v1/refused-orders/SOR-4/cancel").header("Authorization", bearer("S1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("order_closed"));

        // A warehouse user sees orders of their warehouse, as SP_BP_OPEN_DOCS does.
        when(orders.findForCancel("SOR-5")).thenReturn(Optional.of(new OrderForCancel("SOR-5", "Z", "05", 1, "C")));
        lockedBy("SOR-5", "W1");
        mvc.perform(post("/api/v1/refused-orders/SOR-5/cancel").header("Authorization", bearer("W1")))
                .andExpect(status().isOk());
        verify(orders, never()).cancel(any(), eq("SOR-3"), any(), any());
        verify(orders, never()).cancel(any(), eq("SOR-4"), any(), any());
    }

    // --- e-invoice ----------------------------------------------------------------------------

    @Test
    void eInvoiceRequestForEligibleInvoice() throws Exception {
        when(eInvoices.findInvoice("SIN-1")).thenReturn(Optional.of(new Invoice("SIN-1", "C1", "BANK", false, 3)));
        when(eInvoices.copy("SIN-1", "S2", "dev-S2")).thenReturn(new CopyResult("VHF-7", true, true, null));
        mvc.perform(post("/api/v1/invoices/SIN-1/e-invoice-request").header("Authorization", bearer("S2")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requestNo").value("VHF-7"))
                .andExpect(jsonPath("$.created").value(true));
    }

    @Test
    void eInvoiceRequestRefusals() throws Exception {
        when(eInvoices.findInvoice("SIN-2")).thenReturn(Optional.of(new Invoice("SIN-2", "X9", "BANK", false, 3)));
        mvc.perform(post("/api/v1/invoices/SIN-2/e-invoice-request").header("Authorization", bearer("S2")))
                .andExpect(status().isNotFound());
        when(eInvoices.findInvoice("SIN-3")).thenReturn(Optional.of(new Invoice("SIN-3", "C1", "CASH", false, 3)));
        mvc.perform(post("/api/v1/invoices/SIN-3/e-invoice-request").header("Authorization", bearer("S2")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not_eligible"));
        when(eInvoices.findInvoice("SIN-4")).thenReturn(Optional.of(new Invoice("SIN-4", "C1", "BANK", false, 3)));
        when(eInvoices.copy("SIN-4", "S2", "dev-S2")).thenReturn(new CopyResult(null, false, true, null));
        mvc.perform(post("/api/v1/invoices/SIN-4/e-invoice-request").header("Authorization", bearer("S2")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("erp_rejected"));
        verify(eInvoices, never()).copy(eq("SIN-2"), any(), any());
        verify(eInvoices, never()).copy(eq("SIN-3"), any(), any());
    }

    // --- labels -------------------------------------------------------------------------------

    @Test
    void labelListIsReplacedAndUnknownBarcodesReported() throws Exception {
        when(labels.add(eq("S2"), anyString(), anyInt())).thenReturn(true);
        when(labels.add("S2", "999", 1)).thenReturn(false);
        mvc.perform(put("/api/v1/label-print-list").header("Authorization", bearer("S2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"barcode\":\"476\",\"quantity\":2},{\"barcode\":\"999\",\"quantity\":1},"
                                + "{\"barcode\":\"476 \",\"quantity\":3}]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(1))
                .andExpect(jsonPath("$.unknownBarcodes[0]").value("999"));
        verify(labels).clear("S2");
        verify(labels).add("S2", "476", 5);
        verify(stagingLock).lockResource("zdroid:labels:S2");

        mvc.perform(put("/api/v1/label-print-list").header("Authorization", bearer("S2"))
                        .contentType(MediaType.APPLICATION_JSON).content("[{\"barcode\":\"\",\"quantity\":0}]"))
                .andExpect(status().isBadRequest());
    }
}
