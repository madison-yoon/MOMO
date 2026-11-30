package com.momo.backend.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;

import jakarta.annotation.PostConstruct;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Value;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;

@Configuration
@Profile("!test")
public class FirebaseConfig {

    @Value("${firebase.credentials.path:config/firebase-service-account.json}")
    private String credentialsPath;

    @PostConstruct
    public void initializeFirebase() throws IOException {

        // 서비스 계정 키 파일을 읽은 뒤 사용이 끝나면 자동으로 닫습니다.
        Path serviceAccountPath = Path.of(credentialsPath);
        // A root .env is shared by commands launched from the repository root
        // and from momo-backend. Resolve the same root-relative secret in both cases.
        if (!serviceAccountPath.isAbsolute() && !Files.isRegularFile(serviceAccountPath)) {
            Path parentRelativePath = Path.of("..").resolve(serviceAccountPath).normalize();
            if (Files.isRegularFile(parentRelativePath)) {
                serviceAccountPath = parentRelativePath;
            }
        }

        try (InputStream serviceAccount = Files.newInputStream(serviceAccountPath)) {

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
}