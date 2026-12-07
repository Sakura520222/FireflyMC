package firefly520.fireflymc.story.prologue;

import firefly520.fireflymc.story.StoryDifficultyChangeEvent;
import firefly520.fireflymc.story.StoryTriggers;
import firefly520.fireflymc.story.adapter.StorySessionGate;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryAttachments;
import firefly520.fireflymc.story.progress.StoryProgress;
import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
 * <p>Registered once from {@code StoryEngine.register(IEventBus)} and strictly respects
 * {@link StorySessionGate} so unauthenticated dedicated-server players never mutate sites or
 * advance contraptions.</p>
 */
public final class PrologueRuntime {
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    private static final PrologueRuntime INSTANCE = new PrologueRuntime();

    private final PrologueHintTracker hintTracker = new PrologueHintTracker();
    private final PrologueContraptionService contraptions =
        new PrologueContraptionService(hintTracker);
    private final PrologueEncounterService encounters =
        new PrologueEncounterService(contraptions);
    private final Set<UUID> announcedSitePlayers = new HashSet<>();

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

    /** Ensures the Overworld Prologue sites are bound/built around {@code player}'s spawn anchor. */
    public PrologueWorldSites ensureSitesForPlayer(ServerPlayer player) {
        Objects.requireNonNull(player, "player");
        ServerLevel overworld = player.server.overworld();
        BlockPos anchor = player.serverLevel().dimension().equals(Level.OVERWORLD)
            ? player.blockPosition()
            : overworld.getSharedSpawnPos();
        PrologueWorldSites sites = PrologueSiteBuilder.ensureSitesBuilt(overworld, anchor);
        if (announcedSitePlayers.add(player.getUUID())) {
            sites.campOrigin().ifPresent(camp -> player.sendSystemMessage(Component.translatable(
                sites.usedNaturalCamp()
                    ? "story.fireflymc.prologue.site.bound_natural"
                    : "story.fireflymc.prologue.site.bound_fallback",
                camp.getX(), camp.getY(), camp.getZ()
            ).withStyle(ChatFormatting.AQUA)));
        }
        return sites;
    }

    /** Public server-thread entry for interacting with a bound Prologue fixture role. */
    public PrologueContraptionService.InteractionOutcome interactFixture(
        ServerPlayer player,
        PrologueFixtureRole role
    ) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(role, "role");
        if (!StorySessionGate.isOpen(player)) {
            return PrologueContraptionService.InteractionOutcome.IGNORED;
        }
        PrologueWorldSites sites = PrologueWorldSites.get(player.server);
        if (!sites.isInitialized()) {
            sites = ensureSitesForPlayer(player);
        }
        PrologueContraptionService.InteractionOutcome outcome =
            contraptions.interact(role, createPort(player, sites));
        if (outcome == PrologueContraptionService.InteractionOutcome.HANDLED_REQUIRES_ENCOUNTER_START) {
            encounters.startOrResumeEncounter(player, sites);
        }
        return outcome;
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

    private void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            encounters.onPlayerLoggedOut(player);
            hintTracker.cleanupPlayer(player.getUUID());
            announcedSitePlayers.remove(player.getUUID());
        }
    }

    private void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        long tick = server.getTickCount();
        // Run lightweight prologue checks once per second (every 20 ticks).
        if (tick % 20L != 0L) {
            return;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!StorySessionGate.isOpen(player)) {
                continue;
            }
            StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
            if (progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE) == QuestState.ACTIVE
                && !announcedSitePlayers.contains(player.getUUID())) {
                ensureSitesForPlayer(player);
            }
            maybeSendStallHint(player, progress, tick);
        }
    }

    private void maybeSendStallHint(ServerPlayer player, StoryProgress progress, long tick) {
        StoryDifficultyContext difficulty = StoryTriggers.currentDifficulty(player.server);
        String hintKey = activeStageTargetHintKey(progress, difficulty);
        if (hintKey == null) {
            return;
        }
        String stageStateKey = PrologueContraptionService.activeStageStateKey(progress, difficulty);
        if (hintTracker.shouldSendStallHint(player.getUUID(), stageStateKey, tick)) {
            player.sendSystemMessage(Component.translatable(
                "story.fireflymc.prologue.site.hint_target",
                Component.translatable(hintKey)
            ).withStyle(ChatFormatting.AQUA));
        }
    }

    static String activeStageTargetHintKey(StoryProgress progress, StoryDifficultyContext difficulty) {
        if (progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE) == QuestState.ACTIVE) {
            return PrologueContraptionService.stage1TargetHintKey(difficulty.tier());
        }
        if (progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT) == QuestState.ACTIVE) {
            return "story.fireflymc.prologue.s2.pulley_target";
        }
        if (progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK) == QuestState.ACTIVE) {
            return "story.fireflymc.prologue.s3.order_target";
        }
        if (progress.getQuestState(PrologueIds.QUEST_RECOVER_CORE) == QuestState.ACTIVE) {
            return difficulty.isCombatAllowed()
                ? "story.fireflymc.prologue.s4.combat_target"
                : "story.fireflymc.prologue.s4.sluice_target";
        }
        if (progress.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN) == QuestState.ACTIVE) {
            return "story.fireflymc.prologue.s5.target_hint";
        }
        return null;
    }

    private void onServerStopping(ServerStoppingEvent event) {
        encounters.clearAll();
        hintTracker.clearAll();
        announcedSitePlayers.clear();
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
                        BlockPos dryLedge = origin.offset(2, 5, 2);
                        player.teleportTo(overworld, dryLedge.getX() + 0.5D, dryLedge.getY(),
                            dryLedge.getZ() + 0.5D, player.getYRot(), player.getXRot());
                    });
                }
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
