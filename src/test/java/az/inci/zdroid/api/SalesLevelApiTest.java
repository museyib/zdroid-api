package az.inci.zdroid.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.levels.SalesLevelRepository;
import az.inci.zdroid.api.levels.SalesLevelRepository.LevelItem;
import az.inci.zdroid.api.user.UserParamsRepository;
import java.math.BigDecimal;
import java.util.Map;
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
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class SalesLevelApiTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenService tokens;

    @MockitoBean
    UserParamsRepository params;

    @MockitoBean
    SalesLevelRepository repo;

    @BeforeEach
    void setUp() {
        when(params.findParamValues("U1")).thenReturn(Map.of("PARAM_COMPANY", "1000", "PARAM_MANAGER", "S01"));
        when(params.findParamValues("U2")).thenReturn(Map.of("PARAM_COMPANY", "1000"));
    }

    private ResultActions ask(String user, String body) throws Exception {
        return mvc.perform(post("/api/v1/sales-levels")
                .header("Authorization", "Bearer " + tokens.issue(user, "dev-1").accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Test
    void givesEachItemsCostAndLimitsInTheOrderAsked() throws Exception {
        when(repo.findItems(eq(Set.of("A1", "P1", "Q1", "NONE")), eq("M03"))).thenReturn(Map.of(
                "A1", new LevelItem("A1", "Dəftərlər", "INCI", "OYAL", new BigDecimal("0.0850")),
                "P1", new LevelItem("P1", "Dəftərlər", "Alınma", null, null),
                "Q1", new LevelItem("Q1", "Dəftərlər", null, "Qardaşlar", BigDecimal.ONE)));

        ask("U1", "{\"itemCodes\":[\"NONE\",\"a1\",\"P1\",\"Q1\"]}").andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].itemCode").value("NONE"))
                .andExpect(jsonPath("$[0].low").isEmpty())
                .andExpect(jsonPath("$[1].itemCode").value("a1"))
                .andExpect(jsonPath("$[1].unitCost").value(0.085))
                .andExpect(jsonPath("$[1].low").value(1.35))
                .andExpect(jsonPath("$[1].high").value(1.55))
                .andExpect(jsonPath("$[1].atLow").value("ASSORTMENT"))
                .andExpect(jsonPath("$[2].unitCost").isEmpty())
                .andExpect(jsonPath("$[2].low").value(1.3))
                .andExpect(jsonPath("$[2].high").isEmpty())
                .andExpect(jsonPath("$[2].atLow").value("ASSORTMENT"))
                .andExpect(jsonPath("$[3].low").isEmpty())
                .andExpect(jsonPath("$[3].unitCost").isEmpty());
    }

    @Test
    void refusedWithoutSalesUnitsOrCodes() throws Exception {
        ask("U2", "{\"itemCodes\":[\"A1\"]}").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("no_sales_units"));
        ask("U1", "{\"itemCodes\":[]}").andExpect(status().isBadRequest());
        ask("U1", "{\"itemCodes\":[\" \"]}").andExpect(status().isBadRequest());
        verify(repo, never()).findItems(any(), any());
    }

    @Test
    void needsASignedInUser() throws Exception {
        mvc.perform(post("/api/v1/sales-levels").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }
}
