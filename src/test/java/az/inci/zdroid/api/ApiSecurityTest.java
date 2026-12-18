package az.inci.zdroid.api;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.emptyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import az.inci.zdroid.api.auth.BmsUserRepository;
import az.inci.zdroid.api.auth.TokenService;
import az.inci.zdroid.api.masterdata.MasterDataRepository;
import az.inci.zdroid.api.masterdata.MasterDataRepository.SalesUnit;
import az.inci.zdroid.api.masterdata.MasterDataRepository.Warehouse;
import az.inci.zdroid.api.user.UserParamsRepository;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Full application context with the database-facing repositories mocked. Covers the auth flow,
 * token-type separation, server-side scoping and the error format.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ApiSecurityTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    TokenService tokens;

    @MockitoBean
    BmsUserRepository users;

    @MockitoBean
    UserParamsRepository params;

    @MockitoBean
    MasterDataRepository masterData;

    private static final String LOGIN_BODY = """
            {"userId":"U1","password":"secret","deviceId":"dev-1","deviceType":"Phone","appVersion":1}""";

    @Test
    void loginWithValidCredentialsReturnsTokensAndRecordsLogon() throws Exception {
        when(users.credentialsValid("U1", "secret")).thenReturn(true);

        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value(not(emptyString())))
                .andExpect(jsonPath("$.refreshToken").value(not(emptyString())))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900));

        verify(users).recordLogon("U1", "dev-1", "Phone", "1", "ZDroid");
    }

    @Test
    void loginWithBadCredentialsReturnsProblem401() throws Exception {
        when(users.credentialsValid(anyString(), anyString())).thenReturn(false);

        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_credentials"))
                .andExpect(jsonPath("$.requestId").exists())
                .andExpect(header().exists("X-Request-Id"));

        verify(users, never()).recordLogon(any(), any(), any(), any(), any());
    }

    @Test
    void loginRequestIsValidated() throws Exception {
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"\",\"password\":\"x\",\"deviceId\":\"d\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void protectedEndpointRequiresToken() throws Exception {
        mvc.perform(get("/api/v1/warehouses")).andExpect(status().isUnauthorized());
    }

    @Test
    void accessTokenGrantsAccess() throws Exception {
        when(masterData.findActiveWarehouses(List.of("07"))).thenReturn(List.of(new Warehouse("01", "Main")));
        String access = tokens.issue("U1", "dev-1").accessToken();

        mvc.perform(get("/api/v1/warehouses").header("Authorization", "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("01"))
                .andExpect(jsonPath("$[0].name").value("Main"));
    }

    @Test
    void refreshTokenIsNotAcceptedAsAccessToken() throws Exception {
        String refresh = tokens.issue("U1", "dev-1").refreshToken();

        mvc.perform(get("/api/v1/warehouses").header("Authorization", "Bearer " + refresh))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refreshIssuesNewTokensForActiveUser() throws Exception {
        when(users.isActiveTerminalUser("U1")).thenReturn(true);
        String refresh = tokens.issue("U1", "dev-1").refreshToken();

        mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value(not(emptyString())));
    }

    @Test
    void refreshIsRejectedForDeactivatedUser() throws Exception {
        when(users.isActiveTerminalUser("U1")).thenReturn(false);
        String refresh = tokens.issue("U1", "dev-1").refreshToken();

        mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("user_inactive"));
    }

    @Test
    void meRejectsUserRemovedSinceTokenWasIssued() throws Exception {
        when(users.isActiveTerminalUser("U1")).thenReturn(false);
        String access = tokens.issue("U1", "dev-1").accessToken();

        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + access))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("user_inactive"));

        verify(params, never()).findTerminalParams(any());
    }

    @Test
    void accessTokenIsNotAcceptedAsRefreshToken() throws Exception {
        String access = tokens.issue("U1", "dev-1").accessToken();

        mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + access + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_refresh_token"));
    }

    @Test
    void salesUnitsComeFromUserSettingsNotTheRequest() throws Exception {
        when(params.findParamValues("U1")).thenReturn(Map.of("PARAM_MANAGER", "S01, S02"));
        when(masterData.findSalesUnitHierarchy("S01,S02"))
                .thenReturn(List.of(new SalesUnit("S01", "North"), new SalesUnit("S03", "North-1")));
        String access = tokens.issue("U1", "dev-1").accessToken();

        // A manager=... parameter, as the legacy client sent, must have no effect.
        mvc.perform(get("/api/v1/sales-units").param("manager", "S99").header("Authorization", "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));

        verify(masterData).findSalesUnitHierarchy(eq("S01,S02"));
    }

    @Test
    void exchangeRateRangeIsValidated() throws Exception {
        String access = tokens.issue("U1", "dev-1").accessToken();

        mvc.perform(get("/api/v1/exchange-rates").param("from", "2026-02-01").param("to", "2026-01-01")
                        .header("Authorization", "Bearer " + access))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_date_range"));
    }
}
