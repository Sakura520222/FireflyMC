package firefly520.fireflymc.story.chapter1;

import static org.junit.jupiter.api.Assertions.*;

import firefly520.fireflymc.story.chapter1.network.Chapter1DialogueOpenPayload;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.prologue.PrologueIds;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class Chapter1DialogueServiceTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000911");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void stage2SupportsDeferReturnTopicBranchingAndRecordsPlayerChoice() {
        Chapter1DialogueService service = new Chapter1DialogueService();
        StoryProgress progress = eligibleProgress();
        progress.activate(Chapter1Ids.QUEST_FIRST_MEETING);
        MockDialoguePort port = new MockDialoguePort(progress);

        // Open Stage 2 -> defer without advancing
        Chapter1DialogueOpenPayload open1 = service.openDialogue(port).orElseThrow();
        assertEquals(Chapter1DialogueService.NODE_S2_OPEN, open1.nodeId());
        assertEquals(List.of(FireflyNpcService.ANIM_WAVE), port.playedAnims);

        assertEquals(
            Chapter1DialogueService.ChoiceResult.CLOSED,
            service.handleChoice(open1.sessionId(), open1.nodeId(), Chapter1DialogueService.OPT_DEFER, port)
        );
        assertTrue(port.emittedEvents.isEmpty(), "Deferring must not advance Stage 2");
        assertTrue(port.stoppedAnimCount >= 1, "Closing dialogue must return Firefly to idle");

        // Reopen (simulates reconnect / returning later) -> pick shard topic -> agree to inspect
        Chapter1DialogueOpenPayload open2 = service.openDialogue(port).orElseThrow();
        assertEquals(
            Chapter1DialogueService.ChoiceResult.TRANSITIONED,
            service.handleChoice(open2.sessionId(), open2.nodeId(), Chapter1DialogueService.OPT_TOPIC_SHARD, port)
        );
        assertEquals(Optional.of("shard"), Chapter1DialogueService.openingTopicChoice(progress));
        assertEquals(Chapter1DialogueService.NODE_S2_SHARD, port.openedPayloads.getLast().nodeId());

        // Invalid option ID rejected
        assertEquals(
            Chapter1DialogueService.ChoiceResult.REJECTED_INVALID,
            service.handleChoice(open2.sessionId(), Chapter1DialogueService.NODE_S2_SHARD, "bogus_opt", port)
        );

        // Agree -> emits EVT_S2_TALK_FIREFLY and records completion
        assertEquals(
            Chapter1DialogueService.ChoiceResult.COMPLETED_AND_CLOSED,
            service.handleChoice(open2.sessionId(), Chapter1DialogueService.NODE_S2_SHARD,
                Chapter1DialogueService.OPT_AGREE_INSPECT, port)
        );
        assertTrue(Chapter1DialogueService.hasAgreedToInspect(progress));
        assertEquals(List.of(Chapter1Ids.EVT_S2_TALK_FIREFLY), port.emittedEvents);
        assertTrue(port.playedAnims.contains(FireflyNpcService.ANIM_NOD));
    }

    @Test
    void stage5OpensFarewellOnlyAfterReceiptClaimedAndRecordsTwoChoiceBranch() {
        Chapter1DialogueService service = new Chapter1DialogueService();
        StoryProgress progress = eligibleProgress();
        progress.activate(Chapter1Ids.QUEST_VERIFY_RECEIPT);
        MockDialoguePort port = new MockDialoguePort(progress);

        // Before receipt claimed -> shows waiting hint node
        port.receiptClaimed = false;
        Chapter1DialogueOpenPayload wait = service.openDialogue(port).orElseThrow();
        assertEquals(Chapter1DialogueService.NODE_S5_WAIT, wait.nodeId());
        service.clearSession(PLAYER);

        // After receipt claimed -> opens Stage 5 two-choice farewell
        port.receiptClaimed = true;
        Chapter1DialogueOpenPayload open = service.openDialogue(port).orElseThrow();
        assertEquals(Chapter1DialogueService.NODE_S5_OPEN, open.nodeId());
        assertEquals(2, open.options().size());

        assertEquals(
            Chapter1DialogueService.ChoiceResult.TRANSITIONED,
            service.handleChoice(open.sessionId(), open.nodeId(), Chapter1DialogueService.OPT_ASK_OLD_VOICE, port)
        );
        assertEquals(Optional.of("old_voice"), Chapter1DialogueService.farewellTopicChoice(progress));

        assertEquals(
            Chapter1DialogueService.ChoiceResult.COMPLETED_AND_CLOSED,
            service.handleChoice(open.sessionId(), Chapter1DialogueService.NODE_S5_OLD_VOICE,
                Chapter1DialogueService.OPT_CONFIRM_RENDEZVOUS, port)
        );
        assertTrue(Chapter1DialogueService.hasCompletedFarewell(progress));
        assertEquals(List.of(Chapter1Ids.EVT_S5_FAREWELL_TALK), port.emittedEvents);
    }

    @Test
    void stage3DialogueAdaptsToProgressAndOmitsRoboticChecklistLine() {
        Chapter1DialogueService service = new Chapter1DialogueService();
        StoryProgress progress = eligibleProgress();
        progress.activate(Chapter1Ids.QUEST_FIND_FALSE_LOOP);
        MockDialoguePort port = new MockDialoguePort(progress);

        // Neither proven yet -> directional intro (2 lines, no grey checklist 3rd line)
        Chapter1DialogueOpenPayload initial = service.openDialogue(port).orElseThrow();
        assertEquals(Chapter1DialogueService.NODE_S3_GUIDE, initial.nodeId());
        assertEquals(2, initial.lines().size(), "Stage 3 guide must be two concise human lines");
        assertTrue(initial.lines().get(0).toString().contains("dialogue.s3.guide.line1"));
        service.clearSession(PLAYER);

        // Low proven, high pending -> points player up the east stone stairs
        Chapter1RelayService relay = new Chapter1RelayService();
        Chapter1RelayService.RelayPort relayPort = new Chapter1RelayService.RelayPort() {
            @Override public UUID playerId() { return PLAYER; }
            @Override public String playerName() { return "tester"; }
            @Override public StoryProgress progress() { return progress; }
            @Override public StoryDifficultyContext difficulty() {
                return StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true);
            }
            @Override public long currentTick() { return 100L; }
            @Override public String stationCode() { return "RLY-04"; }
            @Override public void emitStoryEvent(ResourceLocation eventId) {}
            @Override public void sendMessage(Component message) {}
        };
        relay.interact(Chapter1FixtureRole.S3_LOW_CRANK, relayPort);
        relay.interact(Chapter1FixtureRole.S3_LOW_REMOTE_SWITCH, relayPort);
        relay.interact(Chapter1FixtureRole.S3_LOW_CRANK, relayPort);

        Chapter1DialogueOpenPayload needHigh = service.openDialogue(port).orElseThrow();
        assertEquals(2, needHigh.lines().size());
        assertTrue(needHigh.lines().get(0).toString().contains("dialogue.s3.guide.need_high.line1"));
        service.clearSession(PLAYER);

        // Both proven -> tells player to tap the copper block on the north console
        relay.interact(Chapter1FixtureRole.S3_HIGH_CRANK, relayPort);
        relay.interact(Chapter1FixtureRole.S3_HIGH_REMOTE_SWITCH, relayPort);
        relay.interact(Chapter1FixtureRole.S3_HIGH_CRANK, relayPort);

        Chapter1DialogueOpenPayload ready = service.openDialogue(port).orElseThrow();
        assertEquals(2, ready.lines().size());
        assertTrue(ready.lines().get(0).toString().contains("dialogue.s3.guide.ready.line1"));
    }

    @Test
    void ineligibleOrOutOfRangePlayerIsRejectedSafely() {
        Chapter1DialogueService service = new Chapter1DialogueService();
        StoryProgress ineligible = new StoryProgress();
        MockDialoguePort port = new MockDialoguePort(ineligible);
        assertTrue(service.openDialogue(port).isEmpty(), "Ineligible player must not open dialogue");

        StoryProgress eligible = eligibleProgress();
        eligible.activate(Chapter1Ids.QUEST_FIRST_MEETING);
        MockDialoguePort farPort = new MockDialoguePort(eligible);
        farPort.withinRange = false;
        assertTrue(service.openDialogue(farPort).isEmpty(), "Out-of-range player must not open dialogue");

        farPort.withinRange = true;
        Chapter1DialogueOpenPayload opened = service.openDialogue(farPort).orElseThrow();
        farPort.withinRange = false;
        assertEquals(
            Chapter1DialogueService.ChoiceResult.REJECTED_TOO_FAR,
            service.handleChoice(opened.sessionId(), opened.nodeId(), Chapter1DialogueService.OPT_TOPIC_DISTRESS, farPort)
        );
    }

    private static StoryProgress eligibleProgress() {
        StoryProgress p = new StoryProgress();
        p.activate(PrologueIds.QUEST_EMBERS_END);
        p.complete(PrologueIds.QUEST_EMBERS_END);
        return p;
    }

    private static final class MockDialoguePort implements Chapter1DialogueService.DialoguePort {
        private final StoryProgress progress;
        boolean withinRange = true;
        boolean receiptClaimed;
        final List<Chapter1DialogueOpenPayload> openedPayloads = new ArrayList<>();
        final List<ResourceLocation> emittedEvents = new ArrayList<>();
        final List<String> playedAnims = new ArrayList<>();
        int stoppedAnimCount;

        private MockDialoguePort(StoryProgress progress) {
            this.progress = progress;
        }

        @Override public UUID playerId() { return PLAYER; }
        @Override public StoryProgress progress() { return progress; }
        @Override public StoryDifficultyContext difficulty() {
            return StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true);
        }
        @Override public long currentTick() { return 100L; }
        @Override public boolean isWithinTalkRange() { return withinRange; }
        @Override public boolean isReceiptClaimed() { return receiptClaimed; }
        @Override public void openDialogueScreen(Chapter1DialogueOpenPayload payload) { openedPayloads.add(payload); }
        @Override public void emitStoryEvent(ResourceLocation eventId) { emittedEvents.add(eventId); }
        @Override public void sendMessage(Component message) {}
        @Override public void playFireflyAnim(String animName, int durationTicks) { playedAnims.add(animName); }
        @Override public void stopFireflyAnim() { stoppedAnimCount++; }
    }
}
