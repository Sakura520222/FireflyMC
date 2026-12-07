package firefly520.fireflymc.story.prologue;

import firefly520.fireflymc.story.engine.StoryRuntimeSnapshot;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.RequirementProgressKey;
import firefly520.fireflymc.story.progress.StoryProgress;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceLocation;

/**
 * One-time, idempotent migration from the legacy 6-node prologue to the 9-node five-stage prologue.
 *
 * <p>Runs BEFORE {@link StoryProgress#reconcile(StoryRuntimeSnapshot)} so legacy counters (such as
 * {@code quiet_night:zombies} and {@code find_memory:memory}) and quest lifecycle facts are archived
 * before reconciliation could prune retired entries.</p>
 *
 * <p>Rules ratified by the owner:
 * <ul>
 *   <li>Brand-new players (no legacy prologue progress): untouched; enter the full new flow via
 *       {@code first_light}.</li>
 *   <li>Completed {@code embers_end} personally: preserve completion and Chapter 1 eligibility; never
 *       re-grant the 3 bread or force replay. World flag {@code prologue.awaiting_firefly} alone
 *       never completes another player's personal prologue.</li>
 *   <li>All incomplete legacy players (before shard pickup, after shard pickup, after voice,
 *       mid-{@code quiet_night}, or {@code old_trail} ready/active): archive legacy facts, keep
 *       {@code first_light}/{@code find_memory}/{@code heard_voice} completion where already
 *       earned (no title replay, no forced shard re-pickup, no voice replay), do NOT convert zombie
 *       kills or torches into new challenge completions, and activate {@code verify_route} directly
 *       without re-running completed {@code on_complete} actions.</li>
 * </ul>
 * </p>
 */
public final class PrologueMigration {
    public static final int CURRENT_VERSION = 2;

    private static final List<ResourceLocation> LEGACY_PROLOGUE_QUESTS = List.of(
        PrologueIds.QUEST_FIRST_LIGHT,
        PrologueIds.QUEST_FIND_MEMORY,
        PrologueIds.QUEST_HEARD_VOICE,
        PrologueIds.LEGACY_QUIET_NIGHT,
        PrologueIds.LEGACY_OLD_TRAIL,
        PrologueIds.QUEST_EMBERS_END
    );

    private PrologueMigration() {}

    /**
     * Migrates {@code progress} in place if the loaded snapshot defines the new 9-node prologue and
     * this player has not yet been migrated to {@link #CURRENT_VERSION}.
     *
     * @return {@code true} if {@code progress} was mutated.
     */
    public static boolean migrateIfNeeded(
        StoryProgress progress,
        StoryRuntimeSnapshot snapshot
    ) {
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(snapshot, "snapshot");
        if (!snapshot.quests().containsKey(PrologueIds.QUEST_VERIFY_ROUTE)) {
            return false;
        }
        if (progress.prologueMigrationVersion() >= CURRENT_VERSION) {
            return false;
        }

        boolean hasAnyLegacyPrologueState = hasLegacyPrologueProgress(progress);
        if (!hasAnyLegacyPrologueState) {
            // Brand-new player: mark migrated without altering initial bootstrap.
            return progress.setPrologueMigrationVersion(CURRENT_VERSION);
        }

        // Archive all legacy prologue state before any mutation or reconcile pruning.
        CompoundTag archive = buildLegacyArchive(progress);
        progress.setLegacyArchive(archive);

        // Case 6: Player personally completed embers_end -> retain completion & Chapter 1 entry.
        if (progress.getQuestState(PrologueIds.QUEST_EMBERS_END) == QuestState.COMPLETED) {
            // Clean retired quest IDs out of active/completed sets after archiving so reload does
            // not emit stale deleted-quest warnings, while keeping embers_end & narrative history.
            retireLegacyQuests(progress);
            progress.setFlag(PrologueIds.FLAG_PROLOGUE_COMPLETED, true);
            if (progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY) == QuestState.COMPLETED) {
                progress.setFlag(PrologueIds.FLAG_LEGACY_SHARD_RETAINED, true);
            }
            progress.setPrologueMigrationVersion(CURRENT_VERSION);
            return true;
        }

        // Cases 2..5: Player has legacy prologue state and has NOT personally completed embers_end.
        boolean shardAlreadyPickedUp =
            progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY) == QuestState.COMPLETED;
        boolean voiceAlreadyHeard =
            progress.getQuestState(PrologueIds.QUEST_HEARD_VOICE) == QuestState.COMPLETED;

        // Retire quiet_night and old_trail cleanly without converting kills or torches.
        retireLegacyQuests(progress);

        // Withdraw premature active find_memory / heard_voice so player enters cleanly at Stage 1
        // (verify_route). When they later finish open_vault, new players unlock find_memory while
        // already-completed find_memory / heard_voice automatically skip forward to separate_playback.
        if (!shardAlreadyPickedUp) {
            progress.deactivateForMigration(PrologueIds.QUEST_FIND_MEMORY);
        } else {
            progress.setFlag(PrologueIds.FLAG_LEGACY_SHARD_RETAINED, true);
        }
        if (!voiceAlreadyHeard) {
            progress.deactivateForMigration(PrologueIds.QUEST_HEARD_VOICE);
        }

        // Ensure first_light stays COMPLETED (no title/intro replay) if they had already begun.
        if (progress.getQuestState(PrologueIds.QUEST_FIRST_LIGHT) == QuestState.ACTIVE) {
            progress.complete(PrologueIds.QUEST_FIRST_LIGHT);
        } else if (progress.getQuestState(PrologueIds.QUEST_FIRST_LIGHT) == QuestState.LOCKED) {
            progress.activate(PrologueIds.QUEST_FIRST_LIGHT);
            progress.complete(PrologueIds.QUEST_FIRST_LIGHT);
        }

        // Enter new five-stage flow directly at Stage 1 without re-running first_light actions.
        if (progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE) == QuestState.LOCKED) {
            progress.activate(PrologueIds.QUEST_VERIFY_ROUTE);
        }

        progress.setPrologueMigrationVersion(CURRENT_VERSION);
        return true;
    }

    private static boolean hasLegacyPrologueProgress(StoryProgress progress) {
        for (ResourceLocation quest : LEGACY_PROLOGUE_QUESTS) {
            if (progress.getQuestState(quest) != QuestState.LOCKED) {
                return true;
            }
        }
        for (RequirementProgressKey key : progress.counters().keySet()) {
            if (isPrologueQuest(key.questId())) {
                return true;
            }
        }
        if (progress.getFlag(PrologueIds.FLAG_HEARD_VOICE)) {
            return true;
        }
        return progress.getVar(PrologueIds.VAR_MEMORY_RESONANCE) > 0;
    }

    private static boolean isPrologueQuest(ResourceLocation questId) {
        return "fireflymc".equals(questId.getNamespace())
            && questId.getPath().startsWith("prologue/");
    }

    private static void retireLegacyQuests(StoryProgress progress) {
        for (ResourceLocation retired : List.of(
            PrologueIds.LEGACY_QUIET_NIGHT,
            PrologueIds.LEGACY_OLD_TRAIL
        )) {
            progress.deactivateForMigration(retired);
            progress.removeCompletedForMigration(retired);
            progress.removeRequirementProgressForMigration(retired);
        }
    }

    private static CompoundTag buildLegacyArchive(StoryProgress progress) {
        CompoundTag archive = progress.legacyArchive().orElseGet(CompoundTag::new);
        CompoundTag prologueV1 = new CompoundTag();
        prologueV1.putInt("schema_from", 1);
        prologueV1.putInt("schema_to", CURRENT_VERSION);

        ListTag completed = new ListTag();
        for (ResourceLocation quest : progress.completedQuests()) {
            if (isPrologueQuest(quest)) {
                completed.add(StringTag.valueOf(quest.toString()));
            }
        }
        prologueV1.put("completed_quests", completed);

        ListTag active = new ListTag();
        for (ResourceLocation quest : progress.activeQuests()) {
            if (isPrologueQuest(quest)) {
                active.add(StringTag.valueOf(quest.toString()));
            }
        }
        prologueV1.put("active_quests", active);

        CompoundTag counters = new CompoundTag();
        for (Map.Entry<RequirementProgressKey, Integer> entry : progress.counters().entrySet()) {
            if (isPrologueQuest(entry.getKey().questId())) {
                counters.putInt(entry.getKey().toString(), entry.getValue());
            }
        }
        prologueV1.put("counters", counters);

        int legacyZombieKills = progress.counter(
            new RequirementProgressKey(PrologueIds.LEGACY_QUIET_NIGHT, "zombies", 1));
        prologueV1.putInt("legacy_quiet_night_kills", legacyZombieKills);
        prologueV1.putBoolean("legacy_quiet_night_completed",
            progress.getQuestState(PrologueIds.LEGACY_QUIET_NIGHT) == QuestState.COMPLETED);
        prologueV1.putBoolean("legacy_old_trail_active",
            progress.getQuestState(PrologueIds.LEGACY_OLD_TRAIL) == QuestState.ACTIVE);
        prologueV1.putBoolean("legacy_old_trail_completed",
            progress.getQuestState(PrologueIds.LEGACY_OLD_TRAIL) == QuestState.COMPLETED);
        prologueV1.putBoolean("legacy_find_memory_completed",
            progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY) == QuestState.COMPLETED);
        prologueV1.putBoolean("legacy_heard_voice_completed",
            progress.getQuestState(PrologueIds.QUEST_HEARD_VOICE) == QuestState.COMPLETED);
        prologueV1.putBoolean("legacy_embers_end_completed",
            progress.getQuestState(PrologueIds.QUEST_EMBERS_END) == QuestState.COMPLETED);
        prologueV1.putBoolean("legacy_flag_heard_voice",
            progress.getFlag(PrologueIds.FLAG_HEARD_VOICE));
        prologueV1.putInt("legacy_var_memory_resonance",
            progress.getVar(PrologueIds.VAR_MEMORY_RESONANCE));

        archive.put("prologue_v1", prologueV1);
        return archive;
    }

    /** Convenience check for tests and callers inspecting whether a player kept legacy shard history. */
    public static boolean hasLegacyShardFact(StoryProgress progress) {
        Objects.requireNonNull(progress, "progress");
        return progress.getFlag(PrologueIds.FLAG_LEGACY_SHARD_RETAINED)
            || progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY) == QuestState.COMPLETED;
    }

    public static Set<ResourceLocation> retiredQuestIds() {
        return Set.of(PrologueIds.LEGACY_QUIET_NIGHT, PrologueIds.LEGACY_OLD_TRAIL);
    }
}
