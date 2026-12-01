package com.momo.backend.service;

import com.momo.backend.dto.chat.ChatHistoryPage;
import com.momo.backend.dto.chat.ChatMessageResponse;
import com.momo.backend.entity.User;
import com.momo.backend.repository.ChatImageRepository;
import com.momo.backend.repository.ChatMessageRepository;
import com.momo.backend.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:chat-message-service;DB_CLOSE_DELAY=-1;MODE=MySQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "jwt.secret=TW9tb1Rlc3RPbmx5U2VjcmV0S2V5Rm9ySlZUVGVzdHMxMjM0NQ=="
})
@ActiveProfiles("test")
class ChatMessageServiceTest {

    private static final Path imageDirectory = Path.of(System.getProperty("java.io.tmpdir"), "momo-chat-message-test");

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("momo.storage.chat-image-dir", () -> imageDirectory.toString());
    }

    @Autowired ChatMessageService service;
    @Autowired ChatImageStorageService imageStorage;
    @Autowired ChatMessageRepository messages;
    @Autowired ChatImageRepository images;
    @Autowired UserRepository users;
    @Autowired ChatProfanityFilter profanityFilter;

    @BeforeEach
    void reset() throws Exception {
        Files.createDirectories(imageDirectory);
        messages.deleteAll();
        images.deleteAll();
        try (var paths = Files.walk(imageDirectory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.equals(imageDirectory)) Files.deleteIfExists(path);
            }
        }
    }

    @Test
    void keepsOnlyLatestThousandAndPagesOlderMessagesFromDatabase() {
        List<User> members = createMembers(1_005);
        List<ChatMessageResponse> sent = new ArrayList<>();
        for (int index = 0; index < members.size(); index++) {
            sent.add(service.send(members.get(index), "message " + (index + 1)));
        }

        ChatHistoryPage latest = service.getHistory(null, null);
        assertEquals(50, latest.messages().size());
        assertEquals(sent.get(955).id(), latest.messages().getFirst().id());
        assertEquals(sent.get(1_004).id(), latest.messages().getLast().id());
        assertTrue(latest.hasMore());

        ChatHistoryPage earlier = service.getHistory(latest.nextBeforeId(), 50);
        assertEquals(sent.get(905).id(), earlier.messages().getFirst().id());
        assertEquals(sent.get(954).id(), earlier.messages().getLast().id());
        assertTrue(earlier.hasMore());
        assertEquals(1_000, messages.count());

        // 새 서비스 인스턴스는 메모리 큐 없이도 동일한 MySQL 이력을 읽는다.
        ChatMessageService restarted = new ChatMessageService(profanityFilter, imageStorage, messages);
        assertEquals(latest.messages(), restarted.getHistory(null, null).messages());
    }

    @Test
    void returnsMessagesAfterReconnectCursorInBoundedPages() {
        List<User> members = createMembers(120);
        List<ChatMessageResponse> sent = new ArrayList<>();
        for (int index = 0; index < members.size(); index++) {
            sent.add(service.send(members.get(index), "message " + (index + 1)));
        }

        Long cursor = sent.get(9).id();
        ChatHistoryPage first = service.getMessagesAfter(cursor, 50);
        assertEquals(50, first.messages().size());
        assertEquals(sent.get(10).id(), first.messages().getFirst().id());
        assertEquals(sent.get(59).id(), first.messages().getLast().id());
        assertTrue(first.hasMore());

        ChatHistoryPage second = service.getMessagesAfter(first.nextAfterId(), 50);
        assertEquals(sent.get(60).id(), second.messages().getFirst().id());
        assertEquals(sent.get(109).id(), second.messages().getLast().id());
        assertTrue(second.hasMore());

        ChatHistoryPage last = service.getMessagesAfter(second.nextAfterId(), 50);
        assertEquals(sent.subList(110, 120).stream().map(ChatMessageResponse::id).toList(),
                last.messages().stream().map(ChatMessageResponse::id).toList());
        assertFalse(last.hasMore());
    }

    @Test
    void rejectsFourthMessageWithinThreeSecondsWithoutStoringIt() {
        User member = createMembers(1).getFirst();
        service.send(member, "one");
        service.send(member, "two");
        service.send(member, "three");
        ChatRuleViolationException exception = assertThrows(
                ChatRuleViolationException.class,
                () -> service.send(member, "four"));

        assertEquals("RATE_LIMITED", exception.getCode());
        assertEquals(3, service.getHistory(null, 50).messages().size());
    }

    @Test
    void rejectsBannedAndOverlongMessages() {
        User bannedMember = createMembers(1).getFirst();
        ChatRuleViolationException profanity = assertThrows(
                ChatRuleViolationException.class,
                () -> service.send(bannedMember, "씨발"));
        assertEquals("BANNED_WORD", profanity.getCode());
        assertTrue(service.getHistory(null, 50).messages().isEmpty());

        User longMessageMember = createMembers(1).getFirst();
        ChatRuleViolationException tooLong = assertThrows(
                ChatRuleViolationException.class,
                () -> service.send(longMessageMember, "😀".repeat(501)));
        assertEquals("MESSAGE_TOO_LONG", tooLong.getCode());
        assertTrue(service.getHistory(null, 50).messages().isEmpty());
    }

    @Test
    void allowsOnlyAuthorToDeleteStoredMessage() {
        List<User> members = createMembers(2);
        User author = members.get(0);
        User anotherMember = members.get(1);
        ChatMessageResponse message = service.send(author, "hello");

        ChatRuleViolationException exception = assertThrows(
                ChatRuleViolationException.class,
                () -> service.deleteOwnMessage(anotherMember, message.id()));
        assertEquals("NOT_MESSAGE_OWNER", exception.getCode());
        assertEquals(1, service.getHistory(null, 50).messages().size());

        service.deleteOwnMessage(author, message.id());
        assertFalse(service.getHistory(null, 50).messages().stream()
                .anyMatch(item -> item.id() == message.id()));
    }

    @Test
    void imageMessagesAndOwnershipRemainValidAfterServiceRecreation() throws Exception {
        User author = createMembers(1).getFirst();
        ByteArrayOutputStream imageBytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", imageBytes);
        String imageId = imageStorage.store(
                new MockMultipartFile("file", "photo.png", "image/png", imageBytes.toByteArray()),
                author.getUserId());

        ChatMessageResponse message = service.sendImage(author, imageId);
        assertEquals("IMAGE", message.messageType());
        assertTrue(service.containsImage(imageId));
        assertEquals(message.id(), service.getHistory(null, null).messages().getFirst().id());

        ChatMessageService restarted = new ChatMessageService(profanityFilter, imageStorage, messages);
        assertTrue(restarted.containsImage(imageId));
        assertEquals(imageId, restarted.getHistory(null, null).messages().getFirst().imageId());
        assertTrue(imageStorage.read(imageId).bytes().length > 0);

        restarted.deleteOwnMessage(author, message.id());
        assertFalse(restarted.containsImage(imageId));
        assertTrue(restarted.getHistory(null, null).messages().isEmpty());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> imageStorage.read(imageId));
        assertEquals(1, imageStorage.cleanupExpiredUploadsAndPendingDeletes());
    }

    private List<User> createMembers(int count) {
        List<User> members = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            String suffix = UUID.randomUUID().toString().replace("-", "");
            members.add(new User(
                    "m" + suffix.substring(0, 12),
                    "test-hash",
                    "n" + suffix.substring(0, 8),
                    suffix + "@example.test"));
        }
        return users.saveAllAndFlush(members);
    }
}
