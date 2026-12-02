package com.momo.backend.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AuthTokenCookieTest {
    @Test
    void refreshCookieIsHttpOnlyScopedAndSecureForHttps() {
        String header = AuthTokenCookie.issue("opaque-refresh", true, 604800000L).toString();

        assertTrue(header.contains("momo_refresh=opaque-refresh"));
        assertTrue(header.contains("Path=/api/auth/reissue"));
        assertTrue(header.contains("HttpOnly"));
        assertTrue(header.contains("Secure"));
        assertTrue(header.contains("SameSite=Lax"));
        assertTrue(header.contains("Max-Age=604800"));
    }

    @Test
    void refreshCookieCanBeClearedUsingTheSameScope() {
        String header = AuthTokenCookie.clear(true).toString();

        assertTrue(header.contains("momo_refresh="));
        assertTrue(header.contains("Path=/api/auth/reissue"));
        assertTrue(header.contains("HttpOnly"));
        assertTrue(header.contains("Secure"));
        assertTrue(header.contains("Max-Age=0"));
    }
}
