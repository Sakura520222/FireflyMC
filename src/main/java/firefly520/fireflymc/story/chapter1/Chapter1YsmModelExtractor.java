package firefly520.fireflymc.story.chapter1;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import firefly520.fireflymc.FireflyMCMod;
import firefly520.fireflymc.ServerConfig;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;

/**
 * Extracts the bundled Firefly Spring Missive ({@code 流萤-春日手信v1.0.ysm}) model into Yes Steve
 * Model's authorization-free custom models folder ({@code config/yes_steve_model/custom/}).
 *
 * <p>Guarantees:</p>
 * <ul>
 *   <li><b>Bundled integrity check:</b> verifies bundled bytes against {@code manifest.json} /
 *       expected SHA-256, byte length, and {@code YSGP} archive header before touching disk.</li>
 *   <li><b>Idempotency:</b> skips writes and reloads whenever the target file already matches the
 *       bundled SHA-256.</li>
 *   <li><b>No old-over-new overwrite:</b> persists managed version/revision metadata under
 *       {@code config/fireflymc/chapter1_ysm_model.json} (outside YSM's model folder) and refuses
 *       to overwrite either a higher managed revision (downgrade protection) or a valid custom
 *       {@code YSGP} archive placed by an administrator, while still repairing truncated or
 *       corrupted non-{@code YSGP} files atomically.</li>
 * </ul>
 */
public final class Chapter1YsmModelExtractor {
    private static final String YSM_DIR_NAME = "yes_steve_model";
    private static final String YSM_CUSTOM_SUBDIR = "custom";
    private static final String YSM_RELOAD_COMMAND = "ysm model reload";
    private static final String METADATA_FILE_NAME = "chapter1_ysm_model.json";
    private static final byte[] YSGP_MAGIC = new byte[] {'Y', 'S', 'G', 'P'};
    private static final byte[] UTF8_BOM = new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final HexFormat HEX = HexFormat.of();

    private Chapter1YsmModelExtractor() {}

    @FunctionalInterface
    public interface ResourceSupplier {
        @Nullable InputStream open() throws IOException;
    }

    public enum ExtractionStatus {
        DISABLED,
        SKIPPED_UNCHANGED,
        SKIPPED_NEWER_OR_CUSTOM,
        WRITTEN,
        UPDATED,
        FAILED
    }

    public enum ReloadStatus {
        NOT_NEEDED,
        YSM_NOT_LOADED,
        RELOADED,
        MANUAL_RELOAD_REQUIRED
    }

    public record BundledModelSpec(
        String modelId,
        String fileName,
        String version,
        int revision,
        @Nullable String expectedSha256,
        long expectedByteLength,
        boolean requireYsgpHeader
    ) {}

    public record ExtractedMetadata(
        String modelId,
        String fileName,
        String version,
        int revision,
        String sha256,
        long byteLength,
        String modVersion
    ) {}

    public record ExtractionResult(
        ExtractionStatus status,
        ReloadStatus reloadStatus,
        Path targetPath,
        @Nullable String detail
    ) {}

    /** Resolves {@code <configDir>/yes_steve_model/custom/流萤-春日手信v1.0.ysm}. */
    public static Path resolveTargetPath(Path configDir) {
        Objects.requireNonNull(configDir, "configDir");
        return configDir.resolve(YSM_DIR_NAME)
            .resolve(YSM_CUSTOM_SUBDIR)
            .resolve(Chapter1Ids.YSM_FIREFLY_MODEL_FILE);
    }

    /** Resolves {@code <configDir>/fireflymc/chapter1_ysm_model.json} (kept outside YSM's folder). */
    public static Path resolveMetadataPath(Path configDir) {
        Objects.requireNonNull(configDir, "configDir");
        return configDir.resolve(FireflyMCMod.MODID).resolve(METADATA_FILE_NAME);
    }

    /** Loads and validates the bundled model manifest shipped in the FireflyMC JAR. */
    public static BundledModelSpec loadBundledModelSpec() {
        try (InputStream stream = Chapter1YsmModelExtractor.class.getResourceAsStream(
            Chapter1Ids.YSM_FIREFLY_MANIFEST_RESOURCE_PATH)) {
            if (stream != null) {
                String jsonText = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                JsonElement parsed = JsonParser.parseString(jsonText);
                if (parsed.isJsonObject()) {
                    JsonObject obj = parsed.getAsJsonObject();
                    String modelId = stringOrDefault(obj, "modelId", Chapter1Ids.YSM_FIREFLY_MODEL_ID);
                    String fileName = stringOrDefault(obj, "fileName", Chapter1Ids.YSM_FIREFLY_MODEL_FILE);
                    String version = stringOrDefault(obj, "version", Chapter1Ids.YSM_FIREFLY_MODEL_VERSION);
                    int revision = obj.has("revision")
                        ? obj.get("revision").getAsInt()
                        : Chapter1Ids.YSM_FIREFLY_MODEL_REVISION;
                    String sha256 = stringOrDefault(obj, "sha256", Chapter1Ids.YSM_FIREFLY_MODEL_SHA256);
                    long byteLength = obj.has("byteLength")
                        ? obj.get("byteLength").getAsLong()
                        : Chapter1Ids.YSM_FIREFLY_MODEL_BYTES;
                    return new BundledModelSpec(modelId, fileName, version, revision, sha256, byteLength, true);
                }
            }
        } catch (IOException | JsonParseException | IllegalStateException | UnsupportedOperationException exception) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Failed to read bundled YSM manifest {}: {}; falling back to compiled constants",
                Chapter1Ids.YSM_FIREFLY_MANIFEST_RESOURCE_PATH, exception.getMessage());
        }
        return new BundledModelSpec(
            Chapter1Ids.YSM_FIREFLY_MODEL_ID,
            Chapter1Ids.YSM_FIREFLY_MODEL_FILE,
            Chapter1Ids.YSM_FIREFLY_MODEL_VERSION,
            Chapter1Ids.YSM_FIREFLY_MODEL_REVISION,
            Chapter1Ids.YSM_FIREFLY_MODEL_SHA256,
            Chapter1Ids.YSM_FIREFLY_MODEL_BYTES,
            true
        );
    }

    /** Checks whether {@code bytes} begins with a valid YSM {@code YSGP} archive header (with optional UTF-8 BOM). */
    public static boolean hasValidYsmArchiveHeader(byte[] bytes) {
        if (bytes == null || bytes.length < YSGP_MAGIC.length) {
            return false;
        }
        int offset = 0;
        if (bytes.length >= UTF8_BOM.length + YSGP_MAGIC.length
            && bytes[0] == UTF8_BOM[0]
            && bytes[1] == UTF8_BOM[1]
            && bytes[2] == UTF8_BOM[2]) {
            offset = UTF8_BOM.length;
        }
        for (int i = 0; i < YSGP_MAGIC.length; i++) {
            if (bytes[offset + i] != YSGP_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Runs automatic model extraction on dedicated or integrated server startup using
     * {@link ServerConfig.ServerConfigImpl#chapter1AutoExtractYsmModel} and NeoForge's
     * {@code FMLPaths.CONFIGDIR}. Never throws; all I/O or soft-dependency errors are logged.
     */
    public static ExtractionResult extractOnServerStart(MinecraftServer server) {
        Objects.requireNonNull(server, "server");
        boolean enabled = isAutoExtractEnabled();
        return extractAndReload(
            FMLPaths.CONFIGDIR.get(),
            enabled,
            () -> Chapter1YsmModelExtractor.class.getResourceAsStream(
                Chapter1Ids.YSM_FIREFLY_RESOURCE_PATH),
            Chapter1YsmModelExtractor::isYsmModLoaded,
            () -> tryReloadYsmModels(server),
            loadBundledModelSpec()
        );
    }

    /**
     * Extracts the bundled {@code .ysm} model when enabled and missing or safely updatable, then
     * triggers {@code reloadAction} only when a new/updated file was written and YSM is loaded.
     */
    public static ExtractionResult extractAndReload(
        Path configDir,
        boolean enabled,
        ResourceSupplier resourceSupplier,
        BooleanSupplier ysmLoaded,
        BooleanSupplier reloadAction
    ) {
        BundledModelSpec defaultTestSpec = new BundledModelSpec(
            Chapter1Ids.YSM_FIREFLY_MODEL_ID,
            Chapter1Ids.YSM_FIREFLY_MODEL_FILE,
            Chapter1Ids.YSM_FIREFLY_MODEL_VERSION,
            Chapter1Ids.YSM_FIREFLY_MODEL_REVISION,
            null,
            -1L,
            false
        );
        return extractAndReload(configDir, enabled, resourceSupplier, ysmLoaded, reloadAction, defaultTestSpec);
    }

    /**
     * Full version-aware, integrity-checked extraction entry point.
     */
    public static ExtractionResult extractAndReload(
        Path configDir,
        boolean enabled,
        ResourceSupplier resourceSupplier,
        BooleanSupplier ysmLoaded,
        BooleanSupplier reloadAction,
        BundledModelSpec spec
    ) {
        Objects.requireNonNull(configDir, "configDir");
        Objects.requireNonNull(resourceSupplier, "resourceSupplier");
        Objects.requireNonNull(ysmLoaded, "ysmLoaded");
        Objects.requireNonNull(reloadAction, "reloadAction");
        Objects.requireNonNull(spec, "spec");

        Path targetPath = resolveTargetPath(configDir);
        Path metadataPath = resolveMetadataPath(configDir);
        if (!enabled) {
            FireflyMCMod.LOGGER.info(
                "[Chapter1] Step 1/4 Extract: Automatic YSM model extraction is disabled in server config (target={})",
                targetPath);
            return new ExtractionResult(
                ExtractionStatus.DISABLED, ReloadStatus.NOT_NEEDED, targetPath, "disabled");
        }

        byte[] bundledBytes;
        try (InputStream stream = resourceSupplier.open()) {
            if (stream == null) {
                FireflyMCMod.LOGGER.warn(
                    "[Chapter1] Bundled YSM model resource missing: {}",
                    Chapter1Ids.YSM_FIREFLY_RESOURCE_PATH);
                return new ExtractionResult(
                    ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, "missing resource");
            }
            bundledBytes = stream.readAllBytes();
        } catch (IOException | RuntimeException exception) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Failed to read bundled YSM model resource {}: {}",
                Chapter1Ids.YSM_FIREFLY_RESOURCE_PATH, exception.getMessage());
            return new ExtractionResult(
                ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, exception.getMessage());
        }

        if (bundledBytes.length == 0) {
            FireflyMCMod.LOGGER.error("[Chapter1] Bundled YSM model resource is empty");
            return new ExtractionResult(
                ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, "empty resource");
        }
        if (spec.expectedByteLength() > 0 && bundledBytes.length != spec.expectedByteLength()) {
            FireflyMCMod.LOGGER.error(
                "[Chapter1] Bundled YSM model byte length mismatch (expected={}, actual={})",
                spec.expectedByteLength(), bundledBytes.length);
            return new ExtractionResult(
                ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, "bundled byte length mismatch");
        }
        if (spec.requireYsgpHeader() && !hasValidYsmArchiveHeader(bundledBytes)) {
            FireflyMCMod.LOGGER.error("[Chapter1] Bundled YSM model resource lacks valid YSGP archive header");
            return new ExtractionResult(
                ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, "invalid bundled YSGP header");
        }

        String bundledHashHex = sha256Hex(bundledBytes);
        if (spec.expectedSha256() != null && !spec.expectedSha256().isBlank()
            && !spec.expectedSha256().equalsIgnoreCase(bundledHashHex)) {
            FireflyMCMod.LOGGER.error(
                "[Chapter1] Bundled YSM model SHA-256 mismatch (expected={}, actual={}); refusing extraction",
                spec.expectedSha256(), bundledHashHex);
            return new ExtractionResult(
                ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, "bundled sha256 mismatch");
        }

        Optional<ExtractedMetadata> existingMetadata = readMetadata(metadataPath);
        boolean existedBefore = Files.exists(targetPath);
        if (existedBefore) {
            if (Files.isDirectory(targetPath)) {
                FireflyMCMod.LOGGER.warn(
                    "[Chapter1] Cannot extract YSM model because target path is a directory: {}",
                    targetPath);
                return new ExtractionResult(
                    ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, "target is directory");
            }
            FileInspection disk;
            try {
                disk = inspectFile(targetPath);
            } catch (IOException | RuntimeException exception) {
                FireflyMCMod.LOGGER.warn(
                    "[Chapter1] Failed to inspect existing YSM model at {}: {}",
                    targetPath, exception.getMessage());
                return new ExtractionResult(
                    ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, exception.getMessage());
            }

            if (bundledHashHex.equalsIgnoreCase(disk.sha256Hex())) {
                if (existingMetadata.isEmpty()
                    || existingMetadata.get().revision() < spec.revision()
                    || !spec.modelId().equals(existingMetadata.get().modelId())) {
                    writeMetadataQuietly(metadataPath, spec, bundledHashHex, bundledBytes.length);
                }
                FireflyMCMod.LOGGER.info(
                    "[Chapter1] Step 1/4 Extract: Firefly YSM model already up to date (modelId='{}', v{} rev {}, sha256={}) at {}",
                    spec.modelId(), spec.version(), spec.revision(), bundledHashHex, targetPath);
                return new ExtractionResult(
                    ExtractionStatus.SKIPPED_UNCHANGED,
                    ReloadStatus.NOT_NEEDED,
                    targetPath,
                    "hash matched"
                );
            }

            // Target exists with a different hash. Never allow an older bundled model to overwrite
            // a newer managed revision or a valid administrator-supplied YSGP archive.
            if (disk.byteLength() > 0 && disk.hasValidYsgpHeader()) {
                if (existingMetadata.isPresent() && existingMetadata.get().revision() > spec.revision()) {
                    FireflyMCMod.LOGGER.warn(
                        "[Chapter1] Preserving newer Firefly YSM model at {} (disk rev {} v{} > bundled rev {} v{})",
                        targetPath,
                        existingMetadata.get().revision(),
                        existingMetadata.get().version(),
                        spec.revision(),
                        spec.version()
                    );
                    return new ExtractionResult(
                        ExtractionStatus.SKIPPED_NEWER_OR_CUSTOM,
                        ReloadStatus.NOT_NEEDED,
                        targetPath,
                        "newer managed revision on disk"
                    );
                }
                boolean isManagedOlderCopy = existingMetadata.isPresent()
                    && existingMetadata.get().revision() < spec.revision()
                    && disk.sha256Hex().equalsIgnoreCase(existingMetadata.get().sha256());
                if (!isManagedOlderCopy) {
                    FireflyMCMod.LOGGER.info(
                        "[Chapter1] Preserving existing valid custom/newer YSM model at {} (disk sha256={}, bundled rev {} sha256={})",
                        targetPath, disk.sha256Hex(), spec.revision(), bundledHashHex);
                    return new ExtractionResult(
                        ExtractionStatus.SKIPPED_NEWER_OR_CUSTOM,
                        ReloadStatus.NOT_NEEDED,
                        targetPath,
                        "existing valid custom or newer model preserved"
                    );
                }
                FireflyMCMod.LOGGER.info(
                    "[Chapter1] Upgrading Firefly YSM model at {} from rev {} to rev {}",
                    targetPath, existingMetadata.get().revision(), spec.revision());
            } else {
                FireflyMCMod.LOGGER.warn(
                    "[Chapter1] Existing file at {} is corrupted or non-YSGP ({} bytes); repairing atomically",
                    targetPath, disk.byteLength());
            }
        }

        try {
            atomicWrite(targetPath, bundledBytes);
            String writtenHashHex = sha256FileHex(targetPath);
            if (!bundledHashHex.equalsIgnoreCase(writtenHashHex)) {
                throw new IOException("Post-write SHA-256 verification failed");
            }
        } catch (IOException | RuntimeException exception) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Failed to extract Firefly YSM model to {}: {}",
                targetPath, exception.getMessage());
            return new ExtractionResult(
                ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, exception.getMessage());
        }

        writeMetadataQuietly(metadataPath, spec, bundledHashHex, bundledBytes.length);

        ExtractionStatus writeStatus =
            existedBefore ? ExtractionStatus.UPDATED : ExtractionStatus.WRITTEN;

        if (!ysmLoaded.getAsBoolean()) {
            FireflyMCMod.LOGGER.info(
                "[Chapter1] Step 1/4 Extract: Extracted Firefly YSM model '{}' v{} (rev {}, sha256={}) to {} (Yes Steve Model not loaded; skipping reload)",
                spec.modelId(), spec.version(), spec.revision(), bundledHashHex, targetPath);
            return new ExtractionResult(writeStatus, ReloadStatus.YSM_NOT_LOADED, targetPath, null);
        }

        boolean reloaded = false;
        try {
            reloaded = reloadAction.getAsBoolean();
        } catch (RuntimeException exception) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Step 1/4 Extract: Failed to trigger automatic YSM reload after extracting {}: {}",
                targetPath, exception.getMessage());
        }

        if (reloaded) {
            FireflyMCMod.LOGGER.info(
                "[Chapter1] Step 1/4 Extract: Extracted Firefly YSM model '{}' v{} (rev {}, sha256={}) to {} and triggered /ysm model reload",
                spec.modelId(), spec.version(), spec.revision(), bundledHashHex, targetPath);
            return new ExtractionResult(writeStatus, ReloadStatus.RELOADED, targetPath, null);
        }

        FireflyMCMod.LOGGER.warn(
            "[Chapter1] Step 1/4 Extract: Extracted Firefly YSM model '{}' v{} (rev {}) to {}, but automatic YSM reload is unavailable; please run /ysm model reload",
            spec.modelId(), spec.version(), spec.revision(), targetPath);
        return new ExtractionResult(
            writeStatus, ReloadStatus.MANUAL_RELOAD_REQUIRED, targetPath, "manual reload required");
    }

    public static Optional<ExtractedMetadata> readMetadata(Path metadataPath) {
        if (!Files.isRegularFile(metadataPath)) {
            return Optional.empty();
        }
        try {
            String raw = Files.readString(metadataPath, StandardCharsets.UTF_8);
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) {
                return Optional.empty();
            }
            JsonObject obj = parsed.getAsJsonObject();
            String modelId = stringOrDefault(obj, "modelId", "");
            String fileName = stringOrDefault(obj, "fileName", "");
            String version = stringOrDefault(obj, "version", "");
            int revision = obj.has("revision") ? obj.get("revision").getAsInt() : 0;
            String sha256 = stringOrDefault(obj, "sha256", "");
            long byteLength = obj.has("byteLength") ? obj.get("byteLength").getAsLong() : 0L;
            String modVersion = stringOrDefault(obj, "modVersion", "");
            if (sha256.isBlank() || revision <= 0) {
                return Optional.empty();
            }
            return Optional.of(
                new ExtractedMetadata(modelId, fileName, version, revision, sha256, byteLength, modVersion));
        } catch (IOException | JsonParseException | IllegalStateException | UnsupportedOperationException exception) {
            FireflyMCMod.LOGGER.debug(
                "[Chapter1] Ignoring unreadable YSM model metadata at {}: {}",
                metadataPath, exception.getMessage());
            return Optional.empty();
        }
    }

    private static void writeMetadataQuietly(
        Path metadataPath,
        BundledModelSpec spec,
        String sha256Hex,
        long byteLength
    ) {
        try {
            JsonObject obj = new JsonObject();
            obj.addProperty("modelId", spec.modelId());
            obj.addProperty("fileName", spec.fileName());
            obj.addProperty("version", spec.version());
            obj.addProperty("revision", spec.revision());
            obj.addProperty("sha256", sha256Hex);
            obj.addProperty("byteLength", byteLength);
            obj.addProperty("modVersion", FireflyMCMod.VERSION);
            atomicWrite(metadataPath, GSON.toJson(obj).getBytes(StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException exception) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Failed to persist YSM model metadata at {}: {}",
                metadataPath, exception.getMessage());
        }
    }

    private static String stringOrDefault(JsonObject obj, String key, String fallback) {
        if (!obj.has(key) || !obj.get(key).isJsonPrimitive()) {
            return fallback;
        }
        String value = obj.get(key).getAsString();
        return value == null || value.isBlank() ? fallback : value;
    }

    private static boolean isAutoExtractEnabled() {
        try {
            return ServerConfig.SERVER.chapter1AutoExtractYsmModel.get();
        } catch (IllegalStateException ignored) {
            return true;
        }
    }

    private static boolean isYsmModLoaded() {
        try {
            ModList modList = ModList.get();
            return modList != null && modList.isLoaded(Chapter1Ids.MOD_ID_YSM);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static boolean tryReloadYsmModels(MinecraftServer server) {
        if (!isYsmModLoaded()) {
            return false;
        }
        RootCommandNode<CommandSourceStack> root = server.getCommands().getDispatcher().getRoot();
        CommandNode<CommandSourceStack> ysmNode = root.getChild("ysm");
        CommandNode<CommandSourceStack> modelNode =
            ysmNode != null ? ysmNode.getChild("model") : null;
        CommandNode<CommandSourceStack> reloadNode =
            modelNode != null ? modelNode.getChild("reload") : null;
        if (reloadNode == null || reloadNode.getCommand() == null) {
            return false;
        }

        AtomicBoolean failed = new AtomicBoolean();
        CommandSource trackingSource = new CommandSource() {
            @Override
            public void sendSystemMessage(Component component) {
                // acceptsSuccess() is false and acceptsFailure() is true, so any message
                // delivered here comes from CommandSourceStack.sendFailure(...) (e.g. reload.in_progress).
                failed.set(true);
            }

            @Override
            public boolean acceptsSuccess() {
                return false;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };

        // Do not call withSuppressedOutput(), which sets silent=true and drops sendFailure callbacks.
        CommandSourceStack source = server.createCommandSourceStack()
            .withSource(trackingSource)
            .withCallback((success, result) -> {
                if (!success || result <= 0) {
                    failed.set(true);
                }
            });
        server.getCommands().performPrefixedCommand(source, YSM_RELOAD_COMMAND);
        return !failed.get();
    }

    private static void atomicWrite(Path targetPath, byte[] bytes) throws IOException {
        Path parentDir = targetPath.getParent();
        if (parentDir == null) {
            throw new IOException("Target path has no parent directory: " + targetPath);
        }
        Files.createDirectories(parentDir);
        Path tempFile = Files.createTempFile(parentDir, ".firefly-ysm-", ".tmp");
        try {
            Files.write(tempFile, bytes);
            try {
                Files.move(
                    tempFile,
                    targetPath,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                );
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tempFile, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    private static FileInspection inspectFile(Path path) throws IOException {
        MessageDigest digest = newSha256();
        byte[] header = new byte[UTF8_BOM.length + YSGP_MAGIC.length];
        int headerFilled = 0;
        long totalBytes = 0L;
        byte[] buffer = new byte[8192];
        try (InputStream in = Files.newInputStream(path)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
                if (headerFilled < header.length) {
                    int copy = Math.min(read, header.length - headerFilled);
                    System.arraycopy(buffer, 0, header, headerFilled, copy);
                    headerFilled += copy;
                }
                totalBytes += read;
            }
        }
        byte[] headerSlice = headerFilled == header.length ? header : java.util.Arrays.copyOf(header, headerFilled);
        return new FileInspection(HEX.formatHex(digest.digest()), totalBytes, hasValidYsmArchiveHeader(headerSlice));
    }

    private static String sha256Hex(byte[] bytes) {
        return HEX.formatHex(newSha256().digest(bytes));
    }

    private static String sha256FileHex(Path path) throws IOException {
        return inspectFile(path).sha256Hex();
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private record FileInspection(String sha256Hex, long byteLength, boolean hasValidYsgpHeader) {}
}
