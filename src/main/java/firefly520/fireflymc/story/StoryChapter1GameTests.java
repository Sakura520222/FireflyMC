package firefly520.fireflymc.story;

import com.mojang.authlib.GameProfile;
import firefly520.fireflymc.ServerConfig;
import firefly520.fireflymc.network.ModPayloadHandler;
import firefly520.fireflymc.story.adapter.StoryGameEvents;
import firefly520.fireflymc.story.chapter1.Chapter1DialogueService;
import firefly520.fireflymc.story.chapter1.Chapter1FixtureRole;
import firefly520.fireflymc.story.chapter1.Chapter1Ids;
import firefly520.fireflymc.story.chapter1.Chapter1RelayService;
import firefly520.fireflymc.story.chapter1.Chapter1Runtime;
import firefly520.fireflymc.story.chapter1.Chapter1WorldSites;
import firefly520.fireflymc.story.chapter1.Chapter1YsmModelExtractor;
import firefly520.fireflymc.story.chapter1.FireflyNpcService;
import firefly520.fireflymc.story.chapter1.network.Chapter1DialogueOpenPayload;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryAttachments;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.progress.WorldStoryState;
import firefly520.fireflymc.story.prologue.PrologueIds;
import firefly520.fireflymc.story.sync.StorySyncService;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/**
 * End-to-end server GameTests for Chapter 1 ("An Echo Answered" / 《微光有回应》):
 * personal embers_end gating, station binding, Firefly TLM+YSM NPC spawn & right-click cake-tame
 * interception, option dialogue branching, Stage 3-5 relay physics (false loopback, sole power bus
 * protection reset, dual-notch calibration, outage recovery, idempotent formal send, speaker vs
 * formal receipt), multiplayer isolation, and mid-stage difficulty switching.
 */
@GameTestHolder("fireflymc")
@PrefixGameTestTemplate(false)
public final class StoryChapter1GameTests {
    private StoryChapter1GameTests() {}

    @GameTest(template = "story_empty", batch = "story-chapter1-normal", timeoutTicks = 600)
    public static void fiveStageNormalPlaythroughFireflyNpcCakeInterceptAndMultiplayerIsolation(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerLevel overworld = server.overworld();
        WorldStoryState world = WorldStoryState.get(server);
        Chapter1WorldSites sites = Chapter1WorldSites.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());
        Difficulty difficultyBefore = server.getWorldData().getDifficulty();

        try {
            sites.clear();
            Chapter1Runtime runtime = Chapter1Runtime.instance();
            server.setDifficulty(Difficulty.NORMAL, true);
            runPendingTasksAndFlush(server);

            try (
                PlayerSession alpha = new PlayerSession(helper, UUID.randomUUID(), "ch1-alpha");
                PlayerSession beta = new PlayerSession(helper, UUID.randomUUID(), "ch1-beta")
            ) {
                StoryProgress progressA = alpha.progress();
                StoryProgress progressB = beta.progress();

                // Complete Alpha's personal Prologue -> Chapter 1 Stage 1 unlocks immediately!
                completePersonalPrologue(alpha.player);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_EMBERS_END),
                    QuestState.COMPLETED, "Alpha completed embers_end");
                helper.assertValueEqual(progressA.getQuestState(Chapter1Ids.QUEST_FIND_STATION),
                    QuestState.ACTIVE, "Chapter 1 Stage 1 unlocks immediately for Alpha");

                // Beta did NOT complete Prologue even though world flag is true -> LOCKED!
                helper.assertTrue(world.getFlag(PrologueIds.FLAG_AWAITING_FIREFLY),
                    "World flag is set by Alpha");
                helper.assertValueEqual(progressB.getQuestState(Chapter1Ids.QUEST_FIND_STATION),
                    QuestState.LOCKED, "Chapter 1 stays LOCKED for Beta");

                // Bind station & spawn shared Firefly NPC.
                Chapter1WorldSites bound = runtime.ensureStationForPlayer(alpha.player);
                helper.assertTrue(bound.isInitialized(), "Chapter 1 station must initialize");
                helper.assertTrue(bound.fireflyAnchor().isPresent(), "Firefly anchor bound");
                Entity firefly = bound.fireflyEntityUuid().map(overworld::getEntity).orElse(null);
                helper.assertTrue(firefly != null && firefly.isAlive(), "Firefly NPC must spawn alive");
                helper.assertTrue(runtime.fireflyNpc().isFireflyNpc(firefly), "Firefly NPC tag present");

                // If Supplementaries is loaded, verify real Supplementaries blocks were placed!
                if (firefly520.fireflymc.story.chapter1.Chapter1Blocks.isSupplementariesInstalled()) {
                    BlockPos boardPos = bound.posOf(Chapter1FixtureRole.S2_CACHE_BOARD).orElseThrow();
                    BlockPos crankPos = bound.posOf(Chapter1FixtureRole.S3_LOW_CRANK).orElseThrow();
                    BlockPos illumPos = bound.posOf(Chapter1FixtureRole.S3_LOW_ILLUMINATOR).orElseThrow();
                    BlockPos cogPos = bound.posOf(Chapter1FixtureRole.S4_COG_COUPLER).orElseThrow();
                    BlockPos speakerPos = bound.posOf(Chapter1FixtureRole.S5_SPEAKER).orElseThrow();
                    helper.assertValueEqual(
                        net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(
                            overworld.getBlockState(boardPos).getBlock()),
                        Chapter1Ids.MOD_SUPP_NOTICE_BOARD,
                        "Supplementaries Notice Board must be placed when mod is installed"
                    );
                    net.minecraft.world.level.block.entity.BlockEntity boardBe = overworld.getBlockEntity(boardPos);
                    helper.assertTrue(boardBe instanceof net.minecraft.world.Container,
                        "Supplementaries NoticeBoardBlockTile must implement Container");
                    ItemStack boardBook = ((net.minecraft.world.Container) boardBe).getItem(0);
                    helper.assertTrue(boardBook.is(Items.WRITTEN_BOOK),
                        "Notice Board must hold the populated RLY-04 Cache Log written book");
                    boolean waxed = firefly520.fireflymc.story.chapter1.ServerSafeMemberAccess.invokeVirtual(
                        boardBe,
                        "isWaxed",
                        java.lang.invoke.MethodType.methodType(boolean.class),
                        Boolean.class
                    ).orElse(false);
                    helper.assertTrue(waxed, "NoticeBoardBlockTile must be waxed via server-safe MethodHandle");
                    helper.assertValueEqual(
                        net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(
                            overworld.getBlockState(crankPos).getBlock()),
                        Chapter1Ids.MOD_SUPP_CRANK,
                        "Supplementaries Crank must be placed when mod is installed"
                    );
                    helper.assertValueEqual(
                        net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(
                            overworld.getBlockState(illumPos).getBlock()),
                        Chapter1Ids.MOD_SUPP_REDSTONE_ILLUMINATOR,
                        "Supplementaries Redstone Illuminator must be placed"
                    );
                    helper.assertValueEqual(
                        net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(
                            overworld.getBlockState(cogPos).getBlock()),
                        Chapter1Ids.MOD_SUPP_COG_BLOCK,
                        "Supplementaries Cog Block must be placed"
                    );
                    helper.assertValueEqual(
                        net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(
                            overworld.getBlockState(speakerPos).getBlock()),
                        Chapter1Ids.MOD_SUPP_SPEAKER_BLOCK,
                        "Supplementaries Speaker Block must be placed"
                    );
                }

                // If Touhou Little Maid is loaded in this server, verify YSM model fields directly!
                if (runtime.fireflyNpc().isTouhouLittleMaidInstalled()) {
                    helper.assertTrue(runtime.fireflyNpc().isMaidEntity(firefly),
                        "Firefly host must be EntityMaid when Touhou Little Maid is installed");
                    helper.assertValueEqual(
                        runtime.fireflyNpc().inspectMaidYsmModelId(firefly).orElse(""),
                        runtime.fireflyNpc().effectiveYsmModelId(),
                        "EntityMaid must carry Spring Missive YSM model ID"
                    );
                }

                // Beta cannot operate station fixtures before finishing personal Prologue.
                helper.assertValueEqual(
                    runtime.interactFixture(beta.player, Chapter1FixtureRole.S1_ARRIVAL_LANTERN),
                    Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Ineligible player rejected at station"
                );

                // Stage 1: Alpha arrives at perimeter lantern.
                BlockPos anchor = bound.fireflyAnchor().orElseThrow();
                alpha.player.teleportTo(overworld, anchor.getX() + 0.5D, anchor.getY(),
                    anchor.getZ() + 2.0D, 0.0F, 0.0F);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S1_ARRIVAL_LANTERN);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(Chapter1Ids.QUEST_FIND_STATION),
                    QuestState.COMPLETED, "Stage 1 completes");
                helper.assertValueEqual(progressA.getQuestState(Chapter1Ids.QUEST_FIRST_MEETING),
                    QuestState.ACTIVE, "Stage 2 activates");

                // Stage 2: Right-click Firefly holding a CAKE -> MUST cancel native Maid taming/GUI/LLM!
                alpha.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.CAKE, 1));
                PlayerInteractEvent.EntityInteract interactEvent =
                    new PlayerInteractEvent.EntityInteract(alpha.player, InteractionHand.MAIN_HAND, firefly);
                NeoForge.EVENT_BUS.post(interactEvent);
                helper.assertTrue(interactEvent.isCanceled(),
                    "Right-click on Firefly with cake MUST cancel native EntityMaid.mobInteract");
                helper.assertValueEqual(alpha.player.getMainHandItem().getCount(), 1,
                    "Cake must NOT be consumed by Maid taming");
                helper.assertTrue(runtime.dialogue().activeSession(alpha.player.getUUID()).isPresent(),
                    "Intercepted right-click must open Chapter 1 dialogue session");
                if (runtime.fireflyNpc().isMaidEntity(firefly)) {
                    helper.assertTrue(runtime.fireflyNpc().isMaidRoulettePlaying(firefly),
                        "Opening dialogue must trigger Firefly YSM roulette animation");
                    runtime.fireflyNpc().stopDialogueAnimation(overworld, bound);
                    helper.assertTrue(!runtime.fireflyNpc().isMaidRoulettePlaying(firefly),
                        "stopDialogueAnimation must return Firefly EntityMaid to idle");
                }

                // Complete Stage 2 option dialogue + cache board.
                var sessionS2 = runtime.dialogue().activeSession(alpha.player.getUUID()).orElseThrow();
                helper.assertValueEqual(
                    runtime.submitDialogueChoice(alpha.player, sessionS2.sessionId(),
                        Chapter1DialogueService.NODE_S2_OPEN, Chapter1DialogueService.OPT_TOPIC_SHARD),
                    Chapter1DialogueService.ChoiceResult.TRANSITIONED,
                    "Stage 2 shard topic transitions"
                );
                helper.assertValueEqual(
                    runtime.submitDialogueChoice(alpha.player, sessionS2.sessionId(),
                        Chapter1DialogueService.NODE_S2_SHARD, Chapter1DialogueService.OPT_AGREE_INSPECT),
                    Chapter1DialogueService.ChoiceResult.COMPLETED_AND_CLOSED,
                    "Stage 2 agree completes talk"
                );
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S2_CACHE_BOARD);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(Chapter1Ids.QUEST_FIRST_MEETING),
                    QuestState.COMPLETED, "Stage 2 completes");
                helper.assertValueEqual(progressA.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP),
                    QuestState.ACTIVE, "Stage 3 activates");

                // Stage 3 (Normal): Low loopback contrast + High external contrast + verdict!
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S3_LOW_CRANK);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S3_LOW_REMOTE_SWITCH);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S3_LOW_CRANK);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S3_HIGH_CRANK);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S3_HIGH_REMOTE_SWITCH);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S3_HIGH_CRANK);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S3_HOST_VERDICT);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP),
                    QuestState.COMPLETED, "Stage 3 completes under Normal");
                helper.assertValueEqual(progressA.getQuestState(Chapter1Ids.QUEST_RESTORE_AND_SEND),
                    QuestState.ACTIVE, "Stage 4 activates");

                // Stage 4 (Normal): isolate + bus + cog + notch 1 + notch 2 + idempotent formal send!
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S4_BYPASS_ISOLATOR);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S4_POWER_BUS_SWITCH);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S4_COG_COUPLER);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S4_CALIBRATION_CRANK);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S4_CALIBRATION_CRANK);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S4_FORMAL_SEND_BUTTON);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(Chapter1Ids.QUEST_RESTORE_AND_SEND),
                    QuestState.COMPLETED, "Stage 4 completes under Normal");
                helper.assertValueEqual(progressA.getQuestState(Chapter1Ids.QUEST_VERIFY_RECEIPT),
                    QuestState.ACTIVE, "Stage 5 activates");
                String seq = Chapter1RelayService.formalSendSequence(progressA).orElseThrow();

                // Stage 5: Speaker & stale cache never complete or erase formal send; claim + farewell!
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S5_SPEAKER);
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S5_STALE_CACHE_BUTTON);
                helper.assertValueEqual(
                    Chapter1RelayService.formalSendSequence(progressA).orElse(""),
                    seq,
                    "Stale cache rejection preserves formal send sequence"
                );
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S5_RECEIPT_CONSOLE); // inspect
                runtime.interactFixture(alpha.player, Chapter1FixtureRole.S5_RECEIPT_CONSOLE); // claim
                Chapter1DialogueOpenPayload s5Open = runtime.openFireflyDialogue(alpha.player).orElseThrow();
                helper.assertValueEqual(s5Open.nodeId(), Chapter1DialogueService.NODE_S5_OPEN,
                    "Stage 5 farewell dialogue opens after receipt claimed");
                runtime.submitDialogueChoice(alpha.player, s5Open.sessionId(),
                    Chapter1DialogueService.NODE_S5_OPEN, Chapter1DialogueService.OPT_ASK_OUTPOST);
                runtime.submitDialogueChoice(alpha.player, s5Open.sessionId(),
                    Chapter1DialogueService.NODE_S5_OUTPOST, Chapter1DialogueService.OPT_CONFIRM_RENDEZVOUS);
                runPendingTasksAndFlush(server);

                helper.assertValueEqual(progressA.getQuestState(Chapter1Ids.QUEST_VERIFY_RECEIPT),
                    QuestState.COMPLETED, "Stage 5 completes");
                helper.assertTrue(progressA.getFlag(Chapter1Ids.FLAG_CHAPTER1_COMPLETED),
                    "chapter1.completed flag set");
                helper.assertValueEqual(progressB.getQuestState(Chapter1Ids.QUEST_FIND_STATION),
                    QuestState.LOCKED, "Beta remains completely unaffected");
            }
        } finally {
            cleanupFireflyEntity(overworld, sites);
            sites.clear();
            server.setDifficulty(difficultyBefore, true);
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-chapter1-hard", timeoutTicks = 600)
    public static void hardModeReverseProbeProtectionResetOutageRecoveryAndMidStageDifficultySwitch(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerLevel overworld = server.overworld();
        WorldStoryState world = WorldStoryState.get(server);
        Chapter1WorldSites sites = Chapter1WorldSites.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());
        Difficulty difficultyBefore = server.getWorldData().getDifficulty();

        try {
            sites.clear();
            Chapter1Runtime runtime = Chapter1Runtime.instance();
            server.setDifficulty(Difficulty.HARD, true);
            runPendingTasksAndFlush(server);

            try (PlayerSession playerSession = new PlayerSession(helper, UUID.randomUUID(), "ch1-hard")) {
                ServerPlayer player = playerSession.player;
                StoryProgress progress = playerSession.progress();
                completePersonalPrologue(player);
                runPendingTasksAndFlush(server);
                Chapter1WorldSites bound = runtime.ensureStationForPlayer(player);
                BlockPos anchor = bound.fireflyAnchor().orElseThrow();
                player.teleportTo(overworld, anchor.getX() + 0.5D, anchor.getY(),
                    anchor.getZ() + 2.0D, 0.0F, 0.0F);

                // Stage 1 & 2
                runtime.interactFixture(player, Chapter1FixtureRole.S1_ARRIVAL_LANTERN);
                var open = runtime.openFireflyDialogue(player).orElseThrow();
                runtime.submitDialogueChoice(player, open.sessionId(),
                    Chapter1DialogueService.NODE_S2_OPEN, Chapter1DialogueService.OPT_TOPIC_DISTRESS);
                runtime.submitDialogueChoice(player, open.sessionId(),
                    Chapter1DialogueService.NODE_S2_DISTRESS, Chapter1DialogueService.OPT_AGREE_INSPECT);
                runtime.interactFixture(player, Chapter1FixtureRole.S2_CACHE_BOARD);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progress.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP),
                    QuestState.ACTIVE, "Stage 3 active under Hard");

                // Stage 3 Hard: low + high + reverse relayer -> verdict!
                runtime.interactFixture(player, Chapter1FixtureRole.S3_LOW_CRANK);
                runtime.interactFixture(player, Chapter1FixtureRole.S3_LOW_REMOTE_SWITCH);
                runtime.interactFixture(player, Chapter1FixtureRole.S3_LOW_CRANK);
                runtime.interactFixture(player, Chapter1FixtureRole.S3_HIGH_CRANK);
                runtime.interactFixture(player, Chapter1FixtureRole.S3_HIGH_REMOTE_SWITCH);
                runtime.interactFixture(player, Chapter1FixtureRole.S3_HIGH_CRANK);
                helper.assertValueEqual(
                    runtime.interactFixture(player, Chapter1FixtureRole.S3_HOST_VERDICT),
                    Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Hard verdict requires reverse relayer probe"
                );
                runtime.interactFixture(player, Chapter1FixtureRole.S3_REVERSE_RELAYER);
                runtime.interactFixture(player, Chapter1FixtureRole.S3_HOST_VERDICT);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progress.getQuestState(Chapter1Ids.QUEST_RESTORE_AND_SEND),
                    QuestState.ACTIVE, "Stage 4 active under Hard");

                // Stage 4 Hard: trip BACKFEED -> reset losslessly -> dual-notch + outage recovery -> send!
                helper.assertValueEqual(
                    runtime.interactFixture(player, Chapter1FixtureRole.S4_POWER_BUS_SWITCH),
                    Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Unisolated power bus trips BACKFEED"
                );
                runtime.interactFixture(player, Chapter1FixtureRole.S4_PROTECTION_RESET);
                runtime.interactFixture(player, Chapter1FixtureRole.S4_BYPASS_ISOLATOR);
                runtime.interactFixture(player, Chapter1FixtureRole.S4_POWER_BUS_SWITCH);
                runtime.interactFixture(player, Chapter1FixtureRole.S4_COG_COUPLER);
                runtime.interactFixture(player, Chapter1FixtureRole.S4_CALIBRATION_CRANK);
                runtime.interactFixture(player, Chapter1FixtureRole.S4_CALIBRATION_CRANK);
                runtime.interactFixture(player, Chapter1FixtureRole.S4_OUTAGE_BREAKER);
                runtime.interactFixture(player, Chapter1FixtureRole.S4_POWER_BUS_SWITCH);
                runtime.interactFixture(player, Chapter1FixtureRole.S4_CALIBRATION_CRANK);
                runtime.interactFixture(player, Chapter1FixtureRole.S4_FORMAL_SEND_BUTTON);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progress.getQuestState(Chapter1Ids.QUEST_VERIFY_RECEIPT),
                    QuestState.ACTIVE, "Stage 5 active under Hard");

                // Stage 5 Hard: test live mid-stage difficulty downgrade (Hard -> Normal)!
                // Under Hard, receipt claim is blocked until read-only re-check; switch to Normal -> allowed!
                helper.assertValueEqual(
                    runtime.interactFixture(player, Chapter1FixtureRole.S5_RECEIPT_CONSOLE),
                    Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Hard blocks receipt claim before read-only re-check"
                );
                server.setDifficulty(Difficulty.NORMAL, true);
                runPendingTasksAndFlush(server);
                runtime.interactFixture(player, Chapter1FixtureRole.S5_RECEIPT_CONSOLE); // inspect
                runtime.interactFixture(player, Chapter1FixtureRole.S5_RECEIPT_CONSOLE); // claim
                var s5Open = runtime.openFireflyDialogue(player).orElseThrow();
                runtime.submitDialogueChoice(player, s5Open.sessionId(),
                    Chapter1DialogueService.NODE_S5_OPEN, Chapter1DialogueService.OPT_ASK_OLD_VOICE);
                runtime.submitDialogueChoice(player, s5Open.sessionId(),
                    Chapter1DialogueService.NODE_S5_OLD_VOICE, Chapter1DialogueService.OPT_CONFIRM_RENDEZVOUS);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progress.getQuestState(Chapter1Ids.QUEST_VERIFY_RECEIPT),
                    QuestState.COMPLETED, "Downgraded Stage 5 completes cleanly");
            }
        } finally {
            cleanupFireflyEntity(overworld, sites);
            sites.clear();
            server.setDifficulty(difficultyBefore, true);
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-chapter1-ysm", timeoutTicks = 200)
    public static void bundledYsmModelExtractsToConfigDirectoryAndRespectsToggle(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        Path target = Chapter1YsmModelExtractor.resolveTargetPath(
            net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get());
        boolean originalToggle = ServerConfig.SERVER.chapter1AutoExtractYsmModel.get();
        byte[] bundledBytes;
        try (InputStream stream =
            Chapter1YsmModelExtractor.class.getResourceAsStream(Chapter1Ids.YSM_FIREFLY_RESOURCE_PATH)) {
            if (stream == null) {
                helper.fail("Missing bundled YSM resource: " + Chapter1Ids.YSM_FIREFLY_RESOURCE_PATH);
                return;
            }
            bundledBytes = stream.readAllBytes();
        } catch (IOException exception) {
            helper.fail("Failed reading bundled YSM resource: " + exception.getMessage());
            return;
        }

        try {
            // 1. Server startup extraction already populated config/yes_steve_model/custom/流萤-春日手信v1.0.ysm
            helper.assertTrue(Files.isRegularFile(target),
                "Extracted .ysm model must exist in config/yes_steve_model/custom after server start");
            byte[] onDisk = Files.readAllBytes(target);
            helper.assertTrue(Arrays.equals(bundledBytes, onDisk),
                "Extracted .ysm bytes must match bundled resource");

            Chapter1Runtime runtime = Chapter1Runtime.instance();
            var startupResult = runtime.lastYsmExtraction().orElse(null);
            helper.assertTrue(startupResult != null
                    && startupResult.status() != Chapter1YsmModelExtractor.ExtractionStatus.FAILED,
                "Startup YSM extraction must not fail");

            // 2. Re-running with matching content skips write
            var skipped = runtime.extractYsmModel(server);
            helper.assertValueEqual(skipped.status(),
                Chapter1YsmModelExtractor.ExtractionStatus.SKIPPED_UNCHANGED,
                "Identical hash must skip write");

            // 3. Corrupted file is atomically replaced
            Files.write(target, "corrupted".getBytes(StandardCharsets.UTF_8));
            var updated = runtime.extractYsmModel(server);
            helper.assertValueEqual(updated.status(),
                Chapter1YsmModelExtractor.ExtractionStatus.UPDATED,
                "Changed hash must overwrite .ysm atomically");
            helper.assertTrue(Arrays.equals(bundledBytes, Files.readAllBytes(target)),
                "Updated .ysm bytes must match bundled resource");
            boolean ysmLoaded = net.neoforged.fml.ModList.get().isLoaded(Chapter1Ids.MOD_ID_YSM);
            if (ysmLoaded) {
                helper.assertTrue(
                    updated.reloadStatus() == Chapter1YsmModelExtractor.ReloadStatus.RELOADED
                        || updated.reloadStatus() == Chapter1YsmModelExtractor.ReloadStatus.MANUAL_RELOAD_REQUIRED,
                    "Loaded YSM must attempt reload or fall back to manual reload prompt");
            } else {
                helper.assertValueEqual(updated.reloadStatus(),
                    Chapter1YsmModelExtractor.ReloadStatus.YSM_NOT_LOADED,
                    "Missing YSM soft dependency must skip reload cleanly");
            }

            // 4. Valid custom YSGP archive on disk is preserved and not overwritten by bundled model
            byte[] customYsgp = "\uFEFFYSGP\r\n<name> custom-newer-test".getBytes(StandardCharsets.UTF_8);
            Files.write(target, customYsgp);
            var preserved = runtime.extractYsmModel(server);
            helper.assertValueEqual(preserved.status(),
                Chapter1YsmModelExtractor.ExtractionStatus.SKIPPED_NEWER_OR_CUSTOM,
                "Valid custom/newer YSGP archive must not be overwritten");
            helper.assertTrue(Arrays.equals(customYsgp, Files.readAllBytes(target)),
                "Preserved custom YSGP bytes must remain untouched");

            // 5. Config toggle off skips extraction even when file is missing
            ServerConfig.SERVER.chapter1AutoExtractYsmModel.set(false);
            Files.deleteIfExists(target);
            var disabled = runtime.extractYsmModel(server);
            helper.assertValueEqual(disabled.status(),
                Chapter1YsmModelExtractor.ExtractionStatus.DISABLED,
                "Disabled config switch must skip extraction");
            helper.assertTrue(Files.notExists(target),
                "Disabled config switch must not recreate deleted .ysm");
        } catch (IOException exception) {
            helper.fail("I/O error verifying YSM extraction: " + exception.getMessage());
            return;
        } finally {
            ServerConfig.SERVER.chapter1AutoExtractYsmModel.set(originalToggle);
            try {
                Files.deleteIfExists(target);
            } catch (IOException ignored) {
            }
            Chapter1Runtime.instance().extractYsmModel(server);
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-chapter1-ysm", timeoutTicks = 400)
    public static void ysmRegistryReadinessRetryReadbackAndOldSaveSelfHealing(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerLevel overworld = server.overworld();
        Chapter1WorldSites sites = Chapter1WorldSites.get(server);
        Chapter1Runtime runtime = Chapter1Runtime.instance();
        FireflyNpcService npcService = runtime.fireflyNpc();
        WorldStoryState world = WorldStoryState.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());

        try {
            sites.clear();
            // Step 1: Verify extraction + reload pipeline runs cleanly.
            var extraction = runtime.extractYsmModel(server);
            helper.assertTrue(
                extraction.status() != Chapter1YsmModelExtractor.ExtractionStatus.FAILED,
                "YSM extraction must succeed before NPC verification");
            helper.assertTrue(
                Files.isRegularFile(extraction.targetPath()),
                "Extracted .ysm file must exist on disk");

            try (PlayerSession session = new PlayerSession(helper, UUID.randomUUID(), "ch1-ysm-heal")) {
                completePersonalPrologue(session.player);
                runPendingTasksAndFlush(server);
                Chapter1WorldSites bound = runtime.ensureStationForPlayer(session.player);
                Entity firefly = bound.fireflyEntityUuid().map(overworld::getEntity).orElse(null);
                helper.assertTrue(firefly != null && firefly.isAlive(), "Firefly NPC must exist");

                if (npcService.isTouhouLittleMaidInstalled()) {
                    helper.assertTrue(npcService.isMaidEntity(firefly),
                        "Firefly NPC must be EntityMaid when TLM is loaded");

                    // Step 2: Simulate legacy config without .ysm while YSM async reload is still in progress.
                    npcService.setYsmModelId(Chapter1Ids.YSM_FIREFLY_MODEL_STEM);
                    npcService.setYsmRegistryProbe(srv -> new firefly520.fireflymc.story.chapter1.Chapter1YsmRegistry.RegistrySnapshot(
                        true, true, true, java.util.Set.of("default", "wine_fox/18_wedding"), "test_reloading"
                    ));
                    var waiting = npcService.reconcileFireflyEntity(overworld, bound, firefly, "test_wait")
                        .orElseThrow();
                    helper.assertValueEqual(waiting.status(),
                        FireflyNpcService.YsmApplyStatus.WAITING_FOR_YSM_REGISTRY,
                        "Must wait and retry when YSM registry has not yet registered Firefly model");
                    helper.assertTrue(npcService.needsYsmReconciliation(),
                        "Pending reconciliation flag must stay active during async reload");

                    // Step 3: Simulate YSM finishing reload with packed archive ID (with .ysm extension).
                    npcService.setYsmRegistryProbe(srv -> new firefly520.fireflymc.story.chapter1.Chapter1YsmRegistry.RegistrySnapshot(
                        true, true, true,
                        java.util.Set.of("default", "wine_fox/18_wedding", Chapter1Ids.YSM_FIREFLY_MODEL_ID),
                        "test_ready"
                    ));
                    // Corrupt entity fields to simulate an old-save NPC written without .ysm and with isYsmModel=false.
                    firefly520.fireflymc.story.chapter1.ServerSafeMemberAccess.invokeVoid(
                        firefly, "setIsYsmModel",
                        java.lang.invoke.MethodType.methodType(void.class, boolean.class), false);
                    firefly520.fireflymc.story.chapter1.ServerSafeMemberAccess.invokeVoid(
                        firefly, "setYsmModel",
                        java.lang.invoke.MethodType.methodType(void.class, String.class, String.class,
                            net.minecraft.network.chat.Component.class),
                        Chapter1Ids.YSM_FIREFLY_MODEL_STEM, "wrong_tex",
                        net.minecraft.network.chat.Component.literal("old"));
                    helper.assertFalse(npcService.isMaidYsmEnabled(firefly),
                        "Old-save simulation must start with isYsmModel=false");

                    // Step 4: Fire PlayerEvent.StartTracking -> old-save NPC must self-heal immediately!
                    NeoForge.EVENT_BUS.post(
                        new net.neoforged.neoforge.event.entity.player.PlayerEvent.StartTracking(
                            session.player, firefly));
                    helper.assertTrue(npcService.isMaidYsmEnabled(firefly),
                        "StartTracking reconciliation must restore isYsmModel=true");
                    helper.assertValueEqual(
                        npcService.inspectMaidYsmModelId(firefly).orElse(""),
                        Chapter1Ids.YSM_FIREFLY_MODEL_ID,
                        "Legacy stem config must auto-resolve to YSM 2.6.5 .ysm archive ID and verify readback"
                    );
                    helper.assertValueEqual(
                        npcService.inspectMaidYsmTexture(firefly).orElse(""),
                        Chapter1Ids.YSM_FIREFLY_TEXTURE,
                        "Texture must reconcile and read back as default"
                    );
                    var verified = npcService.lastYsmApplyReport().orElseThrow();
                    helper.assertValueEqual(verified.status(),
                        FireflyNpcService.YsmApplyStatus.APPLIED_AND_VERIFIED,
                        "Final apply status must be APPLIED_AND_VERIFIED");
                    helper.assertFalse(npcService.needsYsmReconciliation(),
                        "Reconciliation retry flag clears after verified write");

                    // Step 5: Verify retry cap stops cleanly when model stays absent.
                    npcService.setYsmRegistryProbe(srv -> new firefly520.fireflymc.story.chapter1.Chapter1YsmRegistry.RegistrySnapshot(
                        true, true, true, java.util.Set.of("default"), "test_missing"
                    ));
                    FireflyNpcService.YsmApplyReport lastReport = null;
                    for (int i = 0; i < FireflyNpcService.MAX_YSM_APPLY_ATTEMPTS; i++) {
                        lastReport = npcService.reconcileFireflyEntity(
                            overworld, bound, firefly, "test_cap_" + i).orElseThrow();
                    }
                    helper.assertTrue(lastReport != null, "Retry cap must produce report");
                    helper.assertValueEqual(lastReport.status(),
                        FireflyNpcService.YsmApplyStatus.RETRIES_EXHAUSTED,
                        "Retries must cap at MAX_YSM_APPLY_ATTEMPTS");
                    helper.assertFalse(npcService.needsYsmReconciliation(),
                        "Must stop retrying after reaching cap");
                }
            }
        } finally {
            npcService.setYsmModelId(null);
            npcService.setYsmRegistryProbe(null);
            cleanupFireflyEntity(overworld, sites);
            sites.clear();
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-chapter1-normal", timeoutTicks = 400)
    public static void stationStaircaseIsSolidFlushWalkableAndOldBrokenSiteSelfHeals(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerLevel overworld = server.overworld();
        Chapter1WorldSites sites = Chapter1WorldSites.get(server);
        Chapter1Runtime runtime = Chapter1Runtime.instance();
        WorldStoryState world = WorldStoryState.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());

        try {
            sites.clear();
            try (PlayerSession session = new PlayerSession(helper, UUID.randomUUID(), "ch1-stairs")) {
                completePersonalPrologue(session.player);
                runPendingTasksAndFlush(server);
                Chapter1WorldSites bound = runtime.ensureStationForPlayer(session.player);
                helper.assertTrue(bound.isInitialized(), "Chapter 1 station must initialize");

                // 1. Fresh station passes full 3D BFS walkability & stair continuity validation
                var report = firefly520.fireflymc.story.chapter1.Chapter1SiteBuilder
                    .validateSiteIntegrity(overworld, bound);
                helper.assertTrue(report.valid(),
                    "Fresh Chapter 1 station must pass BFS & stair integrity: " + report.failures());

                // 2. Verify every step 1..6 is a real NORTH stair with solid support underneath (no floating slabs)
                BlockPos origin = bound.stationOrigin().orElseThrow();
                for (int step = 1; step <= firefly520.fireflymc.story.chapter1.Chapter1SiteBuilder.HIGH_TERMINAL_ELEVATION; step++) {
                    BlockPos stairPos = origin.offset(
                        firefly520.fireflymc.story.chapter1.Chapter1SiteBuilder.STAIR_COLUMN_X,
                        step,
                        firefly520.fireflymc.story.chapter1.Chapter1SiteBuilder.STAIR_START_Z + 1 - step
                    );
                    var stairState = overworld.getBlockState(stairPos);
                    helper.assertTrue(
                        stairState.getBlock() instanceof net.minecraft.world.level.block.StairBlock,
                        "Step " + step + " must be a real StairBlock");
                    helper.assertFalse(
                        overworld.getBlockState(stairPos.below()).isAir(),
                        "Step " + step + " must have solid support beneath it (no floating)");
                }

                // 3. Simulate an old-save broken station (floating slabs + missing step 5) -> must self-heal in place!
                BlockPos brokenStep5 = origin.offset(
                    firefly520.fireflymc.story.chapter1.Chapter1SiteBuilder.STAIR_COLUMN_X,
                    5,
                    firefly520.fireflymc.story.chapter1.Chapter1SiteBuilder.STAIR_START_Z + 1 - 5
                );
                overworld.setBlock(brokenStep5, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),
                    net.minecraft.world.level.block.Block.UPDATE_ALL);
                overworld.setBlock(brokenStep5.below(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),
                    net.minecraft.world.level.block.Block.UPDATE_ALL);
                var brokenReport = firefly520.fireflymc.story.chapter1.Chapter1SiteBuilder
                    .validateSiteIntegrity(overworld, bound);
                helper.assertFalse(brokenReport.valid(),
                    "Broken floating/gap staircase must fail integrity check");

                firefly520.fireflymc.story.chapter1.Chapter1SiteBuilder.ensureStationBound(overworld, origin);
                var healedReport = firefly520.fireflymc.story.chapter1.Chapter1SiteBuilder
                    .validateSiteIntegrity(overworld, bound);
                helper.assertTrue(healedReport.valid(),
                    "Old-save broken station must self-heal in place: " + healedReport.failures());
                helper.assertValueEqual(bound.stationOrigin().orElseThrow(), origin,
                    "In-place self-healing must preserve stationOrigin coordinates");
            }
        } finally {
            cleanupFireflyEntity(overworld, sites);
            sites.clear();
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-chapter1-normal", timeoutTicks = 200)
    public static void noticeBoardPopulatesBookSafelyInDedicatedServerMode(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos boardPos = helper.absolutePos(new BlockPos(2, 2, 2));
        level.setBlock(
            boardPos,
            firefly520.fireflymc.story.chapter1.Chapter1Blocks.withHorizontalFacing(
                firefly520.fireflymc.story.chapter1.Chapter1Blocks.noticeBoard(),
                net.minecraft.core.Direction.SOUTH
            ),
            net.minecraft.world.level.block.Block.UPDATE_ALL
        );
        firefly520.fireflymc.story.chapter1.Chapter1Blocks.populateNoticeBoard(
            level,
            boardPos,
            "RLY-04 Cache Log",
            "Relay Archive",
            java.util.List.of("Page 1", "Page 2")
        );

        net.minecraft.world.level.block.entity.BlockEntity be = level.getBlockEntity(boardPos);
        helper.assertTrue(be != null, "Notice board block entity must exist");
        if (firefly520.fireflymc.story.chapter1.Chapter1Blocks.isSupplementariesInstalled()) {
            helper.assertTrue(be instanceof net.minecraft.world.Container,
                "Supplementaries NoticeBoardBlockTile must implement Container");
            ItemStack item = ((net.minecraft.world.Container) be).getItem(0);
            helper.assertTrue(item.is(Items.WRITTEN_BOOK),
                "Supplementaries NoticeBoardBlockTile must contain populated written book");
            boolean waxed = firefly520.fireflymc.story.chapter1.ServerSafeMemberAccess.invokeVirtual(
                be,
                "isWaxed",
                java.lang.invoke.MethodType.methodType(boolean.class),
                Boolean.class
            ).orElse(false);
            helper.assertTrue(waxed, "NoticeBoardBlockTile must be waxed without invoking Class.getMethod");
        } else {
            helper.assertTrue(be instanceof net.minecraft.world.level.block.entity.LecternBlockEntity,
                "Vanilla fallback must use LecternBlockEntity");
            ItemStack item = ((net.minecraft.world.level.block.entity.LecternBlockEntity) be).getBook();
            helper.assertTrue(item.is(Items.WRITTEN_BOOK),
                "Vanilla LecternBlockEntity fallback must hold the populated written book");
        }
        verifyDedicatedServerNoClientMaterialResolution(helper);
        helper.succeed();
    }

    /**
     * Simulates a real Dedicated Server JVM (blocking {@code net.minecraft.client.*}) inside the
     * GameTest server by dynamically defining a {@code NoticeBoardBlockTile}-shaped class via ASM
     * with an unrelated method returning {@code net/minecraft/client/resources/model/Material}.
     * Proves {@code Class.getMethod} throws {@link NoClassDefFoundError} while
     * {@link firefly520.fireflymc.story.chapter1.ServerSafeMemberAccess} succeeds.
     */
    private static void verifyDedicatedServerNoClientMaterialResolution(GameTestHelper helper) {
        String binaryName = "firefly520.fireflymc.story.DedicatedServerNoticeBoardProbe";
        String internalName = binaryName.replace('.', '/');
        String missingClientDescriptor = "()L" + "net/minecraft/" + "client/resources/model/Material;";
        org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(
            org.objectweb.asm.ClassWriter.COMPUTE_FRAMES);
        cw.visit(
            org.objectweb.asm.Opcodes.V21,
            org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_FINAL,
            internalName,
            null,
            "java/lang/Object",
            null
        );
        cw.visitField(org.objectweb.asm.Opcodes.ACC_PRIVATE, "waxed", "Z", null, null).visitEnd();

        var ctor = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        ctor.visitMaxs(1, 1);
        ctor.visitEnd();

        var getCachedPattern = cw.visitMethod(
            org.objectweb.asm.Opcodes.ACC_PUBLIC, "getCachedPattern", missingClientDescriptor, null, null);
        getCachedPattern.visitCode();
        getCachedPattern.visitInsn(org.objectweb.asm.Opcodes.ACONST_NULL);
        getCachedPattern.visitInsn(org.objectweb.asm.Opcodes.ARETURN);
        getCachedPattern.visitMaxs(1, 1);
        getCachedPattern.visitEnd();

        var setWaxed = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC, "setWaxed", "(Z)V", null, null);
        setWaxed.visitCode();
        setWaxed.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
        setWaxed.visitVarInsn(org.objectweb.asm.Opcodes.ILOAD, 1);
        setWaxed.visitFieldInsn(org.objectweb.asm.Opcodes.PUTFIELD, internalName, "waxed", "Z");
        setWaxed.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        setWaxed.visitMaxs(2, 2);
        setWaxed.visitEnd();

        var isWaxed = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_PUBLIC, "isWaxed", "()Z", null, null);
        isWaxed.visitCode();
        isWaxed.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
        isWaxed.visitFieldInsn(org.objectweb.asm.Opcodes.GETFIELD, internalName, "waxed", "Z");
        isWaxed.visitInsn(org.objectweb.asm.Opcodes.IRETURN);
        isWaxed.visitMaxs(1, 1);
        isWaxed.visitEnd();
        cw.visitEnd();

        byte[] bytecode = cw.toByteArray();
        String clientPrefix = "net.minecraft." + "client.";
        ClassLoader dedicatedLoader = new ClassLoader(StoryChapter1GameTests.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith(clientPrefix)) {
                    throw new ClassNotFoundException("Dedicated server has no client class: " + name);
                }
                if (name.equals(binaryName)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded != null) {
                        return loaded;
                    }
                    Class<?> defined = defineClass(name, bytecode, 0, bytecode.length);
                    if (resolve) {
                        resolveClass(defined);
                    }
                    return defined;
                }
                return super.loadClass(name, resolve);
            }
        };
        try {
            Class<?> isolated = Class.forName(binaryName, true, dedicatedLoader);
            Object probe = isolated.getDeclaredConstructor().newInstance();

            boolean getMethodCrashed = false;
            try {
                isolated.getMethod("setWaxed", boolean.class);
            } catch (NoClassDefFoundError expected) {
                getMethodCrashed = true;
            }
            helper.assertTrue(getMethodCrashed,
                "Eager Class.getMethod must fail with NoClassDefFoundError when client classes are blocked");

            boolean invoked = firefly520.fireflymc.story.chapter1.ServerSafeMemberAccess.invokeVoid(
                probe,
                "setWaxed",
                java.lang.invoke.MethodType.methodType(void.class, boolean.class),
                true
            );
            helper.assertTrue(invoked, "ServerSafeMemberAccess must invoke setWaxed without client classes");
            boolean waxed = firefly520.fireflymc.story.chapter1.ServerSafeMemberAccess.invokeVirtual(
                probe,
                "isWaxed",
                java.lang.invoke.MethodType.methodType(boolean.class),
                Boolean.class
            ).orElse(false);
            helper.assertTrue(waxed, "Dedicated-server-isolated setWaxed(true) must take effect");
        } catch (ReflectiveOperationException exception) {
            helper.fail("Failed dedicated-server isolation probe: " + exception.getMessage());
        }
    }

    private static void completePersonalPrologue(ServerPlayer player) {
        StoryEngine.CommandApi api = StoryEngine.CommandApi.production();
        api.complete(api.context(player), PrologueIds.QUEST_VERIFY_ROUTE);
        api.complete(api.context(player), PrologueIds.QUEST_OPEN_VAULT);
        api.complete(api.context(player), PrologueIds.QUEST_FIND_MEMORY);
        api.complete(api.context(player), PrologueIds.QUEST_SEPARATE_PLAYBACK);
        api.complete(api.context(player), PrologueIds.QUEST_RECOVER_CORE);
        api.complete(api.context(player), PrologueIds.QUEST_CALIBRATE_AND_RETURN);
    }

    private static void cleanupFireflyEntity(ServerLevel overworld, Chapter1WorldSites sites) {
        sites.fireflyEntityUuid().map(overworld::getEntity).ifPresent(Entity::discard);
        Chapter1Runtime.instance().dialogue().clearAll();
        Chapter1Runtime.instance().relay().clearAllLeases();
        Chapter1Runtime.instance().fireflyNpc().clearRuntimeState();
    }

    private static void runPendingTasksAndFlush(MinecraftServer server) {
        for (int i = 0; i < 64 && server.pollTask(); i++) {}
        StoryEngine.instance().onServerTick(server);
        StorySyncService.instance().flush(server);
    }

    private static final class PlayerSession implements AutoCloseable {
        final ServerPlayer player;
        final EmbeddedChannel channel;
        boolean closed;

        PlayerSession(GameTestHelper helper, UUID id, String name) {
            MinecraftServer server = helper.getLevel().getServer();
            var cookie = new CommonListenerCookie(
                new GameProfile(id, name),
                0,
                ClientInformation.createDefault(),
                false,
                ConnectionType.NEOFORGE
            );
            player = new ServerPlayer(
                server,
                helper.getLevel(),
                cookie.gameProfile(),
                cookie.clientInformation()
            );
            Connection connection = new Connection(PacketFlow.SERVERBOUND);
            channel = new EmbeddedChannel(connection);
            NetworkRegistry.configureMockConnection(connection);
            server.getPlayerList().placeNewPlayer(connection, player, cookie);
            player.setGameMode(GameType.SURVIVAL);
            ModPayloadHandler.VERIFIED_PLAYERS.put(id, true);
            ModPayloadHandler.CONFIRMED_PLAYERS.put(id, true);
            ModPayloadHandler.PASSWORD_VERIFIED_PLAYERS.put(id, true);
            StoryGameEvents.onJoinCompleted(player);
        }

        StoryProgress progress() {
            return player.getData(StoryAttachments.PROGRESS.get());
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            player.server.getPlayerList().remove(player);
            net.neoforged.neoforge.common.IOUtilities.waitUntilIOWorkerComplete();
            StoryEngine.instance().cleanupPlayer(player);
            UUID id = player.getUUID();
            ModPayloadHandler.VERIFIED_PLAYERS.remove(id);
            ModPayloadHandler.CONFIRMED_PLAYERS.remove(id);
            ModPayloadHandler.PASSWORD_VERIFIED_PLAYERS.remove(id);
            channel.finishAndReleaseAll();
        }
    }
}
