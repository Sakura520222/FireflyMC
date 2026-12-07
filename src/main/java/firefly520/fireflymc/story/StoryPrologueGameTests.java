package firefly520.fireflymc.story;

import com.mojang.authlib.GameProfile;
import firefly520.fireflymc.network.ModPayloadHandler;
import firefly520.fireflymc.story.adapter.StoryGameEvents;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.RequirementProgressKey;
import firefly520.fireflymc.story.progress.StoryAttachments;
import firefly520.fireflymc.story.progress.StoryEncounterCheckpoint;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.progress.WorldStoryState;
import firefly520.fireflymc.story.prologue.PrologueContraptionService;
import firefly520.fireflymc.story.prologue.PrologueEncounterService;
import firefly520.fireflymc.story.prologue.PrologueFixtureRole;
import firefly520.fireflymc.story.prologue.PrologueIds;
import firefly520.fireflymc.story.prologue.PrologueRuntime;
import firefly520.fireflymc.story.prologue.PrologueWorldSites;
import firefly520.fireflymc.story.sync.StorySyncService;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/**
 * End-to-end server GameTests for the five-stage Prologue ("A Light Still Burning"):
 * fallback site construction, physical wool/contraption verification, Stage 4 controlled boss
 * encounter with bystander isolation + mid-fight Peaceful checkpointing, Stage 4 two-tier sluice
 * gate, and legacy player migration.
 */
@GameTestHolder("fireflymc")
@PrefixGameTestTemplate(false)
public final class StoryPrologueGameTests {
    private StoryPrologueGameTests() {}

    @GameTest(template = "story_empty", batch = "story-prologue-v2-combat", timeoutTicks = 600)
    public static void fiveStageNormalPlaythroughBossOwnershipMidFightPauseAndMultiplayerIsolation(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        WorldStoryState world = WorldStoryState.get(server);
        PrologueWorldSites sites = PrologueWorldSites.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());
        Difficulty difficultyBefore = server.getWorldData().getDifficulty();
        boolean spawningBefore = server.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING);

        try {
            sites.clear();
            PrologueRuntime runtime = PrologueRuntime.instance();
            server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(true, server);
            server.setDifficulty(Difficulty.NORMAL, true);
            runPendingTasksAndFlush(server);

            try (
                PlayerSession alpha = new PlayerSession(helper, UUID.randomUUID(), "prol-alpha");
                PlayerSession beta = new PlayerSession(helper, UUID.randomUUID(), "prol-beta")
            ) {
                StoryProgress progressA = alpha.progress();
                StoryProgress progressB = beta.progress();

                // Build fallback prologue sites around alpha in Overworld.
                PrologueWorldSites built = runtime.ensureSitesForPlayer(alpha.player);
                helper.assertTrue(built.isInitialized(), "Prologue sites must initialize");
                helper.assertTrue(built.posOf(PrologueFixtureRole.S3_WOOL_GAP_1).isPresent(),
                    "Stage 3 wool gap 1 must be bound");
                helper.assertTrue(built.posOf(PrologueFixtureRole.S4_COMBAT_START_BELL).isPresent(),
                    "Stage 4 combat bell must be bound");

                // Stage 1 (Normal): premature entry fails; full landmarks pass.
                helper.assertValueEqual(
                    runtime.interactFixture(alpha.player, PrologueFixtureRole.S1_SHAFT_ENTRY),
                    PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "premature Stage 1 entry must fail"
                );
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S1_CAMP_BOARD);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S1_INVERTED_SIGN);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S1_PIER_LANDMARK);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S1_SLOPE_LANDMARK);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S1_SHAFT_ENTRY);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE),
                    QuestState.COMPLETED, "Stage 1 completes under Normal");
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_OPEN_VAULT),
                    QuestState.ACTIVE, "Stage 2 activates");

                // Stage 2 (Normal): workbench + east/west brakes + pulley + vault dispenses real echo shard.
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S2_WORKBENCH_BOARD);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S2_BRAKE_EAST);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S2_BRAKE_WEST);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S2_PULLEY_CRANK);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S2_ECHO_VAULT);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_OPEN_VAULT),
                    QuestState.COMPLETED, "Stage 2 vault opens");
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_FIND_MEMORY),
                    QuestState.ACTIVE, "find_memory activates after vault");

                // Physically pick up the dispensed echo shard from the vault pedestal.
                BlockPos vaultPos = built.posOf(PrologueFixtureRole.S2_ECHO_VAULT).orElseThrow();
                ServerLevel overworld = server.overworld();
                List<ItemEntity> shards = overworld.getEntitiesOfClass(
                    ItemEntity.class,
                    new net.minecraft.world.phys.AABB(vaultPos).inflate(4.0D),
                    item -> item.getItem().is(Items.ECHO_SHARD)
                );
                helper.assertTrue(!shards.isEmpty(), "Echo Vault must dispense a physical echo shard");
                ItemEntity shard = shards.getFirst();
                shard.setNoPickUpDelay();
                shard.playerTouch(alpha.player);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_FIND_MEMORY),
                    QuestState.COMPLETED, "find_memory completes on vault shard pickup");
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_HEARD_VOICE),
                    QuestState.COMPLETED, "heard_voice completes automatically");
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK),
                    QuestState.ACTIVE, "Stage 3 activates");

                // Stage 3 (Normal): forward send fails until real wool blocks seal the bypass gap.
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S3_TIMING_ARCHIVE);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S3_SCULK_TUNER);
                helper.assertValueEqual(
                    runtime.interactFixture(alpha.player, PrologueFixtureRole.S3_FORWARD_CRANK),
                    PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Stage 3 forward send must fail while bypass gap is unsealed"
                );
                overworld.setBlock(built.posOf(PrologueFixtureRole.S3_WOOL_GAP_1).orElseThrow(),
                    Blocks.WHITE_WOOL.defaultBlockState(), Block.UPDATE_ALL);
                overworld.setBlock(built.posOf(PrologueFixtureRole.S3_WOOL_GAP_2).orElseThrow(),
                    Blocks.WHITE_WOOL.defaultBlockState(), Block.UPDATE_ALL);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S3_FORWARD_CRANK);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK),
                    QuestState.COMPLETED, "Stage 3 completes after real wool sealing & forward test");
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_RECOVER_CORE),
                    QuestState.ACTIVE, "Stage 4 activates");

                // Stage 4 (Normal Combat): observe + retreat -> start controlled encounter.
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S4_COMBAT_OBSERVE);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S4_COMBAT_RETREAT);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S4_COMBAT_START_BELL);
                runPendingTasksAndFlush(server);

                PrologueEncounterService.ActiveEncounter active =
                    runtime.encounters().activeEncounter(alpha.player.getUUID()).orElseThrow();
                Entity rawBoss = overworld.getEntity(active.bossEntityId());
                helper.assertTrue(rawBoss instanceof LivingEntity && rawBoss.isAlive(),
                    "Stage 4 encounter must spawn a live controlled guardian");
                LivingEntity boss = (LivingEntity) rawBoss;
                float initialHp = boss.getHealth();

                // Bystander Beta attempts to strike Alpha's guardian -> damage MUST be canceled!
                if (active.usedModBoss()) {
                    exposeWroughtnautBack(boss, beta.player);
                }
                boolean bystanderHit = boss.hurt(beta.player.damageSources().playerAttack(beta.player), 10.0F);
                helper.assertTrue(!bystanderHit && boss.getHealth() == initialHp,
                    "Bystander must not damage another player's controlled guardian");

                // When real Mowzie's Ferrous Wroughtnaut is active, verify native back-vulnerability
                // window works when owner attacks from behind!
                if (active.usedModBoss()) {
                    exposeWroughtnautBack(boss, alpha.player);
                }
                boss.hurt(alpha.player.damageSources().playerAttack(alpha.player), 5.0F);
                float damagedHp = boss.getHealth();
                helper.assertTrue(damagedHp < initialHp, "Owner must be able to damage their guardian");

                server.setDifficulty(Difficulty.PEACEFUL, true);
                runPendingTasksAndFlush(server);
                helper.assertTrue(runtime.encounters().activeEncounter(alpha.player.getUUID()).isEmpty(),
                    "Peaceful switch must immediately pause active combat");
                StoryEncounterCheckpoint paused =
                    progressA.encounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN).orElseThrow();
                helper.assertValueEqual(paused.phase(), PrologueEncounterService.PHASE_PAUSED,
                    "Paused checkpoint phase recorded");
                helper.assertTrue(Math.abs(paused.health() - damagedHp) < 0.5D,
                    "Paused checkpoint must preserve authoritative boss health");

                // Switch back to Normal and re-enter -> resumes at saved HP!
                server.setDifficulty(Difficulty.NORMAL, true);
                runPendingTasksAndFlush(server);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S4_COMBAT_START_BELL);
                runPendingTasksAndFlush(server);
                PrologueEncounterService.ActiveEncounter resumed =
                    runtime.encounters().activeEncounter(alpha.player.getUUID()).orElseThrow();
                LivingEntity resumedBoss = (LivingEntity) overworld.getEntity(resumed.bossEntityId());
                helper.assertTrue(resumedBoss != null && Math.abs(resumedBoss.getHealth() - damagedHp) < 0.5D,
                    "Re-entering encounter must restore saved boss HP checkpoint");

                // Alpha defeats their guardian -> releases safety -> claims core!
                if (resumed.usedModBoss()) {
                    exposeWroughtnautBack(resumedBoss, alpha.player);
                }
                resumedBoss.hurt(alpha.player.damageSources().playerAttack(alpha.player), 1000.0F);
                runPendingTasksAndFlush(server);
                // Verify native boss loot was suppressed in the arena slot.
                List<ItemEntity> bossLoot = overworld.getEntitiesOfClass(
                    ItemEntity.class,
                    resumedBoss.getBoundingBox().inflate(6.0D)
                );
                helper.assertTrue(bossLoot.isEmpty(),
                    "Controlled story guardian must not drop native farmable loot");
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S4_COMBAT_CORE_SAFETY);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S4_CORE_PEDESTAL_COMBAT);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_RECOVER_CORE),
                    QuestState.COMPLETED, "Stage 4 completes after boss defeat, safety, and core claim");
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN),
                    QuestState.ACTIVE, "Stage 5 activates");

                // Stage 5 (Normal Radio): install -> probe -> dual indicators -> surface exit!
                int breadBefore = alpha.player.getInventory().countItem(Items.BREAD);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S5_RADIO_CORE_SLOT);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S5_RADIO_PROBE_CRANK);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S5_RADIO_DUAL_DISPLAY);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S5_SURFACE_EXIT_LAMP);
                runPendingTasksAndFlush(server);

                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN),
                    QuestState.COMPLETED, "Stage 5 completes");
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_EMBERS_END),
                    QuestState.COMPLETED, "embers_end completes");
                helper.assertValueEqual(alpha.player.getInventory().countItem(Items.BREAD) - breadBefore,
                    3, "embers_end grants 3 bread once");
                helper.assertTrue(world.getFlag(PrologueIds.FLAG_AWAITING_FIREFLY),
                    "world flag awaiting_firefly set");

                // Beta's progress must remain completely independent (still at Stage 1!).
                helper.assertValueEqual(progressB.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE),
                    QuestState.ACTIVE, "Player B must remain unaffected by Player A's completion");
                helper.assertValueEqual(progressB.getQuestState(PrologueIds.QUEST_EMBERS_END),
                    QuestState.LOCKED, "World flag must never complete Player B's personal prologue");
            }
        } finally {
            PrologueRuntime.instance().encounters().clearAll();
            sites.clear();
            server.setDifficulty(difficultyBefore, true);
            server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(spawningBefore, server);
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-prologue-v2-sluice-migration", timeoutTicks = 600)
    public static void peacefulSluiceGateAndLiveLegacyMigrationWorkEndToEnd(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        WorldStoryState world = WorldStoryState.get(server);
        PrologueWorldSites sites = PrologueWorldSites.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());
        Difficulty difficultyBefore = server.getWorldData().getDifficulty();

        try {
            sites.clear();
            PrologueRuntime runtime = PrologueRuntime.instance();
            server.setDifficulty(Difficulty.PEACEFUL, true);
            runPendingTasksAndFlush(server);

            // 1. Live legacy player mid-quiet_night migrates cleanly and skips shard/voice after vault.
            try (PlayerSession legacy = new PlayerSession(helper, UUID.randomUUID(), "prol-legacy", false)) {
                StoryProgress lp = new StoryProgress();
                lp.activate(PrologueIds.QUEST_FIRST_LIGHT);
                lp.complete(PrologueIds.QUEST_FIRST_LIGHT);
                lp.activate(PrologueIds.QUEST_FIND_MEMORY);
                lp.complete(PrologueIds.QUEST_FIND_MEMORY);
                lp.setFlag(PrologueIds.FLAG_HEARD_VOICE, true);
                lp.activate(PrologueIds.QUEST_HEARD_VOICE);
                lp.complete(PrologueIds.QUEST_HEARD_VOICE);
                lp.activate(PrologueIds.LEGACY_QUIET_NIGHT);
                lp.incrementCounter(
                    new RequirementProgressKey(PrologueIds.LEGACY_QUIET_NIGHT, "zombies", 1), 2);
                legacy.player.setData(StoryAttachments.PROGRESS.get(), lp);

                StoryGameEvents.onJoinCompleted(legacy.player);
                runPendingTasksAndFlush(server);

                helper.assertValueEqual(lp.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE),
                    QuestState.ACTIVE, "legacy mid-quiet_night enters Stage 1");
                helper.assertTrue(lp.getFlag(PrologueIds.FLAG_LEGACY_SHARD_RETAINED),
                    "legacy shard fact retained");
                helper.assertValueEqual(
                    lp.legacyArchive().orElseThrow().getCompound("prologue_v1")
                        .getInt("legacy_quiet_night_kills"),
                    2, "legacy zombie kills archived before reconcile"
                );

                // Complete Stage 1 & Stage 2 under Peaceful -> skips find_memory & heard_voice straight to Stage 3!
                runtime.ensureSitesForPlayer(legacy.player);
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S1_CAMP_BOARD);
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S1_PIER_LANDMARK);
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S1_SHAFT_ENTRY);
                runPendingTasksAndFlush(server);

                runtime.interactFixture(legacy.player, PrologueFixtureRole.S2_WORKBENCH_BOARD);
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S2_PULLEY_CRANK);
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S2_ECHO_VAULT);
                runPendingTasksAndFlush(server);

                helper.assertValueEqual(lp.getQuestState(PrologueIds.QUEST_OPEN_VAULT),
                    QuestState.COMPLETED, "legacy player completes open_vault");
                helper.assertValueEqual(lp.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK),
                    QuestState.ACTIVE, "legacy player skips straight past completed shard & voice to Stage 3");

                // Advance to Stage 4 and solve the Two-Tier Sluice Gate!
                StoryEngine.CommandApi api = StoryEngine.CommandApi.production();
                api.complete(api.context(legacy.player), PrologueIds.QUEST_SEPARATE_PLAYBACK);
                helper.assertValueEqual(lp.getQuestState(PrologueIds.QUEST_RECOVER_CORE),
                    QuestState.ACTIVE, "Stage 4 active under Peaceful");

                // Wrong order: pulley before backflow isolation triggers surge kickback.
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S4_SLUICE_PROTOTYPE);
                helper.assertValueEqual(
                    runtime.interactFixture(legacy.player, PrologueFixtureRole.S4_SLUICE_PULLEY_LOCK),
                    PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Reversed sluice sequence must fail safely"
                );

                // Correct Peaceful sluice sequence!
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S4_SLUICE_BACKFLOW_VALVE);
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S4_SLUICE_PULLEY_LOCK);
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S4_SLUICE_WATER_GAUGE);
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S4_CORE_PEDESTAL_SLUICE);
                runtime.interactFixture(legacy.player, PrologueFixtureRole.S4_SLUICE_BYPASS_VALVE);
                runPendingTasksAndFlush(server);

                helper.assertValueEqual(lp.getQuestState(PrologueIds.QUEST_RECOVER_CORE),
                    QuestState.COMPLETED, "Peaceful sluice gate completes Stage 4");
                helper.assertValueEqual(lp.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN),
                    QuestState.ACTIVE, "Stage 5 activates after sluice");
            }

            // 2. Legacy completed embers_end player retains completion and receives zero extra bread.
            try (PlayerSession done = new PlayerSession(helper, UUID.randomUUID(), "prol-done", false)) {
                StoryProgress dp = new StoryProgress();
                for (var quest : List.of(
                    PrologueIds.QUEST_FIRST_LIGHT,
                    PrologueIds.QUEST_FIND_MEMORY,
                    PrologueIds.QUEST_HEARD_VOICE,
                    PrologueIds.LEGACY_QUIET_NIGHT,
                    PrologueIds.LEGACY_OLD_TRAIL,
                    PrologueIds.QUEST_EMBERS_END
                )) {
                    dp.activate(quest);
                    dp.complete(quest);
                }
                done.player.setData(StoryAttachments.PROGRESS.get(), dp);
                int breadBefore = done.player.getInventory().countItem(Items.BREAD);

                StoryGameEvents.onJoinCompleted(done.player);
                runPendingTasksAndFlush(server);

                helper.assertValueEqual(dp.getQuestState(PrologueIds.QUEST_EMBERS_END),
                    QuestState.COMPLETED, "Completed legacy embers_end preserved");
                helper.assertValueEqual(dp.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE),
                    QuestState.LOCKED, "Completed legacy player not forced into new Stage 1");
                helper.assertValueEqual(done.player.getInventory().countItem(Items.BREAD),
                    breadBefore, "Completed legacy player receives zero extra bread");
            }
        } finally {
            PrologueRuntime.instance().encounters().clearAll();
            sites.clear();
            server.setDifficulty(difficultyBefore, true);
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    private static void exposeWroughtnautBack(LivingEntity boss, ServerPlayer attacker) {
        // Test-only helper: simulate Wroughtnaut's vertical-slam exposed back window and place
        // attacker behind its body facing angle without introducing a compile-time Mowzie dep.
        try {
            var vulnerableField = boss.getClass().getField("vulnerable");
            vulnerableField.setBoolean(boss, true);
        } catch (ReflectiveOperationException ignored) {
            return;
        }
        boss.yBodyRot = 0.0F; // facing +Z, so -Z is directly behind its back
        attacker.setPos(boss.getX(), boss.getY(), boss.getZ() - 2.0D);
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
            this(helper, id, name, true);
        }

        PlayerSession(GameTestHelper helper, UUID id, String name, boolean triggerJoin) {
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
            if (triggerJoin && server.isDedicatedServer()) {
                StoryGameEvents.onJoinCompleted(player);
            }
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
