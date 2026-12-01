package com.momo.backend.repository;

import com.momo.backend.entity.ChatMessage;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {

    List<ChatMessage> findAllByOrderByMessageIdDesc(Pageable pageable);

    List<ChatMessage> findByMessageIdLessThanOrderByMessageIdDesc(Long messageId, Pageable pageable);

    List<ChatMessage> findByMessageIdGreaterThanOrderByMessageIdAsc(Long messageId, Pageable pageable);

    Optional<ChatMessage> findFirstByOrderByMessageIdAsc();

    boolean existsByMessageTypeAndImageId(String messageType, String imageId);
}
