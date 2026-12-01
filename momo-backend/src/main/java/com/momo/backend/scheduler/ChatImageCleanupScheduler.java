package com.momo.backend.scheduler;

import com.momo.backend.service.ChatImageStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 만료 업로드와 삭제 대기 파일을 재시도해 프로세스 종료 후에도 정리 작업을 복구한다. */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "momo.chat.image.cleanup.enabled", havingValue = "true", matchIfMissing = true)
public class ChatImageCleanupScheduler {

    private final ChatImageStorageService storage;

    @Scheduled(
            fixedDelayString = "${momo.chat.image.cleanup.interval-ms:60000}",
            initialDelayString = "${momo.chat.image.cleanup.initial-delay-ms:60000}")
    public void cleanup() {
        try {
            int removed = storage.cleanupExpiredUploadsAndPendingDeletes();
            if (removed > 0) {
                log.info("채팅 이미지 정리 완료: {}개", removed);
            }
        } catch (RuntimeException failure) {
            // 파일 경로, 회원 데이터, 이미지 본문 등 민감 정보는 로그에 넣지 않는다.
            log.warn("채팅 이미지 정리 작업 실패: {}", failure.getClass().getSimpleName());
        }
    }
}
