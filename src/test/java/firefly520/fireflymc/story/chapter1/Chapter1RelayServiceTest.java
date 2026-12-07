package firefly520.fireflymc.story.chapter1;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.prologue.PrologueIds;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class Chapter1RelayServiceTest {
    private static final UUID ALPHA = UUID.fromString("00000000-0000-0000-0000-000000000921");
    private static final UUID BETA = UUID.fromString("00000000-0000-0000-0000-000000000922");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void stage3FalseLoopbackPhysicsDistinguishesLowEchoFromHighExternalAndRequiresEvidence() {
        Chapter1RelayService service = new Chapter1RelayService();
        StoryProgress progress = progressAtStage(Chapter1Ids.QUEST_FIND_FALSE_LOOP);
        MockRelayPort port = new MockRelayPort(ALPHA, "alpha", progress, StoryDifficultyTier.HARD);

        // Premature verdict without field contrasts must fail.
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(Chapter1FixtureRole.S3_HOST_VERDICT, port)
        );

        // Low terminal: pulse closed -> open remote -> change crank -> display STILL echoes new notch!
        service.interact(Chapter1FixtureRole.S3_LOW_CRANK, port);
        assertEquals(5, port.lastLowDisplay);
        assertTrue(port.lastLowBulb);
        service.interact(Chapter1FixtureRole.S3_LOW_REMOTE_SWITCH, port);
        assertTrue(port.lastLowRemoteOpen);
        assertEquals(5, port.lastLowDisplay, "Low loopback keeps echoing even with remote open");
        service.interact(Chapter1FixtureRole.S3_LOW_CRANK, port);
        assertEquals(9, port.lastLowDisplay, "Low loopback echoes changed crank value under voltage loss");
        assertTrue(port.events.contains(Chapter1Ids.EVT_S3_LOW_LOOPBACK_PROOF));

        // High terminal: pulse closed -> open remote -> display drops to 0 while bulb stays LIT!
        service.interact(Chapter1FixtureRole.S3_HIGH_CRANK, port);
        assertEquals(6, port.lastHighDisplay);
        assertTrue(port.lastHighBulb);
        service.interact(Chapter1FixtureRole.S3_HIGH_REMOTE_SWITCH, port);
        assertTrue(port.lastHighRemoteOpen);
        assertEquals(0, port.lastHighDisplay, "High external display drops to 0 when remote cut");
        assertTrue(port.lastHighBulb, "Copper bulb retains prior pulse memory");
        service.interact(Chapter1FixtureRole.S3_HIGH_CRANK, port);
        assertEquals(0, port.lastHighDisplay, "Changing crank with remote cut still reads 0 on true external");
        assertTrue(port.events.contains(Chapter1Ids.EVT_S3_HIGH_EXTERNAL_PROOF));

        // Hard requires reverse relayer probe before verdict passes.
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(Chapter1FixtureRole.S3_HOST_VERDICT, port)
        );
        service.interact(Chapter1FixtureRole.S3_REVERSE_RELAYER, port);
        assertTrue(port.events.contains(Chapter1Ids.EVT_S3_REVERSE_RELAY_PROOF));

        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(Chapter1FixtureRole.S3_HOST_VERDICT, port)
        );
        assertTrue(port.events.contains(Chapter1Ids.EVT_S3_SUBMIT_VERDICT));
    }

    @Test
    void stage4ProtectionTripsResetLosslesslyEnforcesDualNotchAndOutageRecoveryAndSendsIdempotently() {
        Chapter1RelayService service = new Chapter1RelayService();
        StoryProgress progress = progressAtStage(Chapter1Ids.QUEST_RESTORE_AND_SEND);
        MockRelayPort port = new MockRelayPort(ALPHA, "alpha", progress, StoryDifficultyTier.HARD);

        // 1. Powering sole bus without isolating bypass trips BACKFEED!
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(Chapter1FixtureRole.S4_POWER_BUS_SWITCH, port)
        );
        assertTrue(port.lastHostFaultVoltageLoss);
        // While fault-latched, bypass switch is blocked until reset.
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(Chapter1FixtureRole.S4_BYPASS_ISOLATOR, port)
        );
        service.interact(Chapter1FixtureRole.S4_PROTECTION_RESET, port);

        // 2. Isolate bypass, try cranking before bus/cog -> trips VOLTAGE_LOSS!
        service.interact(Chapter1FixtureRole.S4_BYPASS_ISOLATOR, port);
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(Chapter1FixtureRole.S4_CALIBRATION_CRANK, port)
        );
        service.interact(Chapter1FixtureRole.S4_PROTECTION_RESET, port);

        // 3. Assign sole bus + couple vertical cog shaft -> calibrate notch 1 -> notch 2 -> Hard outage recovery!
        service.interact(Chapter1FixtureRole.S4_POWER_BUS_SWITCH, port);
        service.interact(Chapter1FixtureRole.S4_COG_COUPLER, port);
        assertTrue(port.events.contains(Chapter1Ids.EVT_S4_ISOLATE_AND_BUS));

        service.interact(Chapter1FixtureRole.S4_CALIBRATION_CRANK, port);
        assertTrue(port.events.contains(Chapter1Ids.EVT_S4_PRIMARY_CALIBRATE));
        // Formal send still blocked on Normal/Hard until second notch!
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(Chapter1FixtureRole.S4_FORMAL_SEND_BUTTON, port)
        );

        service.interact(Chapter1FixtureRole.S4_CALIBRATION_CRANK, port);
        assertTrue(port.events.contains(Chapter1Ids.EVT_S4_SECOND_NOTCH_VERIFY));
        // Still blocked on Hard until simulated power-cut recovery!
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(Chapter1FixtureRole.S4_FORMAL_SEND_BUTTON, port)
        );

        service.interact(Chapter1FixtureRole.S4_OUTAGE_BREAKER, port);
        service.interact(Chapter1FixtureRole.S4_POWER_BUS_SWITCH, port);
        service.interact(Chapter1FixtureRole.S4_CALIBRATION_CRANK, port);
        assertTrue(port.events.contains(Chapter1Ids.EVT_S4_OUTAGE_RECOVERY_VERIFY));

        // 4. Formal send succeeds and is strictly idempotent (same sequence number on repeat clicks)!
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(Chapter1FixtureRole.S4_FORMAL_SEND_BUTTON, port)
        );
        String firstSeq = Chapter1RelayService.formalSendSequence(progress).orElseThrow();
        service.interact(Chapter1FixtureRole.S4_FORMAL_SEND_BUTTON, port);
        String secondSeq = Chapter1RelayService.formalSendSequence(progress).orElseThrow();
        assertEquals(firstSeq, secondSeq, "Repeated formal send clicks must keep identical sequence");
    }

    @Test
    void stage5RejectsSpeakerAndStaleCacheWithoutLosingFormalSendAndEnforcesHardReadonlyRecheck() {
        Chapter1RelayService service = new Chapter1RelayService();
        StoryProgress progress = progressAtStage(Chapter1Ids.QUEST_RESTORE_AND_SEND);
        MockRelayPort port = new MockRelayPort(ALPHA, "alpha", progress, StoryDifficultyTier.PEACEFUL);

        // Complete Stage 4 quickly on Peaceful to obtain a real formal send
        service.interact(Chapter1FixtureRole.S4_BYPASS_ISOLATOR, port);
        service.interact(Chapter1FixtureRole.S4_POWER_BUS_SWITCH, port);
        service.interact(Chapter1FixtureRole.S4_COG_COUPLER, port);
        service.interact(Chapter1FixtureRole.S4_CALIBRATION_CRANK, port);
        service.interact(Chapter1FixtureRole.S4_FORMAL_SEND_BUTTON, port);
        String savedSeq = Chapter1RelayService.formalSendSequence(progress).orElseThrow();

        progress.activate(Chapter1Ids.QUEST_VERIFY_RECEIPT);
        port.tier = StoryDifficultyTier.HARD;
        port.events.clear();

        // Speaker plays anonymous status pulse and NEVER emits receipt claim!
        service.interact(Chapter1FixtureRole.S5_SPEAKER, port);
        assertEquals(1, port.speakerPulses);
        assertTrue(port.events.isEmpty(), "Speaker must never substitute for formal receipt");

        // Clicking stale cache rejects safely and NEVER wipes formal send or sequence!
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(Chapter1FixtureRole.S5_STALE_CACHE_BUTTON, port)
        );
        assertTrue(Chapter1RelayService.isFormalSent(progress));
        assertEquals(savedSeq, Chapter1RelayService.formalSendSequence(progress).orElseThrow());

        // Claiming receipt on Hard before read-only re-check is blocked.
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_FAILED_TRY,
            service.interact(Chapter1FixtureRole.S5_RECEIPT_CONSOLE, port)
        );

        // Hard read-only re-check under bypass isolation -> inspect -> claim!
        service.interact(Chapter1FixtureRole.S5_READONLY_RECHECK, port);
        assertTrue(port.events.contains(Chapter1Ids.EVT_S5_READONLY_RECHECK));
        service.interact(Chapter1FixtureRole.S5_RECEIPT_CONSOLE, port); // inspect
        service.interact(Chapter1FixtureRole.S5_RECEIPT_CONSOLE, port); // claim
        assertTrue(port.events.contains(Chapter1Ids.EVT_S5_CLAIM_RECEIPT));
        assertTrue(Chapter1RelayService.isReceiptClaimed(progress));
    }

    @Test
    void shortTermBenchLeaseIsolatesConcurrentOperatorsAndReleasesCleanly() {
        Chapter1RelayService service = new Chapter1RelayService();
        StoryProgress progA = progressAtStage(Chapter1Ids.QUEST_FIND_FALSE_LOOP);
        StoryProgress progB = progressAtStage(Chapter1Ids.QUEST_FIND_FALSE_LOOP);
        MockRelayPort portA = new MockRelayPort(ALPHA, "alpha", progA, StoryDifficultyTier.NORMAL);
        MockRelayPort portB = new MockRelayPort(BETA, "beta", progB, StoryDifficultyTier.NORMAL);

        portA.tick = 100L;
        portB.tick = 120L;
        service.interact(Chapter1FixtureRole.S3_LOW_CRANK, portA);

        // Beta attempts same Low Terminal bench while Alpha holds lease -> HANDLED_BUSY!
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_BUSY,
            service.interact(Chapter1FixtureRole.S3_LOW_CRANK, portB)
        );

        // After Alpha logs out (or lease expires), Beta acquires cleanly without losing own state.
        service.releaseAllLeases(ALPHA);
        assertEquals(
            Chapter1RelayService.InteractionOutcome.HANDLED_PROGRESS,
            service.interact(Chapter1FixtureRole.S3_LOW_CRANK, portB)
        );
    }

    @Test
    void stage3SuppressesRoutineToggleSpamAndEmitsConclusionsStrictlyOnce() {
        Chapter1RelayService service = new Chapter1RelayService();
        StoryProgress progress = progressAtStage(Chapter1Ids.QUEST_FIND_FALSE_LOOP);
        MockRelayPort port = new MockRelayPort(ALPHA, "alpha", progress, StoryDifficultyTier.NORMAL);

        // Routine closed crank + switch toggles + display/bulb/illuminator inspects produce ZERO chat lines.
        service.interact(Chapter1FixtureRole.S3_LOW_CRANK, port);
        service.interact(Chapter1FixtureRole.S3_LOW_REMOTE_SWITCH, port);
        service.interact(Chapter1FixtureRole.S3_LOW_DISPLAY, port);
        service.interact(Chapter1FixtureRole.S3_LOW_ILLUMINATOR, port);
        service.interact(Chapter1FixtureRole.S3_LOW_BULB, port);
        assertTrue(port.messages.isEmpty(),
            "Routine Stage 3 lever toggles and inspects must not spam chat: " + port.messages);

        // Proving low loopback emits exactly ONE conclusion message; repeating never duplicates it.
        service.interact(Chapter1FixtureRole.S3_LOW_CRANK, port);
        assertEquals(1, port.messages.size(), "Low loopback conclusion must emit once");
        service.interact(Chapter1FixtureRole.S3_LOW_CRANK, port);
        assertEquals(1, port.messages.size(), "Repeating low crank must not duplicate conclusion");

        // Same for High terminal: routine closed crank + switch + inspect silent; conclusion strictly once.
        port.messages.clear();
        service.interact(Chapter1FixtureRole.S3_HIGH_CRANK, port);
        service.interact(Chapter1FixtureRole.S3_HIGH_REMOTE_SWITCH, port);
        service.interact(Chapter1FixtureRole.S3_HIGH_DISPLAY, port);
        assertTrue(port.messages.isEmpty(), "Routine High terminal actions must be silent in chat");
        service.interact(Chapter1FixtureRole.S3_HIGH_CRANK, port);
        assertEquals(1, port.messages.size(), "High external conclusion must emit once");
        service.interact(Chapter1FixtureRole.S3_HIGH_CRANK, port);
        assertEquals(1, port.messages.size(), "Repeating high crank must not duplicate conclusion");
        assertTrue(Chapter1RelayService.isStage3ReadyToSubmit(progress, StoryDifficultyTier.NORMAL));
    }

    @Test
    void chapter1LangCopyHasNoBracketTagsNoDashesAndMatchesZhAndEnPlaceholders() throws Exception {
        JsonObject zh = loadLang("assets/fireflymc/lang/zh_cn.json");
        JsonObject en = loadLang("assets/fireflymc/lang/en_us.json");

        Set<String> zhKeys = new TreeSet<>();
        Set<String> enKeys = new TreeSet<>();
        for (String key : zh.keySet()) {
            if (key.startsWith("story.fireflymc.chapter1.") || key.startsWith("story.fireflymc.title.chapter1.")) {
                zhKeys.add(key);
            }
        }
        for (String key : en.keySet()) {
            if (key.startsWith("story.fireflymc.chapter1.") || key.startsWith("story.fireflymc.title.chapter1.")) {
                enKeys.add(key);
            }
        }
        assertEquals(zhKeys, enKeys, "zh_cn and en_us must define identical Chapter 1 keys");

        for (String key : zhKeys) {
            String zhVal = zh.get(key).getAsString();
            String enVal = en.get(key).getAsString();
            assertFalse(zhVal.contains("[") || zhVal.contains("]"), "zh_cn must not have bracket tags in " + key + ": " + zhVal);
            assertFalse(enVal.contains("[") || enVal.contains("]"), "en_us must not have bracket tags in " + key + ": " + enVal);
            assertFalse(zhVal.contains("—") || zhVal.contains("--"), "zh_cn must not have dashes in " + key + ": " + zhVal);
            assertFalse(enVal.contains("—") || enVal.contains("--"), "en_us must not have dashes in " + key + ": " + enVal);
            assertEquals(countPlaceholders(zhVal), countPlaceholders(enVal),
                "Placeholder %s count mismatch for " + key);
        }
    }

    private static JsonObject loadLang(String resourcePath) throws Exception {
        try (var stream = Chapter1RelayServiceTest.class.getClassLoader().getResourceAsStream(resourcePath)) {
            assertNotNull(stream, "Missing lang resource: " + resourcePath);
            JsonElement parsed = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            return parsed.getAsJsonObject();
        }
    }

    private static int countPlaceholders(String value) {
        int count = 0;
        int idx = 0;
        while ((idx = value.indexOf("%s", idx)) >= 0) {
            count++;
            idx += 2;
        }
        return count;
    }

    private static StoryProgress progressAtStage(ResourceLocation quest) {
        StoryProgress p = new StoryProgress();
        p.activate(PrologueIds.QUEST_EMBERS_END);
        p.complete(PrologueIds.QUEST_EMBERS_END);
        for (ResourceLocation q : Chapter1Ids.ALL_QUESTS) {
            p.activate(q);
            if (q.equals(quest)) {
                break;
            }
            p.complete(q);
        }
        return p;
    }

    private static final class MockRelayPort implements Chapter1RelayService.RelayPort {
        private final UUID id;
        private final String name;
        private final StoryProgress progress;
        StoryDifficultyTier tier;
        long tick = 100L;
        final List<ResourceLocation> events = new ArrayList<>();
        final List<Component> messages = new ArrayList<>();
        int lastLowDisplay;
        boolean lastLowRemoteOpen;
        boolean lastLowBulb;
        int lastHighDisplay;
        boolean lastHighRemoteOpen;
        boolean lastHighBulb;
        boolean lastHostFaultVoltageLoss;
        int speakerPulses;

        private MockRelayPort(UUID id, String name, StoryProgress progress, StoryDifficultyTier tier) {
            this.id = id;
            this.name = name;
            this.progress = progress;
            this.tier = tier;
        }

        @Override public UUID playerId() { return id; }
        @Override public String playerName() { return name; }
        @Override public StoryProgress progress() { return progress; }
        @Override public StoryDifficultyContext difficulty() { return StoryDifficultyContext.of(tier, true); }
        @Override public long currentTick() { return tick; }
        @Override public String stationCode() { return Chapter1WorldSites.DEFAULT_STATION_CODE; }
        @Override public void emitStoryEvent(ResourceLocation eventId) { events.add(eventId); }
        @Override public void sendMessage(Component message) { messages.add(message); }

        @Override
        public void updateLowTerminalVisuals(int crankPower, boolean remoteOpen, int displayValue, boolean bulbLit) {
            lastLowRemoteOpen = remoteOpen;
            lastLowDisplay = displayValue;
            lastLowBulb = bulbLit;
        }

        @Override
        public void updateHighTerminalVisuals(int crankPower, boolean remoteOpen, int displayValue, boolean bulbLit) {
            lastHighRemoteOpen = remoteOpen;
            lastHighDisplay = displayValue;
            lastHighBulb = bulbLit;
        }

        @Override
        public void updateHostConsoleVisuals(
            boolean bypassIsolated, int busTarget, boolean cogCoupled, boolean faultVoltageLoss,
            int mainlineDisplay, int bypassDisplay, boolean formalSent
        ) {
            lastHostFaultVoltageLoss = faultVoltageLoss;
        }

        @Override
        public void emitSpeakerPulse(Component statusText) {
            speakerPulses++;
        }
    }
}
