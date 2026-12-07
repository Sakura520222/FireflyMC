package firefly520.fireflymc.story.chapter1;

import firefly520.fireflymc.story.engine.StoryRuntimeSnapshot;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.prologue.PrologueIds;
import java.util.Objects;
import net.minecraft.resources.ResourceLocation;

/**
 * Entry gate for Chapter 1 ("An Echo Answered").
 *
 * <p>Chapter 1 opens strictly on each player's personal completion of {@code prologue/embers_end},
 * never on the shared world flag {@code prologue.awaiting_firefly}. Keeping this activation hook
 * separate from {@code embers_end.json} preserves all Phase 1/2 Prologue tests and legacy migration
 * contracts untouched while ensuring both new and legacy {@code embers_end}-completed players enter
 * Chapter 1 immediately on completion, login, or datapack reload.</p>
 */
public final class Chapter1Entry {
    private Chapter1Entry() {}

    /**
     * Activates {@link Chapter1Ids#QUEST_FIND_STATION} if and only if:
     * <ol>
     *   <li>The loaded snapshot defines {@link Chapter1Ids#QUEST_FIND_STATION}.</li>
     *   <li>The player has personally completed {@link PrologueIds#QUEST_EMBERS_END}.</li>
     *   <li>No Chapter 1 quest is already active or completed for this player.</li>
     * </ol>
     *
     * @return {@code true} if {@link Chapter1Ids#QUEST_FIND_STATION} was newly activated.
     */
    public static boolean activateIfEligible(
        StoryProgress progress,
        StoryRuntimeSnapshot snapshot
    ) {
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(snapshot, "snapshot");
        if (!snapshot.quests().containsKey(Chapter1Ids.QUEST_FIND_STATION)) {
            return false;
        }
        if (progress.getQuestState(PrologueIds.QUEST_EMBERS_END) != QuestState.COMPLETED) {
            return false;
        }
        for (ResourceLocation questId : Chapter1Ids.ALL_QUESTS) {
            if (progress.getQuestState(questId) != QuestState.LOCKED) {
                return false;
            }
        }
        progress.activate(Chapter1Ids.QUEST_FIND_STATION);
        return true;
    }

    /** True when the player has personally completed the Prologue and is eligible for Chapter 1. */
    public static boolean isEligible(StoryProgress progress) {
        Objects.requireNonNull(progress, "progress");
        return progress.getQuestState(PrologueIds.QUEST_EMBERS_END) == QuestState.COMPLETED;
    }
}
