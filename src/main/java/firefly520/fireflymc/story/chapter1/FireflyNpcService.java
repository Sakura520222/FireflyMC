package firefly520.fireflymc.story.chapter1;

import firefly520.fireflymc.FireflyMCMod;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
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
 * <p>All Touhou Little Maid calls use dynamic reflection so FireflyMC requires zero compile-time
 * dependency on external modpack JARs, while cleanly falling back to a stationary invulnerable
 * Villager host only in vanilla headless environments where Touhou Little Maid is not loaded.</p>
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

    private static final String MAID_CLASS_NAME =
        "com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid";

    private static final MethodType BOOLEAN_GETTER = MethodType.methodType(boolean.class);
    private static final MethodType STRING_GETTER = MethodType.methodType(String.class);
    private static final MethodType BOOLEAN_SETTER = MethodType.methodType(void.class, boolean.class);
    private static final MethodType SET_YSM_MODEL_TYPE =
        MethodType.methodType(void.class, String.class, String.class, Component.class);
    private static final MethodType PLAY_ROULETTE_TYPE = MethodType.methodType(void.class, String.class);
    private static final MethodType VOID_NO_ARGS = MethodType.methodType(void.class);

    @Nullable
    private String activeAnimation;
    private long animationStopTick = -1L;
    @Nullable
    private String ysmModelIdOverride;
    @Nullable
    private String ysmTextureOverride;

    public boolean isTouhouLittleMaidInstalled() {
        return BuiltInRegistries.ENTITY_TYPE.containsKey(Chapter1Ids.MOD_TLM_MAID);
    }

    public boolean isFireflyNpc(@Nullable Entity entity) {
        return entity != null && entity.getTags().contains(Chapter1Ids.ENTITY_TAG_FIREFLY_NPC);
    }

    public boolean isMaidEntity(@Nullable Entity entity) {
        return entity != null && MAID_CLASS_NAME.equals(entity.getClass().getName());
    }

    /** Allows overriding the runtime YSM model ID if YSM normalizes a custom package name. */
    public void setYsmModelId(String modelId) {
        if (modelId != null && !modelId.isBlank()) {
            this.ysmModelIdOverride = modelId;
        }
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
            enforceStationState(existing, anchor);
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
            enforceStationState(recovered, anchor);
            return Optional.of(recovered);
        }

        // 3. Spawn a fresh shared station NPC (Touhou Little Maid primary path, Villager vanilla fallback).
        Entity spawned = createStationEntity(level);
        if (spawned == null) {
            return Optional.empty();
        }
        spawned.moveTo(anchor.getX() + 0.5D, anchor.getY(), anchor.getZ() + 0.5D, 0.0F, 0.0F);
        configureNewStationEntity(spawned, anchor);
        level.addFreshEntity(spawned);
        sites.setFireflyEntityUuid(spawned.getUUID());
        return Optional.of(spawned);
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

    /** Periodic maintenance: stops expired animations and re-applies station posture/YSM fields. */
    public void tick(ServerLevel level, Chapter1WorldSites sites, long currentTick) {
        if (activeAnimation != null && animationStopTick >= 0L && currentTick >= animationStopTick) {
            stopDialogueAnimation(level, sites);
        }
        if (currentTick % 100L == 0L && sites.isInitialized()) {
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

    /** Reads the current YSM model ID from an EntityMaid (for diagnostics & GameTest assertions). */
    public Optional<String> inspectMaidYsmModelId(Entity entity) {
        if (!isMaidEntity(entity)) {
            return Optional.empty();
        }
        boolean isYsm = ServerSafeMemberAccess
            .invokeVirtual(entity, "isYsmModel", BOOLEAN_GETTER, Boolean.class)
            .orElse(false);
        if (!isYsm) {
            return Optional.empty();
        }
        return ServerSafeMemberAccess
            .invokeVirtual(entity, "getYsmModelId", STRING_GETTER, String.class)
            .filter(id -> !id.isBlank());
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

    private void configureNewStationEntity(Entity entity, BlockPos anchor) {
        entity.addTag(Chapter1Ids.ENTITY_TAG_FIREFLY_NPC);
        enforceStationState(entity, anchor);
    }

    private void enforceStationState(Entity entity, BlockPos anchor) {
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
            applyMaidYsmFields(entity, displayName);
        }
    }

    private void applyMaidYsmFields(Entity maid, Component displayName) {
        ServerSafeMemberAccess.invokeVoid(maid, "setHomeModeEnable", BOOLEAN_SETTER, true);
        ServerSafeMemberAccess.invokeVoid(maid, "setInSittingPose", BOOLEAN_SETTER, false);

        Optional<Boolean> alreadyYsmOpt = ServerSafeMemberAccess.invokeVirtual(
            maid, "isYsmModel", BOOLEAN_GETTER, Boolean.class);
        if (alreadyYsmOpt.isEmpty()) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] EntityMaid YSM integration methods unavailable on {}", maid.getClass().getName());
            return;
        }
        boolean alreadyYsm = alreadyYsmOpt.get();
        String currentId = ServerSafeMemberAccess
            .invokeVirtual(maid, "getYsmModelId", STRING_GETTER, String.class)
            .orElse("");
        String currentTex = ServerSafeMemberAccess
            .invokeVirtual(maid, "getYsmModelTexture", STRING_GETTER, String.class)
            .orElse("");

        String desiredModelId = ysmModelId();
        String desiredTexture = ysmTexture();
        if (!alreadyYsm) {
            ServerSafeMemberAccess.invokeVoid(maid, "setIsYsmModel", BOOLEAN_SETTER, true);
        }
        if (!desiredModelId.equals(currentId) || !desiredTexture.equals(currentTex)) {
            boolean applied = ServerSafeMemberAccess.invokeVoid(
                maid, "setYsmModel", SET_YSM_MODEL_TYPE, desiredModelId, desiredTexture, displayName);
            if (!applied) {
                FireflyMCMod.LOGGER.warn(
                    "[Chapter1] Failed to invoke EntityMaid.setYsmModel on {}", maid.getClass().getName());
            }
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
