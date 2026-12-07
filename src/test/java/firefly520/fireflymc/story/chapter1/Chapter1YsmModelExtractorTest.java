package firefly520.fireflymc.story.chapter1;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Chapter1YsmModelExtractorTest {
    @TempDir
    Path tempDir;

    @Test
    void bundledResourceExistsAndTargetPathMatchesYsmCustomConvention() throws IOException {
        Path target = Chapter1YsmModelExtractor.resolveTargetPath(tempDir);
        assertEquals(
            tempDir.resolve("yes_steve_model").resolve("custom").resolve("流萤-春日手信v1.0.ysm"),
            target
        );

        try (InputStream stream =
            Chapter1YsmModelExtractor.class.getResourceAsStream(Chapter1Ids.YSM_FIREFLY_RESOURCE_PATH)) {
            assertNotNull(stream, "Bundled .ysm resource must be present on classpath");
            byte[] bytes = stream.readAllBytes();
            assertTrue(bytes.length > 100_000, "Bundled .ysm should not be truncated");
        }
    }

    @Test
    void extractsWhenMissingAndSkipsReloadWhenYsmNotLoaded() throws IOException {
        byte[] payload = "firefly-ysm-v1".getBytes(StandardCharsets.UTF_8);
        AtomicInteger reloadCalls = new AtomicInteger();

        var result = Chapter1YsmModelExtractor.extractAndReload(
            tempDir,
            true,
            () -> new ByteArrayInputStream(payload),
            () -> false,
            () -> {
                reloadCalls.incrementAndGet();
                return true;
            }
        );

        assertEquals(Chapter1YsmModelExtractor.ExtractionStatus.WRITTEN, result.status());
        assertEquals(Chapter1YsmModelExtractor.ReloadStatus.YSM_NOT_LOADED, result.reloadStatus());
        assertTrue(Files.isRegularFile(result.targetPath()));
        assertArrayEquals(payload, Files.readAllBytes(result.targetPath()));
        assertEquals(0, reloadCalls.get());
    }

    @Test
    void skipsWriteAndReloadWhenExistingHashMatches() throws IOException {
        byte[] payload = "firefly-ysm-identical".getBytes(StandardCharsets.UTF_8);
        Path target = Chapter1YsmModelExtractor.resolveTargetPath(tempDir);
        Files.createDirectories(target.getParent());
        Files.write(target, payload);

        AtomicInteger reloadCalls = new AtomicInteger();
        var result = Chapter1YsmModelExtractor.extractAndReload(
            tempDir,
            true,
            () -> new ByteArrayInputStream(payload),
            () -> true,
            () -> {
                reloadCalls.incrementAndGet();
                return true;
            }
        );

        assertEquals(Chapter1YsmModelExtractor.ExtractionStatus.SKIPPED_UNCHANGED, result.status());
        assertEquals(Chapter1YsmModelExtractor.ReloadStatus.NOT_NEEDED, result.reloadStatus());
        assertEquals(0, reloadCalls.get());
    }

    @Test
    void overwritesAtomicallyAndTriggersReloadWhenHashDiffers() throws IOException {
        byte[] oldPayload = "old-ysm-content".getBytes(StandardCharsets.UTF_8);
        byte[] newPayload = "new-ysm-content-v2".getBytes(StandardCharsets.UTF_8);
        Path target = Chapter1YsmModelExtractor.resolveTargetPath(tempDir);
        Files.createDirectories(target.getParent());
        Files.write(target, oldPayload);

        AtomicInteger reloadCalls = new AtomicInteger();
        var result = Chapter1YsmModelExtractor.extractAndReload(
            tempDir,
            true,
            () -> new ByteArrayInputStream(newPayload),
            () -> true,
            () -> {
                reloadCalls.incrementAndGet();
                return true;
            }
        );

        assertEquals(Chapter1YsmModelExtractor.ExtractionStatus.UPDATED, result.status());
        assertEquals(Chapter1YsmModelExtractor.ReloadStatus.RELOADED, result.reloadStatus());
        assertArrayEquals(newPayload, Files.readAllBytes(target));
        assertEquals(1, reloadCalls.get());
        try (var files = Files.list(target.getParent())) {
            List<String> names = files.map(p -> p.getFileName().toString()).toList();
            assertEquals(List.of(Chapter1Ids.YSM_FIREFLY_MODEL_FILE), names,
                "No temporary files may remain after atomic move");
        }
    }

    @Test
    void fallsBackToManualReloadStatusWithoutThrowingWhenReloadUnavailableOrThrows() {
        byte[] payload = "firefly-ysm-reload-fallback".getBytes(StandardCharsets.UTF_8);

        var unavailable = Chapter1YsmModelExtractor.extractAndReload(
            tempDir.resolve("case-unavailable"),
            true,
            () -> new ByteArrayInputStream(payload),
            () -> true,
            () -> false
        );
        assertEquals(Chapter1YsmModelExtractor.ExtractionStatus.WRITTEN, unavailable.status());
        assertEquals(
            Chapter1YsmModelExtractor.ReloadStatus.MANUAL_RELOAD_REQUIRED,
            unavailable.reloadStatus()
        );

        var threw = Chapter1YsmModelExtractor.extractAndReload(
            tempDir.resolve("case-threw"),
            true,
            () -> new ByteArrayInputStream(payload),
            () -> true,
            () -> {
                throw new IllegalStateException("simulated reload failure");
            }
        );
        assertEquals(Chapter1YsmModelExtractor.ExtractionStatus.WRITTEN, threw.status());
        assertEquals(
            Chapter1YsmModelExtractor.ReloadStatus.MANUAL_RELOAD_REQUIRED,
            threw.reloadStatus()
        );
    }

    @Test
    void skipsExtractionAndCreatesNoFilesWhenDisabled() {
        AtomicInteger reloadCalls = new AtomicInteger();
        var result = Chapter1YsmModelExtractor.extractAndReload(
            tempDir,
            false,
            () -> {
                fail("Resource should not be opened when disabled");
                return null;
            },
            () -> true,
            () -> {
                reloadCalls.incrementAndGet();
                return true;
            }
        );

        assertEquals(Chapter1YsmModelExtractor.ExtractionStatus.DISABLED, result.status());
        assertEquals(Chapter1YsmModelExtractor.ReloadStatus.NOT_NEEDED, result.reloadStatus());
        assertFalse(Files.exists(result.targetPath()));
        assertFalse(Files.exists(tempDir.resolve("yes_steve_model")));
        assertEquals(0, reloadCalls.get());
    }

    @Test
    void failsGracefullyWhenTargetUnwritableOrResourceMissing() throws IOException {
        // 1. Target path is blocked by an existing directory
        Path blockedAsDir = Chapter1YsmModelExtractor.resolveTargetPath(tempDir.resolve("dir-block"));
        Files.createDirectories(blockedAsDir);
        var dirResult = assertDoesNotThrow(() -> Chapter1YsmModelExtractor.extractAndReload(
            tempDir.resolve("dir-block"),
            true,
            () -> new ByteArrayInputStream(new byte[] {1, 2, 3}),
            () -> true,
            () -> true
        ));
        assertEquals(Chapter1YsmModelExtractor.ExtractionStatus.FAILED, dirResult.status());

        // 2. Parent path 'custom' is blocked by a regular file (simulating unwritable parent)
        Path fileParentRoot = tempDir.resolve("file-parent");
        Files.createDirectories(fileParentRoot.resolve("yes_steve_model"));
        Files.writeString(fileParentRoot.resolve("yes_steve_model").resolve("custom"), "not-a-dir");
        var parentBlocked = assertDoesNotThrow(() -> Chapter1YsmModelExtractor.extractAndReload(
            fileParentRoot,
            true,
            () -> new ByteArrayInputStream(new byte[] {1, 2, 3}),
            () -> true,
            () -> true
        ));
        assertEquals(Chapter1YsmModelExtractor.ExtractionStatus.FAILED, parentBlocked.status());

        // 3. Missing / unreadable resource
        var missingRes = assertDoesNotThrow(() -> Chapter1YsmModelExtractor.extractAndReload(
            tempDir.resolve("missing-res"),
            true,
            () -> null,
            () -> true,
            () -> true
        ));
        assertEquals(Chapter1YsmModelExtractor.ExtractionStatus.FAILED, missingRes.status());

        var ioErrorRes = assertDoesNotThrow(() -> Chapter1YsmModelExtractor.extractAndReload(
            tempDir.resolve("io-res"),
            true,
            () -> {
                throw new IOException("simulated read failure");
            },
            () -> true,
            () -> true
        ));
        assertEquals(Chapter1YsmModelExtractor.ExtractionStatus.FAILED, ioErrorRes.status());
    }
}
