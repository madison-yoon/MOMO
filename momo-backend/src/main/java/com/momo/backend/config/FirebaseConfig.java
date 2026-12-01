package com.momo.backend.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;

import jakarta.annotation.PostConstruct;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Value;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Configuration
@Profile("!test")
public class FirebaseConfig {

    @Value("${firebase.credentials.path:config/firebase-service-account.json}")
    private String credentialsPath;

    @PostConstruct
    public void initializeFirebase() throws IOException {

        // 서비스 계정 키 파일을 읽은 뒤 사용이 끝나면 자동으로 닫습니다.
        Path serviceAccountPath = resolveCredentialsPath();
        try (FileInputStream serviceAccount =
                     new FileInputStream(serviceAccountPath.toFile())) {

            // Firebase Admin SDK 인증 정보와 Storage 버킷을 설정합니다.
            FirebaseOptions options = FirebaseOptions.builder()
                    .setCredentials(GoogleCredentials.fromStream(serviceAccount))
                    .setStorageBucket("momo-ca07b.firebasestorage.app")
                    .build();

            // Firebase가 중복 초기화되지 않도록 최초 1회만 실행합니다.
            if (FirebaseApp.getApps().isEmpty()) {
                FirebaseApp.initializeApp(options);
            }
        }
    }

    /**
     * Supports the new root config directory and the legacy backend/config location.
     * Docker supplies an absolute read-only secret mount path.
     */
    private Path resolveCredentialsPath() throws IOException {
        Path configured = Path.of(credentialsPath);
        if (!configured.isAbsolute()) {
            configured = Path.of("").toAbsolutePath().resolve(configured).normalize();
        }
        if (Files.isRegularFile(configured)) {
            return configured;
        }

        String fileName = Path.of(credentialsPath).getFileName().toString();
        Path workingDirectory = Path.of("").toAbsolutePath();
        Path[] fallbackPaths = {
                workingDirectory.resolve("momo-backend/config").resolve(fileName),
                workingDirectory.resolve("config").resolve(fileName),
                workingDirectory.resolve("../momo-backend/config").resolve(fileName)
        };
        for (Path fallback : fallbackPaths) {
            Path candidate = fallback.normalize();
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IOException("Firebase service account file was not found in the configured or legacy local paths.");
    }
}