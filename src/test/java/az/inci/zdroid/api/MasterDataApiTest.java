package az.inci.zdroid.api;

import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.catalog.CatalogRepository;
import az.inci.zdroid.api.catalog.CatalogRepository.BlockingDocument;
import az.inci.zdroid.api.catalog.CatalogRepository.CatalogRow;
import az.inci.zdroid.api.catalog.CatalogRepository.CatalogRows;
import az.inci.zdroid.api.customers.CustomerRepository;
import az.inci.zdroid.api.customers.CustomerRepository.Customer;
import az.inci.zdroid.api.user.UserParamsRepository;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Catalog, sync status, stock, photos, customers and open invoices, with the ERP mocked. */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class MasterDataApiTest {

    static final Path IMAGE_DIR;

    static {
        try {
            IMAGE_DIR = Files.createTempDirectory("zdroid-img");
            Files.write(IMAGE_DIR.resolve("INV1.jpg"), new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});
            IMAGE_DIR.toFile().deleteOnExit();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("zdroid.images.directory", IMAGE_DIR::toString);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenService tokens;

    @MockitoBean
    UserParamsRepository params;

    @MockitoBean
    CatalogRepository catalog;

    @MockitoBean
    CustomerRepository customers;

    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 16, 10, 0);

    /** A van-sales user: own warehouse V1, orders from 01, sales unit S01, filtered to two brands. */
    static final Map<String, String> VAN_USER = Map.of(
            "PARAM_COMPANY", "1000", "PARAM_BRANCH", "B1", "PARAM_MANAGER", "S01",
            "PARAM_WHS", "V1", "PARAM_OWHS", "01", "PARAM_BRANDS", "Brand A, BrandB");

    @BeforeEach
    void setUp() {
        when(catalog.databaseNow()).thenReturn(NOW);
    }

    private MockHttpServletRequestBuilder authed(MockHttpServletRequestBuilder req) {
        return req.header("Authorization", "Bearer " + tokens.issue("U1", "dev-1").accessToken());
    }

    @Test
    void catalogPivotsPricesAndFlagsPhotos() throws Exception {
        when(params.findParamValues("U1")).thenReturn(VAN_USER);
        when(catalog.findDocumentsBlockingCatalog("V1")).thenReturn(List.of());
        when(catalog.loadCatalog("S01", "1000", "V1", null, "N'BrandA',N'BrandB'"))
                .thenReturn(new CatalogRows(List.of("P01", "M01"), List.of(
                        new CatalogRow("4760001", "INV1", "Item one", "BrandA", new BigDecimal("12"), "",
                                List.of(new BigDecimal("2.50"), new BigDecimal("1.80")),
                                List.of(new BigDecimal("5"), BigDecimal.ZERO)),
                        new CatalogRow("4760002", "INV2", "Item two", "BrandB", BigDecimal.ONE, null,
                                List.of(new BigDecimal("9.99"), new BigDecimal("7.00")),
                                List.of(BigDecimal.ZERO, BigDecimal.ZERO)))));

        mvc.perform(authed(get("/api/v1/catalog")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warehouse").value("V1"))
                .andExpect(jsonPath("$.syncedAt").value("2026-12-16T10:00:00"))
                .andExpect(jsonPath("$.priceCodes", hasSize(2)))
                .andExpect(jsonPath("$.items[0].code").value("INV1"))
                .andExpect(jsonPath("$.items[0].hasImage").value(true))
                .andExpect(jsonPath("$.items[0].prices[0].priceCode").value("P01"))
                .andExpect(jsonPath("$.items[0].prices[0].price").value(2.50))
                .andExpect(jsonPath("$.items[0].prices[0].discount").value(5))
                .andExpect(jsonPath("$.items[1].hasImage").value(false));
    }

    @Test
    void vanWarehouseWithOpenDocumentsIsBlocked() throws Exception {
        when(params.findParamValues("U1")).thenReturn(VAN_USER);
        when(catalog.findDocumentsBlockingCatalog("V1")).thenReturn(List.of(
                new BlockingDocument(BlockingDocument.Type.TRANSFER_NOT_RECEIVED, "ITO-1",
                        LocalDate.of(2026, 12, 1), "05")));

        mvc.perform(authed(get("/api/v1/catalog")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("open_documents"))
                .andExpect(jsonPath("$.documents[0].type").value("TRANSFER_NOT_RECEIVED"))
                .andExpect(jsonPath("$.documents[0].trxNo").value("ITO-1"))
                .andExpect(jsonPath("$.documents[0].otherWarehouse").value("05"));

        verify(catalog, never()).loadCatalog(any(), any(), any(), any(), any());
    }

    @Test
    void orderWarehouseUserSkipsOpenDocumentCheck() throws Exception {
        when(params.findParamValues("U1")).thenReturn(Map.of(
                "PARAM_COMPANY", "1000", "PARAM_MANAGER", "S01", "PARAM_WHS", "", "PARAM_OWHS", "01"));
        when(catalog.loadCatalog(anyString(), anyString(), anyString(), isNull(), isNull()))
                .thenReturn(new CatalogRows(List.of(), List.of()));

        mvc.perform(authed(get("/api/v1/catalog")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warehouse").value("01"));

        verify(catalog, never()).findDocumentsBlockingCatalog(anyString());
    }

    @Test
    void userWithoutWarehouseGets422() throws Exception {
        when(params.findParamValues("U1")).thenReturn(Map.of("PARAM_MANAGER", "S01"));

        mvc.perform(authed(get("/api/v1/catalog")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("no_warehouse_configured"));
    }

    @Test
    void syncStatusChecksPricesAndTheUsersOwnWarehouse() throws Exception {
        when(params.findParamValues("U1")).thenReturn(VAN_USER);
        LocalDateTime since = LocalDateTime.of(2026, 12, 15, 8, 30);
        when(catalog.pricesChangedSince(since)).thenReturn(false);
        when(catalog.stockAdjustedSince("V1", since)).thenReturn(true);

        mvc.perform(authed(get("/api/v1/sync/status").param("since", "2026-12-15T08:30:00")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pricesChanged").value(false))
                .andExpect(jsonPath("$.stockAdjusted").value(true))
                .andExpect(jsonPath("$.reloadRequired").value(true));
    }

    @Test
    void stockQueryValidatesWarehouses() throws Exception {
        mvc.perform(authed(get("/api/v1/stock").param("warehouse", "01", "02", "03", "04")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("too_many_warehouses"));

        mvc.perform(authed(get("/api/v1/stock").param("warehouse", "01' OR 1=1--")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_warehouse"));
    }

    @Test
    void itemPhotoIsServedAndPathsCannotEscapeTheFolder() throws Exception {
        mvc.perform(authed(get("/api/v1/items/INV1/image")))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"));

        mvc.perform(authed(get("/api/v1/items/INV1/images")))
                .andExpect(status().isOk())
                .andExpect(content().json("[0]"));
        mvc.perform(authed(get("/api/v1/items/INV1/image?number=7")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("image_not_found"));
        mvc.perform(authed(get("/api/v1/items/INV2/images")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("image_not_found"));
        mvc.perform(authed(get("/api/v1/items/INV2/image")))
                .andExpect(status().isNotFound());

        // Rejected before any file access (the request firewall or the code check); never served.
        mvc.perform(authed(get("/api/v1/items/..%5C..%5Cwindows/image")))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void customersUseTheUsersCompanyAndSalesUnits() throws Exception {
        when(params.findParamValues("U1")).thenReturn(VAN_USER);
        when(customers.findCustomers("1000", "S01")).thenReturn(List.of(
                new Customer("C1", "Shop", "A1", "Unit A1", "V18", "P01", new BigDecimal("120.50"), new BigDecimal("50000"))));

        mvc.perform(authed(get("/api/v1/customers").param("manager", "S99").param("company", "9999")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].code").value("C1"))
                .andExpect(jsonPath("$[0].salesUnitCode").value("A1"))
                .andExpect(jsonPath("$[0].salesUnitName").value("Unit A1"))
                .andExpect(jsonPath("$[0].balance").value(120.50));

        verify(customers).findCustomers(eq("1000"), eq("S01"));
    }

    @Test
    void userWithoutSalesUnitsSeesNoCustomers() throws Exception {
        when(params.findParamValues("U1")).thenReturn(Map.of("PARAM_COMPANY", "1000"));

        mvc.perform(authed(get("/api/v1/customers")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(authed(get("/api/v1/open-invoices")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));

        verify(customers, never()).findCustomers(any(), any());
        verify(customers, never()).findOpenInvoices(any());
    }

    @Test
    void unchangedDownloadAnswers304WithEtag() throws Exception {
        when(params.findParamValues("U1")).thenReturn(VAN_USER);
        when(customers.findCustomers("1000", "S01")).thenReturn(List.of(
                new Customer("C1", "Shop", "A1", "Unit A1", "V18", "P01", BigDecimal.TEN, BigDecimal.TEN)));

        MvcResult first = mvc.perform(authed(get("/api/v1/customers")))
                .andExpect(status().isOk())
                .andExpect(header().exists("ETag"))
                .andReturn();
        String etag = first.getResponse().getHeader("ETag");

        mvc.perform(authed(get("/api/v1/customers")).header("If-None-Match", etag))
                .andExpect(status().isNotModified())
                .andExpect(content().string(""));
    }
}
