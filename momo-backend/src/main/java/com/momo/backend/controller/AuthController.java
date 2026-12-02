package com.momo.backend.controller;

import com.momo.backend.dto.auth.PasswordCheckRequest;
import com.momo.backend.dto.auth.SignupRequest;
import com.momo.backend.dto.auth.UserResponse;
import com.momo.backend.dto.auth.LoginRequest;
import com.momo.backend.dto.auth.UserUpdateRequest;
import com.momo.backend.dto.auth.UserDeleteRequest;

import com.momo.backend.entity.User;
import com.momo.backend.service.AuthService;
import com.momo.backend.dto.auth.LoginResponse;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import org.springframework.security.core.Authentication;
import com.momo.backend.security.MemberPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.MediaType;
import com.momo.backend.service.RefreshTokenService;
import com.momo.backend.security.AuthTokenCookie;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.web.csrf.CsrfToken;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.CookieValue;
import java.util.Map;
import com.momo.backend.dto.auth.TokenRefreshRequest;
import com.momo.backend.dto.auth.TokenRefreshResponse;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

        // 로그인 성공 시 Access Token을 발급한다.
        private final AuthService authService;
        private final RefreshTokenService refreshTokenService;

        // JWT 발급 담당
         private final com.momo.backend.service.LoginSessionService loginSessions;
         private final com.momo.backend.service.AccountDeletionService deletions;

        @Value("${jwt.refresh-exp-ms:604800000}")
        private long refreshTokenTtlMillis;

        // 1. 회원가입

        @PostMapping("/signup")
        public ResponseEntity<UserResponse> signUp(
                        @Valid @RequestBody SignupRequest dto) {

                UserResponse response = authService.signUp(dto);

                return ResponseEntity
                                .status(HttpStatus.CREATED)
                                .body(response);
        }

        // 로그인 및 Access Token과 Refresh Token 발급
        @PostMapping("/login")
        public ResponseEntity<LoginResponse> login(
                        @Valid @RequestBody LoginRequest dto,
                        HttpServletRequest request) {

                User user = authService.login(
                                dto.getLoginId(),
                                dto.getPassword());

                LoginResponse response = loginSessions.issue(user);
                return ResponseEntity.ok()
                                .cacheControl(org.springframework.http.CacheControl.noStore())
                                .header(org.springframework.http.HttpHeaders.SET_COOKIE,
                                                AuthTokenCookie.issue(response.refreshToken(), request.isSecure(),
                                                                refreshTokenTtlMillis).toString())
                                .body(response);
        }

        // 재발급용 CSRF 토큰을 발급한다. Refresh Token 자체는 HttpOnly 쿠키로만 전송한다.
        @GetMapping("/csrf")
        public ResponseEntity<Map<String, String>> csrfToken(CsrfToken csrfToken) {
                return ResponseEntity.ok()
                                .cacheControl(org.springframework.http.CacheControl.noStore())
                                .body(Map.of("token", csrfToken.getToken()));
        }

        // Refresh Token Rotation은 HttpOnly 쿠키와 CSRF 검증으로만 수행한다.
        @PostMapping("/reissue")
        public ResponseEntity<TokenRefreshResponse> reissue(
                        @CookieValue(name = AuthTokenCookie.NAME, required = false) String refreshToken,
                        HttpServletRequest request) {
                if (refreshToken == null || refreshToken.isBlank()) {
                        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                                        .header(org.springframework.http.HttpHeaders.SET_COOKIE,
                                                        AuthTokenCookie.clear(request.isSecure()).toString())
                                        .build();
                }
                try {
                        TokenRefreshResponse response = refreshTokenService.reissue(refreshToken);
                        return ResponseEntity.ok()
                                        .cacheControl(org.springframework.http.CacheControl.noStore())
                                        .header(org.springframework.http.HttpHeaders.SET_COOKIE,
                                                        AuthTokenCookie.issue(response.refreshToken(), request.isSecure(),
                                                                        refreshTokenTtlMillis).toString())
                                        .body(response);
                } catch (com.momo.backend.exception.CustomException error) {
                        if (!"UNAUTHORIZED".equals(error.getCode())) throw error;
                        // 만료·폐기된 Refresh Token은 브라우저 쿠키에서도 제거한다.
                        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                                        .header(org.springframework.http.HttpHeaders.SET_COOKIE,
                                                        AuthTokenCookie.clear(request.isSecure()).toString())
                                        .build();
                }
        }

        // 서비스 단위 테스트에서 사용하는 내부 헬퍼이며 HTTP 엔드포인트는 쿠키만 받는다.
        public TokenRefreshResponse reissue(TokenRefreshRequest dto) {
                return refreshTokenService.reissue(dto.refreshToken());
        }
        // 3. 로그인한 회원 정보 조회

        @GetMapping("/me")
        public ResponseEntity<UserResponse> getMyInfo(
                        Authentication authentication) {

                User user = authService.getLoginUser(
                                MemberPrincipal.requireUserId(authentication));

                return ResponseEntity.ok(new UserResponse(user));
        }

        // 4. 회원 정보 수정

        @PutMapping("/me")
        public ResponseEntity<UserResponse> updateMyInfo(
                        @Valid @RequestBody UserUpdateRequest dto,
                        Authentication authentication) {

                UserResponse response = authService.updateMyInfo(
                                MemberPrincipal.requireUserId(authentication),
                                dto);

                return ResponseEntity.ok(response);
        }

        // 5. 회원 탈퇴

        @DeleteMapping("/me")
        public ResponseEntity<String> deleteMyAccount(
                        @Valid @RequestBody UserDeleteRequest dto,
                        Authentication authentication,
                        HttpServletRequest request) {

                // 회원 탈퇴 처리
                 deletions.delete(MemberPrincipal.requireUserId(authentication), dto);

                // 인증 정보 제거
                SecurityContextHolder.clearContext();

                return ResponseEntity.ok()
                                .header(org.springframework.http.HttpHeaders.SET_COOKIE,
                                                AuthTokenCookie.clear(request.isSecure()).toString())
                                .body("회원 탈퇴가 완료되었습니다.");
        }

        // 로그아웃 및 Refresh Token 삭제
        @PostMapping("/logout")
        public ResponseEntity<Void> logout(
                        Authentication authentication,
                        HttpServletRequest request) {

                refreshTokenService.deleteByUserIdWithLock(
                                MemberPrincipal.requireUserId(authentication));

                SecurityContextHolder.clearContext();

                return ResponseEntity.noContent()
                                .header(org.springframework.http.HttpHeaders.SET_COOKIE,
                                                AuthTokenCookie.clear(request.isSecure()).toString())
                                .build();
        }

        // 7. 내가 누른 좋아요 총개수 조회

        @GetMapping("/me/likes/count")
        public ResponseEntity<Long> getMyLikeCount(
                        Authentication authentication) {

                long count = authService.getMyLikeCount(
                                MemberPrincipal.requireUserId(authentication));

                return ResponseEntity.ok(count);
        }

        // 8. 회원 아이디 중복 확인

        @GetMapping("/exists/id/{loginId}")
        public ResponseEntity<Boolean> checkLoginId(
                        @PathVariable String loginId) {

                boolean exists = authService.isMember(loginId);

                return ResponseEntity.ok(exists);
        }

        // 9. 현재 비밀번호 일치 여부 확인

        @PostMapping("/me/password-check")
        public ResponseEntity<Boolean> checkCurrentPassword(
                        @Valid @RequestBody PasswordCheckRequest dto,
                        Authentication authentication) {

                boolean result = authService.checkCurrentPassword(
                                MemberPrincipal.requireUserId(authentication),
                                dto.currentPassword());

                return ResponseEntity.ok(result);
        }

        // 10. 프로필 이미지 업로드 및 변경
        @PostMapping("/me/profile-image")
        public ResponseEntity<UserResponse> updateProfileImage(
                        @RequestParam("file") MultipartFile file,
                        Authentication authentication) throws Exception {

                // 로그인한 회원의 프로필 이미지를 Firebase Storage에 업로드
                UserResponse response = authService.updateProfileImage(
                                MemberPrincipal.requireUserId(authentication),
                                file);

                return ResponseEntity.ok(response);
        }

        // 11. 프로필 이미지 삭제
        @DeleteMapping("/me/profile-image")
        public ResponseEntity<UserResponse> removeProfileImage(
                        Authentication authentication) {

                // 로그인한 회원의 프로필 이미지 정보를 제거
                UserResponse response = authService.removeProfileImage(
                                MemberPrincipal.requireUserId(authentication));

                return ResponseEntity.ok(response);
        }

        // 12. 프로필 이미지 조회
        @GetMapping("/me/profile-image")
        public ResponseEntity<byte[]> getProfileImage(
                        Authentication authentication) {

                Long userId = MemberPrincipal.requireUserId(authentication);

                byte[] image = authService.getProfileImage(userId);

                if (image == null || image.length == 0) {
                        return ResponseEntity.notFound().build();
                }

                String contentType = authService.getProfileImageContentType(userId);

                if (contentType == null) {
                        return ResponseEntity.notFound().build();
                }

                return ResponseEntity.ok()
                                .contentType(MediaType.parseMediaType(contentType))
                                .body(image);
        }

        // 13. 커뮤니티에서 공개적으로 사용하는 회원별 프로필 이미지 조회
        @GetMapping("/users/{userId}/profile-image")
        public ResponseEntity<byte[]> getUserProfileImage(
                        @PathVariable Long userId) {

                byte[] image = authService.getProfileImageByUserId(userId);

                String contentType = authService.getProfileImageContentTypeByUserId(userId);

                if (image == null || image.length == 0 || contentType == null) {
                        return ResponseEntity.notFound().build();
                }

                return ResponseEntity.ok()
                                .contentType(MediaType.parseMediaType(contentType))
                                .body(image);
        }

}
