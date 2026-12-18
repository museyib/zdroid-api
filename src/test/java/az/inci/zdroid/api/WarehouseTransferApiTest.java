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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.common.IdempotencyStore;
import az.inci.zdroid.api.common.IdempotencyStore.StoredResponse;
import az.inci.zdroid.api.common.UserStagingLock;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.AmountLimit;
import az.inci.zdroid.api.transfers.WarehouseTransferDtos.WarehouseTransferRequest;
import az.inci.zdroid.api.transfers.WarehouseTransferRepository;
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

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class WarehouseTransferApiTest {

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
    WarehouseTransferRepository transfers;

    @MockitoBean
    UserStagingLock lock;

    @MockitoSpyBean
    IdempotencyStore idempotency;

    final Map<String, StoredResponse> storedResponses = new HashMap<>();

    /** The user's own warehouse is V1. */
    static final String OUT_OF_VAN = """
            {"fromWarehouse":"V1","toWarehouse":"01",
             "lines":[{"itemCode":"INV1","quantity":5},{"itemCode":"INV2","quantity":1.5}]}""";

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        when(params.findParamValues("U1")).thenReturn(Map.of(
                "PARAM_COMPANY", "1000", "PARAM_BRANCH", "B1", "PARAM_MANAGER", "S01", "PARAM_WHS", "V1"));
        when(scope.warehouseActive(anyString())).thenReturn(true);
        when(scope.existingItemCodes(anyCollection())).thenReturn(Set.of("INV1", "INV2"));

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
        return post("/api/v1/warehouse-transfers")
                .header("Authorization", bearer())
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    @Test
    void transferIsStagedAndCreatedInOneTransaction() throws Exception {
        mvc.perform(upload(OUT_OF_VAN, "trf-00000001"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(jsonPath("$.lineCount").value(2))
                .andExpect(jsonPath("$.status").value("SUBMITTED"));

        InOrder order = inOrder(lock, transfers, idempotency);
        order.verify(lock).lock("U1");
        order.verify(transfers).stage(eq("U1"), eq("dev-1"), any(WarehouseTransferRequest.class));
        order.verify(transfers).createDocument("U1");
        order.verify(idempotency).save(eq("U1"), eq("trf-00000001"), eq("warehouse-transfer"), anyString(), eq(201), anyString());
        verify(transactionManager).commit(any());
    }

    @Test
    void transferIntoTheOwnWarehouseIsAllowedToo() throws Exception {
        mvc.perform(upload(OUT_OF_VAN.replace("\"fromWarehouse\":\"V1\",\"toWarehouse\":\"01\"",
                        "\"fromWarehouse\":\"01\",\"toWarehouse\":\"v1\""), "trf-00000002"))
                .andExpect(status().isCreated());
        verify(scope).warehouseActive("01");
    }

    @Test
    void retryDoesNotCreateASecondDocument() throws Exception {
        mvc.perform(upload(OUT_OF_VAN, "trf-00000003")).andExpect(status().isCreated());
        mvc.perform(upload(OUT_OF_VAN, "trf-00000003"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"));
        verify(transfers, times(1)).createDocument(any());
    }

    @Test
    void transferMustTouchTheUsersOwnWarehouse() throws Exception {
        mvc.perform(upload(OUT_OF_VAN.replace("\"fromWarehouse\":\"V1\"", "\"fromWarehouse\":\"02\""), "trf-00000004"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("warehouse_not_allowed"));
        mvc.perform(upload(OUT_OF_VAN.replace("\"toWarehouse\":\"01\"", "\"toWarehouse\":\"V1\""), "trf-00000005"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("same_warehouse"));
        verify(transfers, never()).stage(any(), any(), any());
    }

    @Test
    void excludedOrInactiveWarehouseIsRejected() throws Exception {
        // "07" is excluded in application.yml, as in the legacy warehouse list.
        mvc.perform(upload(OUT_OF_VAN.replace("\"toWarehouse\":\"01\"", "\"toWarehouse\":\"07\""), "trf-00000006"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("unknown_warehouse"));

        when(scope.warehouseActive("01")).thenReturn(false);
        mvc.perform(upload(OUT_OF_VAN, "trf-00000007"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("unknown_warehouse"));
    }

    @Test
    void duplicateItemsAreRejectedBeforeAnyDatabaseWork() throws Exception {
        mvc.perform(upload(OUT_OF_VAN.replace("INV2", "INV1"), "trf-00000008"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("duplicate_items"));
        verify(lock, never()).lock(any());
    }

    @Test
    void erpBusinessErrorIsShownAndRolledBack() throws Exception {
        doThrow(new UncategorizedSQLException("create", "EXEC ...",
                new SQLException("Anbar limiti aşılır", "S0001", 50000)))
                .when(transfers).createDocument(any());

        mvc.perform(upload(OUT_OF_VAN, "trf-00000009"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("erp_rejected"))
                .andExpect(jsonPath("$.detail").value("Anbar limiti aşılır"));
        verify(transactionManager).rollback(any());
    }

    @Test
    void amountLimitIsForTheUsersOwnWarehouse() throws Exception {
        when(transfers.findAmountLimit("V1")).thenReturn(Optional.of(
                new AmountLimit("V1", new BigDecimal("50000"), new BigDecimal("12500.40"))));

        mvc.perform(get("/api/v1/warehouse-transfers/amount-limit").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warehouseCode").value("V1"))
                .andExpect(jsonPath("$.remainingAmount").value(12500.40));
    }

    @Test
    void userWithoutAWarehouseGetsAClearError() throws Exception {
        when(params.findParamValues("U1")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_MANAGER", "S01"));

        mvc.perform(get("/api/v1/warehouse-transfers/amount-limit").header("Authorization", bearer()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("no_warehouse_configured"));
    }
}
