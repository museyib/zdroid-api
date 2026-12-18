package az.inci.zdroid.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.BmsUserRepository;
import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.documents.DocumentLockRepository;
import az.inci.zdroid.api.documents.DocumentLockRepository.LockRow;
import az.inci.zdroid.api.orders.SaleOrderRepository;
import az.inci.zdroid.api.orders.SaleOrderRepository.OrderHeader;
import az.inci.zdroid.api.requests.SaleRequestRepository;
import az.inci.zdroid.api.requests.SaleRequestRepository.RequestHeader;
import az.inci.zdroid.api.sales.PricingRepository;
import az.inci.zdroid.api.sales.PricingRepository.ItemPrice;
import az.inci.zdroid.api.user.UserParamsRepository;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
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
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * Document locks, sale order approval and sale requests with the ERP mocked. F008 is an order
 * approver by default (application.yml); U1 is a sales rep; M1 is a branch manager.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class DocumentWorkflowApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenService tokens;

    @MockitoBean
    PlatformTransactionManager transactionManager;

    @MockitoBean
    UserParamsRepository params;

    @MockitoBean
    BmsUserRepository users;

    @MockitoBean
    DocumentLockRepository lockRows;

    @MockitoBean
    SaleOrderRepository orders;

    @MockitoBean
    SaleRequestRepository requests;

    @MockitoBean
    PricingRepository pricing;

    static final LocalDateTime LOCKED_AT = LocalDateTime.of(2026, 12, 16, 9, 30);

    static OrderHeader order(int recStatus) {
        return new OrderHeader("SOR-1", LocalDate.of(2026, 12, 15), "Customer", "S01", "Sales 1", "01",
                new BigDecimal("150.00"), "", recStatus, true);
    }

    static RequestHeader request(int recStatus) {
        return new RequestHeader("SRQ-1", LocalDate.of(2026, 12, 15), "C1", "Customer", "S01", "V1",
                new BigDecimal("80.00"), recStatus, "VP4");
    }

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        when(params.findParamValues("F008")).thenReturn(Map.of("PARAM_COMPANY", "1000"));
        when(params.findParamValues("U1")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_MANAGER", "S01",
                "PARAM_WHS", "V1"));
        when(params.findParamValues("M1")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_MANAGER", "S01",
                "PARAM_WHS", "V1", "PARAM_BRANCH_MANAGER", "1"));
        when(orders.findHeader("SOR-1")).thenReturn(Optional.of(order(2)));
        when(orders.findLineItem("SOR-1", 7L)).thenReturn(Optional.of("INV1"));
        when(orders.countLines("SOR-1")).thenReturn(2);
        when(orders.formId()).thenReturn("3001");
        when(orders.approve(any(), any(), any())).thenReturn(1);
        when(requests.findVisible(eq("SRQ-1"), eq("V1"), eq("S01"))).thenReturn(Optional.of(request(3)));
        when(requests.findOpenLineItem("SRQ-1", 9L)).thenReturn(Optional.of("INV2"));
        when(requests.countOpenLines("SRQ-1")).thenReturn(3);
        when(requests.cancel(any(), any(), any())).thenReturn(1);
    }

    private String bearer(String user) {
        return "Bearer " + tokens.issue(user, "dev-" + user).accessToken();
    }

    private void lockedBy(String trxNo, String user) {
        when(lockRows.findLocks(eq(trxNo), anyBoolean())).thenReturn(List.of(new LockRow(user, user + " name", LOCKED_AT)));
    }

    // --- locks -------------------------------------------------------------------------------

    @Test
    void lockingAnUnlockedOrderWritesOneRowWithTheServersFormId() throws Exception {
        when(lockRows.findLocks(eq("SOR-1"), anyBoolean()))
                .thenReturn(List.of())                                              // check under UPDLOCK
                .thenReturn(List.of(new LockRow("F008", "Approver", LOCKED_AT))); // re-read after insert

        mvc.perform(post("/api/v1/sale-orders/SOR-1/lock").header("Authorization", bearer("F008")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.locked").value(true))
                .andExpect(jsonPath("$.mine").value(true));

        verify(lockRows).findLocks("SOR-1", true);
        verify(lockRows).insert("SOR-1", "3001", "F008");
    }

    @Test
    void relockingMyOwnDocumentAddsNoRow() throws Exception {
        lockedBy("SOR-1", "F008");

        mvc.perform(post("/api/v1/sale-orders/SOR-1/lock").header("Authorization", bearer("F008")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mine").value(true));
        verify(lockRows, never()).insert(any(), any(), any());
    }

    @Test
    void documentOpenBySomeoneElseCannotBeLocked() throws Exception {
        lockedBy("SOR-1", "M001");

        mvc.perform(post("/api/v1/sale-orders/SOR-1/lock").header("Authorization", bearer("F008")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("document_locked"))
                .andExpect(jsonPath("$.lockedBy").value("M001"))
                .andExpect(jsonPath("$.lockedAt").value("2026-12-16T09:30"));
        verify(lockRows, never()).insert(any(), any(), any());
    }

    // --- sale order approval ---------------------------------------------------------------

    @Test
    void onlyOrderApproversSeeOrApproveOrders() throws Exception {
        mvc.perform(get("/api/v1/sale-orders/awaiting-approval").header("Authorization", bearer("U1")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not_order_approver"));
        mvc.perform(post("/api/v1/sale-orders/SOR-1/approve").header("Authorization", bearer("U1")))
                .andExpect(status().isForbidden());
        verify(orders, never()).approve(any(), any(), any());
    }

    @Test
    void approvingNeedsTheLock() throws Exception {
        when(lockRows.findLocks(eq("SOR-1"), anyBoolean())).thenReturn(List.of());
        mvc.perform(post("/api/v1/sale-orders/SOR-1/approve").header("Authorization", bearer("F008")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("lock_required"));

        lockedBy("SOR-1", "M001");
        mvc.perform(post("/api/v1/sale-orders/SOR-1/approve").header("Authorization", bearer("F008")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("document_locked"));
        verify(orders, never()).approve(any(), any(), any());
    }

    @Test
    void approveWithTheLockCommits() throws Exception {
        lockedBy("SOR-1", "F008");

        mvc.perform(post("/api/v1/sale-orders/SOR-1/approve").header("Authorization", bearer("F008")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        verify(orders).approve("SOR-1", "F008", "dev-F008");
        verify(transactionManager, atLeastOnce()).commit(any());
        verify(transactionManager, never()).rollback(any());
    }

    @Test
    void anOrderNoLongerAwaitingApprovalCannotBeChanged() throws Exception {
        lockedBy("SOR-1", "F008");
        when(orders.findHeader("SOR-1")).thenReturn(Optional.of(order(3)));

        mvc.perform(post("/api/v1/sale-orders/SOR-1/cancel").header("Authorization", bearer("F008")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not_awaiting_approval"));
        verify(orders, never()).cancel(any(), any(), any(), any());
    }

    @Test
    void cancelUsesTheUsersCompany() throws Exception {
        lockedBy("SOR-1", "F008");

        mvc.perform(post("/api/v1/sale-orders/SOR-1/cancel").header("Authorization", bearer("F008")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        verify(orders).cancel("1000", "SOR-1", "F008", "dev-F008");
    }

    @Test
    void lineChangeUsesTheItemStoredOnTheLineAndShowsErpErrors() throws Exception {
        lockedBy("SOR-1", "F008");
        doThrow(new UncategorizedSQLException("upd", "EXEC ...", new SQLException("Endirim çox yüksəkdir", "S0001", 50000)))
                .when(orders).updateLine(any(), any(), any(), any(), anyLong(), any(), any());

        mvc.perform(put("/api/v1/sale-orders/SOR-1/lines/7").header("Authorization", bearer("F008"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":3,\"discount\":12.5}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("erp_rejected"))
                .andExpect(jsonPath("$.detail").value("Endirim çox yüksəkdir"));

        verify(orders).updateLine("SOR-1", "INV1", new BigDecimal("3"), new BigDecimal("12.5"), 7L, "F008", "dev-F008");
        verify(transactionManager, atLeastOnce()).rollback(any());
    }

    @Test
    void lastLineCannotBeDeletedAndUnknownLineIsNotFound() throws Exception {
        lockedBy("SOR-1", "F008");
        when(orders.countLines("SOR-1")).thenReturn(1);

        mvc.perform(delete("/api/v1/sale-orders/SOR-1/lines/7").header("Authorization", bearer("F008")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("last_line"));
        mvc.perform(delete("/api/v1/sale-orders/SOR-1/lines/99").header("Authorization", bearer("F008")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("line_not_found"));
        verify(orders, never()).deleteLine(any(), anyLong(), any(), any());
    }

    // --- sale requests ----------------------------------------------------------------------

    @Test
    void requestsOutsideMyWarehouseAndSalesUnitsAreNotFound() throws Exception {
        mvc.perform(get("/api/v1/sale-requests/SRQ-9").header("Authorization", bearer("U1")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("request_not_found"));
        mvc.perform(post("/api/v1/sale-requests/SRQ-9/lock").header("Authorization", bearer("U1")))
                .andExpect(status().isNotFound());
        verify(lockRows, never()).insert(any(), any(), any());
    }

    @Test
    void requestLockUsesTheLegacyFormId() throws Exception {
        when(lockRows.findLocks(eq("SRQ-1"), anyBoolean())).thenReturn(List.of())
                .thenReturn(List.of(new LockRow("U1", "Rep", LOCKED_AT)));

        mvc.perform(post("/api/v1/sale-requests/SRQ-1/lock").header("Authorization", bearer("U1")))
                .andExpect(status().isOk());
        verify(lockRows).insert("SRQ-1", "3030", "U1");
    }

    @Test
    void salesRepMayEditLinesButNotCancel() throws Exception {
        lockedBy("SRQ-1", "U1");

        mvc.perform(delete("/api/v1/sale-requests/SRQ-1/lines/9").header("Authorization", bearer("U1")))
                .andExpect(status().isOk());
        verify(requests).deleteLine("SRQ-1", 9L, "U1", "dev-U1");

        mvc.perform(post("/api/v1/sale-requests/SRQ-1/cancel").header("Authorization", bearer("U1")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not_branch_manager"));
        verify(requests, never()).cancel(any(), any(), any());
    }

    @Test
    void anAddedItemIsPricedFromTheRequestsPriceListNotByTheDevice() throws Exception {
        lockedBy("SRQ-1", "U1");
        BigDecimal listPrice = new BigDecimal("12.5000");
        when(pricing.findPrices(List.of("inv3"), "VP4"))
                .thenReturn(Map.of("INV3", new ItemPrice("INV3", listPrice, new BigDecimal("10"), null)));

        mvc.perform(post("/api/v1/sale-requests/SRQ-1/lines").header("Authorization", bearer("U1"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"itemCode\":\"inv3\",\"quantity\":2,\"discount\":5,\"price\":1}"))
                .andExpect(status().isOk());

        verify(requests).addLine("SRQ-1", "INV3", new BigDecimal("2"), listPrice, new BigDecimal("5"), "VP4",
                "U1", "dev-U1");
    }

    @Test
    void anItemIsNotAddedTwiceWithoutAPriceOrWithADiscountTheErpCannotStore() throws Exception {
        lockedBy("SRQ-1", "U1");
        when(pricing.findPrices(List.of("INV2"), "VP4"))
                .thenReturn(Map.of("INV2", new ItemPrice("INV2", BigDecimal.TEN, null, null)));
        when(requests.hasItem("SRQ-1", "INV2")).thenReturn(true);
        when(pricing.findPrices(List.of("INV4"), "VP4"))
                .thenReturn(Map.of("INV4", new ItemPrice("INV4", null, null, null)));
        when(pricing.findPrices(List.of("NOPE"), "VP4")).thenReturn(Map.of());

        mvc.perform(post("/api/v1/sale-requests/SRQ-1/lines").header("Authorization", bearer("U1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"itemCode\":\"INV2\",\"quantity\":1,\"discount\":0}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("item_on_request"));
        mvc.perform(post("/api/v1/sale-requests/SRQ-1/lines").header("Authorization", bearer("U1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"itemCode\":\"INV4\",\"quantity\":1,\"discount\":0}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("no_price"));
        mvc.perform(post("/api/v1/sale-requests/SRQ-1/lines").header("Authorization", bearer("U1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"itemCode\":\"NOPE\",\"quantity\":1,\"discount\":0}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("item_not_found"));
        mvc.perform(post("/api/v1/sale-requests/SRQ-1/lines").header("Authorization", bearer("U1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"itemCode\":\"INV5\",\"quantity\":1,\"discount\":100}"))
                .andExpect(status().isBadRequest());
        verify(requests, never()).addLine(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aFullDiscountIsRefusedBeforeTheProcedureOverflows() throws Exception {
        lockedBy("SRQ-1", "U1");
        mvc.perform(put("/api/v1/sale-requests/SRQ-1/lines/9").header("Authorization", bearer("U1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":1,\"discount\":100}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/v1/sale-requests/SRQ-1/lines/9").header("Authorization", bearer("U1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":1,\"discount\":99.999}"))
                .andExpect(status().isOk());
        verify(requests).updateLine("SRQ-1", "INV2", new BigDecimal("1"), new BigDecimal("99.999"), 9L, "U1", "dev-U1");
    }

    @Test
    void addingNeedsTheLock() throws Exception {
        lockedBy("SRQ-1", "M1");
        mvc.perform(post("/api/v1/sale-requests/SRQ-1/lines").header("Authorization", bearer("U1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"itemCode\":\"INV3\",\"quantity\":1,\"discount\":0}"))
                .andExpect(status().isConflict());
        verify(requests, never()).addLine(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void branchManagerCancelsWithTheLock() throws Exception {
        lockedBy("SRQ-1", "M1");

        mvc.perform(post("/api/v1/sale-requests/SRQ-1/cancel").header("Authorization", bearer("M1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        verify(requests).cancel("SRQ-1", "M1", "dev-M1");
    }

    @Test
    void conversionErrorMessageFromTheProcedureIsShownAndRolledBack() throws Exception {
        lockedBy("SRQ-1", "M1");
        when(requests.convertToOrder("SRQ-1", "M1", "dev-M1")).thenReturn("Müştərinin kredit limiti bitib");

        mvc.perform(post("/api/v1/sale-requests/SRQ-1/convert-to-order").header("Authorization", bearer("M1")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("erp_rejected"))
                .andExpect(jsonPath("$.detail").value("Müştərinin kredit limiti bitib"));
        verify(transactionManager, atLeastOnce()).rollback(any());
    }

    @Test
    void conversionWithoutMessageSucceeds() throws Exception {
        lockedBy("SRQ-1", "M1");
        when(requests.convertToOrder("SRQ-1", "M1", "dev-M1")).thenReturn(null);

        mvc.perform(post("/api/v1/sale-requests/SRQ-1/convert-to-order").header("Authorization", bearer("M1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONVERTED_TO_ORDER"));
        verify(transactionManager, atLeastOnce()).commit(any());
        verify(transactionManager, never()).rollback(any());
    }

    // --- permissions in /me -----------------------------------------------------------------

    @Test
    void meListsThePermissions() throws Exception {
        when(params.findTerminalParams("F008")).thenReturn(List.of());
        when(params.findTerminalParams("M1")).thenReturn(List.of(
                new UserParamsRepository.TerminalParam("PARAM_BRANCH_MANAGER", "", "1", true, "1", true)));
        when(users.isActiveTerminalUser(any())).thenReturn(true);

        mvc.perform(get("/api/v1/me").header("Authorization", bearer("F008")))
                .andExpect(jsonPath("$.permissions[0]").value("order-approver"));
        mvc.perform(get("/api/v1/me").header("Authorization", bearer("M1")))
                .andExpect(jsonPath("$.permissions[0]").value("branch-manager"))
                .andExpect(jsonPath("$.scope.branchManager").value(true));
    }

    /**
     * SP_GET_USER_TERM_PARAMS returns only parameters defined in BMS_TERM_PARAM_DEF (empty on the
     * test database). The scope must still show the user's warehouse, as the other endpoints see it.
     */
    @Test
    void meTakesTheScopeFromTheUsersParametersNotFromTheProceduresList() throws Exception {
        when(params.findTerminalParams("U1")).thenReturn(List.of());
        when(users.isActiveTerminalUser(any())).thenReturn(true);

        mvc.perform(get("/api/v1/me").header("Authorization", bearer("U1")))
                .andExpect(jsonPath("$.scope.warehouse").value("V1"))
                .andExpect(jsonPath("$.scope.salesUnitList").value("S01"))
                .andExpect(jsonPath("$.params").isEmpty());
    }
}
