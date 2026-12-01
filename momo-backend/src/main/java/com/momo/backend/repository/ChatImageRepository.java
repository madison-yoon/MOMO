package com.momo.backend.repository;

import com.momo.backend.entity.ChatImage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface ChatImageRepository extends JpaRepository<ChatImage, String> {

    List<ChatImage> findByAttachedFalseAndCreatedAtBefore(LocalDateTime cutoff);

    List<ChatImage> findAllByDeletionPendingTrue();
}
