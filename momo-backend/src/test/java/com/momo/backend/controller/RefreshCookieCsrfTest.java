package com.momo.backend.controller;

import com.momo.backend.config.SecurityConfig;
import com.momo.backend.dto.auth.TokenRefreshResponse;
import com.momo.backend.repository.UserRepository;
import com.momo.backend.security.TokenProvider;
import com.momo.backend.service.AccountDeletionService;
import com.momo.backend.service.AuthService;
import com.momo.backend.service.LoginSessionService;
import com.momo.backend.service.RefreshTokenService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = AuthController.class, excludeFilters = @org.springframework.context.annotation.ComponentScan.Filter(
        type = org.springframework.context.annotation.FilterType.ASSIGNABLE_TYPE,
        classes = com.momo.backend.config.PosterResourceConfig.class))
@Import(SecurityConfig.class)
class RefreshCookieCsrfTest {
    @Autowired MockMvc mvc;
    @MockitoBean AuthService auth;
    @MockitoBean RefreshTokenService refresh;
    @MockitoBean LoginSessionService sessions;
    @MockitoBean AccountDeletionService deletions;
    @MockitoBean TokenProvider tokens;
    @MockitoBean UserRepository users;

    @Test
    void refreshRequiresDoubleSubmitCsrfToken() throws Exception {
        var result = mvc.perform(post("/api/auth/reissue").secure(true)
                        .cookie(new Cookie("momo_refresh", "test-refresh")))
                .andReturn();
        org.junit.jupiter.api.Assertions.assertEquals(403, result.getResponse().getStatus(),
                "response=" + result.getResponse().getContentAsString()
                        + ", resolved=" + result.getResolvedException());
        verifyNoInteractions(refresh);
    }

    @Test
    void csrfTokenCookieAndHeaderAllowRefreshWithoutReturningRefreshTokenInJson() throws Exception {
        var csrfResponse = mvc.perform(get("/api/auth/csrf").secure(true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andReturn();

        String csrfToken = new tools.jackson.databind.ObjectMapper()
                .readTree(csrfResponse.getResponse().getContentAsString())
                .get("token").asString();

        String xsrfCookieHeader = csrfResponse.getResponse().getHeaders("Set-Cookie").stream()
                .filter(value -> value.startsWith("XSRF-TOKEN="))
                .findFirst()
                .orElseThrow(() -> new AssertionError("XSRF-TOKEN cookie was not set"));
        assertTrue(xsrfCookieHeader.contains("Secure"));
        assertEquals(csrfToken, xsrfCookieHeader.substring("XSRF-TOKEN=".length()).split(";", 2)[0]);

        when(refresh.reissue("test-refresh")).thenReturn(new TokenRefreshResponse("new-access", "rotated-refresh"));

        mvc.perform(post("/api/auth/reissue").secure(true)
                        .cookie(new Cookie("momo_refresh", "test-refresh"), new Cookie("XSRF-TOKEN", csrfToken))
                        .header("X-XSRF-TOKEN", csrfToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("new-access"))
                .andExpect(jsonPath("$.refreshToken").doesNotExist());

        verify(refresh).reissue("test-refresh");
    }
}
