package com.momo.backend.service;

import com.momo.backend.dto.chat.ChatHistoryPage;
import com.momo.backend.dto.chat.ChatMessageResponse;
import com.momo.backend.entity.ChatMessage;
import com.momo.backend.entity.User;
import com.momo.backend.repository.ChatMessageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 공용 채팅의 DB 영속화, 입력 검증, 속도 제한, 본인 삭제를 담당한다. */
@Service
@RequiredArgsConstructor
public class ChatMessageService {

    private static final int MAX_STORED_MESSAGES = 1_000;
    private static final int DEFAULT_PAGE_SIZE = 50;
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_MESSAGE_CODE_POINTS = 500;
    private static final long RATE_WINDOW_NANOS = 3_000_000_000L;
    private static final int MAX_MESSAGES_PER_WINDOW = 3;

    private final ChatProfanityFilter profanityFilter;
    private final ChatImageStorageService imageStorageService;
    private final ChatMessageRepository messages;

    // 단일 EC2 인스턴스의 짧은 요청 제한만 메모리에 둔다. 메시지·소유권·이력은 MySQL에 저장한다.
    private final Map<Long, Deque<Long>> memberSendTimes = new ConcurrentHashMap<>();

    /** 검증된 회원 정보로만 작성자를 구성하고, 허용된 메시지를 영속 저장한다. */
    @Transactional
    public synchronized ChatMessageResponse send(User user, String rawContent) {
        if (user == null || user.getUserId() == null) {
            throw new ChatRuleViolationException("MEMBER_NOT_FOUND", "회원 정보를 확인할 수 없습니다.");
        }
        String content = validateText(rawContent);
        enforceRateLimit(user.getUserId());

        ChatMessage saved = messages.saveAndFlush(new ChatMessage(
                user.getUserId(),
                user.getNickname(),
                user.getProfileImage() != null && !user.getProfileImage().isBlank(),
                content,
                "TEXT",
                null
        ));
        removeOverflowMessages();
        return saved.toResponse();
    }

    /** 업로더를 확인하고 일반 메시지와 같은 제한 및 영속 보관 정책을 적용한다. */
    @Transactional
    public synchronized ChatMessageResponse sendImage(User user, String imageId) {
        if (user == null || user.getUserId() == null) {
            throw new ChatRuleViolationException("MEMBER_NOT_FOUND", "회원 정보를 확인할 수 없습니다.");
        }
        if (imageId == null || imageId.isBlank()) {
            throw new ChatRuleViolationException("IMAGE_UNAVAILABLE", "이미지를 사용할 수 없습니다.");
        }
        enforceRateLimit(user.getUserId());
        imageStorageService.attachToMessage(imageId, user.getUserId());

        ChatMessage saved = messages.saveAndFlush(new ChatMessage(
                user.getUserId(),
                user.getNickname(),
                user.getProfileImage() != null && !user.getProfileImage().isBlank(),
                "",
                "IMAGE",
                imageId
        ));
        removeOverflowMessages();
        return saved.toResponse();
    }

    /** 첫 화면은 최근 50개, 추가 조회는 전달된 ID보다 오래된 페이지를 반환한다. */
    @Transactional(readOnly = true)
    public ChatHistoryPage getHistory(Long beforeId, Integer requestedSize) {
        int pageSize = normalizePageSize(requestedSize);
        var pageable = PageRequest.of(0, pageSize + 1);
        List<ChatMessage> eligible = beforeId == null
                ? messages.findAllByOrderByMessageIdDesc(pageable)
                : messages.findByMessageIdLessThanOrderByMessageIdDesc(beforeId, pageable);

        boolean hasMore = eligible.size() > pageSize;
        List<ChatMessage> page = new ArrayList<>(eligible.subList(0, Math.min(pageSize, eligible.size())));
        java.util.Collections.reverse(page);
        List<ChatMessageResponse> response = page.stream().map(ChatMessage::toResponse).toList();
        Long nextBeforeId = response.isEmpty() ? null : response.getFirst().id();
        return new ChatHistoryPage(response, hasMore, nextBeforeId, null);
    }

    /** 재연결 시 마지막 수신 ID 이후의 영속 메시지를 작은 페이지로 이어서 반환한다. */
    @Transactional(readOnly = true)
    public ChatHistoryPage getMessagesAfter(Long afterId, Integer requestedSize) {
        int pageSize = normalizePageSize(requestedSize);
        long cursor = afterId == null ? 0 : Math.max(0, afterId);
        List<ChatMessage> eligible = messages.findByMessageIdGreaterThanOrderByMessageIdAsc(
                cursor, PageRequest.of(0, pageSize + 1));

        boolean hasMore = eligible.size() > pageSize;
        List<ChatMessageResponse> response = eligible.stream()
                .limit(pageSize)
                .map(ChatMessage::toResponse)
                .toList();
        Long nextAfterId = response.isEmpty() ? cursor : response.getLast().id();
        return new ChatHistoryPage(response, hasMore, null, nextAfterId);
    }

    /** 보관 중인 메시지만 작성자 ID를 대조해 삭제하고, 이미지 정리는 DB 커밋 후 수행한다. */
    @Transactional
    public synchronized void deleteOwnMessage(User user, long messageId) {
        ChatMessage target = messages.findById(messageId)
                .orElseThrow(() -> new ChatRuleViolationException("MESSAGE_NOT_FOUND", "메시지를 찾을 수 없습니다."));

        if (user == null || user.getUserId() == null || !target.getUserId().equals(user.getUserId())) {
            throw new ChatRuleViolationException("NOT_MESSAGE_OWNER", "본인이 작성한 메시지만 삭제할 수 있습니다.");
        }
        messages.delete(target);
        if ("IMAGE".equals(target.getMessageType()) && target.getImageId() != null) {
            // 파일 삭제는 image metadata를 먼저 deletion_pending으로 커밋한 뒤 처리한다.
            imageStorageService.delete(target.getImageId());
        }
    }

    /** 이미지 URL은 메시지에 실제 연결된 이미지에 대해서만 노출한다. */
    @Transactional(readOnly = true)
    public boolean containsImage(String imageId) {
        return imageId != null && messages.existsByMessageTypeAndImageId("IMAGE", imageId);
    }

    private String validateText(String rawContent) {
        if (rawContent == null || rawContent.isBlank()) {
            throw new ChatRuleViolationException("EMPTY_MESSAGE", "메시지를 입력해 주세요.");
        }
        String content = rawContent.strip();
        if (content.codePointCount(0, content.length()) > MAX_MESSAGE_CODE_POINTS) {
            throw new ChatRuleViolationException("MESSAGE_TOO_LONG", "메시지는 500자 이하로 입력해 주세요.");
        }
        if (profanityFilter.containsBannedWord(content)) {
            throw new ChatRuleViolationException("BANNED_WORD", "금칙어가 포함된 메시지는 보낼 수 없습니다.");
        }
        return content;
    }

    /** 최근 1,000개만 보관하고 오래된 이미지 파일 삭제는 커밋 후 정리 서비스가 처리한다. */
    private void removeOverflowMessages() {
        while (messages.count() > MAX_STORED_MESSAGES) {
            ChatMessage oldest = messages.findFirstByOrderByMessageIdAsc().orElse(null);
            if (oldest == null) return;
            messages.delete(oldest);
            if ("IMAGE".equals(oldest.getMessageType()) && oldest.getImageId() != null) {
                imageStorageService.delete(oldest.getImageId());
            }
        }
    }

    private int normalizePageSize(Integer requestedSize) {
        if (requestedSize == null || requestedSize < 1) return DEFAULT_PAGE_SIZE;
        return Math.min(requestedSize, MAX_PAGE_SIZE);
    }

    private void enforceRateLimit(Long userId) {
        long now = System.nanoTime();
        Deque<Long> sendTimes = memberSendTimes.computeIfAbsent(userId, ignored -> new ArrayDeque<>());
        synchronized (sendTimes) {
            while (!sendTimes.isEmpty() && now - sendTimes.peekFirst() >= RATE_WINDOW_NANOS) {
                sendTimes.removeFirst();
            }
            if (sendTimes.size() >= MAX_MESSAGES_PER_WINDOW) {
                throw new ChatRuleViolationException("RATE_LIMITED", "최근 3초 동안 최대 3개 메시지만 보낼 수 있습니다.");
            }
            sendTimes.addLast(now);
        }

        // 사용이 끝난 회원별 버킷은 제거하여 장기 실행 시 메모리가 누적되지 않게 한다.
        Iterator<Map.Entry<Long, Deque<Long>>> iterator = memberSendTimes.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Long, Deque<Long>> entry = iterator.next();
            Deque<Long> times = entry.getValue();
            synchronized (times) {
                if (times.isEmpty()) memberSendTimes.remove(entry.getKey(), times);
            }
        }
    }
}
