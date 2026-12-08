package firefly520.fireflymc.story.prologue;

import com.mojang.logging.LogUtils;
import firefly520.fireflymc.story.StoryDifficultyChangeEvent;
import firefly520.fireflymc.story.StoryTriggers;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.progress.StoryAttachments;
import firefly520.fireflymc.story.progress.StoryEncounterCheckpoint;
import firefly520.fireflymc.story.progress.StoryProgress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Manages Stage 4 controlled Gatehouse encounters with per-player reusable arena slots, strict
 * ownership isolation, loot suppression, Mowzie's Ferrous Wroughtnaut integration (with vanilla
 * Breeze fallback when Mowzie's Mobs is absent), and mid-fight Peaceful/no-spawning checkpointing.
 */
public final class PrologueEncounterService {
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final String TAG_ENCOUNTER = "fireflymc_story_encounter";
    public static final String TAG_OWNER = "fireflymc_story_owner";
    public static final String TAG_SLOT = "fireflymc_story_slot";
    public static final String TAG_MOD_BOSS = "fireflymc_story_mod_boss";

    public static final String PHASE_ACTIVE = "active_combat";
    public static final String PHASE_PAUSED = "paused_combat";
    public static final String PHASE_DEFEATED = "defeated";

    public static final String META_PENDING_DECK_RESPAWN = "pending_deck_respawn";
    public static final String META_PENDING_DECK_RETURN = "pending_deck_return";

    private final PrologueContraptionService contraptions;
    private final Map<UUID, ActiveEncounter> activeByOwner = new HashMap<>();
    private final Map<Integer, UUID> slotOwners = new HashMap<>();
    private final Set<UUID> pendingDeckRespawn = new HashSet<>();

    public PrologueEncounterService(PrologueContraptionService contraptions) {
        this.contraptions = Objects.requireNonNull(contraptions, "contraptions");
    }

    public record ActiveEncounter(
        UUID ownerId,
        UUID bossEntityId,
        int slotIndex,
        BlockPos slotOrigin,
        boolean usedModBoss,
        int effectiveHits
    ) {
        ActiveEncounter withEffectiveHit() {
            return new ActiveEncounter(
                ownerId, bossEntityId, slotIndex, slotOrigin, usedModBoss, effectiveHits + 1);
        }
    }

    /** Pure slot allocator for concurrent players (reuses lowest free slot index). */
    public int allocateSlot(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        for (Map.Entry<Integer, UUID> entry : slotOwners.entrySet()) {
            if (entry.getValue().equals(playerId)) {
                return entry.getKey();
            }
        }
        int slot = 0;
        while (slotOwners.containsKey(slot)) {
            slot++;
        }
        slotOwners.put(slot, playerId);
        return slot;
    }

    public void releaseSlot(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        slotOwners.entrySet().removeIf(entry -> entry.getValue().equals(playerId));
        activeByOwner.remove(playerId);
    }

    public Optional<ActiveEncounter> activeEncounter(UUID playerId) {
        return Optional.ofNullable(activeByOwner.get(playerId));
    }

    /** Pure ownership check: only the encounter's owning player may damage a story-owned boss. */
    public static boolean isOwnerAllowedToDamage(
        @Nullable UUID bossOwnerId,
        @Nullable UUID attackingPlayerId
    ) {
        if (bossOwnerId == null) {
            return true; // Natural entity, not a story-controlled encounter boss.
        }
        if (attackingPlayerId == null) {
            return true; // Non-player environmental/self damage does not steal ownership.
        }
        return bossOwnerId.equals(attackingPlayerId);
    }

    /** Pure policy: an already defeated encounter must never respawn on difficulty changes. */
    public static boolean shouldRespawnOnReenter(StoryProgress progress) {
        Objects.requireNonNull(progress, "progress");
        return progress.encounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN)
            .map(cp -> !PHASE_DEFEATED.equals(cp.phase()))
            .orElse(true);
    }

    /** Pure checkpoint builder used when pausing combat mid-fight (Peaceful / no_mob_spawning). */
    public static StoryEncounterCheckpoint buildPausedCheckpoint(
        double currentHealth,
        double maxHealth,
        int effectiveHits,
        boolean usedModBoss
    ) {
        double safeMax = Math.max(1.0D, maxHealth);
        double safeHealth = Math.clamp(currentHealth, 1.0D, safeMax);
        CompoundTag meta = new CompoundTag();
        meta.putInt("effective_hits", Math.max(0, effectiveHits));
        meta.putBoolean("used_mod_boss", usedModBoss);
        return new StoryEncounterCheckpoint(PHASE_PAUSED, safeHealth, safeMax, meta);
    }

    /** Starts or resumes a player's personal Stage 4 controlled Gatehouse encounter. */
    public boolean startOrResumeEncounter(ServerPlayer player, PrologueWorldSites sites) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(sites, "sites");
        MinecraftServer server = player.server;
        StoryDifficultyContext diff = StoryTriggers.currentDifficulty(server);
        if (!diff.isCombatAllowed()) {
            player.sendSystemMessage(Component.translatable(
                "story.fireflymc.prologue.recover_core.hint.no_mob_spawning")
                .withStyle(ChatFormatting.AQUA));
            return false;
        }

        StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
        if (contraptions.isPersonalGuardianDefeated(progress) || !shouldRespawnOnReenter(progress)) {
            player.sendSystemMessage(Component.translatable(
                "story.fireflymc.prologue.s4.encounter_already_defeated")
                .withStyle(ChatFormatting.GREEN));
            return false;
        }

        ServerLevel overworld = server.overworld();
        // If player already has a live boss in this session, simply teleport them back into the arena.
        ActiveEncounter existing = activeByOwner.get(player.getUUID());
        if (existing != null) {
            Entity boss = overworld.getEntity(existing.bossEntityId());
            if (boss != null && boss.isAlive()) {
                teleportPlayerToArenaEntrance(player, overworld, existing.slotOrigin());
                return true;
            }
            releaseSlot(player.getUUID());
        }

        int slotIndex = allocateSlot(player.getUUID());
        BlockPos slotOrigin = PrologueSiteBuilder.ensureArenaSlotBuilt(overworld, sites, slotIndex);
        // Seal the north exit gate while combat is active; victory opens it for a walkable exit.
        PrologueSiteBuilder.setArenaExitGateOpen(overworld, slotOrigin, false);
        boolean hardBaffles = diff.tier() == StoryDifficultyTier.HARD
            || diff.tier() == StoryDifficultyTier.HARDCORE;
        PrologueSiteBuilder.setArenaCoverBaffles(overworld, slotOrigin, hardBaffles);
        pendingDeckRespawn.remove(player.getUUID());

        BlockPos bossSpawn = slotOrigin.offset(8, 1, 8);
        Optional<EntityType<?>> modBossType =
            BuiltInRegistries.ENTITY_TYPE.getOptional(PrologueIds.MOD_MOWZIE_WROUGHTNAUT);
        boolean usedModBoss = modBossType.isPresent();
        EntityType<?> spawnType = modBossType.orElseGet(() ->
            BuiltInRegistries.ENTITY_TYPE.get(PrologueIds.FALLBACK_BREEZE));

        Entity created = spawnType.create(overworld);
        if (!(created instanceof LivingEntity boss)) {
            releaseSlot(player.getUUID());
            LOGGER.error("Failed to create Stage 4 encounter boss entity type={}", spawnType);
            return false;
        }

        boss.moveTo(bossSpawn.getX() + 0.5D, bossSpawn.getY(), bossSpawn.getZ() + 0.5D, 180.0F, 0.0F);
        if (boss instanceof Mob mob) {
            mob.setPersistenceRequired();
            mob.finalizeSpawn(overworld, overworld.getCurrentDifficultyAt(bossSpawn),
                MobSpawnType.EVENT, null);
        }

        // Configure Mowzie's Ferrous Wroughtnaut NBT (restPos/active/alwaysActive) without compile dep.
        if (usedModBoss) {
            CompoundTag nbt = new CompoundTag();
            boss.saveWithoutId(nbt);
            nbt.put("restPos", NbtUtils.writeBlockPos(bossSpawn));
            nbt.putBoolean("active", true);
            nbt.putBoolean("alwaysActive", false);
            nbt.putBoolean("PersistenceRequired", true);
            boss.load(nbt);
        }

        // Tag ownership and slot on persistentData so bystanders & native drops are strictly isolated.
        CompoundTag persistent = boss.getPersistentData();
        persistent.putString(TAG_ENCOUNTER, PrologueIds.ENCOUNTER_GATE_GUARDIAN);
        persistent.putString(TAG_OWNER, player.getUUID().toString());
        persistent.putInt(TAG_SLOT, slotIndex);
        persistent.putBoolean(TAG_MOD_BOSS, usedModBoss);

        // Restore saved health checkpoint if resuming from a mid-fight Peaceful/no-spawning pause.
        Optional<StoryEncounterCheckpoint> checkpoint =
            progress.encounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN);
        int priorHits = 0;
        boolean resumed = false;
        if (checkpoint.isPresent()
            && PHASE_PAUSED.equals(checkpoint.get().phase())
            && checkpoint.get().health() > 0.0D) {
            float restoredHp = (float) Math.clamp(checkpoint.get().health(), 1.0D, boss.getMaxHealth());
            boss.setHealth(restoredHp);
            priorHits = checkpoint.get().metadata().getInt("effective_hits");
            resumed = true;
        }

        // Move player to arena entrance and register a standard post-teleport chunk ticket for Slot 1+
        // so the boss spawn chunk is promoted to entity-ticking before spawning.
        teleportPlayerToArenaEntrance(player, overworld, slotOrigin);
        overworld.getChunkSource().addRegionTicket(
            TicketType.POST_TELEPORT, new ChunkPos(bossSpawn), 2, player.getId());
        overworld.getChunk(bossSpawn);
        if (!overworld.addFreshEntity(boss)) {
            releaseSlot(player.getUUID());
            teleportPlayerToObservationDeck(player, sites);
            return false;
        }

        ActiveEncounter active = new ActiveEncounter(
            player.getUUID(), boss.getUUID(), slotIndex, slotOrigin, usedModBoss, priorHits);
        activeByOwner.put(player.getUUID(), active);

        CompoundTag activeMeta = new CompoundTag();
        activeMeta.putInt("effective_hits", priorHits);
        activeMeta.putBoolean("used_mod_boss", usedModBoss);
        progress.putEncounter(
            PrologueIds.ENCOUNTER_GATE_GUARDIAN,
            new StoryEncounterCheckpoint(PHASE_ACTIVE, boss.getHealth(), boss.getMaxHealth(), activeMeta)
        );
        if (resumed) {
            player.sendSystemMessage(Component.translatable(
                "story.fireflymc.prologue.s4.encounter_resume",
                Math.round(boss.getHealth()),
                Math.round(boss.getMaxHealth())
            ).withStyle(ChatFormatting.GOLD));
        } else {
            player.sendSystemMessage(Component.translatable(
                usedModBoss
                    ? "story.fireflymc.prologue.s4.encounter_start"
                    : "story.fireflymc.prologue.s4.encounter_start_fallback",
                slotIndex + 1
            ).withStyle(ChatFormatting.GOLD));
        }
        return true;
    }

    /** Returns true if {@code pos} is the inside-arena retreat switch for any built arena slot. */
    public boolean isArenaRetreatSwitch(BlockPos pos, PrologueWorldSites sites) {
        if (pos == null || sites == null || !sites.isInitialized()) {
            return false;
        }
        for (BlockPos slotOrigin : sites.arenaSlots().values()) {
            if (PrologueSiteBuilder.arenaRetreatLeverPos(slotOrigin).equals(pos)) {
                return true;
            }
        }
        return false;
    }

    /** Handles retreat to safe observation deck; checkpoints live boss HP, cleans boss, and preserves progress. */
    public void retreatPlayer(ServerPlayer player, PrologueWorldSites sites) {
        ActiveEncounter active = activeByOwner.get(player.getUUID());
        if (active != null) {
            ServerLevel overworld = player.server.overworld();
            Entity raw = overworld.getEntity(active.bossEntityId());
            if (raw instanceof LivingEntity boss && boss.isAlive()) {
                StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
                progress.putEncounter(
                    PrologueIds.ENCOUNTER_GATE_GUARDIAN,
                    buildPausedCheckpoint(
                        boss.getHealth(), boss.getMaxHealth(),
                        active.effectiveHits(), active.usedModBoss())
                );
                if (ownerOf(boss) != null) {
                    boss.discard();
                }
            } else {
                discardBoss(overworld, active.bossEntityId());
            }
            releaseSlot(player.getUUID());
        }
        teleportPlayerToObservationDeck(player, sites);
        player.sendSystemMessage(Component.translatable("story.fireflymc.prologue.s4.encounter_retreat")
            .withStyle(ChatFormatting.AQUA));
    }

    // ---- NeoForge Event Hooks ----

    public void onIncomingDamage(LivingIncomingDamageEvent event) {
        LivingEntity target = event.getEntity();
        UUID ownerId = ownerOf(target);
        if (ownerId == null) {
            return;
        }
        Entity attacker = event.getSource().getEntity();
        if (attacker instanceof ServerPlayer player
            && !isOwnerAllowedToDamage(ownerId, player.getUUID())) {
            event.setCanceled(true);
            player.sendSystemMessage(Component.translatable(
                "story.fireflymc.prologue.s4.encounter_not_owner")
                .withStyle(ChatFormatting.RED));
        }
    }

    public void onLivingDamagePost(LivingDamageEvent.Post event) {
        LivingEntity target = event.getEntity();
        UUID ownerId = ownerOf(target);
        if (ownerId == null || event.getNewDamage() <= 0.0F) {
            return;
        }
        ActiveEncounter active = activeByOwner.get(ownerId);
        if (active == null || !active.bossEntityId().equals(target.getUUID())) {
            return;
        }
        Entity attacker = event.getSource().getEntity();
        if (attacker instanceof ServerPlayer player && player.getUUID().equals(ownerId)) {
            ActiveEncounter updated = active.withEffectiveHit();
            activeByOwner.put(ownerId, updated);
            if (target.isAlive() && target.getHealth() > 0.0F) {
                StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
                CompoundTag meta = new CompoundTag();
                meta.putInt("effective_hits", updated.effectiveHits());
                meta.putBoolean("used_mod_boss", updated.usedModBoss());
                progress.putEncounter(
                    PrologueIds.ENCOUNTER_GATE_GUARDIAN,
                    new StoryEncounterCheckpoint(
                        PHASE_ACTIVE, target.getHealth(), target.getMaxHealth(), meta)
                );
            }
        }
    }

    public void onLivingDeath(LivingDeathEvent event) {
        LivingEntity entity = event.getEntity();

        // Case 1: Encounter player died -> save checkpoint (no item compensation, vanilla death intact),
        // recycle boss, and queue respawn repositioning to Stage 4 observation deck.
        if (entity instanceof ServerPlayer deadPlayer) {
            ActiveEncounter active = activeByOwner.get(deadPlayer.getUUID());
            if (active != null) {
                ServerLevel overworld = deadPlayer.server.overworld();
                Entity raw = overworld.getEntity(active.bossEntityId());
                StoryProgress progress = deadPlayer.getData(StoryAttachments.PROGRESS.get());
                double hp = 1.0D;
                double maxHp = 40.0D;
                if (raw instanceof LivingEntity boss && boss.isAlive()) {
                    hp = boss.getHealth();
                    maxHp = boss.getMaxHealth();
                    if (ownerOf(boss) != null) {
                        boss.discard();
                    }
                } else {
                    Optional<StoryEncounterCheckpoint> prior =
                        progress.encounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN);
                    if (prior.isPresent() && prior.get().maxHealth() > 0.0D) {
                        hp = prior.get().health();
                        maxHp = prior.get().maxHealth();
                    }
                }
                StoryEncounterCheckpoint paused = buildPausedCheckpoint(
                    hp, maxHp, active.effectiveHits(), active.usedModBoss());
                CompoundTag meta = paused.metadata();
                meta.putBoolean(META_PENDING_DECK_RESPAWN, true);
                progress.putEncounter(
                    PrologueIds.ENCOUNTER_GATE_GUARDIAN,
                    new StoryEncounterCheckpoint(PHASE_PAUSED, paused.health(), paused.maxHealth(), meta)
                );
                pendingDeckRespawn.add(deadPlayer.getUUID());
                releaseSlot(deadPlayer.getUUID());
            }
            return;
        }

        // Case 2: Story-owned encounter boss died -> credit ONLY the owning player & unlock walkable exit!
        UUID ownerId = ownerOf(entity);
        if (ownerId == null) {
            return;
        }
        ActiveEncounter active = activeByOwner.get(ownerId);
        if (active == null || !active.bossEntityId().equals(entity.getUUID())) {
            return;
        }
        releaseSlot(ownerId);
        MinecraftServer server = entity.getServer();
        if (server == null) {
            return;
        }
        // Open this arena's north exit gate so the victorious player walks out back to Stage 4 deck!
        PrologueSiteBuilder.setArenaExitGateOpen(server.overworld(), active.slotOrigin(), true);
        ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
        if (owner == null) {
            return;
        }
        Entity killer = event.getSource().getEntity();
        boolean ownerCredited = (killer instanceof ServerPlayer p && p.getUUID().equals(ownerId))
            || active.effectiveHits() > 0;
        if (!ownerCredited) {
            return;
        }

        StoryProgress progress = owner.getData(StoryAttachments.PROGRESS.get());
        CompoundTag meta = new CompoundTag();
        meta.putInt("effective_hits", Math.max(1, active.effectiveHits()));
        meta.putBoolean("used_mod_boss", active.usedModBoss());
        progress.putEncounter(
            PrologueIds.ENCOUNTER_GATE_GUARDIAN,
            new StoryEncounterCheckpoint(PHASE_DEFEATED, 0.0D, entity.getMaxHealth(), meta)
        );
        contraptions.recordPersonalGuardianDefeated(progress);
        owner.sendSystemMessage(Component.translatable("story.fireflymc.prologue.s4.encounter_defeated")
            .withStyle(ChatFormatting.GREEN));
        StoryTriggers.fireCustomEvent(server, owner, PrologueIds.EVT_S4_DEFEAT_GUARDIAN, 1);
    }

    /** Repositions an encounter participant to Stage 4 observation deck upon respawn (without Hardcore interference). */
    public void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event, PrologueWorldSites sites) {
        if (event.isEndConquered() || !(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
        boolean markedInMemory = pendingDeckRespawn.remove(player.getUUID());
        boolean markedInProgress = progress.encounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN)
            .map(cp -> cp.metadata().getBoolean(META_PENDING_DECK_RESPAWN))
            .orElse(false);
        if (!markedInMemory && !markedInProgress) {
            return;
        }
        clearEncounterPendingFlags(progress);
        if (player.isSpectator()) {
            // Respect Hardcore spectator mode without forcing a teleport.
            return;
        }
        teleportPlayerToObservationDeck(player, sites);
        player.sendSystemMessage(Component.translatable("story.fireflymc.prologue.s4.encounter_death_respawn")
            .withStyle(ChatFormatting.AQUA));
    }

    /** Returns a player who disconnected mid-encounter safely to the Stage 4 observation deck on login. */
    public void onPlayerLoggedIn(ServerPlayer player, PrologueWorldSites sites) {
        if (player == null || sites == null || !sites.isInitialized()) {
            return;
        }
        StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
        boolean pendingReturn = progress.encounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN)
            .map(cp -> cp.metadata().getBoolean(META_PENDING_DECK_RETURN))
            .orElse(false);
        boolean trappedInsideSlot = false;
        if (!pendingReturn && activeByOwner.get(player.getUUID()) == null && player.isAlive() && !player.isSpectator()) {
            BlockPos pos = player.blockPosition();
            for (BlockPos slotOrigin : sites.arenaSlots().values()) {
                if (PrologueSiteBuilder.isInsideArenaSlot(pos, slotOrigin)) {
                    BlockPos gateCenter = PrologueSiteBuilder.arenaExitGateCenter(slotOrigin);
                    if (!player.server.overworld().getBlockState(gateCenter).isAir()) {
                        trappedInsideSlot = true;
                        break;
                    }
                }
            }
        }
        if (!pendingReturn && !trappedInsideSlot) {
            return;
        }
        clearEncounterPendingFlags(progress);
        if (player.isAlive() && !player.isSpectator()) {
            teleportPlayerToObservationDeck(player, sites);
            player.sendSystemMessage(Component.translatable("story.fireflymc.prologue.s4.encounter_relogin_return")
                .withStyle(ChatFormatting.AQUA));
        }
    }

    public void onLivingDrops(LivingDropsEvent event) {
        if (ownerOf(event.getEntity()) != null) {
            // Isolate story encounter drops so native Wroughtnaut loot cannot be farmed or gate story.
            event.getDrops().clear();
            event.setCanceled(true);
        }
    }

    /**
     * Responds immediately to online difficulty or {@code doMobSpawning} changes:
     * <ul>
     *   <li>Combat -> Peaceful / no-mob-spawning: snapshots boss HP checkpoint immediately, removes
     *       the transient boss, returns player safely to the observation deck, and opens Sluice.</li>
     *   <li>Combat -> Combat: retains the exact same live boss and HP, updating Hard cover baffles.</li>
     * </ul>
     */
    public void onDifficultyChange(StoryDifficultyChangeEvent event, PrologueWorldSites sites) {
        MinecraftServer server = event.getServer();
        ServerLevel overworld = server.overworld();
        StoryDifficultyContext current = event.getCurrent();

        if (!current.isCombatAllowed()) {
            Set<UUID> owners = new HashSet<>(activeByOwner.keySet());
            for (UUID ownerId : owners) {
                ActiveEncounter active = activeByOwner.get(ownerId);
                if (active == null) {
                    continue;
                }
                Entity raw = overworld.getEntity(active.bossEntityId());
                double hp = 1.0D;
                double maxHp = 40.0D;
                if (raw instanceof LivingEntity boss && boss.isAlive()) {
                    hp = boss.getHealth();
                    maxHp = boss.getMaxHealth();
                    if (ownerOf(boss) != null) {
                        boss.discard();
                    }
                }
                releaseSlot(ownerId);

                ServerPlayer player = server.getPlayerList().getPlayer(ownerId);
                if (player != null) {
                    StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
                    StoryEncounterCheckpoint paused = buildPausedCheckpoint(
                        hp, maxHp, active.effectiveHits(), active.usedModBoss());
                    progress.putEncounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN, paused);
                    teleportPlayerToObservationDeck(player, sites);
                    player.sendSystemMessage(Component.translatable(
                        "story.fireflymc.prologue.s4.encounter_paused_peaceful",
                        Math.round(paused.health()),
                        Math.round(paused.maxHealth())
                    ).withStyle(ChatFormatting.AQUA));
                }
            }
            return;
        }

        // Combat -> Combat switch: keep live boss & HP untouched, just adjust Hard cover baffles.
        boolean hardBaffles = current.tier() == StoryDifficultyTier.HARD
            || current.tier() == StoryDifficultyTier.HARDCORE;
        for (ActiveEncounter active : activeByOwner.values()) {
            PrologueSiteBuilder.setArenaCoverBaffles(overworld, active.slotOrigin(), hardBaffles);
        }
    }

    public void onPlayerLoggedOut(ServerPlayer player) {
        ActiveEncounter active = activeByOwner.get(player.getUUID());
        if (active == null) {
            return;
        }
        ServerLevel overworld = player.server.overworld();
        Entity raw = overworld.getEntity(active.bossEntityId());
        if (raw instanceof LivingEntity boss && boss.isAlive()) {
            StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
            StoryEncounterCheckpoint paused = buildPausedCheckpoint(
                boss.getHealth(), boss.getMaxHealth(),
                active.effectiveHits(), active.usedModBoss());
            CompoundTag meta = paused.metadata();
            meta.putBoolean(META_PENDING_DECK_RETURN, true);
            progress.putEncounter(
                PrologueIds.ENCOUNTER_GATE_GUARDIAN,
                new StoryEncounterCheckpoint(PHASE_PAUSED, paused.health(), paused.maxHealth(), meta)
            );
            if (ownerOf(boss) != null) {
                boss.discard();
            }
        }
        releaseSlot(player.getUUID());
    }

    public void clearAll() {
        activeByOwner.clear();
        slotOwners.clear();
        pendingDeckRespawn.clear();
    }

    private static void clearEncounterPendingFlags(StoryProgress progress) {
        progress.encounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN).ifPresent(cp -> {
            CompoundTag meta = cp.metadata();
            if (meta.getBoolean(META_PENDING_DECK_RESPAWN) || meta.getBoolean(META_PENDING_DECK_RETURN)) {
                meta.remove(META_PENDING_DECK_RESPAWN);
                meta.remove(META_PENDING_DECK_RETURN);
                progress.putEncounter(
                    PrologueIds.ENCOUNTER_GATE_GUARDIAN,
                    new StoryEncounterCheckpoint(cp.phase(), cp.health(), cp.maxHealth(), meta)
                );
            }
        });
    }

    @Nullable
    public static UUID ownerOf(Entity entity) {
        CompoundTag data = entity.getPersistentData();
        if (!PrologueIds.ENCOUNTER_GATE_GUARDIAN.equals(data.getString(TAG_ENCOUNTER))) {
            return null;
        }
        String rawOwner = data.getString(TAG_OWNER);
        if (rawOwner.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(rawOwner);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void discardBoss(ServerLevel level, UUID bossId) {
        Entity entity = level.getEntity(bossId);
        if (entity != null && entity.isAlive() && ownerOf(entity) != null) {
            entity.discard();
        }
    }

    private static void teleportPlayerToArenaEntrance(
        ServerPlayer player,
        ServerLevel overworld,
        BlockPos slotOrigin
    ) {
        BlockPos entry = slotOrigin.offset(8, 1, 2);
        player.teleportTo(overworld, entry.getX() + 0.5D, entry.getY(), entry.getZ() + 0.5D, 0.0F, 0.0F);
    }

    private static void teleportPlayerToObservationDeck(
        ServerPlayer player,
        PrologueWorldSites sites
    ) {
        sites.stage4Origin().ifPresent(origin -> {
            ServerLevel overworld = player.server.overworld();
            BlockPos deck = origin.offset(6, 1, 8);
            player.teleportTo(overworld, deck.getX() + 0.5D, deck.getY(), deck.getZ() + 0.5D, 180.0F, 0.0F);
        });
    }
}
