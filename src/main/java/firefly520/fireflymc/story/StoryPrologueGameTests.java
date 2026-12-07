package firefly520.fireflymc.story;

import com.mojang.authlib.GameProfile;
import firefly520.fireflymc.network.ModPayloadHandler;
import firefly520.fireflymc.story.adapter.StoryGameEvents;
import firefly520.fireflymc.story.chapter1.Chapter1FixtureRole;
import firefly520.fireflymc.story.chapter1.Chapter1Runtime;
import firefly520.fireflymc.story.chapter1.Chapter1WorldSites;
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
import firefly520.fireflymc.story.prologue.PrologueSiteBuilder;
import firefly520.fireflymc.story.prologue.PrologueWorldSites;
import firefly520.fireflymc.story.sync.StorySyncService;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityMobGriefingEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.PistonEvent;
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

                // Stage 1 (Normal): premature entry fails; full landmarks pass (moving physically to each fixture).
                helper.assertValueEqual(
                    interactAt(runtime, built, alpha.player, PrologueFixtureRole.S1_SHAFT_ENTRY),
                    PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "premature Stage 1 entry must fail"
                );
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S1_CAMP_BOARD);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S1_INVERTED_SIGN);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S1_PIER_LANDMARK);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S1_SLOPE_LANDMARK);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S1_SHAFT_ENTRY);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE),
                    QuestState.COMPLETED, "Stage 1 completes under Normal");
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_OPEN_VAULT),
                    QuestState.ACTIVE, "Stage 2 activates");

                // Stage 2 (Normal): workbench + east/west brakes + pulley + vault dispenses real echo shard.
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S2_WORKBENCH_BOARD);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S2_BRAKE_EAST);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S2_BRAKE_WEST);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S2_PULLEY_CRANK);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S2_ECHO_VAULT);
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
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S3_TIMING_ARCHIVE);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S3_SCULK_TUNER);
                helper.assertValueEqual(
                    interactAt(runtime, built, alpha.player, PrologueFixtureRole.S3_FORWARD_CRANK),
                    PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Stage 3 forward send must fail while bypass gap is unsealed"
                );
                overworld.setBlock(built.posOf(PrologueFixtureRole.S3_WOOL_GAP_1).orElseThrow(),
                    Blocks.WHITE_WOOL.defaultBlockState(), Block.UPDATE_ALL);
                overworld.setBlock(built.posOf(PrologueFixtureRole.S3_WOOL_GAP_2).orElseThrow(),
                    Blocks.WHITE_WOOL.defaultBlockState(), Block.UPDATE_ALL);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S3_FORWARD_CRANK);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK),
                    QuestState.COMPLETED, "Stage 3 completes after real wool sealing & forward test");
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_RECOVER_CORE),
                    QuestState.ACTIVE, "Stage 4 activates");

                // Stage 4 (Normal Combat): observe + retreat -> start controlled encounter.
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S4_COMBAT_OBSERVE);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S4_COMBAT_RETREAT);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S4_COMBAT_START_BELL);
                runPendingTasksAndFlush(server);

                PrologueEncounterService.ActiveEncounter active =
                    runtime.encounters().activeEncounter(alpha.player.getUUID()).orElseThrow();
                ensurePositionEntityLoaded(overworld, active.slotOrigin().offset(8, 1, 8), alpha.player.getId());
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
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S4_COMBAT_START_BELL);
                runPendingTasksAndFlush(server);
                PrologueEncounterService.ActiveEncounter resumed =
                    runtime.encounters().activeEncounter(alpha.player.getUUID()).orElseThrow();
                ensurePositionEntityLoaded(overworld, resumed.slotOrigin().offset(8, 1, 8), alpha.player.getId());
                LivingEntity resumedBoss = (LivingEntity) overworld.getEntity(resumed.bossEntityId());
                helper.assertTrue(resumedBoss != null && Math.abs(resumedBoss.getHealth() - damagedHp) < 0.5D,
                    "Re-entering encounter must restore saved boss HP checkpoint");

                // Alpha defeats their guardian -> releases safety -> claims core!
                // Clear any pre-existing non-boss item entities in the persistent test world before the kill.
                overworld.getEntitiesOfClass(ItemEntity.class, resumedBoss.getBoundingBox().inflate(6.0D))
                    .forEach(Entity::discard);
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
                    "Controlled story guardian must not drop native farmable loot, found: "
                        + bossLoot.stream().map(e -> e.getItem().toString()).toList());
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S4_COMBAT_CORE_SAFETY);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S4_CORE_PEDESTAL_COMBAT);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_RECOVER_CORE),
                    QuestState.COMPLETED, "Stage 4 completes after boss defeat, safety, and core claim");
                helper.assertValueEqual(progressA.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN),
                    QuestState.ACTIVE, "Stage 5 activates");

                // Stage 5 (Normal Radio): install -> probe -> dual indicators -> surface exit!
                int breadBefore = alpha.player.getInventory().countItem(Items.BREAD);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S5_RADIO_CORE_SLOT);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S5_RADIO_PROBE_CRANK);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S5_RADIO_DUAL_DISPLAY);
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S5_SURFACE_EXIT_LAMP);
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
            releaseForcedTestChunks(server.overworld());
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
                PrologueWorldSites built = runtime.ensureSitesForPlayer(legacy.player);
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S1_CAMP_BOARD);
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S1_PIER_LANDMARK);
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S1_SHAFT_ENTRY);
                runPendingTasksAndFlush(server);

                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S2_WORKBENCH_BOARD);
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S2_PULLEY_CRANK);
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S2_ECHO_VAULT);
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
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S4_SLUICE_PROTOTYPE);
                helper.assertValueEqual(
                    interactAt(runtime, built, legacy.player, PrologueFixtureRole.S4_SLUICE_PULLEY_LOCK),
                    PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Reversed sluice sequence must fail safely"
                );

                // Correct Peaceful sluice sequence!
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S4_SLUICE_BACKFLOW_VALVE);
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S4_SLUICE_PULLEY_LOCK);
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S4_SLUICE_WATER_GAUGE);
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S4_CORE_PEDESTAL_SLUICE);
                interactAt(runtime, built, legacy.player, PrologueFixtureRole.S4_SLUICE_BYPASS_VALVE);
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
            releaseForcedTestChunks(server.overworld());
            sites.clear();
            server.setDifficulty(difficultyBefore, true);
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-prologue-real-site", timeoutTicks = 600)
    public static void realSiteConnectivityProximityGatingSymbolicSignsAndNoReloginReplay(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerLevel overworld = server.overworld();
        WorldStoryState world = WorldStoryState.get(server);
        PrologueWorldSites sites = PrologueWorldSites.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());
        Difficulty difficultyBefore = server.getWorldData().getDifficulty();
        UUID playerId = UUID.randomUUID();

        try {
            sites.clear();
            PrologueRuntime.instance().hintTracker().clearAll();
            server.setDifficulty(Difficulty.EASY, true);
            runPendingTasksAndFlush(server);

            BlockPos anchor = new BlockPos(120, 64, 120);
            // 1. Build complete real fallback site (natural search disabled) & assert full integrity!
            PrologueWorldSites built = PrologueSiteBuilder.ensureSitesBuilt(overworld, anchor, false);
            PrologueSiteBuilder.IntegrityReport report =
                PrologueSiteBuilder.validateSiteIntegrity(overworld, built);
            helper.assertTrue(report.valid(),
                "Real fallback Prologue site must pass full connectivity & integrity validation: "
                    + String.join("; ", report.failures()));

            BlockPos camp = built.campOrigin().orElseThrow();
            BlockPos mine = built.mineOrigin().orElseThrow();
            helper.assertTrue(mine.getY() >= overworld.getMinBuildHeight() + 6,
                "Mineshaft must stay well above bedrock");
            helper.assertTrue(mine.getY() <= camp.getY() - PrologueSiteBuilder.MIN_SHAFT_DEPTH,
                "Mineshaft must sit underground below Windbreak Camp");

            // Assert spread-out Stage 1 landmarks (never cramped into one tiny box).
            BlockPos boardPos = built.posOf(PrologueFixtureRole.S1_CAMP_BOARD).orElseThrow();
            BlockPos signPos = built.posOf(PrologueFixtureRole.S1_INVERTED_SIGN).orElseThrow();
            BlockPos pierPos = built.posOf(PrologueFixtureRole.S1_PIER_LANDMARK).orElseThrow();
            helper.assertTrue(boardPos.distManhattan(signPos) >= 10,
                "West broken-rail signpost must be genuinely separated from camp board");
            helper.assertTrue(boardPos.distManhattan(pierPos) >= 12,
                "Northeast bridge pier must be genuinely separated from camp board");

            // Assert NO hardcoded English prose in world signs or notice board books!
            assertSymbolicBoardAndSignText(helper, overworld, built);

            // 2. Real Easy playthrough with proximity check, Stage 1 gating, zero success spam & relogin check.
            PrologueRuntime runtime = PrologueRuntime.instance();
            try (PlayerSession session = new PlayerSession(helper, playerId, "prol-real-easy")) {
                runPendingTasksAndFlush(server);
                session.drainChat();

                // Announce camp once while Stage 1 is active; repeated call emits zero.
                runtime.ensureSitesForPlayer(session.player);
                helper.assertValueEqual(session.drainChat().size(), 1,
                    "Camp coordinate announcement should emit once while Stage 1 is active");
                runtime.ensureSitesForPlayer(session.player);
                helper.assertTrue(session.drainChat().isEmpty(),
                    "Repeated ensureSitesForPlayer must not re-announce camp coordinates");

                // Far from camp board -> proximity gate rejects interaction!
                session.player.setPos(boardPos.getX() + 25.0D, boardPos.getY(), boardPos.getZ() + 25.0D);
                helper.assertValueEqual(
                    runtime.interactFixture(session.player, PrologueFixtureRole.S1_CAMP_BOARD),
                    PrologueContraptionService.InteractionOutcome.IGNORED,
                    "Interacting far from a fixture must be ignored server-side"
                );

                // Standing at entry crank WITHOUT visiting Easy landmarks -> blocked!
                helper.assertValueEqual(
                    interactAt(runtime, built, session.player, PrologueFixtureRole.S1_SHAFT_ENTRY),
                    PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Premature Stage 1 entry crank must block progression"
                );
                helper.assertValueEqual(session.progress().getQuestState(PrologueIds.QUEST_VERIFY_ROUTE),
                    QuestState.ACTIVE, "Stage 1 stays ACTIVE until landmarks are visited");

                // Trying to skip straight to Stage 2 workbench while Stage 1 is active -> blocked!
                helper.assertValueEqual(
                    interactAt(runtime, built, session.player, PrologueFixtureRole.S2_WORKBENCH_BOARD),
                    PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Stage 2 workbench must be locked while Stage 1 is still active"
                );

                // Visit Easy landmarks one by one at their actual world positions.
                session.drainChat();
                interactAt(runtime, built, session.player, PrologueFixtureRole.S1_CAMP_BOARD);
                interactAt(runtime, built, session.player, PrologueFixtureRole.S1_INVERTED_SIGN);
                interactAt(runtime, built, session.player, PrologueFixtureRole.S1_PIER_LANDMARK);
                helper.assertValueEqual(session.progress().getQuestState(PrologueIds.QUEST_VERIFY_ROUTE),
                    QuestState.ACTIVE, "Landmarks alone wait for shaft entry confirmation");

                // Confirm shaft entry -> Stage 1 completes, Stage 2 activates, entry_confirmed sent ONCE!
                session.drainChat();
                interactAt(runtime, built, session.player, PrologueFixtureRole.S1_SHAFT_ENTRY);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(session.progress().getQuestState(PrologueIds.QUEST_VERIFY_ROUTE),
                    QuestState.COMPLETED, "Stage 1 completes after Easy landmarks + entry crank");
                helper.assertValueEqual(session.progress().getQuestState(PrologueIds.QUEST_OPEN_VAULT),
                    QuestState.ACTIVE, "Stage 2 activates");

                List<Component> completionChat = session.drainChat();
                long entryConfirmedCount = completionChat.stream()
                    .filter(c -> c.toString().contains("story.fireflymc.prologue.s1.entry_confirmed"))
                    .count();
                helper.assertValueEqual((int) entryConfirmedCount, 1,
                    "entry_confirmed must be sent exactly once");

                // Repeated right-clicks on entry crank & clues MUST send zero replay messages!
                for (int i = 0; i < 4; i++) {
                    interactAt(runtime, built, session.player, PrologueFixtureRole.S1_SHAFT_ENTRY);
                }
                interactAt(runtime, built, session.player, PrologueFixtureRole.S1_CAMP_BOARD);
                interactAt(runtime, built, session.player, PrologueFixtureRole.S1_INVERTED_SIGN);
                runPendingTasksAndFlush(server);
                helper.assertTrue(session.drainChat().isEmpty(),
                    "Repeated clicks on completed Stage 1 entry/clues must emit zero chat messages");
            }

            // 3. Relogin with the same player UUID -> MUST NOT replay clues, camp coords, or stage prompts!
            try (PlayerSession relog = new PlayerSession(helper, playerId, "prol-real-easy")) {
                runPendingTasksAndFlush(server);
                runtime.ensureSitesForPlayer(relog.player);
                List<Component> relogChat = relog.drainChat();
                boolean replayedAnything = relogChat.stream().anyMatch(c -> {
                    String s = c.toString();
                    return s.contains("story.fireflymc.prologue.s1.")
                        || s.contains("story.fireflymc.prologue.site.bound_")
                        || s.contains("story.fireflymc.difficulty.active_quest");
                });
                helper.assertTrue(!replayedAnything,
                    "Relogin must never replay Stage 1 clues, camp coordinates, or already-shown stage prompts: "
                        + relogChat);

                // Continue through Stages 2 -> 3 -> 5 along the real built site!
                interactAt(runtime, built, relog.player, PrologueFixtureRole.S2_WORKBENCH_BOARD);
                interactAt(runtime, built, relog.player, PrologueFixtureRole.S2_BRAKE_EAST);
                interactAt(runtime, built, relog.player, PrologueFixtureRole.S2_PULLEY_CRANK);
                interactAt(runtime, built, relog.player, PrologueFixtureRole.S2_ECHO_VAULT);
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(relog.progress().getQuestState(PrologueIds.QUEST_OPEN_VAULT),
                    QuestState.COMPLETED, "Stage 2 completes on real site under Easy");
            }
        } finally {
            PrologueRuntime.instance().encounters().clearAll();
            PrologueRuntime.instance().hintTracker().clearAll();
            sites.clear();
            server.setDifficulty(difficultyBefore, true);
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-prologue-natural-mine", timeoutTicks = 600)
    public static void naturalMineshaftValidationRejectsMissingOrLowAndAcceptsValidCavity(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerLevel overworld = server.overworld();
        PrologueWorldSites sites = PrologueWorldSites.get(server);

        try {
            BlockPos anchorA = new BlockPos(360, 64, 120);

            // Case A: Candidate in solid stone (no natural mineshaft cavity!) -> MUST reject & fallback!
            BlockPos missingCandidate = anchorA.offset(34, -20, 4);
            PrologueWorldSites fallbackSites = PrologueSiteBuilder
                .ensureSitesBuiltWithNaturalMineCandidate(overworld, anchorA, missingCandidate);
            helper.assertTrue(!fallbackSites.usedNaturalMineshaft(),
                "Missing/empty natural mineshaft candidate must be rejected in favor of fallback");
            PrologueSiteBuilder.IntegrityReport fallbackReport =
                PrologueSiteBuilder.validateSiteIntegrity(overworld, fallbackSites);
            helper.assertTrue(fallbackReport.valid(),
                "Fallback after rejected natural candidate must pass integrity validation: "
                    + String.join("; ", fallbackReport.failures()));

            // Case B: Valid simulated natural mineshaft cavity at a clean anchor -> MUST accept & connect!
            BlockPos anchorB = new BlockPos(360, 64, 260);
            int campSurfaceY = Math.max(overworld.getMinBuildHeight() + PrologueSiteBuilder.MIN_BEDROCK_CLEARANCE
                + PrologueSiteBuilder.DEFAULT_SHAFT_DEPTH,
                overworld.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    anchorB.getX() + 28, anchorB.getZ()));
            int validY = Math.max(overworld.getMinBuildHeight() + 12, campSurfaceY - 16);
            BlockPos simMine = new BlockPos(anchorB.getX() + 28 + 34, validY, anchorB.getZ() + 4);
            // Carve a realistic simulated YUNG/vanilla mineshaft cavity (air + planks + fences + rails).
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    overworld.setBlock(simMine.offset(dx, 0, dz), Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
                    for (int dy = 1; dy <= 3; dy++) {
                        overworld.setBlock(simMine.offset(dx, dy, dz), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                    }
                }
            }
            overworld.setBlock(simMine.offset(0, 1, 0), Blocks.RAIL.defaultBlockState(), Block.UPDATE_ALL);
            overworld.setBlock(simMine.offset(1, 1, 0), Blocks.RAIL.defaultBlockState(), Block.UPDATE_ALL);
            overworld.setBlock(simMine.offset(2, 1, 1), Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_ALL);
            overworld.setBlock(simMine.offset(2, 2, 1), Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_ALL);
            overworld.setBlock(simMine.offset(2, 3, 0), Blocks.OAK_PLANKS.defaultBlockState(), Block.UPDATE_ALL);

            PrologueWorldSites naturalSites = PrologueSiteBuilder
                .ensureSitesBuiltWithNaturalMineCandidate(overworld, anchorB, simMine);
            helper.assertTrue(naturalSites.usedNaturalMineshaft(),
                "Validated natural mineshaft cavity within range must be accepted");
            PrologueSiteBuilder.IntegrityReport naturalReport =
                PrologueSiteBuilder.validateSiteIntegrity(overworld, naturalSites);
            helper.assertTrue(naturalReport.valid(),
                "Natural-integrated mineshaft site must pass full connectivity validation: "
                    + String.join("; ", naturalReport.failures()));
        } finally {
            sites.clear();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-structure-protection", timeoutTicks = 600)
    public static void structureProtectionBlocksGriefingAndPrologueSelfHealsMissingFixtures(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerLevel overworld = server.overworld();
        WorldStoryState world = WorldStoryState.get(server);
        PrologueWorldSites prologueSites = PrologueWorldSites.get(server);
        Chapter1WorldSites ch1Sites = Chapter1WorldSites.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());

        try {
            prologueSites.clear();
            ch1Sites.clear();
            StoryStructureProtection.instance().clearCooldowns();

            BlockPos anchor = new BlockPos(600, 64, 120);
            PrologueWorldSites built = PrologueSiteBuilder.ensureSitesBuilt(overworld, anchor, false);
            BlockPos entryCrankPos = built.posOf(PrologueFixtureRole.S1_SHAFT_ENTRY).orElseThrow();
            BlockPos benchBoardPos = built.posOf(PrologueFixtureRole.S2_WORKBENCH_BOARD).orElseThrow();
            BlockPos outsidePos = anchor.offset(-40, 2, -40);
            overworld.setBlock(outsidePos, Blocks.COBBLESTONE.defaultBlockState(), Block.UPDATE_ALL);

            try (PlayerSession survival = new PlayerSession(helper, UUID.randomUUID(), "prot-surv");
                 PlayerSession creative = new PlayerSession(helper, UUID.randomUUID(), "prot-crea")) {
                survival.player.setGameMode(GameType.SURVIVAL);
                creative.player.setGameMode(GameType.CREATIVE);
                survival.drainChat();

                // 1. Survival player cannot break protected Prologue crank; gets one throttled warning.
                BlockEvent.BreakEvent survBreak = new BlockEvent.BreakEvent(
                    overworld, entryCrankPos, overworld.getBlockState(entryCrankPos), survival.player);
                NeoForge.EVENT_BUS.post(survBreak);
                helper.assertTrue(survBreak.isCanceled(),
                    "Survival break on protected Prologue fixture must be canceled");
                helper.assertTrue(!overworld.getBlockState(entryCrankPos).isAir(),
                    "Protected block must remain intact");
                int warnCount1 = survival.drainChat().size();
                helper.assertValueEqual(warnCount1, 1, "First blocked break emits 1 short warning");

                // Immediate repeat break on same block must be throttled (no spam).
                BlockEvent.BreakEvent survBreak2 = new BlockEvent.BreakEvent(
                    overworld, entryCrankPos, overworld.getBlockState(entryCrankPos), survival.player);
                NeoForge.EVENT_BUS.post(survBreak2);
                helper.assertTrue(survBreak2.isCanceled(), "Repeat survival break still canceled");
                helper.assertTrue(survival.drainChat().isEmpty(),
                    "Blocked break warning must respect per-block cooldown");

                // 2. Creative player CAN break protected blocks for debugging.
                BlockEvent.BreakEvent creaBreak = new BlockEvent.BreakEvent(
                    overworld, entryCrankPos, overworld.getBlockState(entryCrankPos), creative.player);
                NeoForge.EVENT_BUS.post(creaBreak);
                helper.assertTrue(!creaBreak.isCanceled(),
                    "Creative mode must retain ability to break story blocks");

                // 3. Survival player CAN break their own block outside the story site.
                BlockEvent.BreakEvent outsideBreak = new BlockEvent.BreakEvent(
                    overworld, outsidePos, overworld.getBlockState(outsidePos), survival.player);
                NeoForge.EVENT_BUS.post(outsideBreak);
                helper.assertTrue(!outsideBreak.isCanceled(),
                    "Player-placed blocks outside story sites must remain breakable");

                // 4. Explosions must strip protected blocks while leaving outside blocks affected.
                Explosion dummyExplosion = new Explosion(
                    overworld, null, entryCrankPos.getX(), entryCrankPos.getY(), entryCrankPos.getZ(),
                    4.0F, false, Explosion.BlockInteraction.DESTROY);
                dummyExplosion.getToBlow().add(entryCrankPos);
                dummyExplosion.getToBlow().add(outsidePos);
                ExplosionEvent.Detonate detonate = new ExplosionEvent.Detonate(overworld, dummyExplosion, List.of());
                NeoForge.EVENT_BUS.post(detonate);
                helper.assertTrue(!detonate.getAffectedBlocks().contains(entryCrankPos),
                    "Explosion must never destroy protected story blocks");
                helper.assertTrue(detonate.getAffectedBlocks().contains(outsidePos),
                    "Explosion outside story site still behaves normally");

                // 5. Pistons must be canceled when trying to push a protected block.
                BlockPos pistonPos = entryCrankPos.west();
                PistonEvent.Pre pistonPre = new PistonEvent.Pre(
                    overworld, pistonPos, Direction.EAST, PistonEvent.PistonMoveType.EXTEND);
                NeoForge.EVENT_BUS.post(pistonPre);
                helper.assertTrue(pistonPre.isCanceled(),
                    "Piston pushing a protected story fixture must be canceled");

                // 6. Enderman mob griefing must be disabled near protected story sites & enabled outside.
                EnderMan enderman = EntityType.ENDERMAN.create(overworld);
                helper.assertTrue(enderman != null, "Enderman entity created");
                enderman.setPos(entryCrankPos.getX() + 1.0D, entryCrankPos.getY(), entryCrankPos.getZ());
                EntityMobGriefingEvent nearGrief = new EntityMobGriefingEvent(overworld, enderman);
                NeoForge.EVENT_BUS.post(nearGrief);
                helper.assertTrue(!nearGrief.canGrief(),
                    "Enderman griefing near protected story site must be blocked");

                enderman.setPos(outsidePos.getX(), outsidePos.getY(), outsidePos.getZ());
                EntityMobGriefingEvent farGrief = new EntityMobGriefingEvent(overworld, enderman);
                NeoForge.EVENT_BUS.post(farGrief);
                helper.assertTrue(farGrief.canGrief(),
                    "Enderman griefing far outside story sites remains allowed");

                // 7. Chapter 1 station fixtures are also protected from survival breaking.
                Chapter1WorldSites ch1Built = Chapter1Runtime.instance().ensureStationForPlayer(survival.player);
                BlockPos ch1Console = ch1Built.posOf(Chapter1FixtureRole.S3_HOST_VERDICT).orElseThrow();
                BlockEvent.BreakEvent ch1Break = new BlockEvent.BreakEvent(
                    overworld, ch1Console, overworld.getBlockState(ch1Console), survival.player);
                NeoForge.EVENT_BUS.post(ch1Break);
                helper.assertTrue(ch1Break.isCanceled(),
                    "Chapter 1 station fixtures must also be protected from survival breaking");

                // 8. Self-healing: delete S2_WORKBENCH_BOARD -> advancing into Stage 2 rebuilds it automatically!
                overworld.setBlock(benchBoardPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                helper.assertTrue(overworld.getBlockState(benchBoardPos).isAir(),
                    "Precondition: Stage 2 workbench board deleted");
                survival.drainChat();
                PrologueRuntime.instance().onQuestActivated(survival.player, PrologueIds.QUEST_OPEN_VAULT);
                helper.assertTrue(!overworld.getBlockState(benchBoardPos).isAir(),
                    "Self-healing must automatically rebuild missing Stage 2 fixture on stage advance");
                boolean gotRepairNotice = survival.drainChat().stream()
                    .anyMatch(c -> c.toString().contains("story.fireflymc.prologue.site.repaired"));
                helper.assertTrue(gotRepairNotice, "Self-healing should send one short repair notice");
            }
        } finally {
            PrologueRuntime.instance().encounters().clearAll();
            StoryStructureProtection.instance().clearCooldowns();
            prologueSites.clear();
            ch1Sites.clear();
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-prologue-v2-encounter-exits", timeoutTicks = 600)
    public static void stage4EncounterRetreatDeathRespawnDisconnectAndVictoryWalkableExit(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerLevel overworld = server.overworld();
        WorldStoryState world = WorldStoryState.get(server);
        PrologueWorldSites sites = PrologueWorldSites.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());
        Difficulty difficultyBefore = server.getWorldData().getDifficulty();
        boolean spawningBefore = server.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING);

        try {
            sites.clear();
            PrologueRuntime runtime = PrologueRuntime.instance();
            runtime.encounters().clearAll();
            server.setDifficulty(Difficulty.NORMAL, true);
            server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(true, server);
            runPendingTasksAndFlush(server);

            try (
                PlayerSession alpha = new PlayerSession(helper, UUID.randomUUID(), "enc-alpha");
                PlayerSession beta = new PlayerSession(helper, UUID.randomUUID(), "enc-beta")
            ) {
                PrologueWorldSites built = runtime.ensureSitesForPlayer(alpha.player);
                BlockPos stage4Origin = built.stage4Origin().orElseThrow();
                BlockPos deckExpected = stage4Origin.offset(6, 1, 8);

                // Advance both Alpha & Beta to Stage 4 combat ready under Normal.
                advancePlayerToStage4Ready(runtime, built, alpha.player);
                advancePlayerToStage4Ready(runtime, built, beta.player);
                runPendingTasksAndFlush(server);

                // ---- Path 1 & 2: Enter -> verify sealed exit + retreat lever -> damage -> retreat -> re-enter ----
                alpha.drainChat();
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S4_COMBAT_START_BELL);
                runPendingTasksAndFlush(server);

                PrologueEncounterService.ActiveEncounter enc1 =
                    runtime.encounters().activeEncounter(alpha.player.getUUID()).orElseThrow();
                BlockPos slot0Origin = enc1.slotOrigin();
                BlockPos slot0Center = slot0Origin.offset(8, 1, 8);
                ensurePositionEntityLoaded(overworld, slot0Center, alpha.player.getId());
                BlockPos slot0Gate = PrologueSiteBuilder.arenaExitGateCenter(slot0Origin);
                BlockPos slot0Lever = PrologueSiteBuilder.arenaRetreatLeverPos(slot0Origin);

                helper.assertTrue(overworld.getBlockState(slot0Gate).is(Blocks.IRON_BARS),
                    "Arena north exit gate must be sealed with iron bars during active combat");
                helper.assertTrue(overworld.getBlockState(slot0Lever).is(Blocks.LEVER),
                    "Inside-arena retreat lever must be placed on north wall");
                helper.assertTrue(!PrologueSiteBuilder.isWalkablyConnected(
                    overworld, slot0Center, built.posOf(PrologueFixtureRole.S4_COMBAT_CORE_SAFETY).orElseThrow()),
                    "Sealed exit gate must block walking out while boss is alive");

                LivingEntity boss1 = (LivingEntity) overworld.getEntity(enc1.bossEntityId());
                helper.assertTrue(boss1 != null && boss1.isAlive(),
                    "Slot 0 guardian spawned alive (raw=" + boss1
                        + ", alive=" + (boss1 != null && boss1.isAlive())
                        + ", slot0=" + slot0Origin.toShortString()
                        + ", player=" + alpha.player.blockPosition().toShortString()
                        + ", ticking=" + overworld.isPositionEntityTicking(slot0Center)
                        + ", diff=" + overworld.getDifficulty()
                        + ", blockAtSpawn=" + overworld.getBlockState(slot0Center) + ")");
                if (enc1.usedModBoss()) {
                    exposeWroughtnautBack(boss1, alpha.player);
                }
                boss1.hurt(alpha.player.damageSources().playerAttack(alpha.player), 6.0F);
                float hpAfterHit = boss1.getHealth();

                // Click inside-arena retreat lever via real NeoForge RightClickBlock event!
                alpha.player.setPos(slot0Lever.getX() + 0.5D, slot0Lever.getY(), slot0Lever.getZ() + 1.0D);
                BlockHitResult leverHit = new BlockHitResult(
                    Vec3.atCenterOf(slot0Lever), Direction.SOUTH, slot0Lever, false);
                PlayerInteractEvent.RightClickBlock retreatClick = new PlayerInteractEvent.RightClickBlock(
                    alpha.player, net.minecraft.world.InteractionHand.MAIN_HAND, slot0Lever, leverHit);
                NeoForge.EVENT_BUS.post(retreatClick);
                helper.assertTrue(retreatClick.isCanceled(),
                    "Clicking inside-arena retreat lever must be handled by PrologueRuntime");
                helper.assertTrue(runtime.encounters().activeEncounter(alpha.player.getUUID()).isEmpty(),
                    "Retreat must release active encounter slot");
                helper.assertTrue(alpha.player.blockPosition().distManhattan(deckExpected) <= 2,
                    "Retreat must return player to Stage 4 observation deck, got " + alpha.player.blockPosition());
                StoryEncounterCheckpoint afterRetreat =
                    alpha.progress().encounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN).orElseThrow();
                helper.assertValueEqual(afterRetreat.phase(), PrologueEncounterService.PHASE_PAUSED,
                    "Retreat must save paused checkpoint");
                helper.assertTrue(Math.abs(afterRetreat.health() - hpAfterHit) < 0.5D,
                    "Retreat checkpoint must preserve boss HP");

                // Re-enter via bell -> resumes at saved HP!
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S4_COMBAT_START_BELL);
                runPendingTasksAndFlush(server);
                PrologueEncounterService.ActiveEncounter enc2 =
                    runtime.encounters().activeEncounter(alpha.player.getUUID()).orElseThrow();
                LivingEntity boss2 = (LivingEntity) overworld.getEntity(enc2.bossEntityId());
                helper.assertTrue(boss2 != null && Math.abs(boss2.getHealth() - hpAfterHit) < 0.5D,
                    "Re-entering after retreat must resume boss at saved checkpoint HP");

                // ---- Path 3: Player death -> checkpoint saved, no item compensation, respawn to Stage 4 deck ----
                int itemsBeforeDeath = countAllItems(alpha.player);
                NeoForge.EVENT_BUS.post(new LivingDeathEvent(alpha.player, alpha.player.damageSources().generic()));
                helper.assertTrue(runtime.encounters().activeEncounter(alpha.player.getUUID()).isEmpty(),
                    "Player death must discard transient boss and release slot");
                helper.assertValueEqual(countAllItems(alpha.player), itemsBeforeDeath,
                    "Death must grant zero extra compensation items");
                StoryEncounterCheckpoint afterDeath =
                    alpha.progress().encounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN).orElseThrow();
                helper.assertTrue(afterDeath.metadata().getBoolean(PrologueEncounterService.META_PENDING_DECK_RESPAWN),
                    "Death during encounter must mark pending deck respawn");

                // Simulate vanilla respawn at world spawn -> listener repositions cleanly to Stage 4 deck!
                BlockPos worldSpawn = overworld.getSharedSpawnPos();
                alpha.player.setPos(worldSpawn.getX() + 0.5D, worldSpawn.getY(), worldSpawn.getZ() + 0.5D);
                NeoForge.EVENT_BUS.post(new PlayerEvent.PlayerRespawnEvent(alpha.player, false));
                helper.assertTrue(alpha.player.blockPosition().distManhattan(deckExpected) <= 2,
                    "Respawn after encounter death must reposition player to Stage 4 deck, got "
                        + alpha.player.blockPosition());

                // ---- Edge Case: Mid-fight disconnect & reconnect returns player safely to Stage 4 deck ----
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S4_COMBAT_START_BELL);
                runPendingTasksAndFlush(server);
                helper.assertTrue(PrologueSiteBuilder.isInsideArenaSlot(alpha.player.blockPosition(), slot0Origin),
                    "Player is inside arena before simulated disconnect");
                runtime.encounters().onPlayerLoggedOut(alpha.player);
                helper.assertTrue(runtime.encounters().activeEncounter(alpha.player.getUUID()).isEmpty(),
                    "Disconnect must pause encounter and release slot");
                runtime.encounters().onPlayerLoggedIn(alpha.player, built);
                helper.assertTrue(alpha.player.blockPosition().distManhattan(deckExpected) <= 2,
                    "Reconnecting after mid-fight disconnect must return player to Stage 4 deck");

                // ---- Path 4: Victory unlocks walkable exit gate (NO forced teleport) + Multiplayer Slot 1 isolation ----
                interactAt(runtime, built, alpha.player, PrologueFixtureRole.S4_COMBAT_START_BELL);
                interactAt(runtime, built, beta.player, PrologueFixtureRole.S4_COMBAT_START_BELL);
                runPendingTasksAndFlush(server);

                PrologueEncounterService.ActiveEncounter encAlpha =
                    runtime.encounters().activeEncounter(alpha.player.getUUID()).orElseThrow();
                PrologueEncounterService.ActiveEncounter encBeta =
                    runtime.encounters().activeEncounter(beta.player.getUUID()).orElseThrow();
                ensurePositionEntityLoaded(overworld, encAlpha.slotOrigin().offset(8, 1, 8), alpha.player.getId());
                ensurePositionEntityLoaded(overworld, encBeta.slotOrigin().offset(8, 1, 8), beta.player.getId());
                helper.assertTrue(encAlpha.slotIndex() != encBeta.slotIndex(),
                    "Concurrent players must occupy distinct arena slots");
                BlockPos slot1Origin = encBeta.slotOrigin();
                BlockPos slot1Gate = PrologueSiteBuilder.arenaExitGateCenter(slot1Origin);
                helper.assertTrue(overworld.getBlockState(slot1Gate).is(Blocks.IRON_BARS),
                    "Slot 1 gate sealed while Beta fights");

                LivingEntity bossAlpha = (LivingEntity) overworld.getEntity(encAlpha.bossEntityId());
                helper.assertTrue(bossAlpha != null, "Alpha boss exists");
                if (encAlpha.usedModBoss()) {
                    exposeWroughtnautBack(bossAlpha, alpha.player);
                }
                bossAlpha.hurt(alpha.player.damageSources().playerAttack(alpha.player), 1000.0F);
                runPendingTasksAndFlush(server);

                // Alpha stays physically inside arena (zero forced teleport!), Slot 0 gate opens, Slot 1 stays sealed!
                helper.assertTrue(PrologueSiteBuilder.isInsideArenaSlot(alpha.player.blockPosition(), slot0Origin),
                    "Victory must NOT forcibly teleport player out of arena");
                helper.assertTrue(overworld.getBlockState(slot0Gate).isAir(),
                    "Victory must open Slot 0 north exit gate to AIR");
                helper.assertTrue(overworld.getBlockState(slot1Gate).is(Blocks.IRON_BARS),
                    "Alpha's victory must NOT open Beta's sealed Slot 1 gate");

                // Real 3D BFS walkability verification: Arena 0 center -> Stage 4 deck -> Stage 5 radio & Stage 2 mine!
                BlockPos safetyPos = built.posOf(PrologueFixtureRole.S4_COMBAT_CORE_SAFETY).orElseThrow();
                BlockPos radioPos = built.posOf(PrologueFixtureRole.S5_RADIO_CORE_SLOT).orElseThrow();
                BlockPos mineBoard = built.posOf(PrologueFixtureRole.S2_WORKBENCH_BOARD).orElseThrow();
                helper.assertTrue(PrologueSiteBuilder.isWalkablyConnected(overworld, slot0Center, safetyPos),
                    "Unlocked Arena 0 must be 3D-BFS walkable straight back to Stage 4 Core Safety");
                helper.assertTrue(PrologueSiteBuilder.isWalkablyConnected(overworld, slot0Center, radioPos),
                    "Unlocked Arena 0 must be 3D-BFS walkable all the way to Stage 5 surface radio");
                helper.assertTrue(PrologueSiteBuilder.isWalkablyConnected(overworld, slot0Center, mineBoard),
                    "Unlocked Arena 0 must be 3D-BFS walkable back to Stage 2 mineshaft");

                // Beta defeats Slot 1 boss -> Slot 1 west-flank exit corridor is ALSO 3D-BFS walkable to Stage 4!
                LivingEntity bossBeta = (LivingEntity) overworld.getEntity(encBeta.bossEntityId());
                helper.assertTrue(bossBeta != null, "Beta boss exists");
                if (encBeta.usedModBoss()) {
                    exposeWroughtnautBack(bossBeta, beta.player);
                }
                bossBeta.hurt(beta.player.damageSources().playerAttack(beta.player), 1000.0F);
                runPendingTasksAndFlush(server);
                helper.assertTrue(overworld.getBlockState(slot1Gate).isAir(),
                    "Beta victory must open Slot 1 north exit gate");
                helper.assertTrue(PrologueSiteBuilder.isWalkablyConnected(
                    overworld, slot1Origin.offset(8, 1, 8), safetyPos),
                    "Unlocked Arena 1 must be 3D-BFS walkable via west flank corridor back to Stage 4 deck");
            }
        } finally {
            PrologueRuntime.instance().encounters().clearAll();
            releaseForcedTestChunks(server.overworld());
            sites.clear();
            server.setDifficulty(difficultyBefore, true);
            server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(spawningBefore, server);
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    private static void advancePlayerToStage4Ready(
        PrologueRuntime runtime,
        PrologueWorldSites built,
        ServerPlayer player
    ) {
        StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
        for (net.minecraft.resources.ResourceLocation quest : List.of(
            PrologueIds.QUEST_VERIFY_ROUTE,
            PrologueIds.QUEST_OPEN_VAULT,
            PrologueIds.QUEST_SEPARATE_PLAYBACK
        )) {
            if (progress.getQuestState(quest) == QuestState.LOCKED) {
                progress.activate(quest);
            }
            if (progress.getQuestState(quest) == QuestState.ACTIVE) {
                progress.complete(quest);
            }
        }
        if (progress.getQuestState(PrologueIds.QUEST_RECOVER_CORE) == QuestState.LOCKED) {
            progress.activate(PrologueIds.QUEST_RECOVER_CORE);
        }
        interactAt(runtime, built, player, PrologueFixtureRole.S4_COMBAT_OBSERVE);
        interactAt(runtime, built, player, PrologueFixtureRole.S4_COMBAT_RETREAT);
    }

    private static int countAllItems(ServerPlayer player) {
        int total = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            total += player.getInventory().getItem(i).getCount();
        }
        return total;
    }

    private static PrologueContraptionService.InteractionOutcome interactAt(
        PrologueRuntime runtime,
        PrologueWorldSites sites,
        ServerPlayer player,
        PrologueFixtureRole role
    ) {
        BlockPos pos = sites.posOf(role).orElseThrow();
        ServerLevel overworld = player.server.overworld();
        player.teleportTo(overworld, pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D,
            player.getYRot(), player.getXRot());
        ensurePositionEntityLoaded(overworld, pos, player.getId());
        return runtime.interactFixture(player, role);
    }

    private static final java.util.Set<net.minecraft.world.level.ChunkPos> FORCED_TEST_CHUNKS =
        new java.util.HashSet<>();

    private static void ensurePositionEntityLoaded(ServerLevel level, BlockPos pos, int ticketId) {
        if (level.isPositionEntityTicking(pos)) {
            return;
        }
        net.minecraft.world.level.ChunkPos center = new net.minecraft.world.level.ChunkPos(pos);
        if (FORCED_TEST_CHUNKS.add(center)) {
            level.setChunkForced(center.x, center.z, true);
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                level.getChunk(center.x + dx, center.z + dz);
            }
        }
        MinecraftServer server = level.getServer();
        for (int i = 0; i < 16 && !level.isPositionEntityTicking(pos); i++) {
            level.getChunkSource().tick(() -> true, false);
            for (int k = 0; k < 64 && level.getChunkSource().pollTask(); k++) {}
            net.neoforged.neoforge.common.IOUtilities.waitUntilIOWorkerComplete();
            level.tick(() -> true);
            for (int j = 0; j < 16 && server.pollTask(); j++) {}
        }
    }

    private static void releaseForcedTestChunks(ServerLevel level) {
        for (net.minecraft.world.level.ChunkPos chunkPos : FORCED_TEST_CHUNKS) {
            level.setChunkForced(chunkPos.x, chunkPos.z, false);
        }
        FORCED_TEST_CHUNKS.clear();
    }

    private static void assertSymbolicBoardAndSignText(
        GameTestHelper helper,
        ServerLevel overworld,
        PrologueWorldSites sites
    ) {
        for (var entry : sites.allFixtures().entrySet()) {
            BlockPos pos = entry.getValue();
            BlockEntity be = overworld.getBlockEntity(pos);
            if (be instanceof SignBlockEntity sign) {
                for (int i = 0; i < 4; i++) {
                    String line = sign.getFrontText().getMessage(i, false).getString();
                    helper.assertTrue(!containsEnglishSentence(line),
                        "Sign at " + entry.getKey() + " must not contain hardcoded English prose: " + line);
                }
            }
            ItemStack book = ItemStack.EMPTY;
            if (be instanceof net.minecraft.world.Container container && container.getContainerSize() > 0) {
                book = container.getItem(0);
            } else if (be instanceof LecternBlockEntity lectern) {
                book = lectern.getBook();
            }
            if (!book.isEmpty() && book.is(Items.WRITTEN_BOOK)) {
                WrittenBookContent content = book.get(DataComponents.WRITTEN_BOOK_CONTENT);
                if (content != null) {
                    helper.assertTrue(!containsEnglishSentence(content.title().raw()),
                        "Notice board title at " + entry.getKey() + " must not be English prose: "
                            + content.title().raw());
                    for (var page : content.pages()) {
                        String text = page.raw().getString();
                        helper.assertTrue(!containsEnglishSentence(text),
                            "Notice board page at " + entry.getKey() + " must not be English prose: " + text);
                    }
                }
            }
        }
    }

    private static boolean containsEnglishSentence(String text) {
        // Detect any 4+ consecutive ASCII lowercase letters (e.g., "broken", "shaft", "Maintenance").
        return text != null && text.matches("(?s).*[a-z]{4,}.*");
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

        List<Component> drainChat() {
            List<Component> result = new ArrayList<>();
            Object packet;
            while ((packet = channel.readOutbound()) != null) {
                if (packet instanceof ClientboundSystemChatPacket chat) {
                    result.add(chat.content());
                }
            }
            return result;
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
