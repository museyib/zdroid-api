package az.inci.zdroid.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.common.UserStagingLock;
import az.inci.zdroid.api.counts.StockCountDtos.CountStatus;
import az.inci.zdroid.api.counts.StockCountDtos.CountedItem;
import az.inci.zdroid.api.counts.StockCountDtos.StockCountLine;
import az.inci.zdroid.api.counts.StockCountRepository;
import az.inci.zdroid.api.counts.StockCountRepository.CountHeader;
import az.inci.zdroid.api.user.ScopeRepository;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class StockCountApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenService tokens;

    @MockitoBean
    PlatformTransactionManager transactionManager;

    @MockitoBean
    StockCountRepository counts;

    @MockitoBean
    ScopeRepository scope;

    @MockitoBean
    UserStagingLock lock;

    static final String RESULT = """
            {"lines":[{"itemCode":"INV1","quantity":12},{"itemCode":"INV2","quantity":0}]}""";

    static CountHeader header(boolean blind, CountStatus status) {
        return new CountHeader("FI-100", LocalDate.of(2026, 12, 10), "Year-end count", "01", "1000", "B1",
                blind, status);
    }

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(inv -> new SimpleTransactionStatus());
        when(counts.findHeader("U1", "FI-100")).thenReturn(Optional.of(header(false, CountStatus.IN_PROGRESS)));
        when(counts.findLines("FI-100")).thenReturn(List.of(
                new StockCountLine("INV1", "Item one", "476000001", new BigDecimal("10"), BigDecimal.ZERO)));
        when(scope.existingItemCodes(anyCollection())).thenReturn(Set.of("INV1", "INV2"));
    }

    private String bearer() {
        return "Bearer " + tokens.issue("U1", "dev-1").accessToken();
    }

    private MockHttpServletRequestBuilder upload(String trxNo, String body) {
        return put("/api/v1/stock-counts/" + trxNo + "/result")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    @Test
    void resultIsWrittenUnderADocumentLockWithHeaderValuesFromTheErp() throws Exception {
        mvc.perform(upload("FI-100", RESULT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trxNo").value("FI-100"))
                .andExpect(jsonPath("$.lineCount").value(2))
                .andExpect(jsonPath("$.status").value("SUBMITTED"));

        InOrder order = inOrder(lock, counts);
        order.verify(lock).lockResource("zdroid:count:FI-100");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<CountedItem>> lines = ArgumentCaptor.forClass(List.class);
        // Company, branch and warehouse come from the count document, not from the device.
        order.verify(counts).replaceResult(eq("U1"), eq(header(false, CountStatus.IN_PROGRESS)), lines.capture());
        assertEquals(2, lines.getValue().size());
        verify(transactionManager).commit(any());
    }

    @Test
    void someoneElsesCountIsNotFound() throws Exception {
        mvc.perform(upload("FI-999", RESULT))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("stock_count_not_found"));
        verify(counts, never()).replaceResult(any(), any(), any());
    }

    @Test
    void closedCountCannotBeUploadedOrStarted() throws Exception {
        when(counts.findHeader("U1", "FI-100")).thenReturn(Optional.of(header(false, CountStatus.CLOSED)));

        mvc.perform(upload("FI-100", RESULT))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("stock_count_closed"));
        mvc.perform(post("/api/v1/stock-counts/FI-100/start").header("Authorization", bearer()))
                .andExpect(status().isConflict());
        verify(counts, never()).replaceResult(any(), any(), any());
        verify(counts, never()).changePickStatus(any(), any(), any(), any());
    }

    @Test
    void duplicateAndUnknownItemsAreRejected() throws Exception {
        mvc.perform(upload("FI-100", RESULT.replace("INV2", "inv1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("duplicate_items"))
                .andExpect(jsonPath("$.items[0]").value("INV1"));

        when(scope.existingItemCodes(anyCollection())).thenReturn(Set.of("INV1"));
        mvc.perform(upload("FI-100", RESULT))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("unknown_items"))
                .andExpect(jsonPath("$.items[0]").value("INV2"));

        mvc.perform(upload("FI-100", RESULT.replace("12", "-1")))
                .andExpect(status().isBadRequest());
        verify(counts, never()).replaceResult(any(), any(), any());
    }

    @Test
    void failedWriteRollsBack() throws Exception {
        doThrow(new UncategorizedSQLException("insert", "INSERT ...", new SQLException("boom", "S0001", 547)))
                .when(counts).replaceResult(any(), any(), any());

        mvc.perform(upload("FI-100", RESULT))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("database_error"));
        verify(transactionManager).rollback(any());
    }

    @Test
    void blindCountHidesExpectedQuantities() throws Exception {
        mvc.perform(get("/api/v1/stock-counts/FI-100").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].expectedQuantity").value(10));

        when(counts.findHeader("U1", "FI-100")).thenReturn(Optional.of(header(true, CountStatus.IN_PROGRESS)));
        mvc.perform(get("/api/v1/stock-counts/FI-100").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blind").value(true))
                .andExpect(jsonPath("$.lines[0].expectedQuantity").doesNotExist())
                .andExpect(jsonPath("$.lines[0].barcode").value("476000001"));
    }

    @Test
    void startAndReleaseMoveOnlyFromTheExpectedStatus() throws Exception {
        when(counts.findHeader("U1", "FI-100")).thenReturn(Optional.of(header(false, CountStatus.NOT_STARTED)));
        when(counts.changePickStatus("U1", "FI-100", "N", "I")).thenReturn(1);

        mvc.perform(post("/api/v1/stock-counts/FI-100/start").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        verify(counts).changePickStatus("U1", "FI-100", "N", "I");

        // Releasing a count that was never started changes nothing.
        mvc.perform(post("/api/v1/stock-counts/FI-100/release").header("Authorization", bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NOT_STARTED"));
        verify(counts, never()).changePickStatus(any(), any(), eq("I"), eq("N"));
    }

    @Test
    void listValidatesItsParameters() throws Exception {
        when(counts.findAssigned(eq("U1"), any(), any(), any(), eq(200), eq(100))).thenReturn(List.of());

        mvc.perform(get("/api/v1/stock-counts?from=2026-12-01&to=2026-12-16&page=2").header("Authorization", bearer()))
                .andExpect(status().isOk());
        verify(counts).findAssigned("U1", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 16), null, 200, 100);

        mvc.perform(get("/api/v1/stock-counts?from=2026-12-01&to=2026-12-16&size=5000").header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_page"));
        mvc.perform(get("/api/v1/stock-counts?from=2026-12-16&to=2026-12-01").header("Authorization", bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_date_range"));
    }

    @Test
    void searchTextIsMatchedLiterally() {
        assertEquals("50\\% off\\_\\[x]", escape("50% off_[x]"));
    }

    private static String escape(String s) {
        try {
            var m = StockCountRepository.class.getDeclaredMethod("escapeLike", String.class);
            m.setAccessible(true);
            return (String) m.invoke(null, s);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
