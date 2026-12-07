package firefly520.fireflymc.story.chapter1;

import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import firefly520.fireflymc.FireflyMCMod;
import firefly520.fireflymc.ServerConfig;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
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
 * <p>Per YSM 2.2.1+ conventions (verified in YSM 2.6.5 bytecode and official documentation at
 * {@code ysm.cfpa.team}), placing a {@code .ysm} package under {@code config/yes_steve_model/custom/}
 * registers it without OP authorization, supports Chinese filenames, and derives {@code model_id}
 * from the filename stem without extension ({@code 流萤-春日手信v1.0}), matching
 * {@link Chapter1Ids#YSM_FIREFLY_MODEL_ID} and {@code ServerConfig.SERVER.chapter1FireflyYsmModelId}.</p>
 */
public final class Chapter1YsmModelExtractor {
    private static final String YSM_DIR_NAME = "yes_steve_model";
    private static final String YSM_CUSTOM_SUBDIR = "custom";
    private static final String YSM_RELOAD_COMMAND = "ysm model reload";

    private Chapter1YsmModelExtractor() {}

    @FunctionalInterface
    public interface ResourceSupplier {
        @Nullable InputStream open() throws IOException;
    }

    public enum ExtractionStatus {
        DISABLED,
        SKIPPED_UNCHANGED,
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
            () -> tryReloadYsmModels(server)
        );
    }

    /**
     * Extracts the bundled {@code .ysm} model when enabled and missing or changed, then triggers
     * {@code reloadAction} only when a new/updated file was written and YSM is loaded.
     */
    public static ExtractionResult extractAndReload(
        Path configDir,
        boolean enabled,
        ResourceSupplier resourceSupplier,
        BooleanSupplier ysmLoaded,
        BooleanSupplier reloadAction
    ) {
        Objects.requireNonNull(configDir, "configDir");
        Objects.requireNonNull(resourceSupplier, "resourceSupplier");
        Objects.requireNonNull(ysmLoaded, "ysmLoaded");
        Objects.requireNonNull(reloadAction, "reloadAction");

        Path targetPath = resolveTargetPath(configDir);
        if (!enabled) {
            FireflyMCMod.LOGGER.debug(
                "[Chapter1] Automatic YSM model extraction is disabled in server config");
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

        byte[] bundledHash = sha256(bundledBytes);
        boolean existedBefore = Files.exists(targetPath);
        if (existedBefore) {
            if (Files.isDirectory(targetPath)) {
                FireflyMCMod.LOGGER.warn(
                    "[Chapter1] Cannot extract YSM model because target path is a directory: {}",
                    targetPath);
                return new ExtractionResult(
                    ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, "target is directory");
            }
            try {
                byte[] existingHash = sha256File(targetPath);
                if (MessageDigest.isEqual(bundledHash, existingHash)) {
                    FireflyMCMod.LOGGER.debug(
                        "[Chapter1] Firefly YSM model already up to date at {}", targetPath);
                    return new ExtractionResult(
                        ExtractionStatus.SKIPPED_UNCHANGED,
                        ReloadStatus.NOT_NEEDED,
                        targetPath,
                        "hash matched"
                    );
                }
            } catch (IOException | RuntimeException exception) {
                FireflyMCMod.LOGGER.warn(
                    "[Chapter1] Failed to hash existing YSM model at {}: {}",
                    targetPath, exception.getMessage());
                return new ExtractionResult(
                    ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, exception.getMessage());
            }
        }

        try {
            atomicWrite(targetPath, bundledBytes);
        } catch (IOException | RuntimeException exception) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Failed to extract Firefly YSM model to {}: {}",
                targetPath, exception.getMessage());
            return new ExtractionResult(
                ExtractionStatus.FAILED, ReloadStatus.NOT_NEEDED, targetPath, exception.getMessage());
        }

        ExtractionStatus writeStatus =
            existedBefore ? ExtractionStatus.UPDATED : ExtractionStatus.WRITTEN;

        if (!ysmLoaded.getAsBoolean()) {
            FireflyMCMod.LOGGER.info(
                "[Chapter1] Extracted Firefly YSM model to {} (Yes Steve Model not loaded; skipping reload)",
                targetPath);
            return new ExtractionResult(writeStatus, ReloadStatus.YSM_NOT_LOADED, targetPath, null);
        }

        boolean reloaded = false;
        try {
            reloaded = reloadAction.getAsBoolean();
        } catch (Throwable throwable) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Failed to trigger automatic YSM reload after extracting {}: {}",
                targetPath, throwable.getMessage());
        }

        if (reloaded) {
            FireflyMCMod.LOGGER.info(
                "[Chapter1] Extracted Firefly YSM model to {} and triggered /ysm model reload",
                targetPath);
            return new ExtractionResult(writeStatus, ReloadStatus.RELOADED, targetPath, null);
        }

        FireflyMCMod.LOGGER.warn(
            "[Chapter1] Extracted Firefly YSM model to {}, but automatic YSM reload is unavailable; please run /ysm model reload",
            targetPath);
        return new ExtractionResult(
            writeStatus, ReloadStatus.MANUAL_RELOAD_REQUIRED, targetPath, "manual reload required");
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
        } catch (Throwable ignored) {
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

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private static byte[] sha256File(Path path) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
        byte[] buffer = new byte[8192];
        try (InputStream in = Files.newInputStream(path)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return digest.digest();
    }
}
