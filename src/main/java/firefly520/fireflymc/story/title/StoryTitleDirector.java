package firefly520.fireflymc.story.title;

import firefly520.fireflymc.story.chapter1.Chapter1Ids;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryEncounterCheckpoint;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.prologue.PrologueIds;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

/**
 * Decoupled, idempotent fullscreen title director for story milestone beats.
 *
 * <p>Titles are presentation beats rather than quest rewards: their shown versions live in a
 * dedicated {@link StoryProgress} encounter slot ({@value #CHECKPOINT_TITLE_BEATS}) independent of
 * {@code on_complete} reward execution. This guarantees:</p>
 * <ul>
 *   <li>Titles never fire during login, terrain loading, or the password/rules session gate; they
 *       wait {@value #TITLE_SETTLE_DELAY_TICKS} ticks after the player's session is open and alive
 *       in-world.</li>
 *   <li>Back-to-back milestone titles queue with {@value #TITLE_MIN_SPACING_TICKS} ticks spacing so
 *       opening titles and stage titles never overwrite each other.</li>
 *   <li>Existing/migrated saves resuming mid-chapter still receive their chapter opening and
 *       current stage title once (at beat version {@value #CURRENT_BEAT_VERSION}) without ever
 *       replaying quest rewards or resetting progress.</li>
 * </ul>
 */
public final class StoryTitleDirector {
    public static final String CHECKPOINT_TITLE_BEATS = "story_title_beats";
    public static final int CURRENT_BEAT_VERSION = 1;
    public static final long TITLE_SETTLE_DELAY_TICKS = 40L;   // 2.0s after session gate opens
    public static final long TITLE_MIN_SPACING_TICKS = 100L;   // 5.0s between queued titles

    public static final String BEAT_PROLOGUE_OPENING = "prologue.opening";
    public static final String BEAT_PROLOGUE_S1 = "prologue.s1";
    public static final String BEAT_PROLOGUE_S2 = "prologue.s2";
    public static final String BEAT_PROLOGUE_S3 = "prologue.s3";
    public static final String BEAT_PROLOGUE_S4 = "prologue.s4";
    public static final String BEAT_PROLOGUE_S5 = "prologue.s5";
    public static final String BEAT_PROLOGUE_COMPLETE = "prologue.complete";
    public static final String BEAT_CHAPTER1_OPENING = "chapter1.opening";
    public static final String BEAT_CHAPTER1_S1 = "chapter1.s1";
    public static final String BEAT_CHAPTER1_S2 = "chapter1.s2";
    public static final String BEAT_CHAPTER1_S3 = "chapter1.s3";
    public static final String BEAT_CHAPTER1_S4 = "chapter1.s4";
    public static final String BEAT_CHAPTER1_S5 = "chapter1.s5";
    public static final String BEAT_CHAPTER1_COMPLETE = "chapter1.complete";

    private static final TextColor ACCENT_CYAN = TextColor.fromRgb(0x8EEDE2);
    private static final StoryTitleDirector INSTANCE = new StoryTitleDirector();

    public record TitleBeat(
        String beatId,
        Component title,
        Component subtitle,
        int fadeIn,
        int stay,
        int fadeOut
    ) {
        public TitleBeat {
            Objects.requireNonNull(beatId, "beatId");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(subtitle, "subtitle");
        }
    }

    /** Narrow server-thread presentation port so all timing and idempotency rules are unit-testable. */
    public interface TitlePort {
        UUID playerId();

        StoryProgress progress();

        StoryDifficultyContext difficulty();

        boolean sessionOpen();

        boolean playerAlive();

        long currentTick();

        void showTitle(TitleBeat beat);

        default void markProgressDirty() {}
    }

    private static final class PlayerTitleState {
        long sessionOpenSinceTick = -1L;
        long lastShownTick = Long.MIN_VALUE / 2;
        final Deque<TitleBeat> queue = new ArrayDeque<>();
        final Set<String> queuedIds = new HashSet<>();
    }

    private final Map<UUID, PlayerTitleState> runtimeStates = new HashMap<>();

    public static StoryTitleDirector instance() {
        return INSTANCE;
    }

    public StoryTitleDirector() {}

    /** Returns true if {@code beatId} has already been shown at {@value #CURRENT_BEAT_VERSION}. */
    public static boolean hasShownBeat(StoryProgress progress, String beatId) {
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(beatId, "beatId");
        return progress.encounter(CHECKPOINT_TITLE_BEATS)
            .map(cp -> cp.metadata().getInt(beatId) >= CURRENT_BEAT_VERSION)
            .orElse(false);
    }

    /** Marks {@code beatId} as shown at {@value #CURRENT_BEAT_VERSION} in persistent progress. */
    public static void markBeatShown(StoryProgress progress, String beatId) {
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(beatId, "beatId");
        CompoundTag meta = progress.encounter(CHECKPOINT_TITLE_BEATS)
            .map(StoryEncounterCheckpoint::metadata)
            .orElseGet(CompoundTag::new);
        meta.putInt(beatId, CURRENT_BEAT_VERSION);
        progress.putEncounter(
            CHECKPOINT_TITLE_BEATS,
            new StoryEncounterCheckpoint("beats", CURRENT_BEAT_VERSION, CURRENT_BEAT_VERSION, meta)
        );
    }

    /**
     * Records a live quest completion so chapter-finale beats ({@code embers_end},
     * {@code verify_receipt}) queue right when the player earns them, without replaying on old saves
     * that finished those chapters before this update.
     */
    public void onQuestCompleted(UUID playerId, ResourceLocation questId, StoryProgress progress) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(questId, "questId");
        Objects.requireNonNull(progress, "progress");
        if (PrologueIds.QUEST_EMBERS_END.equals(questId)) {
            enqueueIfUnshown(playerId, progress, beat(
                BEAT_PROLOGUE_COMPLETE,
                "story.fireflymc.prologue.embers_end",
                "story.fireflymc.prologue.ending.subtitle",
                15, 70, 25
            ));
        } else if (Chapter1Ids.QUEST_VERIFY_RECEIPT.equals(questId)) {
            enqueueIfUnshown(playerId, progress, beat(
                BEAT_CHAPTER1_COMPLETE,
                "story.fireflymc.chapter1.ending.title",
                "story.fireflymc.chapter1.ending.subtitle",
                15, 75, 25
            ));
        }
    }

    /**
     * Called periodically on the server thread. Evaluates which chapter opening and active stage
     * beats should be queued, enforces the post-gate settle delay and spacing, and emits at most
     * one title per tick.
     */
    public boolean tickPlayer(TitlePort port) {
        Objects.requireNonNull(port, "port");
        UUID playerId = port.playerId();
        PlayerTitleState state = runtimeStates.computeIfAbsent(playerId, ignored -> new PlayerTitleState());

        if (!port.sessionOpen() || !port.playerAlive()) {
            state.sessionOpenSinceTick = -1L;
            return false;
        }

        long now = port.currentTick();
        if (state.sessionOpenSinceTick < 0L) {
            state.sessionOpenSinceTick = now;
        }

        enqueueActiveBeats(playerId, port.progress(), port.difficulty());

        if (state.queue.isEmpty()) {
            return false;
        }
        if (now - state.sessionOpenSinceTick < TITLE_SETTLE_DELAY_TICKS) {
            return false;
        }
        if (now - state.lastShownTick < TITLE_MIN_SPACING_TICKS) {
            return false;
        }

        TitleBeat next = state.queue.pollFirst();
        if (next == null) {
            return false;
        }
        state.queuedIds.remove(next.beatId());
        if (hasShownBeat(port.progress(), next.beatId())) {
            return false;
        }
        markBeatShown(port.progress(), next.beatId());
        port.markProgressDirty();
        state.lastShownTick = now;
        port.showTitle(next);
        return true;
    }

    /** Production helper sending vanilla title packets to a live {@link ServerPlayer}. */
    public static void sendVanillaTitle(ServerPlayer player, TitleBeat beat) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(beat, "beat");
        if (player.connection == null) {
            return;
        }
        player.connection.send(new ClientboundSetTitlesAnimationPacket(
            beat.fadeIn(), beat.stay(), beat.fadeOut()));
        player.connection.send(new ClientboundSetSubtitleTextPacket(beat.subtitle()));
        player.connection.send(new ClientboundSetTitleTextPacket(beat.title()));
    }

    public int queuedCount(UUID playerId) {
        PlayerTitleState state = runtimeStates.get(playerId);
        return state == null ? 0 : state.queue.size();
    }

    public void cleanupPlayer(UUID playerId) {
        runtimeStates.remove(playerId);
    }

    public void clearAll() {
        runtimeStates.clear();
    }

    private void enqueueActiveBeats(
        UUID playerId,
        StoryProgress progress,
        StoryDifficultyContext difficulty
    ) {
        boolean prologueFinished =
            progress.getQuestState(PrologueIds.QUEST_EMBERS_END) == QuestState.COMPLETED;

        if (!prologueFinished && hasAnyActivePrologueStage(progress)) {
            enqueueIfUnshown(playerId, progress, beat(
                BEAT_PROLOGUE_OPENING,
                "story.fireflymc.prologue.title",
                "story.fireflymc.prologue.subtitle",
                15, 70, 20
            ));
            TitleBeat activePrologue = resolveActivePrologueStageBeat(progress, difficulty);
            if (activePrologue != null) {
                enqueueIfUnshown(playerId, progress, activePrologue);
            }
            return;
        }

        boolean chapter1Finished =
            progress.getQuestState(Chapter1Ids.QUEST_VERIFY_RECEIPT) == QuestState.COMPLETED;
        if (prologueFinished && !chapter1Finished && hasAnyActiveChapter1Stage(progress)) {
            enqueueIfUnshown(playerId, progress, beat(
                BEAT_CHAPTER1_OPENING,
                "story.fireflymc.chapter1.title",
                "story.fireflymc.chapter1.subtitle",
                15, 70, 20
            ));
            TitleBeat activeCh1 = resolveActiveChapter1StageBeat(progress);
            if (activeCh1 != null) {
                enqueueIfUnshown(playerId, progress, activeCh1);
            }
        }
    }

    private void enqueueIfUnshown(UUID playerId, StoryProgress progress, TitleBeat beat) {
        if (hasShownBeat(progress, beat.beatId())) {
            return;
        }
        PlayerTitleState state = runtimeStates.computeIfAbsent(playerId, ignored -> new PlayerTitleState());
        if (state.queuedIds.add(beat.beatId())) {
            state.queue.addLast(beat);
        }
    }

    private static boolean hasAnyActivePrologueStage(StoryProgress progress) {
        return progress.getQuestState(PrologueIds.QUEST_FIRST_LIGHT) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_HEARD_VOICE) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_RECOVER_CORE) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN) == QuestState.ACTIVE;
    }

    @Nullable
    private static TitleBeat resolveActivePrologueStageBeat(
        StoryProgress progress,
        StoryDifficultyContext difficulty
    ) {
        if (progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE) == QuestState.ACTIVE) {
            return beat(BEAT_PROLOGUE_S1,
                "story.fireflymc.title.prologue.s1",
                "story.fireflymc.title.prologue.s1.sub",
                10, 60, 20);
        }
        if (progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT) == QuestState.ACTIVE
            || progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY) == QuestState.ACTIVE) {
            return beat(BEAT_PROLOGUE_S2,
                "story.fireflymc.title.prologue.s2",
                "story.fireflymc.title.prologue.s2.sub",
                10, 60, 20);
        }
        if (progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK) == QuestState.ACTIVE) {
            return beat(BEAT_PROLOGUE_S3,
                "story.fireflymc.title.prologue.s3",
                "story.fireflymc.title.prologue.s3.sub",
                10, 60, 20);
        }
        if (progress.getQuestState(PrologueIds.QUEST_RECOVER_CORE) == QuestState.ACTIVE) {
            String subKey = difficulty.isCombatAllowed()
                ? "story.fireflymc.title.prologue.s4.sub.combat"
                : "story.fireflymc.title.prologue.s4.sub.sluice";
            return beat(BEAT_PROLOGUE_S4,
                "story.fireflymc.title.prologue.s4",
                subKey,
                10, 60, 20);
        }
        if (progress.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN) == QuestState.ACTIVE) {
            return beat(BEAT_PROLOGUE_S5,
                "story.fireflymc.title.prologue.s5",
                "story.fireflymc.title.prologue.s5.sub",
                10, 60, 20);
        }
        return null;
    }

    private static boolean hasAnyActiveChapter1Stage(StoryProgress progress) {
        for (ResourceLocation questId : Chapter1Ids.ALL_QUESTS) {
            if (progress.getQuestState(questId) == QuestState.ACTIVE) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static TitleBeat resolveActiveChapter1StageBeat(StoryProgress progress) {
        if (progress.getQuestState(Chapter1Ids.QUEST_FIND_STATION) == QuestState.ACTIVE) {
            return beat(BEAT_CHAPTER1_S1,
                "story.fireflymc.title.chapter1.s1",
                "story.fireflymc.title.chapter1.s1.sub",
                10, 60, 20);
        }
        if (progress.getQuestState(Chapter1Ids.QUEST_FIRST_MEETING) == QuestState.ACTIVE) {
            return beat(BEAT_CHAPTER1_S2,
                "story.fireflymc.title.chapter1.s2",
                "story.fireflymc.title.chapter1.s2.sub",
                10, 60, 20);
        }
        if (progress.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP) == QuestState.ACTIVE) {
            return beat(BEAT_CHAPTER1_S3,
                "story.fireflymc.title.chapter1.s3",
                "story.fireflymc.title.chapter1.s3.sub",
                10, 60, 20);
        }
        if (progress.getQuestState(Chapter1Ids.QUEST_RESTORE_AND_SEND) == QuestState.ACTIVE) {
            return beat(BEAT_CHAPTER1_S4,
                "story.fireflymc.title.chapter1.s4",
                "story.fireflymc.title.chapter1.s4.sub",
                10, 60, 20);
        }
        if (progress.getQuestState(Chapter1Ids.QUEST_VERIFY_RECEIPT) == QuestState.ACTIVE) {
            return beat(BEAT_CHAPTER1_S5,
                "story.fireflymc.title.chapter1.s5",
                "story.fireflymc.title.chapter1.s5.sub",
                10, 60, 20);
        }
        return null;
    }

    private static TitleBeat beat(
        String beatId,
        String titleKey,
        String subtitleKey,
        int fadeIn,
        int stay,
        int fadeOut
    ) {
        return new TitleBeat(
            beatId,
            Component.translatable(titleKey).withStyle(style -> style.withColor(ACCENT_CYAN)),
            Component.translatable(subtitleKey),
            fadeIn,
            stay,
            fadeOut
        );
    }
}
