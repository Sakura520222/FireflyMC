package firefly520.fireflymc.story.title;

import static org.junit.jupiter.api.Assertions.*;

import firefly520.fireflymc.story.chapter1.Chapter1Ids;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.prologue.PrologueIds;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StoryTitleDirectorTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000951");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void titlesWaitForSessionGateAndSettleDelayThenSpaceQueuedBeatsIdempotently() {
        StoryTitleDirector director = new StoryTitleDirector();
        StoryProgress progress = new StoryProgress();
        progress.activate(PrologueIds.QUEST_VERIFY_ROUTE);

        MockTitlePort port = new MockTitlePort(PLAYER, progress,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true));

        // 1. Behind login / password / rules gate -> zero titles emitted!
        port.sessionOpen = false;
        for (long t = 0; t <= 100; t += 10) {
            port.tick = t;
            assertFalse(director.tickPlayer(port));
        }
        assertTrue(port.shown.isEmpty(), "No title may fire while session gate is closed");

        // 2. Session opens at tick 200 -> still waits TITLE_SETTLE_DELAY_TICKS before first title.
        port.sessionOpen = true;
        port.tick = 200L;
        assertFalse(director.tickPlayer(port));
        port.tick = 200L + StoryTitleDirector.TITLE_SETTLE_DELAY_TICKS - 1L;
        assertFalse(director.tickPlayer(port));
        assertTrue(port.shown.isEmpty());

        // 3. At settle delay -> prologue.opening fires first!
        port.tick = 200L + StoryTitleDirector.TITLE_SETTLE_DELAY_TICKS;
        assertTrue(director.tickPlayer(port));
        assertEquals(List.of(StoryTitleDirector.BEAT_PROLOGUE_OPENING), port.beatIds());

        // 4. Before spacing elapses -> Stage 1 stays queued, does not stomp opening title!
        port.tick += StoryTitleDirector.TITLE_MIN_SPACING_TICKS - 1L;
        assertFalse(director.tickPlayer(port));
        assertEquals(1, port.shown.size());

        // 5. After spacing elapses -> prologue.s1 fires!
        port.tick += 1L;
        assertTrue(director.tickPlayer(port));
        assertEquals(
            List.of(StoryTitleDirector.BEAT_PROLOGUE_OPENING, StoryTitleDirector.BEAT_PROLOGUE_S1),
            port.beatIds()
        );

        // 6. Save & relog (new director instance + restored NBT) -> already-shown beats NEVER replay!
        CompoundTag saved = progress.serializeNBT(RegistryAccess.EMPTY);
        StoryProgress reloaded = new StoryProgress();
        reloaded.deserializeNBT(RegistryAccess.EMPTY, saved);
        StoryTitleDirector afterRelog = new StoryTitleDirector();
        MockTitlePort relogPort = new MockTitlePort(PLAYER, reloaded,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true));
        relogPort.sessionOpen = true;
        relogPort.tick = 1000L;
        afterRelog.tickPlayer(relogPort);
        relogPort.tick = 1200L;
        assertFalse(afterRelog.tickPlayer(relogPort));
        assertTrue(relogPort.shown.isEmpty(), "Shown title beats must not replay after relog");
    }

    @Test
    void legacyProloguePlayerSeesOpeningAndCurrentStageWithoutPastStagesOrRewards() {
        StoryTitleDirector director = new StoryTitleDirector();
        StoryProgress legacy = new StoryProgress();
        legacy.activate(PrologueIds.QUEST_FIRST_LIGHT);
        legacy.complete(PrologueIds.QUEST_FIRST_LIGHT);
        legacy.activate(PrologueIds.QUEST_VERIFY_ROUTE);
        legacy.complete(PrologueIds.QUEST_VERIFY_ROUTE);
        legacy.activate(PrologueIds.QUEST_OPEN_VAULT);
        legacy.complete(PrologueIds.QUEST_OPEN_VAULT);
        legacy.activate(PrologueIds.QUEST_SEPARATE_PLAYBACK);

        MockTitlePort port = new MockTitlePort(PLAYER, legacy,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true));
        port.sessionOpen = true;
        port.tick = 10L;
        director.tickPlayer(port);
        port.tick = 10L + StoryTitleDirector.TITLE_SETTLE_DELAY_TICKS;
        director.tickPlayer(port);
        port.tick += StoryTitleDirector.TITLE_MIN_SPACING_TICKS;
        director.tickPlayer(port);
        port.tick += StoryTitleDirector.TITLE_MIN_SPACING_TICKS;
        director.tickPlayer(port);

        assertEquals(
            List.of(StoryTitleDirector.BEAT_PROLOGUE_OPENING, StoryTitleDirector.BEAT_PROLOGUE_S3),
            port.beatIds(),
            "Legacy player resuming at Stage 3 should see Prologue opening and Stage 3 only"
        );
    }

    @Test
    void legacyChapter1PlayerSeesChapter1BeatsWithoutReplayingPrologueAndStage4AdaptsSubtitle() {
        StoryTitleDirector director = new StoryTitleDirector();
        StoryProgress ch1Legacy = new StoryProgress();
        ch1Legacy.activate(PrologueIds.QUEST_EMBERS_END);
        ch1Legacy.complete(PrologueIds.QUEST_EMBERS_END);
        ch1Legacy.activate(Chapter1Ids.QUEST_FIND_STATION);
        ch1Legacy.complete(Chapter1Ids.QUEST_FIND_STATION);
        ch1Legacy.activate(Chapter1Ids.QUEST_FIRST_MEETING);
        ch1Legacy.complete(Chapter1Ids.QUEST_FIRST_MEETING);
        ch1Legacy.activate(Chapter1Ids.QUEST_FIND_FALSE_LOOP);

        MockTitlePort ch1Port = new MockTitlePort(PLAYER, ch1Legacy,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true));
        ch1Port.sessionOpen = true;
        ch1Port.tick = 10L;
        director.tickPlayer(ch1Port);
        ch1Port.tick = 10L + StoryTitleDirector.TITLE_SETTLE_DELAY_TICKS;
        director.tickPlayer(ch1Port);
        ch1Port.tick += StoryTitleDirector.TITLE_MIN_SPACING_TICKS;
        director.tickPlayer(ch1Port);

        assertEquals(
            List.of(StoryTitleDirector.BEAT_CHAPTER1_OPENING, StoryTitleDirector.BEAT_CHAPTER1_S3),
            ch1Port.beatIds(),
            "Chapter 1 returning player sees Chapter 1 opening + current stage, not Prologue beats"
        );

        // Verify Stage 4 subtitle adapts to Peaceful / no-mob-spawning sluice route.
        StoryProgress s4Peaceful = new StoryProgress();
        StoryTitleDirector.markBeatShown(s4Peaceful, StoryTitleDirector.BEAT_PROLOGUE_OPENING);
        s4Peaceful.activate(PrologueIds.QUEST_RECOVER_CORE);
        MockTitlePort s4Port = new MockTitlePort(UUID.randomUUID(), s4Peaceful,
            StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, false));
        s4Port.sessionOpen = true;
        s4Port.tick = 10L;
        director.tickPlayer(s4Port);
        s4Port.tick = 10L + StoryTitleDirector.TITLE_SETTLE_DELAY_TICKS;
        assertTrue(director.tickPlayer(s4Port));
        assertEquals(1, s4Port.shown.size());
        assertEquals(
            "story.fireflymc.title.prologue.s4.sub.sluice",
            ((TranslatableContents) s4Port.shown.getFirst().subtitle().getContents()).getKey()
        );
    }

    private static final class MockTitlePort implements StoryTitleDirector.TitlePort {
        private final UUID id;
        private final StoryProgress progress;
        private final StoryDifficultyContext difficulty;
        boolean sessionOpen;
        boolean playerAlive = true;
        long tick;
        final List<StoryTitleDirector.TitleBeat> shown = new ArrayList<>();

        private MockTitlePort(UUID id, StoryProgress progress, StoryDifficultyContext difficulty) {
            this.id = id;
            this.progress = progress;
            this.difficulty = difficulty;
        }

        List<String> beatIds() {
            return shown.stream().map(StoryTitleDirector.TitleBeat::beatId).toList();
        }

        @Override public UUID playerId() { return id; }
        @Override public StoryProgress progress() { return progress; }
        @Override public StoryDifficultyContext difficulty() { return difficulty; }
        @Override public boolean sessionOpen() { return sessionOpen; }
        @Override public boolean playerAlive() { return playerAlive; }
        @Override public long currentTick() { return tick; }
        @Override public void showTitle(StoryTitleDirector.TitleBeat beat) { shown.add(beat); }
    }
}
