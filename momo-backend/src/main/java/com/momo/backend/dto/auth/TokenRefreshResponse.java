package com.momo.backend.dto.auth;

import tools.jackson.annotation.JsonIgnore;

public record TokenRefreshResponse(
        String accessToken,
        @JsonIgnore String refreshToken,
        String tokenType
) {
    public TokenRefreshResponse(String accessToken, String refreshToken) {
        this(accessToken, refreshToken, "Bearer");
    }
}
