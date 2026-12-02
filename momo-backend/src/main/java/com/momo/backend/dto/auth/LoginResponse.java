package com.momo.backend.dto.auth;

import com.momo.backend.entity.User;
import com.fasterxml.jackson.annotation.JsonIgnore;

public record LoginResponse(
        Long userId,
        String loginId,
        String nickname,
        String profileImage,
        String accessToken,
        @JsonIgnore String refreshToken,
        String tokenType,
        com.momo.backend.entity.AuthProvider provider
) {

    public LoginResponse(User user, String accessToken, String refreshToken) {
        this(
                user.getUserId(),
                user.getLoginId(),
                user.getNickname(),
                user.getProfileImage(),
                accessToken,
                refreshToken,
                "Bearer",
                user.getProvider()
        );
    }
}
