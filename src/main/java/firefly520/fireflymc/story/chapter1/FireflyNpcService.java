package firefly520.fireflymc.story.chapter1;

import firefly520.fireflymc.FireflyMCMod;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

/**
 * Manages the shared Chapter 1 Firefly station entity using the owner-approved main path:
 * Touhou Little Maid 1.5.3 ({@code touhou_little_maid:maid}) rendered by Yes Steve Model 2.6.5
 * using the authorized Spring Missive ({@code 流萤-春日手信v1.0.ysm}) package.
 *
 * <p>All Touhou Little Maid and Yes Steve Model calls use dynamic reflection so FireflyMC requires
 * zero compile-time dependency on external modpack JARs, while cleanly falling back to a stationary
 * invulnerable Villager host only in vanilla headless environments where Touhou Little Maid is not
 * loaded.</p>
 *
 * <p>Model application follows a verified four-step lifecycle:
 * <ol>
 *   <li>Probe YSM's live server model registry ({@link Chapter1YsmRegistry}) and resolve the exact
 *       registered ID (e.g. matching {@code 流萤-春日手信v1.0.ysm} even if an older server config
 *       omitted {@code .ysm}).</li>
 *   <li>Wait and retry (up to {@link #MAX_YSM_APPLY_ATTEMPTS}) when YSM is still finishing an
 *       asynchronous startup reload.</li>
 *   <li>Write {@code setIsYsmModel(true)} + {@code setYsmModel(resolvedId, texture, name)} and
 *       immediately read back all three SynchedEntityData getters to verify persistence.</li>
 *   <li>Reconcile existing entities on server startup, entity chunk load, and player tracking start
 *       so NPCs saved by older builds self-heal automatically.</li>
 * </ol></p>
 */
public final class FireflyNpcService {
    // Verified extra.animation.json clip names in 流萤-春日手信v1.0.ysm
    public static final String ANIM_WAVE = "extra1";
    public static final String ANIM_CLAP = "extra2";
    public static final String ANIM_NOD = "extra3";
    public static final String ANIM_HEADSHAKE = "extra4";
    public static final String ANIM_HAIR_TUCK = "liaofa";

    public static final int DEFAULT_HOLD_TICKS = 30;
    public static final int HAIR_TUCK_TICKS = 56;
    public static final double INTERACT_MAX_DISTANCE_SQR = 6.5D * 6.5D;
    public static final int MAX_YSM_APPLY_ATTEMPTS = 20;
    public static final long RECONCILE_RETRY_INTERVAL_TICKS = 20L;
    public static final long STEADY_MAINTENANCE_INTERVAL_TICKS = 100L;

    private static final String MAID_CLASS_NAME =
        "com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid";

    private static final MethodType BOOLEAN_GETTER = MethodType.methodType(boolean.class);
    private static final MethodType STRING_GETTER = MethodType.methodType(String.class);
    private static final MethodType BOOLEAN_SETTER = MethodType.methodType(void.class, boolean.class);
    private static final MethodType SET_YSM_MODEL_TYPE =
        MethodType.methodType(void.class, String.class, String.class, Component.class);
    private static final MethodType PLAY_ROULETTE_TYPE = MethodType.methodType(void.class, String.class);
    private static final MethodType VOID_NO_ARGS = MethodType.methodType(void.class);

    public enum YsmApplyStatus {
        NOT_MAID,
        MAID_API_UNAVAILABLE,
        WAITING_FOR_YSM_REGISTRY,
        APPLIED_AND_VERIFIED,
        APPLIED_FALLBACK_YSM_UNAVAILABLE,
        READBACK_MISMATCH_RETRY,
        RETRIES_EXHAUSTED
    }

    public record YsmApplyReport(
        YsmApplyStatus status,
        String resolvedModelId,
        String texture,
        boolean readbackIsYsm,
        String readbackModelId,
        String readbackTexture,
        int attempts
    ) {
        public boolean isVerified() {
            return status == YsmApplyStatus.APPLIED_AND_VERIFIED
                || status == YsmApplyStatus.APPLIED_FALLBACK_YSM_UNAVAILABLE;
        }
    }

    @Nullable
    private String activeAnimation;
    private long animationStopTick = -1L;
    @Nullable
    private String ysmModelIdOverride;
    @Nullable
    private String ysmTextureOverride;
    private Function<MinecraftServer, Chapter1YsmRegistry.RegistrySnapshot> registryProbe =
        Chapter1YsmRegistry::probe;

    @Nullable
    private UUID ysmVerifiedEntityId;
    @Nullable
    private String ysmVerifiedModelId;
    @Nullable
    private String ysmVerifiedTexture;
    private boolean ysmRegistryConfirmed;
    private int ysmApplyAttempts;
    private boolean ysmFallbackNoticeLogged;
    private boolean ysmExhaustedLogged;
    @Nullable
    private String lastLoggedResolvedModelId;
    @Nullable
    private YsmApplyReport lastYsmApplyReport;

    public boolean isTouhouLittleMaidInstalled() {
        return BuiltInRegistries.ENTITY_TYPE.containsKey(Chapter1Ids.MOD_TLM_MAID);
    }

    public boolean isFireflyNpc(@Nullable Entity entity) {
        return entity != null && entity.getTags().contains(Chapter1Ids.ENTITY_TAG_FIREFLY_NPC);
    }

    public boolean isMaidEntity(@Nullable Entity entity) {
        return entity != null && MAID_CLASS_NAME.equals(entity.getClass().getName());
    }

    /** Allows overriding the runtime YSM model ID (e.g. in tests or custom server overrides). */
    public void setYsmModelId(@Nullable String modelId) {
        this.ysmModelIdOverride = (modelId == null || modelId.isBlank()) ? null : modelId;
        resetYsmVerificationState();
    }

    /** Allows overriding the runtime YSM registry probe in automated tests. */
    public void setYsmRegistryProbe(
        @Nullable Function<MinecraftServer, Chapter1YsmRegistry.RegistrySnapshot> probe
    ) {
        this.registryProbe = probe != null ? probe : Chapter1YsmRegistry::probe;
        resetYsmVerificationState();
    }

    /** Resets retry tracking after a server startup or YSM model reload so NPCs re-verify promptly. */
    public void onYsmReloadTriggered() {
        resetYsmVerificationState();
    }

    public Optional<YsmApplyReport> lastYsmApplyReport() {
        return Optional.ofNullable(lastYsmApplyReport);
    }

    public int ysmApplyAttempts() {
        return ysmApplyAttempts;
    }

    public boolean needsYsmReconciliation() {
        return !ysmRegistryConfirmed && ysmApplyAttempts < MAX_YSM_APPLY_ATTEMPTS;
    }

    public String ysmModelId() {
        if (ysmModelIdOverride != null && !ysmModelIdOverride.isBlank()) {
            return ysmModelIdOverride;
        }
        try {
            String configured = firefly520.fireflymc.ServerConfig.SERVER.chapter1FireflyYsmModelId.get();
            if (configured != null && !configured.isBlank()) {
                return configured;
            }
        } catch (IllegalStateException ignored) {
            // ServerConfig not bound in isolated unit tests.
        }
        return Chapter1Ids.YSM_FIREFLY_MODEL_ID;
    }

    /**
     * Returns the effective YSM model ID that should be applied to the Firefly EntityMaid:
     * the last registry-verified ID if resolved, otherwise the configured ID normalized for
     * YSM 2.6.5 archive naming.
     */
    public String effectiveYsmModelId() {
        if (ysmVerifiedModelId != null && !ysmVerifiedModelId.isBlank()) {
            return ysmVerifiedModelId;
        }
        return Chapter1YsmRegistry.normalizeFallbackModelId(ysmModelId());
    }

    public String ysmTexture() {
        if (ysmTextureOverride != null && !ysmTextureOverride.isBlank()) {
            return ysmTextureOverride;
        }
        try {
            String configured = firefly520.fireflymc.ServerConfig.SERVER.chapter1FireflyYsmTexture.get();
            if (configured != null && !configured.isBlank()) {
                return configured;
            }
        } catch (IllegalStateException ignored) {
            // ServerConfig not bound in isolated unit tests.
        }
        return Chapter1Ids.YSM_FIREFLY_TEXTURE;
    }

    public Optional<String> activeAnimation() {
        return Optional.ofNullable(activeAnimation);
    }

    /**
     * Ensures the single shared Firefly station NPC exists at {@code sites.fireflyAnchor()},
     * rebinding an existing tagged entity or spawning a fresh one with YSM Spring Missive fields.
     */
    public Optional<Entity> ensureFireflyPresent(ServerLevel level, Chapter1WorldSites sites) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(sites, "sites");
        Optional<BlockPos> anchorOpt = sites.fireflyAnchor();
        if (anchorOpt.isEmpty()) {
            return Optional.empty();
        }
        BlockPos anchor = anchorOpt.get();
        if (!level.isLoaded(anchor)) {
            return Optional.empty();
        }

        // 1. Try persisted UUID lookup.
        Entity existing = sites.fireflyEntityUuid().map(level::getEntity).orElse(null);
        if (existing != null && existing.isAlive() && isFireflyNpc(existing)) {
            enforceStationState(level, existing, anchor, "ensure_existing");
            return Optional.of(existing);
        }

        // 2. Recover any surviving tagged Firefly entity near the anchor (e.g. after chunk reload).
        List<Entity> nearby = level.getEntities(
            (Entity) null,
            new AABB(anchor).inflate(12.0D),
            entity -> entity.isAlive() && isFireflyNpc(entity)
        );
        if (!nearby.isEmpty()) {
            Entity recovered = nearby.getFirst();
            // Remove any accidental duplicates while preserving the primary station entity.
            for (int i = 1; i < nearby.size(); i++) {
                nearby.get(i).discard();
            }
            sites.setFireflyEntityUuid(recovered.getUUID());
            enforceStationState(level, recovered, anchor, "recover_nearby");
            return Optional.of(recovered);
        }

        // 3. Spawn a fresh shared station NPC (Touhou Little Maid primary path, Villager vanilla fallback).
        Entity spawned = createStationEntity(level);
        if (spawned == null) {
            return Optional.empty();
        }
        spawned.moveTo(anchor.getX() + 0.5D, anchor.getY(), anchor.getZ() + 0.5D, 0.0F, 0.0F);
        configureNewStationEntity(level, spawned, anchor);
        level.addFreshEntity(spawned);
        sites.setFireflyEntityUuid(spawned.getUUID());
        return Optional.of(spawned);
    }

    /**
     * Reconciles a loaded or newly tracked Firefly NPC against the station anchor and YSM registry.
     * Used on {@code ServerStartedEvent}, {@code EntityJoinLevelEvent}, and
     * {@code PlayerEvent.StartTracking} so NPCs from older saves self-heal immediately.
     */
    public Optional<YsmApplyReport> reconcileFireflyEntity(
        ServerLevel level,
        Chapter1WorldSites sites,
        Entity entity,
        String reason
    ) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(sites, "sites");
        Objects.requireNonNull(entity, "entity");
        if (!entity.isAlive() || !isFireflyNpc(entity)) {
            return Optional.empty();
        }
        Optional<BlockPos> anchorOpt = sites.fireflyAnchor();
        if (anchorOpt.isPresent()) {
            enforceStationState(level, entity, anchorOpt.get(), reason);
        } else if (isMaidEntity(entity)) {
            Component displayName = Component.translatable("story.fireflymc.chapter1.npc.firefly_name");
            lastYsmApplyReport = applyMaidYsmFields(level.getServer(), entity, displayName, reason);
        }
        return Optional.ofNullable(lastYsmApplyReport);
    }

    /** Turns Firefly smoothly toward the speaking player without moving off her anchor. */
    public void facePlayer(Entity firefly, ServerPlayer player) {
        double dx = player.getX() - firefly.getX();
        double dz = player.getZ() - firefly.getZ();
        float yaw = (float) (Mth.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
        firefly.setYRot(yaw);
        firefly.setYHeadRot(yaw);
        if (firefly instanceof Mob mob) {
            mob.yBodyRot = yaw;
        }
    }

    /**
     * Triggers one of Firefly's Spring Missive YSM roulette animations ({@code extra1}/{@code extra3}/
     * {@code extra4}/{@code liaofa}) and schedules automatic return-to-idle.
     */
    public boolean triggerDialogueAnimation(
        ServerLevel level,
        Chapter1WorldSites sites,
        String animName,
        int durationTicks,
        long currentTick
    ) {
        Objects.requireNonNull(animName, "animName");
        activeAnimation = animName;
        animationStopTick = currentTick + Math.max(10, durationTicks);
        Optional<Entity> npcOpt = ensureFireflyPresent(level, sites);
        if (npcOpt.isEmpty()) {
            return false;
        }
        return invokePlayRouletteAnim(npcOpt.get(), animName);
    }

    /** Immediately stops any active roulette animation so Firefly returns cleanly to idle. */
    public void stopDialogueAnimation(ServerLevel level, Chapter1WorldSites sites) {
        activeAnimation = null;
        animationStopTick = -1L;
        sites.fireflyEntityUuid()
            .map(level::getEntity)
            .filter(Entity::isAlive)
            .ifPresent(this::invokeStopRouletteAnim);
    }

    /**
     * Periodic maintenance: stops expired animations, retries pending YSM registration every 20
     * ticks (1 second) while waiting for async reload, and runs steady maintenance every 100 ticks.
     */
    public void tick(ServerLevel level, Chapter1WorldSites sites, long currentTick) {
        if (activeAnimation != null && animationStopTick >= 0L && currentTick >= animationStopTick) {
            stopDialogueAnimation(level, sites);
        }
        if (!sites.isInitialized()) {
            return;
        }
        long interval = needsYsmReconciliation()
            ? RECONCILE_RETRY_INTERVAL_TICKS
            : STEADY_MAINTENANCE_INTERVAL_TICKS;
        if (currentTick % interval == 0L) {
            ensureFireflyPresent(level, sites);
        }
    }

    /** Checks whether {@code player} is close enough to talk with Firefly at the lowland station. */
    public boolean isPlayerWithinTalkRange(
        ServerLevel level,
        Chapter1WorldSites sites,
        ServerPlayer player
    ) {
        if (!player.serverLevel().dimension().equals(level.dimension())) {
            return false;
        }
        Optional<Entity> npc = sites.fireflyEntityUuid().map(level::getEntity).filter(Entity::isAlive);
        if (npc.isPresent()) {
            return player.distanceToSqr(npc.get()) <= INTERACT_MAX_DISTANCE_SQR;
        }
        return sites.fireflyAnchor()
            .map(anchor -> player.distanceToSqr(
                anchor.getX() + 0.5D, anchor.getY() + 0.5D, anchor.getZ() + 0.5D) <= INTERACT_MAX_DISTANCE_SQR)
            .orElse(false);
    }

    /** Reads {@code isYsmModel()} from an EntityMaid (for diagnostics & tests). */
    public boolean isMaidYsmEnabled(Entity entity) {
        if (!isMaidEntity(entity)) {
            return false;
        }
        return ServerSafeMemberAccess
            .invokeVirtual(entity, "isYsmModel", BOOLEAN_GETTER, Boolean.class)
            .orElse(false);
    }

    /** Reads the current YSM model ID from an EntityMaid (for diagnostics & GameTest assertions). */
    public Optional<String> inspectMaidYsmModelId(Entity entity) {
        if (!isMaidEntity(entity) || !isMaidYsmEnabled(entity)) {
            return Optional.empty();
        }
        return ServerSafeMemberAccess
            .invokeVirtual(entity, "getYsmModelId", STRING_GETTER, String.class)
            .filter(id -> !id.isBlank());
    }

    /** Reads the current YSM texture ID from an EntityMaid (for diagnostics & tests). */
    public Optional<String> inspectMaidYsmTexture(Entity entity) {
        if (!isMaidEntity(entity) || !isMaidYsmEnabled(entity)) {
            return Optional.empty();
        }
        return ServerSafeMemberAccess
            .invokeVirtual(entity, "getYsmModelTexture", STRING_GETTER, String.class)
            .filter(tex -> !tex.isBlank());
    }

    /** Reads whether EntityMaid currently reports {@code rouletteAnimPlaying == true}. */
    public boolean isMaidRoulettePlaying(Entity entity) {
        if (!isMaidEntity(entity)) {
            return false;
        }
        return ServerSafeMemberAccess.getBooleanField(entity, "rouletteAnimPlaying").orElse(false);
    }

    public void clearRuntimeState() {
        activeAnimation = null;
        animationStopTick = -1L;
        resetYsmVerificationState();
    }

    private void resetYsmVerificationState() {
        ysmVerifiedEntityId = null;
        ysmVerifiedModelId = null;
        ysmVerifiedTexture = null;
        ysmRegistryConfirmed = false;
        ysmApplyAttempts = 0;
        ysmFallbackNoticeLogged = false;
        ysmExhaustedLogged = false;
        lastLoggedResolvedModelId = null;
        lastYsmApplyReport = null;
    }

    @Nullable
    private Entity createStationEntity(ServerLevel level) {
        Optional<EntityType<?>> maidType = BuiltInRegistries.ENTITY_TYPE.getOptional(Chapter1Ids.MOD_TLM_MAID);
        if (maidType.isPresent()) {
            Entity maid = maidType.get().create(level);
            if (maid != null) {
                return maid;
            }
        }
        // Headless/vanilla fallback when Touhou Little Maid is not installed.
        Villager fallback = EntityType.VILLAGER.create(level);
        if (fallback != null) {
            FireflyMCMod.LOGGER.info(
                "[Chapter1] Touhou Little Maid not detected; using stationary Villager host for Firefly NPC");
        }
        return fallback;
    }

    private void configureNewStationEntity(ServerLevel level, Entity entity, BlockPos anchor) {
        entity.addTag(Chapter1Ids.ENTITY_TAG_FIREFLY_NPC);
        enforceStationState(level, entity, anchor, "spawn_new");
    }

    private void enforceStationState(ServerLevel level, Entity entity, BlockPos anchor, String reason) {
        Component displayName = Component.translatable("story.fireflymc.chapter1.npc.firefly_name");
        entity.setCustomName(displayName);
        entity.setCustomNameVisible(true);
        entity.setInvulnerable(true);
        entity.setSilent(true);
        if (entity instanceof Mob mob) {
            mob.setPersistenceRequired();
            mob.setNoAi(true);
        }
        double targetX = anchor.getX() + 0.5D;
        double targetY = anchor.getY();
        double targetZ = anchor.getZ() + 0.5D;
        if (entity.distanceToSqr(targetX, targetY, targetZ) > 2.25D) {
            entity.teleportTo(targetX, targetY, targetZ);
        }
        if (isMaidEntity(entity)) {
            lastYsmApplyReport = applyMaidYsmFields(level.getServer(), entity, displayName, reason);
        } else {
            lastYsmApplyReport = new YsmApplyReport(
                YsmApplyStatus.NOT_MAID, "", "", false, "", "", ysmApplyAttempts);
        }
    }

    private YsmApplyReport applyMaidYsmFields(
        @Nullable MinecraftServer server,
        Entity maid,
        Component displayName,
        String reason
    ) {
        ServerSafeMemberAccess.invokeVoid(maid, "setHomeModeEnable", BOOLEAN_SETTER, true);
        ServerSafeMemberAccess.invokeVoid(maid, "setInSittingPose", BOOLEAN_SETTER, false);

        Optional<Boolean> alreadyYsmOpt = ServerSafeMemberAccess.invokeVirtual(
            maid, "isYsmModel", BOOLEAN_GETTER, Boolean.class);
        if (alreadyYsmOpt.isEmpty()) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Step 3/4 Entity: EntityMaid YSM integration methods unavailable on {}",
                maid.getClass().getName());
            return new YsmApplyReport(
                YsmApplyStatus.MAID_API_UNAVAILABLE, "", "", false, "", "", ysmApplyAttempts);
        }

        boolean currentIsYsm = alreadyYsmOpt.get();
        String currentId = ServerSafeMemberAccess
            .invokeVirtual(maid, "getYsmModelId", STRING_GETTER, String.class)
            .orElse("");
        String currentTex = ServerSafeMemberAccess
            .invokeVirtual(maid, "getYsmModelTexture", STRING_GETTER, String.class)
            .orElse("");

        String configuredId = ysmModelId();
        String desiredTexture = ysmTexture();
        UUID entityUuid = maid.getUUID();

        // Fast path: already verified against YSM's live registry and entity fields still match.
        if (ysmRegistryConfirmed
            && entityUuid.equals(ysmVerifiedEntityId)
            && currentIsYsm
            && Objects.equals(ysmVerifiedModelId, currentId)
            && Objects.equals(ysmVerifiedTexture, currentTex)) {
            return new YsmApplyReport(
                YsmApplyStatus.APPLIED_AND_VERIFIED,
                ysmVerifiedModelId,
                ysmVerifiedTexture,
                currentIsYsm,
                currentId,
                currentTex,
                ysmApplyAttempts
            );
        }

        Chapter1YsmRegistry.RegistrySnapshot snapshot = registryProbe.apply(server);
        boolean registryAuthoritative = snapshot.ysmLoaded()
            && snapshot.ysmAvailable()
            && snapshot.registryReadable();

        String targetModelId;
        if (registryAuthoritative) {
            Optional<String> resolved = Chapter1YsmRegistry.resolveRegisteredModelId(
                configuredId, snapshot.registeredModelIds());
            if (resolved.isEmpty()) {
                // YSM is still loading/reloading custom models or the file was removed.
                // Ensure the entity is at least tagged with the canonical candidate so it never stays blank,
                // then keep retrying until YSM finishes registering the model (up to MAX_YSM_APPLY_ATTEMPTS).
                String provisionalId = Chapter1YsmRegistry.normalizeFallbackModelId(configuredId);
                if (!currentIsYsm || currentId.isBlank()) {
                    writeMaidYsmFields(maid, provisionalId, desiredTexture, displayName);
                }
                ysmApplyAttempts++;
                boolean readIsYsm = isMaidYsmEnabled(maid);
                String readId = ServerSafeMemberAccess
                    .invokeVirtual(maid, "getYsmModelId", STRING_GETTER, String.class)
                    .orElse("");
                String readTex = ServerSafeMemberAccess
                    .invokeVirtual(maid, "getYsmModelTexture", STRING_GETTER, String.class)
                    .orElse("");
                if (ysmApplyAttempts >= MAX_YSM_APPLY_ATTEMPTS) {
                    if (!ysmExhaustedLogged) {
                        ysmExhaustedLogged = true;
                        FireflyMCMod.LOGGER.warn(
                            "[Chapter1] Step 2/4 Registry: Exhausted {} retries waiting for YSM to register '{}' "
                                + "(source={}, totalModels={}, sample={}); verify config/yes_steve_model/custom/{} and run /ysm model reload",
                            MAX_YSM_APPLY_ATTEMPTS,
                            configuredId,
                            snapshot.source(),
                            snapshot.registeredModelIds().size(),
                            Chapter1YsmRegistry.summarizeIds(snapshot.registeredModelIds(), 8),
                            Chapter1Ids.YSM_FIREFLY_MODEL_FILE
                        );
                    }
                    return new YsmApplyReport(
                        YsmApplyStatus.RETRIES_EXHAUSTED,
                        provisionalId, desiredTexture, readIsYsm, readId, readTex, ysmApplyAttempts);
                }
                if (ysmApplyAttempts == 1 || ysmApplyAttempts % 5 == 0) {
                    FireflyMCMod.LOGGER.warn(
                        "[Chapter1] Step 2/4 Registry: YSM has {} models (via {}) but '{}' is not registered yet "
                            + "(attempt {}/{}, reason={}); waiting for async reload",
                        snapshot.registeredModelIds().size(),
                        snapshot.source(),
                        configuredId,
                        ysmApplyAttempts,
                        MAX_YSM_APPLY_ATTEMPTS,
                        reason
                    );
                }
                return new YsmApplyReport(
                    YsmApplyStatus.WAITING_FOR_YSM_REGISTRY,
                    provisionalId, desiredTexture, readIsYsm, readId, readTex, ysmApplyAttempts);
            }
            targetModelId = resolved.get();
            if (!targetModelId.equals(lastLoggedResolvedModelId)) {
                lastLoggedResolvedModelId = targetModelId;
                FireflyMCMod.LOGGER.info(
                    "[Chapter1] Step 2/4 Registry: YSM ready ({} models via {}); resolved Firefly modelId='{}' (configured='{}')",
                    snapshot.registeredModelIds().size(), snapshot.source(), targetModelId, configuredId);
            }
        } else {
            targetModelId = Chapter1YsmRegistry.normalizeFallbackModelId(configuredId);
            if (!ysmFallbackNoticeLogged) {
                ysmFallbackNoticeLogged = true;
                if (snapshot.ysmLoaded() && !snapshot.ysmAvailable()) {
                    FireflyMCMod.LOGGER.warn(
                        "[Chapter1] Step 2/4 Registry: Yes Steve Model is loaded but native core is unavailable ({}); "
                            + "writing normalized modelId='{}' (configured='{}') directly to EntityMaid",
                        snapshot.source(), targetModelId, configuredId);
                } else if (snapshot.ysmLoaded()) {
                    FireflyMCMod.LOGGER.info(
                        "[Chapter1] Step 2/4 Registry: YSM loaded but server registry unreadable ({}); "
                            + "writing normalized modelId='{}' (configured='{}') directly to EntityMaid",
                        snapshot.source(), targetModelId, configuredId);
                } else {
                    FireflyMCMod.LOGGER.info(
                        "[Chapter1] Step 2/4 Registry: Yes Steve Model not loaded; writing normalized modelId='{}' to EntityMaid",
                        targetModelId);
                }
            }
        }

        boolean needsWrite = !currentIsYsm
            || !targetModelId.equals(currentId)
            || !desiredTexture.equals(currentTex);
        if (needsWrite) {
            writeMaidYsmFields(maid, targetModelId, desiredTexture, displayName);
        }

        // Read back all three SynchedEntityData fields to prove the write stuck.
        boolean readIsYsm = ServerSafeMemberAccess
            .invokeVirtual(maid, "isYsmModel", BOOLEAN_GETTER, Boolean.class)
            .orElse(false);
        String readId = ServerSafeMemberAccess
            .invokeVirtual(maid, "getYsmModelId", STRING_GETTER, String.class)
            .orElse("");
        String readTex = ServerSafeMemberAccess
            .invokeVirtual(maid, "getYsmModelTexture", STRING_GETTER, String.class)
            .orElse("");

        boolean readbackMatched = readIsYsm
            && targetModelId.equals(readId)
            && desiredTexture.equals(readTex);

        if (!readbackMatched) {
            ysmApplyAttempts++;
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Step 3/4 Entity: Readback mismatch on Firefly NPC uuid={} (reason={}, attempt {}/{}): "
                    + "expected=(isYsm=true, modelId='{}', tex='{}'), actual=(isYsm={}, modelId='{}', tex='{}')",
                entityUuid, reason, ysmApplyAttempts, MAX_YSM_APPLY_ATTEMPTS,
                targetModelId, desiredTexture, readIsYsm, readId, readTex);
            YsmApplyStatus status = ysmApplyAttempts >= MAX_YSM_APPLY_ATTEMPTS
                ? YsmApplyStatus.RETRIES_EXHAUSTED
                : YsmApplyStatus.READBACK_MISMATCH_RETRY;
            return new YsmApplyReport(
                status, targetModelId, desiredTexture, readIsYsm, readId, readTex, ysmApplyAttempts);
        }

        boolean newlyVerified = !entityUuid.equals(ysmVerifiedEntityId)
            || !Objects.equals(ysmVerifiedModelId, targetModelId)
            || !Objects.equals(ysmVerifiedTexture, desiredTexture)
            || (registryAuthoritative && !ysmRegistryConfirmed);

        ysmVerifiedEntityId = entityUuid;
        ysmVerifiedModelId = targetModelId;
        ysmVerifiedTexture = desiredTexture;
        ysmRegistryConfirmed = registryAuthoritative;
        ysmApplyAttempts = 0;
        ysmExhaustedLogged = false;

        if (needsWrite || newlyVerified) {
            FireflyMCMod.LOGGER.info(
                "[Chapter1] Step 3/4 Entity: Verified YSM fields on Firefly NPC uuid={} (reason={}, registryConfirmed={}, "
                    + "isYsmModel={}, modelId='{}', texture='{}', previousModelId='{}')",
                entityUuid, reason, registryAuthoritative, readIsYsm, readId, readTex, currentId);
        }

        return new YsmApplyReport(
            registryAuthoritative
                ? YsmApplyStatus.APPLIED_AND_VERIFIED
                : YsmApplyStatus.APPLIED_FALLBACK_YSM_UNAVAILABLE,
            targetModelId,
            desiredTexture,
            readIsYsm,
            readId,
            readTex,
            0
        );
    }

    private void writeMaidYsmFields(
        Entity maid,
        String modelId,
        String texture,
        Component displayName
    ) {
        boolean flagApplied = ServerSafeMemberAccess.invokeVoid(
            maid, "setIsYsmModel", BOOLEAN_SETTER, true);
        boolean modelApplied = ServerSafeMemberAccess.invokeVoid(
            maid, "setYsmModel", SET_YSM_MODEL_TYPE, modelId, texture, displayName);
        if (!flagApplied || !modelApplied) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Step 3/4 Entity: Failed invoking EntityMaid YSM setters on {} (setIsYsmModel={}, setYsmModel={})",
                maid.getClass().getName(), flagApplied, modelApplied);
        }
    }

    private boolean invokePlayRouletteAnim(Entity entity, String animName) {
        if (!isMaidEntity(entity)) {
            return false;
        }
        boolean invoked = ServerSafeMemberAccess.invokeVoid(
            entity, "playRouletteAnim", PLAY_ROULETTE_TYPE, animName);
        if (!invoked) {
            FireflyMCMod.LOGGER.debug("[Chapter1] playRouletteAnim({}) skipped: method unavailable", animName);
        }
        return invoked;
    }

    private void invokeStopRouletteAnim(Entity entity) {
        if (!isMaidEntity(entity)) {
            return;
        }
        if (!ServerSafeMemberAccess.invokeVoid(entity, "stopRouletteAnim", VOID_NO_ARGS)) {
            FireflyMCMod.LOGGER.debug("[Chapter1] stopRouletteAnim skipped: method unavailable");
        }
    }
}
