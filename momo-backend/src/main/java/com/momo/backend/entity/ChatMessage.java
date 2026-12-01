package com.momo.backend.entity;

import com.momo.backend.dto.chat.ChatMessageResponse;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** 공용 채팅 메시지는 프로세스 메모리가 아닌 MySQL에 보관한다. */
@Entity
@Table(name = "chat_messages", indexes = {
        @Index(name = "ix_chat_messages_user_message", columnList = "user_id, message_id"),
        @Index(name = "ix_chat_messages_created_message", columnList = "created_at, message_id")
})
@Getter
@NoArgsConstructor
public class ChatMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "message_id")
    private Long messageId;

    // 계정 삭제 시 메시지 행도 DB FK의 ON DELETE CASCADE로 제거한다.
    @Column(name = "user_id", nullable = false)
    private Long userId;

    // 회원 탈퇴·닉네임 변경 뒤에도 당시 표시 이름을 재구성할 수 있도록 스냅샷을 저장한다.
    @Column(nullable = false, length = 12)
    private String nickname;

    @Column(name = "profile_image_available", nullable = false)
    private boolean profileImageAvailable;

    @Column(nullable = false, length = 2000)
    private String content;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "DATETIME(6)")
    private LocalDateTime createdAt;

    @Column(name = "message_type", nullable = false, length = 10)
    private String messageType;

    @Column(name = "image_id", length = 36)
    private String imageId;

    public ChatMessage(Long userId, String nickname, boolean profileImageAvailable,
                       String content, String messageType, String imageId) {
        this.userId = userId;
        this.nickname = nickname;
        this.profileImageAvailable = profileImageAvailable;
        this.content = content;
        this.messageType = messageType;
        this.imageId = imageId;
        this.createdAt = LocalDateTime.now(ZoneOffset.UTC);
    }

    public ChatMessageResponse toResponse() {
        return new ChatMessageResponse(
                messageId,
                userId,
                nickname,
                profileImageAvailable,
                content,
                createdAt.toInstant(ZoneOffset.UTC).toString(),
                messageType,
                imageId
        );
    }
}
