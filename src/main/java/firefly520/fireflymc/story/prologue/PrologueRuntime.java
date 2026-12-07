package firefly520.fireflymc.story.prologue;

import firefly520.fireflymc.story.StoryDifficultyChangeEvent;
import firefly520.fireflymc.story.StoryTriggers;
import firefly520.fireflymc.story.adapter.StorySessionGate;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryAttachments;
import firefly520.fireflymc.story.progress.StoryProgress;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Server-side NeoForge event bridge for the five-stage Prologue ("A Light Still Burning").
 *
 * <p>Registered once from {@code StoryEngine.register(IEventBus)} and strictly enforces
 * {@link StorySessionGate}, server-side fixture proximity, and persistent anti-replay across
 * relogins.</p>
 */
public final class PrologueRuntime {
    public static final double MAX_INTERACT_DISTANCE = 6.5D;
    private static final double MAX_INTERACT_DIST_SQR = MAX_INTERACT_DISTANCE * MAX_INTERACT_DISTANCE;

    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    private static final PrologueRuntime INSTANCE = new PrologueRuntime();

    private final PrologueHintTracker hintTracker = new PrologueHintTracker();
    private final PrologueContraptionService contraptions =
        new PrologueContraptionService(hintTracker);
    private final PrologueEncounterService encounters =
        new PrologueEncounterService(contraptions);

    private PrologueRuntime() {}

    public static PrologueRuntime instance() {
        return INSTANCE;
    }

    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(INSTANCE::onRightClickBlock);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onBlockPlaced);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onIncomingDamage);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onLivingDamagePost);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onLivingDeath);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onLivingDrops);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onDifficultyChange);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onPlayerRespawn);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onPlayerLoggedOut);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onServerTick);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onServerStopping);
    }

    public PrologueContraptionService contraptions() {
        return contraptions;
    }

    public PrologueEncounterService encounters() {
        return encounters;
    }

    public PrologueHintTracker hintTracker() {
        return hintTracker;
    }

    /** Ensures the Overworld Prologue sites are bound, validated, and announced once per save. */
    public PrologueWorldSites ensureSitesForPlayer(ServerPlayer player) {
        Objects.requireNonNull(player, "player");
        ServerLevel overworld = player.server.overworld();
        BlockPos anchor = player.serverLevel().dimension().equals(Level.OVERWORLD)
            ? player.blockPosition()
            : overworld.getSharedSpawnPos();
        PrologueWorldSites sites = PrologueSiteBuilder.ensureSitesBuilt(overworld, anchor);
        announceCampOnce(player, sites);
        return sites;
    }

    /**
     * Public server-thread entry for interacting with a bound Prologue fixture role.
     * Strictly enforces Overworld dimension and server-side physical proximity ({@value #MAX_INTERACT_DISTANCE}
     * blocks) to the fixture's real world block coordinate.
     */
    public PrologueContraptionService.InteractionOutcome interactFixture(
        ServerPlayer player,
        PrologueFixtureRole role
    ) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(role, "role");
        if (!StorySessionGate.isOpen(player)) {
            return PrologueContraptionService.InteractionOutcome.IGNORED;
        }
        if (!player.serverLevel().dimension().equals(Level.OVERWORLD)) {
            return PrologueContraptionService.InteractionOutcome.IGNORED;
        }
        PrologueWorldSites sites = PrologueWorldSites.get(player.server);
        if (!sites.isInitialized()) {
            sites = ensureSitesForPlayer(player);
        }
        Optional<BlockPos> fixturePos = sites.posOf(role);
        if (fixturePos.isEmpty() || !isWithinInteractRange(player, fixturePos.get())) {
            return PrologueContraptionService.InteractionOutcome.IGNORED;
        }
        PrologueContraptionService.InteractionOutcome outcome =
            contraptions.interact(role, createPort(player, sites));
        if (outcome == PrologueContraptionService.InteractionOutcome.HANDLED_REQUIRES_ENCOUNTER_START) {
            encounters.startOrResumeEncounter(player, sites);
        }
        return outcome;
    }

    public static boolean isWithinInteractRange(ServerPlayer player, BlockPos targetPos) {
        return player.distanceToSqr(Vec3.atCenterOf(targetPos)) <= MAX_INTERACT_DIST_SQR;
    }

    private void announceCampOnce(ServerPlayer player, PrologueWorldSites sites) {
        StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
        if (progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE) != QuestState.ACTIVE) {
            return;
        }
        sites.campOrigin().ifPresent(camp -> {
            String fingerprint = camp.getX() + "," + camp.getY() + "," + camp.getZ();
            if (PrologueHintTracker.claimSiteAnnouncement(progress, fingerprint)) {
                player.sendSystemMessage(Component.translatable(
                    sites.usedNaturalCamp()
                        ? "story.fireflymc.prologue.site.bound_natural"
                        : "story.fireflymc.prologue.site.bound_fallback",
                    camp.getX(), camp.getY(), camp.getZ()
                ).withStyle(ChatFormatting.AQUA));
            }
        });
    }

    private void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (!player.serverLevel().dimension().equals(Level.OVERWORLD)) {
            return;
        }
        if (!StorySessionGate.isOpen(player)) {
            return;
        }
        PrologueWorldSites sites = PrologueWorldSites.get(player.server);
        if (!sites.isInitialized()) {
            return;
        }
        if (encounters.isArenaRetreatSwitch(event.getPos(), sites)
            && isWithinInteractRange(player, event.getPos())) {
            encounters.retreatPlayer(player, sites);
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }
        Optional<PrologueFixtureRole> role = sites.roleAt(event.getPos());
        if (role.isEmpty()) {
            return;
        }
        PrologueContraptionService.InteractionOutcome outcome =
            interactFixture(player, role.get());
        if (outcome != PrologueContraptionService.InteractionOutcome.IGNORED) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
        }
    }

    private void onBlockPlaced(BlockEvent.EntityPlaceEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (!player.serverLevel().dimension().equals(Level.OVERWORLD)) {
            return;
        }
        if (!StorySessionGate.isOpen(player)) {
            return;
        }
        if (!PrologueBlocks.isWool(event.getPlacedBlock())) {
            return;
        }
        PrologueWorldSites sites = PrologueWorldSites.get(player.server);
        if (!sites.isInitialized()) {
            return;
        }
        Optional<PrologueFixtureRole> role = sites.roleAt(event.getPos());
        if (role.isPresent()
            && (role.get() == PrologueFixtureRole.S3_WOOL_GAP_1
                || role.get() == PrologueFixtureRole.S3_WOOL_GAP_2)) {
            contraptions.handleWoolPlaced(createPort(player, sites));
        }
    }

    private void onIncomingDamage(LivingIncomingDamageEvent event) {
        encounters.onIncomingDamage(event);
    }

    private void onLivingDamagePost(LivingDamageEvent.Post event) {
        encounters.onLivingDamagePost(event);
    }

    private void onLivingDeath(LivingDeathEvent event) {
        encounters.onLivingDeath(event);
    }

    private void onLivingDrops(LivingDropsEvent event) {
        encounters.onLivingDrops(event);
    }

    private void onDifficultyChange(StoryDifficultyChangeEvent event) {
        PrologueWorldSites sites = PrologueWorldSites.get(event.getServer());
        encounters.onDifficultyChange(event, sites);
    }

    private void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            PrologueWorldSites sites = PrologueWorldSites.get(player.server);
            encounters.onPlayerRespawn(event, sites);
        }
    }

    private void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            PrologueWorldSites sites = PrologueWorldSites.get(player.server);
            encounters.onPlayerLoggedIn(player, sites);
        }
    }

    private void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            encounters.onPlayerLoggedOut(player);
            hintTracker.cleanupPlayer(player.getUUID());
        }
    }

    /**
     * Called when a player advances into a Prologue stage: checks that all fixtures for that stage
     * are intact and silently self-heals any missing fixture with a short player notice.
     */
    public void onQuestActivated(ServerPlayer player, ResourceLocation questId) {
        if (player == null || questId == null || !StorySessionGate.isOpen(player)) {
            return;
        }
        int stage = stageNumberForQuest(questId);
        if (stage <= 0) {
            return;
        }
        PrologueWorldSites sites = PrologueWorldSites.get(player.server);
        if (!sites.isInitialized()) {
            return;
        }
        int repaired = PrologueSiteBuilder.repairMissingFixtures(player.server.overworld(), sites, stage);
        if (repaired > 0) {
            player.sendSystemMessage(Component.translatable("story.fireflymc.prologue.site.repaired")
                .withStyle(ChatFormatting.AQUA));
        }
    }

    private static int stageNumberForQuest(ResourceLocation questId) {
        if (PrologueIds.QUEST_VERIFY_ROUTE.equals(questId)) return 1;
        if (PrologueIds.QUEST_OPEN_VAULT.equals(questId)) return 2;
        if (PrologueIds.QUEST_SEPARATE_PLAYBACK.equals(questId)) return 3;
        if (PrologueIds.QUEST_RECOVER_CORE.equals(questId)) return 4;
        if (PrologueIds.QUEST_CALIBRATE_AND_RETURN.equals(questId)) return 5;
        return 0;
    }

    private void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        long tick = server.getTickCount();
        // Run lightweight prologue checks once per second (every 20 ticks).
        if (tick % 20L != 0L) {
            return;
        }
        PrologueWorldSites sites = PrologueWorldSites.get(server);
        if (sites.isInitialized() && tick % 200L == 0L) {
            PrologueSiteBuilder.repairMissingFixtures(server.overworld(), sites);
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!StorySessionGate.isOpen(player)) {
                continue;
            }
            StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
            if (isAnyPrologueStageActive(progress)) {
                if (!sites.isInitialized()) {
                    sites = ensureSitesForPlayer(player);
                } else if (progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE) == QuestState.ACTIVE) {
                    // Validates legacy/broken sites on first tick and announces valid coords once per save.
                    sites = ensureSitesForPlayer(player);
                }
            }
            maybeSendStallHint(player, progress, tick);
        }
    }

    private static boolean isAnyPrologueStageActive(StoryProgress progress) {
        return progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_RECOVER_CORE) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN) == QuestState.ACTIVE;
    }

    private void maybeSendStallHint(ServerPlayer player, StoryProgress progress, long tick) {
        StoryDifficultyContext difficulty = StoryTriggers.currentDifficulty(player.server);
        String hintKey = activeStageTargetHintKey(progress, difficulty);
        if (hintKey == null) {
            return;
        }
        String stageStateKey = PrologueContraptionService.activeStageStateKey(progress, difficulty);
        if (hintTracker.shouldSendStallHint(player.getUUID(), stageStateKey, tick, progress)) {
            player.sendSystemMessage(Component.translatable(
                "story.fireflymc.prologue.site.hint_target",
                Component.translatable(hintKey)
            ).withStyle(ChatFormatting.AQUA));
        }
    }

    static String activeStageTargetHintKey(StoryProgress progress, StoryDifficultyContext difficulty) {
        return PrologueContraptionService.activeStageTargetHintKey(progress, difficulty);
    }

    private void onServerStopping(ServerStoppingEvent event) {
        encounters.clearAll();
        hintTracker.clearAll();
    }

    private PrologueContraptionService.InteractionPort createPort(
        ServerPlayer player,
        PrologueWorldSites sites
    ) {
        ServerLevel overworld = player.server.overworld();
        StoryDifficultyContext diff = StoryTriggers.currentDifficulty(player.server);
        StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
        return new PrologueContraptionService.InteractionPort() {
            @Override public UUID playerId() { return player.getUUID(); }
            @Override public StoryProgress progress() { return progress; }
            @Override public StoryDifficultyContext difficulty() { return diff; }
            @Override public long currentTick() { return player.server.getTickCount(); }

            @Override
            public boolean isWoolGapSealed() {
                return PrologueSiteBuilder.isWoolGapSealed(overworld, sites);
            }

            @Override
            public void emitStoryEvent(ResourceLocation eventId) {
                StoryTriggers.fireCustomEvent(player.server, player, eventId, 1);
            }

            @Override
            public void sendMessage(Component message) {
                player.sendSystemMessage(message);
            }

            @Override
            public void dispenseEchoShard() {
                BlockPos dropPos = sites.posOf(PrologueFixtureRole.S2_ECHO_VAULT)
                    .map(BlockPos::above)
                    .orElse(player.blockPosition());
                ItemEntity shard = new ItemEntity(
                    overworld,
                    dropPos.getX() + 0.5D,
                    dropPos.getY() + 0.25D,
                    dropPos.getZ() + 0.5D,
                    new ItemStack(Items.ECHO_SHARD, 1)
                );
                shard.setTarget(player.getUUID());
                shard.setPickUpDelay(10);
                overworld.addFreshEntity(shard);
            }

            @Override
            public void moveToSafeLedge(int stageNumber) {
                if (stageNumber == 2) {
                    sites.mineOrigin().ifPresent(origin -> {
                        BlockPos ledge = origin.offset(3, 1, 5);
                        player.teleportTo(overworld, ledge.getX() + 0.5D, ledge.getY(),
                            ledge.getZ() + 0.5D, player.getYRot(), player.getXRot());
                    });
                } else if (stageNumber == 4) {
                    sites.stage4Origin().ifPresent(origin -> {
                        BlockPos dryLedge = origin.offset(3, 5, 2);
                        player.teleportTo(overworld, dryLedge.getX() + 0.5D, dryLedge.getY(),
                            dryLedge.getZ() + 0.5D, player.getYRot(), player.getXRot());
                    });
                }
            }

            @Override
            public void updateMineVisuals(boolean brakeEast, boolean brakeWest, boolean pulleyDone) {
                sites.posOf(PrologueFixtureRole.S2_BRAKE_EAST)
                    .ifPresent(pos -> PrologueBlocks.setIndicatorState(overworld, pos, brakeEast, brakeEast ? 15 : 0));
                sites.posOf(PrologueFixtureRole.S2_BRAKE_WEST)
                    .ifPresent(pos -> PrologueBlocks.setIndicatorState(overworld, pos, brakeWest, brakeWest ? 15 : 0));
                sites.posOf(PrologueFixtureRole.S2_PULLEY_CRANK)
                    .ifPresent(pos -> PrologueBlocks.setIndicatorState(overworld, pos, pulleyDone, pulleyDone ? 12 : 0));
            }

            @Override
            public void updateSluiceVisuals(
                boolean backflowIsolated,
                boolean lowerLockOpen,
                boolean bypassRestored
            ) {
                PrologueSiteBuilder.updateSluiceWaterAndLock(
                    overworld, sites, backflowIsolated, lowerLockOpen, bypassRestored);
            }

            @Override
            public void updateRadioVisuals(boolean probed, boolean backupPower) {
                sites.posOf(PrologueFixtureRole.S5_RADIO_DUAL_DISPLAY).ifPresent(pos ->
                    PrologueBlocks.setIndicatorState(overworld, pos, probed, backupPower ? 12 : 8));
                sites.posOf(PrologueFixtureRole.S5_SURFACE_EXIT_LAMP).ifPresent(pos ->
                    PrologueBlocks.setIndicatorState(overworld, pos, probed, probed ? 15 : 0));
            }

            @Override
            public void updateAcousticVisuals(boolean forwardOk, boolean reverseOk) {
                sites.posOf(PrologueFixtureRole.S3_FORWARD_CRANK).ifPresent(pos ->
                    PrologueBlocks.setIndicatorState(overworld, pos.east(), forwardOk, forwardOk ? 9 : 0));
                sites.posOf(PrologueFixtureRole.S3_REVERSE_RELAYER).ifPresent(pos ->
                    PrologueBlocks.setIndicatorState(overworld, pos.east(), reverseOk, reverseOk ? 6 : 0));
            }
        };
    }
}
