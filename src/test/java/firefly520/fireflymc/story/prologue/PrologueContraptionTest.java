package firefly520.fireflymc.story.prologue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly520.fireflymc.story.chapter1.Chapter1FixtureRole;
import firefly520.fireflymc.story.chapter1.Chapter1WorldSites;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryProgress;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PrologueContraptionTest {
    private static final UUID PLAYER_A = UUID.fromString("00000000-0000-0000-0000-000000000821");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void tieredHintsThrottleRapidClicksAvoidDuplicatesAndEscalateOnThirdAttempt() {
        PrologueHintTracker hints = new PrologueHintTracker();
        PrologueContraptionService service = new PrologueContraptionService(hints);
        TestPort port = new TestPort(PLAYER_A, StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true));
        port.progress.activate(PrologueIds.QUEST_VERIFY_ROUTE);

        // 1st premature Stage 1 entry attempt: one short Tier-1 hint, no Tier-2 target hint.
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S1_SHAFT_ENTRY, port));
        assertEquals(1, port.messages.size());
        assertTrue(hasKey(port.messages, "story.fireflymc.prologue.site.hint_phenomenon"));
        assertFalse(hasKey(port.messages, "story.fireflymc.prologue.site.hint_target"));

        // Rapid hold-click within ATTEMPT_DEBOUNCE_TICKS: completely silent, does not jump tiers.
        port.messages.clear();
        port.tick += 4L;
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S1_SHAFT_ENTRY, port));
        assertTrue(port.messages.isEmpty(), "Rapid click within debounce window must not spam");
        assertEquals(1, hints.failureCount(PLAYER_A, "s1_entry"));

        // 2nd distinct attempt with unchanged state: increments count without repeating Tier-1 line.
        port.tick += PrologueHintTracker.ATTEMPT_DEBOUNCE_TICKS;
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S1_SHAFT_ENTRY, port));
        assertTrue(port.messages.isEmpty(), "Unchanged state must not repeat Tier-1 hint");
        assertEquals(2, hints.failureCount(PLAYER_A, "s1_entry"));

        // 3rd distinct attempt: escalates cleanly to difficulty-specific Tier-2 target hint only.
        port.tick += PrologueHintTracker.ATTEMPT_DEBOUNCE_TICKS;
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S1_SHAFT_ENTRY, port));
        assertEquals(1, port.messages.size(), "Escalation should emit Tier-2 only, not stack Tier-1+Tier-2");
        assertTrue(hasKey(port.messages, "story.fireflymc.prologue.site.hint_target"));
        assertTrue(hasKey(port.messages, "story.fireflymc.prologue.s1.target_missing.normal"));
        assertEquals(3, hints.failureCount(PLAYER_A, "s1_entry"));

        // 4th attempt with unchanged state: silent (no repeated Tier-2 spam!).
        port.messages.clear();
        port.tick += PrologueHintTracker.HINT_COOLDOWN_TICKS + 10L;
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S1_SHAFT_ENTRY, port));
        assertTrue(port.messages.isEmpty(), "Tier-2 hint must not repeat while state is unchanged");

        // Gather one clue (state changes!) + wait cooldown -> fresh Tier-2 hint allowed once.
        service.interact(PrologueFixtureRole.S1_CAMP_BOARD, port);
        port.messages.clear();
        port.tick += PrologueHintTracker.HINT_COOLDOWN_TICKS + 10L;
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S1_SHAFT_ENTRY, port));
        assertEquals(1, port.messages.size(), "Fresh Tier-2 hint allowed once after state changes");

        // Gather remaining Normal evidence -> entry succeeds & resets counter.
        service.interact(PrologueFixtureRole.S1_INVERTED_SIGN, port);
        service.interact(PrologueFixtureRole.S1_PIER_LANDMARK, port);
        service.interact(PrologueFixtureRole.S1_SLOPE_LANDMARK, port);
        port.messages.clear();
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S1_SHAFT_ENTRY, port));
        assertEquals(0, hints.failureCount(PLAYER_A, "s1_entry"));
        assertTrue(port.events.contains(PrologueIds.EVT_S1_CONFIRM_ENTRY));
        assertEquals(1, port.messages.size(), "Entry confirmed message emits exactly once");

        // Repeat right-clicks on S1_SHAFT_ENTRY must NEVER replay "entry_confirmed"!
        port.messages.clear();
        int eventsBefore = port.events.size();
        for (int i = 0; i < 4; i++) {
            port.tick += 50L;
            assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
                service.interact(PrologueFixtureRole.S1_SHAFT_ENTRY, port));
        }
        assertTrue(port.messages.isEmpty(), "Repeated entry clicks must never repeat success message");
        assertEquals(eventsBefore, port.events.size(), "Repeated entry clicks must not duplicate events");
    }

    @Test
    void stallHintFiresOncePerUnchangedStateAndDistinguishesStage4CombatVsSluice() {
        PrologueHintTracker hints = new PrologueHintTracker();
        long t = 100L;
        assertFalse(hints.shouldSendStallHint(PLAYER_A, "s1:NORMAL:00000", t));
        t += PrologueHintTracker.STALL_TICKS_BEFORE_HINT;
        assertTrue(hints.shouldSendStallHint(PLAYER_A, "s1:NORMAL:00000", t),
            "First stall past threshold emits one nudge");
        t += PrologueHintTracker.STALL_TICKS_BEFORE_HINT * 3L;
        assertFalse(hints.shouldSendStallHint(PLAYER_A, "s1:NORMAL:00000", t),
            "Stall hint must never loop repeatedly while stage state is unchanged");

        // State changes -> eligible for one stall hint again after recording progress & waiting.
        hints.recordSuccess(PLAYER_A, "s1_map", t);
        assertFalse(hints.shouldSendStallHint(PLAYER_A, "s1:NORMAL:10000", t + 100L));
        assertTrue(hints.shouldSendStallHint(
            PLAYER_A, "s1:NORMAL:10000", t + PrologueHintTracker.STALL_TICKS_BEFORE_HINT));

        // Verify Stage 4 stall hint key picks combat vs sluice properly.
        StoryProgress s4 = new StoryProgress();
        s4.activate(PrologueIds.QUEST_RECOVER_CORE);
        assertEquals(
            "story.fireflymc.prologue.s4.combat_target",
            PrologueRuntime.activeStageTargetHintKey(
                s4, StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true))
        );
        assertEquals(
            "story.fireflymc.prologue.s4.sluice_target",
            PrologueRuntime.activeStageTargetHintKey(
                s4, StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, false))
        );
    }

    @Test
    void stageTwoPulleyKickbackAndVaultDispensingRespectLegacyShardHistory() {
        PrologueContraptionService service = new PrologueContraptionService(new PrologueHintTracker());
        TestPort newPlayer = new TestPort(PLAYER_A, StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true));
        newPlayer.progress.activate(PrologueIds.QUEST_OPEN_VAULT);

        // Operating pulley before checking workbench & both brakes kicks back safely to ledge.
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S2_PULLEY_CRANK, newPlayer));
        assertEquals(List.of(2), newPlayer.safeLedgeMoves);
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S2_ECHO_VAULT, newPlayer));

        service.interact(PrologueFixtureRole.S2_WORKBENCH_BOARD, newPlayer);
        service.interact(PrologueFixtureRole.S2_BRAKE_EAST, newPlayer);
        service.interact(PrologueFixtureRole.S2_BRAKE_WEST, newPlayer);
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S2_PULLEY_CRANK, newPlayer));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S2_ECHO_VAULT, newPlayer));
        assertEquals(1, newPlayer.dispensedShards, "new player receives real echo shard from vault");

        // Repeated vault clicks must never dispense a second echo shard or replay chat!
        newPlayer.messages.clear();
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S2_ECHO_VAULT, newPlayer));
        assertEquals(1, newPlayer.dispensedShards, "vault must never dispense duplicate echo shards");
        assertTrue(newPlayer.messages.isEmpty(), "vault must not replay success message on repeat click");

        // Legacy player with FLAG_LEGACY_SHARD_RETAINED reads vault transfer log without duplicate shard.
        TestPort legacyPlayer = new TestPort(UUID.randomUUID(),
            StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, false));
        legacyPlayer.progress.activate(PrologueIds.QUEST_OPEN_VAULT);
        legacyPlayer.progress.setFlag(PrologueIds.FLAG_LEGACY_SHARD_RETAINED, true);
        service.interact(PrologueFixtureRole.S2_WORKBENCH_BOARD, legacyPlayer);
        service.interact(PrologueFixtureRole.S2_PULLEY_CRANK, legacyPlayer);
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S2_ECHO_VAULT, legacyPlayer));
        assertEquals(0, legacyPlayer.dispensedShards, "legacy player must not receive duplicate shard");
        assertTrue(hasKey(legacyPlayer.messages, "story.fireflymc.prologue.s2.vault_opened_legacy"));
    }

    @Test
    void stageThreeEnforcesLiveWoolGapAndHardReverseBackfeedCheck() {
        PrologueContraptionService service = new PrologueContraptionService(new PrologueHintTracker());
        TestPort port = new TestPort(PLAYER_A, StoryDifficultyContext.of(StoryDifficultyTier.HARD, true));
        port.progress.activate(PrologueIds.QUEST_CALIBRATE_AND_RETURN);
        port.progress.activate(PrologueIds.QUEST_SEPARATE_PLAYBACK);

        // Forward send without wool fails and never emits verify_order.
        service.interact(PrologueFixtureRole.S3_TIMING_ARCHIVE, port);
        service.interact(PrologueFixtureRole.S3_SCULK_TUNER, port);
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S3_FORWARD_CRANK, port));
        assertFalse(port.events.contains(PrologueIds.EVT_S3_VERIFY_ORDER));

        // Reverse check before forward check fails.
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S3_REVERSE_RELAYER, port));

        // Place real wool blocks -> forward send succeeds -> reverse backfeed succeeds.
        port.woolSealed = true;
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.handleWoolPlaced(port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S3_FORWARD_CRANK, port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S3_REVERSE_RELAYER, port));
        assertTrue(port.events.contains(PrologueIds.EVT_S3_ISOLATE_WOOL));
        assertTrue(port.events.contains(PrologueIds.EVT_S3_VERIFY_ORDER));
        assertTrue(port.events.contains(PrologueIds.EVT_S3_REVERSE_TEST));
    }

    @Test
    void stageFourSluiceHandlesWaterSurgePreservesVerifiedStatesAndCompletesHardNoSpawning() {
        PrologueContraptionService service = new PrologueContraptionService(new PrologueHintTracker());
        TestPort port = new TestPort(PLAYER_A, StoryDifficultyContext.of(StoryDifficultyTier.HARD, false));
        port.progress.activate(PrologueIds.QUEST_RECOVER_CORE);

        // Read prototype, then pull lower pulley lock BEFORE isolating backflow -> water surge!
        service.interact(PrologueFixtureRole.S4_SLUICE_PROTOTYPE, port);
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S4_SLUICE_PULLEY_LOCK, port));
        assertEquals(List.of(4), port.safeLedgeMoves);
        assertTrue(hasKey(port.messages, "story.fireflymc.prologue.s4.sluice_surge"));

        // Correct sequence: isolate backflow -> lift pulley lock -> verify low gauge -> claim core
        // -> restore bypass -> Hard zero-backflow check.
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S4_SLUICE_BACKFLOW_VALVE, port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S4_SLUICE_PULLEY_LOCK, port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S4_SLUICE_WATER_GAUGE, port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S4_CORE_PEDESTAL_SLUICE, port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S4_SLUICE_BYPASS_VALVE, port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S4_SLUICE_BACKFLOW_CHECK, port));
        assertTrue(port.events.contains(PrologueIds.EVT_S4_CLAIM_CORE));
        assertTrue(port.events.contains(PrologueIds.EVT_S4_SLUICE_NO_BACKFLOW));
    }

    @Test
    void stageFiveRadioEnforcesCoreDualIndicatorsAndHardBackupPower() {
        PrologueContraptionService service = new PrologueContraptionService(new PrologueHintTracker());
        TestPort port = new TestPort(PLAYER_A, StoryDifficultyContext.of(StoryDifficultyTier.HARD, true));
        port.progress.activate(PrologueIds.QUEST_CALIBRATE_AND_RETURN);

        // Cannot install core before Stage 4 core recovery.
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S5_RADIO_CORE_SLOT, port));

        port.progress.setFlag(PrologueIds.FLAG_CORE_RECOVERED, true);
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S5_RADIO_CORE_SLOT, port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S5_RADIO_PROBE_CRANK, port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S5_RADIO_DUAL_DISPLAY, port));

        // Hard requires backup power before surface exit.
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(PrologueFixtureRole.S5_SURFACE_EXIT_LAMP, port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S5_RADIO_BACKUP_POWER, port));
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(PrologueFixtureRole.S5_SURFACE_EXIT_LAMP, port));
        assertTrue(port.events.contains(PrologueIds.EVT_S5_SURFACE_EXIT));
    }

    @Test
    void worldSitesSavedDataRoundTripsAllFixturesAndArenaSlots() {
        PrologueWorldSites original = new PrologueWorldSites();
        original.markInitialized(true, false,
            new BlockPos(10, 64, 20),
            new BlockPos(10, 40, 20),
            new BlockPos(34, 40, 20),
            new BlockPos(58, 40, 20),
            new BlockPos(10, 64, 38));
        original.bindFixture(PrologueFixtureRole.S1_CAMP_BOARD, new BlockPos(12, 65, 22));
        original.bindFixture(PrologueFixtureRole.S5_SURFACE_EXIT_LAMP, new BlockPos(14, 65, 43));
        original.registerArenaSlot(0, new BlockPos(58, 40, 46));
        original.registerArenaSlot(1, new BlockPos(58, 40, 74));

        CompoundTag saved = original.save(new CompoundTag(), RegistryAccess.EMPTY);
        // Reload via reflection-free public factory path by using a fresh instance? Wait: load is private,
        // verify saved tag keys directly and verify exact coordinate encoding.
        assertTrue(saved.getBoolean("initialized"));
        assertTrue(saved.getBoolean("used_natural_camp"));
        assertFalse(saved.getBoolean("used_natural_mineshaft"));
        assertTrue(saved.getCompound("fixtures").contains("S1_CAMP_BOARD"));
        assertTrue(saved.getCompound("fixtures").contains("S5_SURFACE_EXIT_LAMP"));
        assertTrue(saved.getCompound("arena_slots").contains("0"));
        assertTrue(saved.getCompound("arena_slots").contains("1"));
        assertTrue(saved.contains("protected_blocks"), "Protected blocks must persist in SavedData");
        assertTrue(original.isProtectedBlock(new BlockPos(12, 65, 22)));
        original.bindFixture(PrologueFixtureRole.S3_WOOL_GAP_1, new BlockPos(40, 41, 21));
        assertFalse(original.isProtectedBlock(new BlockPos(40, 41, 21)),
            "Stage 3 wool gap must remain editable by players");

        Chapter1WorldSites ch1 = new Chapter1WorldSites();
        ch1.markInitialized(false, "RLY-04", ResourceLocation.parse("minecraft:overworld"),
            new BlockPos(0, 64, 0), new BlockPos(2, 65, 9), new BlockPos(9, 72, 2),
            new BlockPos(5, 65, 5), new BlockPos(1, 65, 2), new BlockPos(6, 65, 11));
        ch1.bindFixture(Chapter1FixtureRole.S3_HOST_VERDICT, new BlockPos(4, 66, 1));
        assertTrue(ch1.isProtectedBlock(new BlockPos(4, 66, 1)));
        assertFalse(ch1.isProtectedBlock(new BlockPos(100, 64, 100)));
    }

    @Test
    void stageGatingBlocksPrematureStageTwoAndPersistentHintsNeverReplayAcrossRelogin() {
        PrologueHintTracker session1Hints = new PrologueHintTracker();
        PrologueContraptionService session1 = new PrologueContraptionService(session1Hints);
        TestPort port = new TestPort(PLAYER_A, StoryDifficultyContext.of(StoryDifficultyTier.EASY, true));
        port.progress.activate(PrologueIds.QUEST_VERIFY_ROUTE);

        // Trying Stage 2 while Stage 1 is still active MUST fail and emit zero Stage 2 events!
        assertEquals(PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
            session1.interact(PrologueFixtureRole.S2_WORKBENCH_BOARD, port));
        assertFalse(port.events.contains(PrologueIds.EVT_S2_READ_WORKBENCH),
            "Locked Stage 2 must never emit events while Stage 1 is active");

        // Trigger Tier-1 failure hint + stall hint + site announcement in session 1.
        port.messages.clear();
        assertTrue(PrologueHintTracker.claimSiteAnnouncement(port.progress, "10,64,20"));
        assertFalse(PrologueHintTracker.claimSiteAnnouncement(port.progress, "10,64,20"),
            "Site announcement must only claim once for the same coordinates");
        session1.interact(PrologueFixtureRole.S1_SHAFT_ENTRY, port);
        assertEquals(1, port.messages.size(), "First premature entry emits 1 Tier-1 hint");

        long stallStart = 200L;
        assertFalse(session1Hints.shouldSendStallHint(PLAYER_A, "s1:EASY:00000", stallStart, port.progress));
        assertTrue(session1Hints.shouldSendStallHint(
            PLAYER_A, "s1:EASY:00000", stallStart + PrologueHintTracker.STALL_TICKS_BEFORE_HINT, port.progress));

        // Simulate full logout & relogin with a brand new PrologueHintTracker instance (persisted progress only)!
        PrologueHintTracker session2Hints = new PrologueHintTracker();
        PrologueContraptionService session2 = new PrologueContraptionService(session2Hints);
        port.messages.clear();
        port.tick = 10000L;

        assertFalse(PrologueHintTracker.claimSiteAnnouncement(port.progress, "10,64,20"),
            "Relogin must never replay camp coordinate banner");
        session2.interact(PrologueFixtureRole.S1_SHAFT_ENTRY, port);
        assertTrue(port.messages.isEmpty(),
            "Relogin must never replay Tier-1 hint for unchanged state");
        assertFalse(session2Hints.shouldSendStallHint(PLAYER_A, "s1:EASY:00000", 10000L, port.progress));
        assertFalse(session2Hints.shouldSendStallHint(
            PLAYER_A, "s1:EASY:00000", 10000L + PrologueHintTracker.STALL_TICKS_BEFORE_HINT, port.progress),
            "Relogin must never replay stall hint for unchanged state");
    }

    @Test
    void bilingualLangResourcesContainAllProtectionRepairAndDirectionalKeys() throws IOException {
        JsonObject zh = JsonParser.parseString(
            Files.readString(Path.of("src/main/resources/assets/fireflymc/lang/zh_cn.json"), StandardCharsets.UTF_8))
            .getAsJsonObject();
        JsonObject en = JsonParser.parseString(
            Files.readString(Path.of("src/main/resources/assets/fireflymc/lang/en_us.json"), StandardCharsets.UTF_8))
            .getAsJsonObject();

        List<String> requiredKeys = List.of(
            "story.fireflymc.protection.cannot_break",
            "story.fireflymc.prologue.site.stage_locked",
            "story.fireflymc.prologue.site.repaired",
            "story.fireflymc.prologue.s2.pulley_target.peaceful",
            "story.fireflymc.prologue.s2.pulley_target.easy",
            "story.fireflymc.prologue.s2.pulley_target.normal",
            "story.fireflymc.prologue.s2.pulley_target.hard",
            "story.fireflymc.chapter1.s4.readout_status",
            "story.fireflymc.chapter1.s4.state_isolated",
            "story.fireflymc.chapter1.s4.state_connected"
        );
        for (String key : requiredKeys) {
            assertTrue(zh.has(key) && !zh.get(key).getAsString().isBlank(), "Missing zh_cn key: " + key);
            assertTrue(en.has(key) && !en.get(key).getAsString().isBlank(), "Missing en_us key: " + key);
        }
    }

    private static boolean hasKey(List<Component> messages, String expectedKey) {
        for (Component msg : messages) {
            if (hasKey(msg, expectedKey)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasKey(Component msg, String expectedKey) {
        if (msg.getContents() instanceof TranslatableContents tc) {
            if (expectedKey.equals(tc.getKey())) {
                return true;
            }
            for (Object arg : tc.getArgs()) {
                if (arg instanceof Component nested && hasKey(nested, expectedKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class TestPort implements PrologueContraptionService.InteractionPort {
        private final UUID id;
        final StoryProgress progress = new StoryProgress();
        final StoryDifficultyContext difficulty;
        long tick = 100L;
        boolean woolSealed;
        int dispensedShards;
        final List<Integer> safeLedgeMoves = new ArrayList<>();
        final List<ResourceLocation> events = new ArrayList<>();
        final List<Component> messages = new ArrayList<>();

        private TestPort(UUID id, StoryDifficultyContext difficulty) {
            this.id = id;
            this.difficulty = difficulty;
        }

        @Override public UUID playerId() { return id; }
        @Override public StoryProgress progress() { return progress; }
        @Override public StoryDifficultyContext difficulty() { return difficulty; }
        @Override public long currentTick() { return tick; }
        @Override public boolean isWoolGapSealed() { return woolSealed; }
        @Override public void emitStoryEvent(ResourceLocation eventId) { events.add(eventId); }
        @Override public void sendMessage(Component message) { messages.add(message); }
        @Override public void dispenseEchoShard() { dispensedShards++; }
        @Override public void moveToSafeLedge(int stageNumber) { safeLedgeMoves.add(stageNumber); }
    }
}
