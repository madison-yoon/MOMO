package com.momo.backend.service;

import com.momo.backend.entity.User;
import com.momo.backend.repository.ChatImageRepository;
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
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:chat-image-quota;DB_CLOSE_DELAY=-1;MODE=MySQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "jwt.secret=TW9tb1Rlc3RPbmx5U2VjcmV0S2V5Rm9ySlZUVGVzdHMxMjM0NQ=="
})
@ActiveProfiles("test")
class ChatImageStorageQuotaTest {
    private static final Path directory = Path.of(System.getProperty("java.io.tmpdir"), "momo-chat-image-quota-test");

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("momo.storage.chat-image-dir", () -> directory.toString());
    }

    @Autowired ChatImageRepository images;
    @Autowired UserRepository users;

    @BeforeEach
    void reset() throws Exception {
        Files.createDirectories(directory);
        images.deleteAll();
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.equals(directory)) Files.deleteIfExists(path);
            }
        }
    }

    MockMultipartFile png() throws IOException {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return new MockMultipartFile("file", "image.png", "image/png", bytes.toByteArray());
    }

    long ownerId() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        return users.saveAndFlush(new User(
                "m" + suffix.substring(0, 12), "test-hash",
                "n" + suffix.substring(0, 8), suffix + "@example.test")).getUserId();
    }

    ChatImageStorageService service() {
        return new ChatImageStorageService(directory.toString(), images, Clock.systemUTC());
    }

    void status(int expected, org.junit.jupiter.api.function.Executable action) {
        assertEquals(expected, assertThrows(ResponseStatusException.class, action).getStatusCode().value());
    }

    @Test
    void rollingWindowAllowsTenAndExpiresAtExactlySixtySecondsPerMember() throws Exception {
        var now = new AtomicReference<>(Instant.parse("2026-11-15T00:00:00Z"));
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> now.get());
        var storage = new ChatImageStorageService(directory.toString(), images, clock);
        long firstOwner = ownerId();
        long secondOwner = ownerId();

        for (int i = 0; i < 10; i++) storage.store(png(), firstOwner);
        status(429, () -> storage.store(png(), firstOwner));
        storage.store(png(), secondOwner);
        now.set(now.get().plusSeconds(59));
        status(429, () -> storage.store(png(), firstOwner));
        now.set(now.get().plusSeconds(1));
        storage.store(png(), firstOwner);
    }

    @Test
    void failedValidationAndWritesConsumeAttemptsButDoNotConsumeFileCapacity() throws Exception {
        long owner = ownerId();
        var storage = new ChatImageStorageService(directory.toString(), images, Clock.systemUTC()) {
            @Override void writeTemporaryImage(Path temporary, byte[] bytes) throws IOException {
                Files.write(temporary, new byte[]{1});
                throw new IOException("test write failure");
            }
        };
        for (int i = 0; i < 5; i++) status(400, () -> storage.store(null, owner));
        for (int i = 0; i < 5; i++) assertThrows(IllegalStateException.class, () -> storage.store(png(), owner));
        status(429, () -> storage.store(png(), owner));
        assertEquals(0, storage.directoryUsageBytes());
    }

    @Test
    void concurrentSameMemberRequestsCannotBypassTenAttempts() throws Exception {
        long owner = ownerId();
        var storage = service();
        assertEquals(10, parallelUploads(storage, 16, List.of(owner)));
        try (var files = Files.list(directory)) { assertEquals(10, files.count()); }
    }

    @Test
    void concurrentDifferentMembersCannotConsumeTheSameRemainingCapacity() throws Exception {
        int size = png().getBytes().length;
        var storage = new ChatImageStorageService(directory.toString(), images, Clock.systemUTC()) {
            @Override long directoryUsageBytes() throws IOException {
                return MAX_DIRECTORY_BYTES - size + super.directoryUsageBytes();
            }
            @Override long usableSpaceBytes() { return Long.MAX_VALUE; }
        };
        List<Long> owners = new ArrayList<>();
        for (int i = 0; i < 8; i++) owners.add(ownerId());
        assertEquals(1, parallelUploads(storage, 8, owners));
        try (var files = Files.list(directory)) { assertEquals(1, files.count()); }
    }

    int parallelUploads(ChatImageStorageService storage, int count, List<Long> owners) throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var results = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < count; i++) {
                long owner = owners.size() == 1 ? owners.getFirst() : owners.get(i);
                results.add(pool.submit(() -> {
                    start.await();
                    try { storage.store(png(), owner); return true; }
                    catch (ResponseStatusException error) {
                        assertEquals(owners.size() == 1 ? 429 : 507, error.getStatusCode().value());
                        return false;
                    }
                }));
            }
            start.countDown();
            int successes = 0;
            for (var result : results) if (result.get(10, java.util.concurrent.TimeUnit.SECONDS)) successes++;
            return successes;
        }
    }

    @Test
    void directoryLimitAllowsExactBoundaryAndRejectsOneByteOver() throws Exception {
        long firstOwner = ownerId();
        long secondOwner = ownerId();
        int size = png().getBytes().length;
        var used = new java.util.concurrent.atomic.AtomicLong(ChatImageStorageService.MAX_DIRECTORY_BYTES - size);
        var storage = new ChatImageStorageService(directory.toString(), images, Clock.systemUTC()) {
            @Override long directoryUsageBytes() { return used.get(); }
            @Override long usableSpaceBytes() { return Long.MAX_VALUE; }
        };
        storage.store(png(), firstOwner);
        used.incrementAndGet();
        status(507, () -> storage.store(png(), secondOwner));
    }

    @Test
    void restartKeepsKnownMetadataAndPreservesUnknownFilesUntilExplicitCleanup() throws Exception {
        long owner = ownerId();
        var first = service();
        String id = first.store(png(), owner);
        first.attachToMessage(id, owner);
        Path known = directory.resolve(id + ".png");
        Path unknown = Files.write(directory.resolve("untracked.png"), new byte[13]);
        Files.createDirectories(directory.resolve("old"));
        Files.write(directory.resolve("old/upload-leftover.tmp"), new byte[17]);

        var restarted = service();
        assertEquals(3 * png().getSize() + 30, restarted.directoryUsageBytes());
        assertTrue(restarted.read(id).bytes().length > 0);
        assertTrue(Files.exists(known));
        assertTrue(Files.exists(unknown));
        restarted.store(png(), ownerId());
        assertTrue(Files.exists(unknown));
        assertTrue(Files.exists(directory.resolve("old/upload-leftover.tmp")));
    }

    @Test
    void pendingDeleteRemainsInQuotaUntilRetryRemovesTheFile() throws Exception {
        long owner = ownerId();
        var storage = service();
        String id = storage.store(png(), owner);
        storage.attachToMessage(id, owner);
        Path file = directory.resolve(id + ".png");
        Files.delete(file);
        Files.createDirectory(file);
        Path blocker = Files.write(file.resolve("blocker"), new byte[19]);
        storage.delete(id);
        assertEquals(19, storage.directoryUsageBytes());

        Files.delete(blocker);
        Files.delete(file);
        Files.write(file, png().getBytes());
        assertEquals(1, storage.cleanupExpiredUploadsAndPendingDeletes());
        assertFalse(Files.exists(file));
        assertTrue(images.findById(id).isEmpty());
    }

    @Test
    void insufficientDiskAndDiskProbeFailureRejectWithoutCreatingImageFiles() throws Exception {
        long owner = ownerId();
        var space = new java.util.concurrent.atomic.AtomicLong(png().getSize() - 1);
        var storage = new ChatImageStorageService(directory.toString(), images, Clock.systemUTC()) {
            @Override long usableSpaceBytes() throws IOException {
                if (space.get() < 0) throw new IOException("test probe failure");
                return space.get();
            }
        };
        status(507, () -> storage.store(png(), owner));
        space.set(-1);
        status(503, () -> storage.store(png(), owner));
        assertEquals(0, storage.directoryUsageBytes());
        space.set(png().getSize());
        storage.store(png(), owner);
    }

    @Test
    void unreadableInventoryFailsClosedAndPreservesExistingFiles() throws Exception {
        long owner = ownerId();
        Path existing = Files.write(directory.resolve("unknown"), new byte[11]);
        var storage = new ChatImageStorageService(directory.toString(), images, Clock.systemUTC()) {
            @Override long directoryUsageBytes() throws IOException { throw new IOException("test inventory failure"); }
        };
        status(503, () -> storage.store(png(), owner));
        assertEquals(11, Files.size(existing));
        try (var files = Files.list(directory)) { assertEquals(1, files.count()); }
    }
}
