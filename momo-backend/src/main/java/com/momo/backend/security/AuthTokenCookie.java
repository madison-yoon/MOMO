package com.momo.backend.security;

import java.time.Duration;
import org.springframework.http.ResponseCookie;

/** Refresh Token을 브라우저 JavaScript에서 읽을 수 없는 쿠키로만 전달한다. */
public final class AuthTokenCookie {
    public static final String NAME = "momo_refresh";

    private AuthTokenCookie() {
    }

    public static ResponseCookie issue(String token, boolean secure, long maxAgeMillis) {
        return ResponseCookie.from(NAME, token)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path("/api/auth/reissue")
                .maxAge(Duration.ofMillis(maxAgeMillis))
                .build();
    }

    public static ResponseCookie clear(boolean secure) {
        return ResponseCookie.from(NAME, "")
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path("/api/auth/reissue")
                .maxAge(Duration.ZERO)
                .build();
    }
}
