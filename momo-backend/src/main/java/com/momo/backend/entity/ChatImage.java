package com.momo.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** 채팅 이미지 파일의 소유자·업로드 상태를 MySQL에 보존한다. */
@Entity
@Table(name = "chat_images")
@Getter
@NoArgsConstructor
public class ChatImage {

    @Id
    @Column(name = "image_id", nullable = false, length = 36)
    private String imageId;

    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Column(name = "file_name", nullable = false, unique = true, length = 80)
    private String fileName;

    @Column(name = "content_type", nullable = false, length = 50)
    private String contentType;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "DATETIME(6)")
    private LocalDateTime createdAt;

    @Column(nullable = false)
    private boolean attached;

    @Column(name = "deletion_pending", nullable = false)
    private boolean deletionPending;

    public ChatImage(String imageId, Long ownerId, String fileName, String contentType, LocalDateTime createdAt) {
        this.imageId = imageId;
        this.ownerId = ownerId;
        this.fileName = fileName;
        this.contentType = contentType;
        this.createdAt = createdAt == null ? LocalDateTime.now(ZoneOffset.UTC) : createdAt;
        this.attached = false;
        this.deletionPending = false;
    }

    public void attach() {
        this.attached = true;
    }

    public void markDeletionPending() {
        this.deletionPending = true;
    }
}
