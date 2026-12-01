package com.momo.backend.repository;

import com.momo.backend.entity.ChatMessage;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {

    List<ChatMessage> findAllByOrderByMessageIdAsc(Pageable pageable);

    List<ChatMessage> findByMessageIdLessThanOrderByMessageIdDesc(Long messageId, Pageable pageable);

    List<ChatMessage> findByMessageIdGreaterThanOrderByMessageIdAsc(Long messageId, Pageable pageable);

    boolean existsByMessageTypeAndImageId(String messageType, String imageId);
}
