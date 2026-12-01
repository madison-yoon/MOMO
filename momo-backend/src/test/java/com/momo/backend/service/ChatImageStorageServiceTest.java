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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Comparator;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:chat-image-storage;DB_CLOSE_DELAY=-1;MODE=MySQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "jwt.secret=TW9tb1Rlc3RPbmx5U2VjcmV0S2V5Rm9ySlZUVGVzdHMxMjM0NQ=="
})
@ActiveProfiles("test")
class ChatImageStorageServiceTest {

    private static final Path storageDirectory = Path.of(System.getProperty("java.io.tmpdir"), "momo-chat-image-storage-test");

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("momo.storage.chat-image-dir", () -> storageDirectory.toString());
    }

    @Autowired ChatImageStorageService service;
    @Autowired ChatImageRepository images;
    @Autowired UserRepository users;

    @BeforeEach
    void resetStorage() throws Exception {
        Files.createDirectories(storageDirectory);
        images.deleteAll();
        if (Files.exists(storageDirectory)) {
            try (var paths = Files.walk(storageDirectory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    if (!path.equals(storageDirectory)) Files.deleteIfExists(path);
                }
            }
        }
    }

    @Test
    void validatesRealImageBytesAndOnlyUploaderCanAttachOrRead() throws Exception {
        long owner = ownerId();
        long other = ownerId();
        String imageId = service.store(pngFile("renamed.exe"), owner);

        assertThrows(ChatRuleViolationException.class, () -> service.attachToMessage(imageId, other));
        assertThrows(ResponseStatusException.class, () -> service.read(imageId));

        service.attachToMessage(imageId, owner);
        ChatImageStorageService.ImageContent image = service.read(imageId);
        assertEquals("image/png", image.contentType());
        assertTrue(image.bytes().length > 0);
        assertThrows(ChatRuleViolationException.class, () -> service.attachToMessage(imageId, owner));

        service.delete(imageId);
        assertThrows(ResponseStatusException.class, () -> service.read(imageId));
        assertTrue(images.findById(imageId).orElseThrow().isDeletionPending());
        assertEquals(1, service.cleanupExpiredUploadsAndPendingDeletes());
        assertTrue(images.findById(imageId).isEmpty());
    }

    @Test
    void rejectsSvgSpoofedImageAndFilesOverFiveMegabytes() throws Exception {
        long owner = ownerId();
        MockMultipartFile svg = new MockMultipartFile("file", "vector.png", "image/png",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".getBytes());
        assertThrows(ResponseStatusException.class, () -> service.store(svg, owner));

        MockMultipartFile fakePng = new MockMultipartFile("file", "fake.png", "image/png",
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1});
        assertThrows(ResponseStatusException.class, () -> service.store(fakePng, owner));

        MockMultipartFile oversized = new MockMultipartFile("file", "large.png", "image/png",
                new byte[(int) ChatImageStorageService.MAX_IMAGE_BYTES + 1]);
        assertThrows(ResponseStatusException.class, () -> service.store(oversized, owner));
    }

    @Test
    void databaseMetadataRestoresImageAfterCreatingANewServiceInstance() throws Exception {
        long owner = ownerId();
        String imageId = service.store(pngFile("old.png"), owner);
        service.attachToMessage(imageId, owner);
        Path oldFile = storageDirectory.resolve(imageId + ".png");

        ChatImageStorageService restarted = new ChatImageStorageService(
                storageDirectory.toString(), images, Clock.systemUTC());

        assertEquals("image/png", restarted.read(imageId).contentType());
        assertTrue(Files.exists(oldFile));
        assertEquals(owner, images.findById(imageId).orElseThrow().getOwnerId());
    }

    @Test
    void deletionPendingIsRetriedAfterFilesystemFailureAndUnknownFilesArePreserved() throws Exception {
        long owner = ownerId();
        String imageId = service.store(pngFile("image.png"), owner);
        service.attachToMessage(imageId, owner);
        Path file = storageDirectory.resolve(imageId + ".png");

        Files.delete(file);
        Files.createDirectory(file);
        Path blocker = Files.writeString(file.resolve("blocker"), "test only");
        Path unknown = Files.writeString(storageDirectory.resolve("untracked-existing.jpg"), "preserve");

        service.delete(imageId);
        assertEquals(0, service.cleanupExpiredUploadsAndPendingDeletes());
        assertTrue(images.findById(imageId).orElseThrow().isDeletionPending());
        assertThrows(ResponseStatusException.class, () -> service.read(imageId));

        Files.delete(blocker);
        Files.delete(file);
        Files.write(file, pngFile("replacement.png").getBytes());
        assertEquals(1, service.cleanupExpiredUploadsAndPendingDeletes());
        assertFalse(Files.exists(file));
        assertTrue(Files.exists(unknown));
        assertTrue(images.findById(imageId).isEmpty());
    }

    @Test
    void ignoresClientPathAndRejectsTraversalImageIdentifiers() throws Exception {
        long owner = ownerId();
        String id = service.store(pngFile("../../outside.exe"), owner);
        assertTrue(id.matches("[0-9a-f-]{36}"));
        assertTrue(Files.exists(storageDirectory.resolve(id + ".png")));
        assertThrows(ChatRuleViolationException.class, () -> service.attachToMessage("../../outside", owner));
        assertThrows(ResponseStatusException.class, () -> service.read("../../outside"));
    }

    @Test
    void checksActualByteLengthEvenWhenMultipartSizeIsUnderreported() throws Exception {
        long owner = ownerId();
        var file = org.mockito.Mockito.spy(new MockMultipartFile("file", "image.png", "image/png",
                new byte[(int) ChatImageStorageService.MAX_IMAGE_BYTES + 1]));
        org.mockito.Mockito.when(file.getSize()).thenReturn(1L);
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.store(file, owner));
        assertEquals(413, error.getStatusCode().value());
    }

    @Test
    void acceptsActualJpegAndRejectsMalformedWebpContainer() throws Exception {
        long owner = ownerId();
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "jpg", bytes);
        String jpeg = service.store(new MockMultipartFile("file", "spoof.png", "image/png", bytes.toByteArray()), owner);
        service.attachToMessage(jpeg, owner);
        assertEquals("image/jpeg", service.read(jpeg).contentType());

        byte[] malformed = new byte[30];
        System.arraycopy("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, malformed, 0, 4);
        System.arraycopy("WEBP".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, malformed, 8, 4);
        assertThrows(ResponseStatusException.class, () -> service.store(
                new MockMultipartFile("file", "fake.webp", "image/webp", malformed), owner));
    }

    @Test
    void removesPartialTemporaryFileWhenWritingFails() throws Exception {
        long owner = ownerId();
        Path existing = Files.writeString(storageDirectory.resolve("existing-untracked.png"), "preserve");
        var failing = new ChatImageStorageService(storageDirectory.toString(), images, Clock.systemUTC()) {
            @Override void writeTemporaryImage(Path temporary, byte[] bytes) throws java.io.IOException {
                Files.write(temporary, new byte[]{1, 2, 3});
                throw new java.io.IOException("simulated partial write");
            }
        };
        assertThrows(IllegalStateException.class, () -> failing.store(pngFile("upload.png"), owner));
        try (var files = Files.list(storageDirectory)) {
            assertEquals(java.util.List.of(existing), files.toList());
        }
        String id = service.store(pngFile("retry.png"), owner);
        service.attachToMessage(id, owner);
        assertTrue(service.read(id).bytes().length > 0);
        assertTrue(Files.exists(existing));
    }

    private long ownerId() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        User user = new User(
                "m" + suffix.substring(0, 12),
                "test-hash",
                "n" + suffix.substring(0, 8),
                suffix + "@example.test");
        return users.saveAndFlush(user).getUserId();
    }

    private MockMultipartFile pngFile(String name) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return new MockMultipartFile("file", name, "image/png", bytes.toByteArray());
    }
}
