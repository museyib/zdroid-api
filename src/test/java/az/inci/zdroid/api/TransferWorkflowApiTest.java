package az.inci.zdroid.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.documents.DocumentLockRepository;
import az.inci.zdroid.api.documents.DocumentLockRepository.LockRow;
import az.inci.zdroid.api.transfers.TransferDocumentRepository;
import az.inci.zdroid.api.transfers.TransferDocumentRepository.CopyStep;
import az.inci.zdroid.api.transfers.TransferDocumentRepository.TransferHeader;
import az.inci.zdroid.api.transfers.TransferDocumentRepository.TransferOrderHeader;
import az.inci.zdroid.api.transfers.TransferLineRepository;
import az.inci.zdroid.api.transfers.TransferLineRepository.LineRef;
import az.inci.zdroid.api.transfers.TransferStage;
import az.inci.zdroid.api.user.UserParamsRepository;
import java.math.BigDecimal;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * Transfer order approval and the transfer status screens with the ERP mocked. F008 is an order
 * approver; U1 works from van warehouse V1 (order warehouse 01); U2 works straight from 01.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class TransferWorkflowApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenService tokens;

    @MockitoBean
    PlatformTransactionManager transactionManager;

    @MockitoBean
    UserParamsRepository params;

    @MockitoBean
    DocumentLockRepository lockRows;

    @MockitoBean
    TransferDocumentRepository docs;

    @MockitoBean
    TransferLineRepository lines;

    static TransferOrderHeader order(int recStatus) {
        return new TransferOrderHeader("IRO-1", LocalDate.of(2026, 12, 15), "01", "Main", "V1", "Van 1",
                new BigDecimal("500"), "", recStatus, false);
    }

    /** IRO-2: approved order from V1 to 02; SHP-1: shipment from 01 into V1; ITR-1: request V1 → 03. */
    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        when(params.findParamValues("F008")).thenReturn(Map.of("PARAM_COMPANY", "1000"));
        when(params.findParamValues("U1")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_WHS", "V1",
                "PARAM_OWHS", "01"));
        when(params.findParamValues("U2")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_WHS", "01",
                "PARAM_OWHS", "01"));

        when(docs.findOrder("IRO-1")).thenReturn(Optional.of(order(2)));
        when(docs.approveOrder(any(), any(), any())).thenReturn(1);
        when(docs.formId(any())).thenAnswer(inv -> "F" + ((TransferStage) inv.getArgument(0)).trxTypeId());
        when(lines.findLine(TransferStage.ORDER, "IRO-1", 5L)).thenReturn(Optional.of(new LineRef("INV1", BigDecimal.TEN)));
        when(lines.countLines(TransferStage.ORDER, "IRO-1")).thenReturn(2);

        when(docs.findForWarehouse(eq("IRO-2"), eq("1000"), any()))
                .thenReturn(Optional.of(new TransferHeader("IRO-2", TransferStage.ORDER, "V1", "02", 3)));
        when(docs.findForWarehouse(eq("SHP-1"), eq("1000"), any()))
                .thenReturn(Optional.of(new TransferHeader("SHP-1", TransferStage.SHIPMENT, "01", "V1", 3)));
        when(docs.findForWarehouse(eq("ITR-1"), eq("1000"), any()))
                .thenReturn(Optional.of(new TransferHeader("ITR-1", TransferStage.REQUEST, "03", "V1", 3)));
        when(lines.findLine(TransferStage.SHIPMENT, "SHP-1", 8L)).thenReturn(Optional.of(new LineRef("INV3", new BigDecimal("4"))));
    }

    private String bearer(String user) {
        return "Bearer " + tokens.issue(user, "dev-" + user).accessToken();
    }

    private void lockedBy(String trxNo, String user) {
        when(lockRows.findLocks(eq(trxNo), anyBoolean()))
                .thenReturn(List.of(new LockRow(user, user, LocalDateTime.of(2026, 12, 16, 9, 0))));
    }

    // --- transfer order approval -----------------------------------------------------------

    @Test
    void onlyOrderApproversHandleTransferOrders() throws Exception {
        mvc.perform(get("/api/v1/transfer-orders/awaiting-approval").header("Authorization", bearer("U1")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not_order_approver"));
        verify(docs, never()).findOrdersAwaitingApproval();
    }

    @Test
    void approveNeedsLockAndPendingStatus() throws Exception {
        when(lockRows.findLocks(eq("IRO-1"), anyBoolean())).thenReturn(List.of());
        mvc.perform(post("/api/v1/transfer-orders/IRO-1/approve").header("Authorization", bearer("F008")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("lock_required"));

        lockedBy("IRO-1", "F008");
        mvc.perform(post("/api/v1/transfer-orders/IRO-1/approve").header("Authorization", bearer("F008")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        verify(docs).approveOrder("IRO-1", "F008", "dev-F008");

        when(docs.findOrder("IRO-1")).thenReturn(Optional.of(order(5)));
        mvc.perform(post("/api/v1/transfer-orders/IRO-1/approve").header("Authorization", bearer("F008")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not_awaiting_approval"));
    }

    @Test
    void lineChangeUsesTheStoredItemAndLastLineIsKept() throws Exception {
        lockedBy("IRO-1", "F008");

        mvc.perform(put("/api/v1/transfer-orders/IRO-1/lines/5").header("Authorization", bearer("F008"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"quantity\":7}"))
                .andExpect(status().isOk());
        verify(docs).updateOrderLine("IRO-1", "INV1", new BigDecimal("7"), 5L, "F008", "dev-F008");

        when(lines.countLines(TransferStage.ORDER, "IRO-1")).thenReturn(1);
        mvc.perform(delete("/api/v1/transfer-orders/IRO-1/lines/5").header("Authorization", bearer("F008")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("last_line"));
        verify(docs, never()).deleteOrderLine(any(), anyLong(), any(), any());
    }

    @Test
    void cancelUsesTheUsersCompany() throws Exception {
        lockedBy("IRO-1", "F008");
        mvc.perform(post("/api/v1/transfer-orders/IRO-1/cancel").header("Authorization", bearer("F008")))
                .andExpect(status().isOk());
        verify(docs).cancelOrder("1000", "IRO-1", "F008", "dev-F008");
    }

    // --- transfer status screens ------------------------------------------------------------

    @Test
    void listIsForTheUsersOwnCompanyAndWarehouse() throws Exception {
        when(docs.findForWarehouse("1000", "V1")).thenReturn(List.of());
        mvc.perform(get("/api/v1/transfers").header("Authorization", bearer("U1")))
                .andExpect(status().isOk());
        verify(docs).findForWarehouse("1000", "V1");
    }

    @Test
    void transferOfAnotherWarehouseIsNotFound() throws Exception {
        mvc.perform(get("/api/v1/transfers/OTHER-1").header("Authorization", bearer("U1")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("transfer_not_found"));
    }

    @Test
    void lockingAShipmentUsesItsRealFormId() throws Exception {
        when(lockRows.findLocks(eq("SHP-1"), anyBoolean())).thenReturn(List.of())
                .thenReturn(List.of(new LockRow("U1", "U1", LocalDateTime.now())));
        mvc.perform(post("/api/v1/transfers/SHP-1/lock").header("Authorization", bearer("U1")))
                .andExpect(status().isOk());
        verify(lockRows).insert("SHP-1", "F6", "U1");
    }

    @Test
    void supplyingWarehouseShipsAnApprovedOrder() throws Exception {
        lockedBy("IRO-2", "U1");
        when(docs.copyToNextStage(CopyStep.SHIP, "IRO-2", "U1", "dev-U1")).thenReturn(null);

        mvc.perform(post("/api/v1/transfers/IRO-2/ship").header("Authorization", bearer("U1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SHIPPED"));
        verify(transactionManager, never()).rollback(any());
    }

    @Test
    void procedureMessageIsShownAndRolledBack() throws Exception {
        lockedBy("IRO-2", "U1");
        when(docs.copyToNextStage(CopyStep.SHIP, "IRO-2", "U1", "dev-U1")).thenReturn("Anbarda kifayət qədər mal yoxdur");

        mvc.perform(post("/api/v1/transfers/IRO-2/ship").header("Authorization", bearer("U1")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("erp_rejected"))
                .andExpect(jsonPath("$.detail").value("Anbarda kifayət qədər mal yoxdur"));
        verify(transactionManager, atLeastOnce()).rollback(any());
    }

    @Test
    void eachStepOnlyFromTheRightSideAndStage() throws Exception {
        lockedBy("SHP-1", "U1");
        lockedBy("ITR-1", "U1");

        // V1 is the target of SHP-1, so it may receive it but not "ship" it.
        mvc.perform(post("/api/v1/transfers/SHP-1/ship").header("Authorization", bearer("U1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("wrong_stage"));
        // ITR-1 goes from 03 to V1: only 03, the supplier, may turn it into an order.
        mvc.perform(post("/api/v1/transfers/ITR-1/convert-to-order").header("Authorization", bearer("U1")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not_source_warehouse"));
        verify(docs, never()).copyToNextStage(any(), any(), any(), any());

        when(docs.copyToNextStage(CopyStep.RECEIVE, "SHP-1", "U1", "dev-U1")).thenReturn("");
        mvc.perform(post("/api/v1/transfers/SHP-1/receive").header("Authorization", bearer("U1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RECEIVED"));
    }

    @Test
    void userWithoutAnOwnWarehouseCannotMoveTransfers() throws Exception {
        mvc.perform(post("/api/v1/transfers/IRO-2/ship").header("Authorization", bearer("U2")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("no_own_warehouse"));
    }

    @Test
    void countedQuantityMayNotExceedWhatWasShipped() throws Exception {
        lockedBy("SHP-1", "U1");

        mvc.perform(put("/api/v1/transfers/SHP-1/lines/8/picked").header("Authorization", bearer("U1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"pickedQuantity\":5}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("quantity_too_high"))
                .andExpect(jsonPath("$.maxQuantity").value(4));

        mvc.perform(put("/api/v1/transfers/SHP-1/lines/8/picked").header("Authorization", bearer("U1"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"pickedQuantity\":4}"))
                .andExpect(status().isOk());
        verify(docs).updatePicked("SHP-1", "INV3", new BigDecimal("4"), 8L, "U1", "dev-U1");
    }
}
