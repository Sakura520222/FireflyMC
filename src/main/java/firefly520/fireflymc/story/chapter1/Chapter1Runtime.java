package firefly520.fireflymc.story.chapter1;

import firefly520.fireflymc.FireflyMCMod;
import firefly520.fireflymc.story.StoryTriggers;
import firefly520.fireflymc.story.adapter.StorySessionGate;
import firefly520.fireflymc.story.chapter1.network.Chapter1DialogueChoicePayload;
import firefly520.fireflymc.story.chapter1.network.Chapter1DialogueOpenPayload;
import firefly520.fireflymc.story.chapter1.network.Chapter1Networking;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryAttachments;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.prologue.PrologueHintTracker;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.jetbrains.annotations.Nullable;

/**
 * Server-side NeoForge event bridge for Chapter 1 ("An Echo Answered" / 《微光有回应》).
 *
 * <p>Coordinates world site binding, shared Firefly NPC management (Touhou Little Maid + YSM main
 * path with HIGHEST-priority right-click interception blocking cake taming, Maid GUI, and LLM chat),
 * branching option dialogues, and Stages 3-5 relay contraptions. Strictly respects
 * {@link StorySessionGate} and per-player progress isolation.</p>
 */
public final class Chapter1Runtime {
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    private static final Chapter1Runtime INSTANCE = new Chapter1Runtime();
    private static final double ARRIVAL_PROXIMITY_SQR = 5.5D * 5.5D;
    private static final double MAX_INTERACT_DIST_SQR = 6.5D * 6.5D;
    private static final double HOST_SUBMIT_PROMPT_DIST_SQR = 5.5D * 5.5D;
    private static final double STATION_STALL_RADIUS_SQR = 24.0D * 24.0D;

    private final FireflyNpcService fireflyNpc = new FireflyNpcService();
    private final Chapter1DialogueService dialogue = new Chapter1DialogueService();
    private final Chapter1RelayService relay = new Chapter1RelayService();
    private final PrologueHintTracker hintTracker = new PrologueHintTracker();
    private final Set<UUID> announcedStationPlayers = new HashSet<>();
    @Nullable
    private Chapter1YsmModelExtractor.ExtractionResult lastYsmExtraction;

    private Chapter1Runtime() {}

    public static Chapter1Runtime instance() {
        return INSTANCE;
    }

    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        Chapter1Networking.setServerChoiceHandler(INSTANCE::onDialogueChoicePacket);
        // HIGHEST priority guarantees Firefly NPC right-click cancels BEFORE Touhou Little Maid's
        // EntityMaid.mobInteract (blocking cake taming, Maid GUI, and LLMEnabled AI chat).
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, INSTANCE::onEntityInteract);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, INSTANCE::onEntityInteractSpecific);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, INSTANCE::onLivingIncomingDamage);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, INSTANCE::onLivingDeath);
        // Reconcile Firefly NPC YSM fields BEFORE Touhou Little Maid's NORMAL-priority MaidTrackEvent
        // sends SyncYsmMaidDataPackage to tracking clients, so old saves self-heal before sync.
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, INSTANCE::onStartTracking);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onEntityJoinLevel);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onRightClickBlock);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onPlayerLoggedOut);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onServerStarted);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onServerTick);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onServerStopping);
    }

    public FireflyNpcService fireflyNpc() {
        return fireflyNpc;
    }

    public Chapter1DialogueService dialogue() {
        return dialogue;
    }

    public Chapter1RelayService relay() {
        return relay;
    }

    public Optional<Chapter1YsmModelExtractor.ExtractionResult> lastYsmExtraction() {
        return Optional.ofNullable(lastYsmExtraction);
    }

    public Chapter1YsmModelExtractor.ExtractionResult extractYsmModel(MinecraftServer server) {
        Chapter1YsmModelExtractor.ExtractionResult result =
            Chapter1YsmModelExtractor.extractOnServerStart(server);
        lastYsmExtraction = result;
        fireflyNpc.onYsmReloadTriggered();
        return result;
    }

    /** Ensures Chapter 1's Lowland Relay Station and shared Firefly NPC are bound in the Overworld. */
    public Chapter1WorldSites ensureStationForPlayer(ServerPlayer player) {
        Objects.requireNonNull(player, "player");
        ServerLevel overworld = player.server.overworld();
        BlockPos anchor = player.serverLevel().dimension().equals(Level.OVERWORLD)
            ? player.blockPosition()
            : overworld.getSharedSpawnPos();
        Chapter1WorldSites sites = Chapter1SiteBuilder.ensureStationBound(overworld, anchor);
        fireflyNpc.ensureFireflyPresent(overworld, sites);
        StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
        if (progress.getQuestState(Chapter1Ids.QUEST_FIND_STATION) == QuestState.ACTIVE
            && announcedStationPlayers.add(player.getUUID())) {
            sites.stationOrigin().ifPresent(origin -> {
                String fp = sites.stationCode() + ":" + origin.getX() + "," + origin.getY() + "," + origin.getZ();
                if (Chapter1RelayService.claimStationAnnouncement(progress, fp)) {
                    player.sendSystemMessage(Component.translatable(
                        sites.usedNaturalWatchtower()
                            ? "story.fireflymc.chapter1.site.bound_natural"
                            : "story.fireflymc.chapter1.site.bound_fallback",
                        sites.stationCode(),
                        sites.dimension().toString(),
                        origin.getX(), origin.getY(), origin.getZ()
                    ).withStyle(ChatFormatting.AQUA));
                }
            });
        }
        return sites;
    }

    /** Public server-thread entry for interacting with any bound Chapter 1 fixture role. */
    public Chapter1RelayService.InteractionOutcome interactFixture(
        ServerPlayer player,
        Chapter1FixtureRole role
    ) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(role, "role");
        if (!StorySessionGate.isOpen(player)) {
            return Chapter1RelayService.InteractionOutcome.IGNORED;
        }
        Chapter1WorldSites sites = Chapter1WorldSites.get(player.server);
        if (!sites.isInitialized()) {
            sites = ensureStationForPlayer(player);
        }
        Chapter1RelayService.InteractionOutcome outcome = relay.interact(role, createRelayPort(player, sites));
        if (outcome == Chapter1RelayService.InteractionOutcome.HANDLED_PROGRESS) {
            StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
            hintTracker.recordSuccess(player.getUUID(), "ch1_s3", player.server.getTickCount(), progress);
        }
        return outcome;
    }

    /** Public server-thread entry to open Firefly's option dialogue for {@code player}. */
    public Optional<Chapter1DialogueOpenPayload> openFireflyDialogue(ServerPlayer player) {
        Objects.requireNonNull(player, "player");
        if (!StorySessionGate.isOpen(player)) {
            return Optional.empty();
        }
        Chapter1WorldSites sites = Chapter1WorldSites.get(player.server);
        if (!sites.isInitialized()) {
            sites = ensureStationForPlayer(player);
        }
        ServerLevel overworld = player.server.overworld();
        fireflyNpc.ensureFireflyPresent(overworld, sites)
            .ifPresent(npc -> fireflyNpc.facePlayer(npc, player));
        return dialogue.openDialogue(createDialoguePort(player, sites));
    }

    /** Public server-thread entry for submitting a dialogue choice (used by network & GameTests). */
    public Chapter1DialogueService.ChoiceResult submitDialogueChoice(
        ServerPlayer player,
        String sessionId,
        String nodeId,
        String optionId
    ) {
        Objects.requireNonNull(player, "player");
        if (!StorySessionGate.isOpen(player)) {
            return Chapter1DialogueService.ChoiceResult.REJECTED_INVALID;
        }
        Chapter1WorldSites sites = Chapter1WorldSites.get(player.server);
        if (!sites.isInitialized()) {
            return Chapter1DialogueService.ChoiceResult.REJECTED_INVALID;
        }
        return dialogue.handleChoice(sessionId, nodeId, optionId, createDialoguePort(player, sites));
    }

    private void onDialogueChoicePacket(ServerPlayer player, Chapter1DialogueChoicePayload payload) {
        submitDialogueChoice(player, payload.sessionId(), payload.nodeId(), payload.optionId());
    }

    private void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (!fireflyNpc.isFireflyNpc(event.getTarget())) {
            return;
        }
        // Cancel unconditionally on BOTH hands and BOTH sides so EntityMaid.mobInteract (cake tame,
        // Maid GUI, and LLMEnabled AI chat) can NEVER execute on Firefly.
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
        handleFireflyEntityInteract(event.getEntity(), event.getHand());
    }

    private void onEntityInteractSpecific(PlayerInteractEvent.EntityInteractSpecific event) {
        if (!fireflyNpc.isFireflyNpc(event.getTarget())) {
            return;
        }
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
        handleFireflyEntityInteract(event.getEntity(), event.getHand());
    }

    private void handleFireflyEntityInteract(Entity actor, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) {
            return;
        }
        if (!(actor instanceof ServerPlayer player)) {
            return;
        }
        if (!StorySessionGate.isOpen(player)) {
            return;
        }
        // If player walked straight up to Firefly without clicking the perimeter lantern, mark arrival.
        StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
        if (progress.getQuestState(Chapter1Ids.QUEST_FIND_STATION) == QuestState.ACTIVE) {
            interactFixture(player, Chapter1FixtureRole.S1_ARRIVAL_LANTERN);
        }
        openFireflyDialogue(player);
    }

    private void onLivingIncomingDamage(LivingIncomingDamageEvent event) {
        if (fireflyNpc.isFireflyNpc(event.getEntity())) {
            event.setCanceled(true);
        }
    }

    private void onLivingDeath(LivingDeathEvent event) {
        Entity entity = event.getEntity();
        if (!fireflyNpc.isFireflyNpc(entity)) {
            return;
        }
        if (!(entity.level() instanceof ServerLevel level)) {
            return;
        }
        MinecraftServer server = level.getServer();
        String sourceId = event.getSource() != null ? event.getSource().getMsgId() : "unknown";
        FireflyMCMod.LOGGER.warn(
            "[Chapter1] Firefly NPC uuid={} died (source={}); scheduling automatic recovery at station anchor",
            entity.getUUID(), sourceId);
        server.execute(() -> {
            Chapter1WorldSites sites = Chapter1WorldSites.get(server);
            if (sites.isInitialized()) {
                fireflyNpc.ensureFireflyPresent(server.overworld(), sites, "entity_died");
            }
        });
    }

    private void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        Entity entity = event.getEntity();
        if (!fireflyNpc.isFireflyNpc(entity)) {
            return;
        }
        Chapter1WorldSites sites = Chapter1WorldSites.get(level.getServer());
        fireflyNpc.reconcileOnEntityJoin(level, sites, entity);
    }

    private void onStartTracking(PlayerEvent.StartTracking event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        Entity target = event.getTarget();
        if (!fireflyNpc.isFireflyNpc(target)) {
            return;
        }
        if (!(target.level() instanceof ServerLevel level)) {
            return;
        }
        Chapter1WorldSites sites = Chapter1WorldSites.get(level.getServer());
        Optional<FireflyNpcService.YsmApplyReport> reportOpt =
            fireflyNpc.reconcileFireflyEntity(level, sites, target, "player_start_tracking");
        fireflyNpc.flushPendingNotice(player, level);
        if (fireflyNpc.isMaidEntity(target)) {
            boolean isYsm = fireflyNpc.isMaidYsmEnabled(target);
            String modelId = fireflyNpc.inspectMaidYsmModelId(target).orElse("");
            String texture = fireflyNpc.inspectMaidYsmTexture(target).orElse("");
            String status = reportOpt.map(r -> r.status().name()).orElse("UNKNOWN");
            FireflyMCMod.LOGGER.info(
                "[Chapter1] Step 4/4 Sync: Player {} started tracking Firefly NPC uuid={} "
                    + "(isYsmModel={}, modelId='{}', texture='{}', status={})",
                player.getScoreboardName(), target.getUUID(), isYsm, modelId, texture, status);
        }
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
        Chapter1WorldSites sites = Chapter1WorldSites.get(player.server);
        if (!sites.isInitialized()) {
            return;
        }
        Optional<Chapter1FixtureRole> role = sites.roleAt(event.getPos());
        if (role.isEmpty()) {
            return;
        }
        if (player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(event.getPos())) > MAX_INTERACT_DIST_SQR) {
            return;
        }
        Chapter1RelayService.InteractionOutcome outcome = interactFixture(player, role.get());
        if (outcome != Chapter1RelayService.InteractionOutcome.IGNORED) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
        }
    }

    private void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            fireflyNpc.flushPendingNotice(player, player.server.overworld());
        }
    }

    private void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            dialogue.clearSession(player.getUUID());
            relay.releaseAllLeases(player.getUUID());
            hintTracker.cleanupPlayer(player.getUUID());
            announcedStationPlayers.remove(player.getUUID());
        }
    }

    private void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        long tick = server.getTickCount();
        ServerLevel overworld = server.overworld();
        Chapter1WorldSites sites = Chapter1WorldSites.get(server);

        if (sites.isInitialized()) {
            fireflyNpc.tick(overworld, sites, tick);
        }
        if (tick % 20L != 0L) {
            return;
        }
        if (sites.isInitialized() && tick % 200L == 0L) {
            Chapter1SiteBuilder.repairMissingFixtures(overworld, sites);
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!StorySessionGate.isOpen(player)) {
                continue;
            }
            StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
            if (progress.getQuestState(Chapter1Ids.QUEST_FIND_STATION) == QuestState.ACTIVE) {
                if (!announcedStationPlayers.contains(player.getUUID())) {
                    sites = ensureStationForPlayer(player);
                }
                checkArrivalProximity(player, sites);
            } else if (progress.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP) == QuestState.ACTIVE
                && sites.isInitialized()) {
                tickStage3Guidance(player, progress, sites, tick);
            }
        }
    }

    private void tickStage3Guidance(
        ServerPlayer player,
        StoryProgress progress,
        Chapter1WorldSites sites,
        long tick
    ) {
        if (!player.serverLevel().dimension().equals(Level.OVERWORLD)) {
            return;
        }
        StoryDifficultyTier tier = StoryTriggers.currentDifficulty(player.server).tier();
        if (Chapter1RelayService.claimStage3EntryHint(progress)) {
            player.sendSystemMessage(Component.translatable("story.fireflymc.chapter1.s3.entry_direction")
                .withStyle(ChatFormatting.AQUA));
        }

        if (Chapter1RelayService.isStage3ReadyToSubmit(progress, tier)) {
            BlockPos hostTarget = sites.posOf(Chapter1FixtureRole.S3_HOST_VERDICT)
                .or(sites::fireflyAnchor)
                .orElse(null);
            if (hostTarget != null) {
                double distSqr = player.distanceToSqr(
                    hostTarget.getX() + 0.5D,
                    hostTarget.getY() + 0.5D,
                    hostTarget.getZ() + 0.5D
                );
                if (distSqr <= HOST_SUBMIT_PROMPT_DIST_SQR
                    && Chapter1RelayService.claimStage3SubmitReadyPrompt(progress)) {
                    player.sendSystemMessage(Component.translatable(
                        "story.fireflymc.chapter1.s3.ready_to_submit_near_host")
                        .withStyle(ChatFormatting.GREEN));
                }
            }
        }

        sites.stationOrigin().ifPresent(origin -> {
            double distSqr = player.distanceToSqr(
                origin.getX() + 6.5D,
                origin.getY() + 2.0D,
                origin.getZ() + 6.5D
            );
            if (distSqr <= STATION_STALL_RADIUS_SQR) {
                String stateKey = Chapter1RelayService.stage3StateKey(progress, tier);
                if (hintTracker.shouldSendStallHint(player.getUUID(), stateKey, tick, progress)) {
                    player.sendSystemMessage(Component.translatable(
                        Chapter1RelayService.stage3StallHintLangKey(progress, tier))
                        .withStyle(ChatFormatting.AQUA));
                }
            }
        });
    }

    private void checkArrivalProximity(ServerPlayer player, Chapter1WorldSites sites) {
        if (!player.serverLevel().dimension().equals(Level.OVERWORLD)) {
            return;
        }
        sites.posOf(Chapter1FixtureRole.S1_ARRIVAL_LANTERN).ifPresent(lanternPos -> {
            double distSqr = player.distanceToSqr(
                lanternPos.getX() + 0.5D,
                lanternPos.getY() + 0.5D,
                lanternPos.getZ() + 0.5D
            );
            if (distSqr <= ARRIVAL_PROXIMITY_SQR) {
                interactFixture(player, Chapter1FixtureRole.S1_ARRIVAL_LANTERN);
            }
        });
    }

    private void onServerStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        extractYsmModel(server);
        Chapter1WorldSites sites = Chapter1WorldSites.get(server);
        if (sites.isInitialized()) {
            ServerLevel overworld = server.overworld();
            BlockPos anchor = sites.stationOrigin().orElseGet(overworld::getSharedSpawnPos);
            Chapter1SiteBuilder.ensureStationBound(overworld, anchor);
            fireflyNpc.ensureFireflyPresent(overworld, sites, "server_started");
        }
    }

    private void onServerStopping(ServerStoppingEvent event) {
        dialogue.clearAll();
        relay.clearAllLeases();
        hintTracker.clearAll();
        fireflyNpc.clearRuntimeState();
        announcedStationPlayers.clear();
        lastYsmExtraction = null;
    }

    private Chapter1DialogueService.DialoguePort createDialoguePort(
        ServerPlayer player,
        Chapter1WorldSites sites
    ) {
        ServerLevel overworld = player.server.overworld();
        StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
        StoryDifficultyContext diff = StoryTriggers.currentDifficulty(player.server);
        return new Chapter1DialogueService.DialoguePort() {
            @Override public UUID playerId() { return player.getUUID(); }
            @Override public StoryProgress progress() { return progress; }
            @Override public StoryDifficultyContext difficulty() { return diff; }
            @Override public long currentTick() { return player.server.getTickCount(); }

            @Override
            public boolean isWithinTalkRange() {
                return fireflyNpc.isPlayerWithinTalkRange(overworld, sites, player);
            }

            @Override
            public boolean isReceiptClaimed() {
                return Chapter1RelayService.isReceiptClaimed(progress);
            }

            @Override
            public void openDialogueScreen(Chapter1DialogueOpenPayload payload) {
                Chapter1Networking.sendOpenDialogue(player, payload);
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
            public void playFireflyAnim(String animName, int durationTicks) {
                fireflyNpc.triggerDialogueAnimation(overworld, sites, animName, durationTicks, player.server.getTickCount());
            }

            @Override
            public void stopFireflyAnim() {
                fireflyNpc.stopDialogueAnimation(overworld, sites);
            }
        };
    }

    private Chapter1RelayService.RelayPort createRelayPort(
        ServerPlayer player,
        Chapter1WorldSites sites
    ) {
        ServerLevel overworld = player.server.overworld();
        StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
        StoryDifficultyContext diff = StoryTriggers.currentDifficulty(player.server);
        return new Chapter1RelayService.RelayPort() {
            @Override public UUID playerId() { return player.getUUID(); }
            @Override public String playerName() { return player.getScoreboardName(); }
            @Override public StoryProgress progress() { return progress; }
            @Override public StoryDifficultyContext difficulty() { return diff; }
            @Override public long currentTick() { return player.server.getTickCount(); }
            @Override public String stationCode() { return sites.stationCode(); }

            @Override
            public void emitStoryEvent(ResourceLocation eventId) {
                StoryTriggers.fireCustomEvent(player.server, player, eventId, 1);
            }

            @Override
            public void sendMessage(Component message) {
                player.sendSystemMessage(message);
            }

            @Override
            public void updateLowTerminalVisuals(
                int crankPower, boolean remoteOpen, int displayValue, boolean bulbLit
            ) {
                sites.posOf(Chapter1FixtureRole.S3_LOW_CRANK)
                    .ifPresent(pos -> Chapter1Blocks.setAnalogPower(overworld, pos, crankPower));
                sites.posOf(Chapter1FixtureRole.S3_LOW_REMOTE_SWITCH)
                    .ifPresent(pos -> Chapter1Blocks.setSwitchPowered(overworld, pos, remoteOpen));
                sites.posOf(Chapter1FixtureRole.S3_LOW_DISPLAY)
                    .ifPresent(pos -> Chapter1Blocks.setAnalogPower(overworld, pos, displayValue));
                sites.posOf(Chapter1FixtureRole.S3_LOW_ILLUMINATOR)
                    .ifPresent(pos -> Chapter1Blocks.setVoltageLossIndicator(overworld, pos, remoteOpen));
                sites.posOf(Chapter1FixtureRole.S3_LOW_BULB)
                    .ifPresent(pos -> Chapter1Blocks.setCopperBulbLit(overworld, pos, bulbLit));
            }

            @Override
            public void updateHighTerminalVisuals(
                int crankPower, boolean remoteOpen, int displayValue, boolean bulbLit
            ) {
                sites.posOf(Chapter1FixtureRole.S3_HIGH_CRANK)
                    .ifPresent(pos -> Chapter1Blocks.setAnalogPower(overworld, pos, crankPower));
                sites.posOf(Chapter1FixtureRole.S3_HIGH_REMOTE_SWITCH)
                    .ifPresent(pos -> Chapter1Blocks.setSwitchPowered(overworld, pos, remoteOpen));
                sites.posOf(Chapter1FixtureRole.S3_HIGH_DISPLAY)
                    .ifPresent(pos -> Chapter1Blocks.setAnalogPower(overworld, pos, displayValue));
                sites.posOf(Chapter1FixtureRole.S3_HIGH_ILLUMINATOR)
                    .ifPresent(pos -> Chapter1Blocks.setVoltageLossIndicator(overworld, pos, remoteOpen));
                sites.posOf(Chapter1FixtureRole.S3_HIGH_BULB)
                    .ifPresent(pos -> Chapter1Blocks.setCopperBulbLit(overworld, pos, bulbLit));
            }

            @Override
            public void updateHostConsoleVisuals(
                boolean bypassIsolated,
                int busTarget,
                boolean cogCoupled,
                boolean faultVoltageLoss,
                int mainlineDisplay,
                int bypassDisplay,
                boolean formalSent
            ) {
                sites.posOf(Chapter1FixtureRole.S4_BYPASS_ISOLATOR)
                    .ifPresent(pos -> Chapter1Blocks.setSwitchPowered(overworld, pos, bypassIsolated));
                sites.posOf(Chapter1FixtureRole.S4_POWER_BUS_SWITCH)
                    .ifPresent(pos -> Chapter1Blocks.setSwitchPowered(overworld, pos, busTarget == 2));
                sites.posOf(Chapter1FixtureRole.S4_COG_COUPLER)
                    .ifPresent(pos -> Chapter1Blocks.setAnalogPower(overworld, pos, cogCoupled && !faultVoltageLoss ? 12 : 0));
                sites.posOf(Chapter1FixtureRole.S4_BUS_ILLUMINATOR)
                    .ifPresent(pos -> Chapter1Blocks.setVoltageLossIndicator(overworld, pos, faultVoltageLoss));
                sites.posOf(Chapter1FixtureRole.S4_MAINLINE_DISPLAY)
                    .ifPresent(pos -> Chapter1Blocks.setAnalogPower(overworld, pos, mainlineDisplay));
                sites.posOf(Chapter1FixtureRole.S4_BYPASS_DISPLAY)
                    .ifPresent(pos -> Chapter1Blocks.setAnalogPower(overworld, pos, bypassDisplay));
                sites.posOf(Chapter1FixtureRole.S4_FORMAL_SEND_BUTTON)
                    .ifPresent(pos -> Chapter1Blocks.setCopperBulbLit(overworld, pos, formalSent));
            }

            @Override
            public void updateReceiptVisuals(boolean bulbLit, int displayValue) {
                sites.posOf(Chapter1FixtureRole.S5_RECEIPT_LAMP)
                    .ifPresent(pos -> Chapter1Blocks.setCopperBulbLit(overworld, pos, bulbLit));
                sites.posOf(Chapter1FixtureRole.S5_RECEIPT_DISPLAY)
                    .ifPresent(pos -> Chapter1Blocks.setAnalogPower(overworld, pos, displayValue));
            }

            @Override
            public void emitSpeakerPulse(Component statusText) {
                sites.posOf(Chapter1FixtureRole.S5_SPEAKER)
                    .ifPresent(pos -> Chapter1Blocks.emitAnonymousSpeakerPulse(overworld, pos, statusText));
            }
        };
    }
}
