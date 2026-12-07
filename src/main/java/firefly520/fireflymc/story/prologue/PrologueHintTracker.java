package firefly520.fireflymc.story.prologue;

import firefly520.fireflymc.story.progress.StoryEncounterCheckpoint;
import firefly520.fireflymc.story.progress.StoryProgress;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * Tiered, state-aware hint tracker for the five Prologue stages with persistent anti-replay:
 * <ol>
 *   <li>Click-hold debounce ({@value #ATTEMPT_DEBOUNCE_TICKS} ticks) prevents holding right-click on
 *       a fixture from counting as multiple rapid failures.</li>
 *   <li>First failure in a given state emits one short plain hint and will not repeat while the
 *       player's state is unchanged or within {@value #HINT_COOLDOWN_TICKS} ticks — persisted in
 *       {@link StoryProgress} so relogging never replays shown hints.</li>
 *   <li>After {@value #TARGET_HINT_THRESHOLD} distinct failures (or {@value #STALL_TICKS_BEFORE_HINT}
 *       ticks without progress), emits one clearer directional next-step hint, at most once per
 *       unchanged state across sessions.</li>
 * </ol>
 */
public final class PrologueHintTracker {
    public static final int TARGET_HINT_THRESHOLD = 3;
    public static final long STALL_TICKS_BEFORE_HINT = 20L * 180L;     // 3 minutes without progress
    public static final long HINT_COOLDOWN_TICKS = 20L * 20L;          // 20s per-player per-step cooldown
    public static final long ATTEMPT_DEBOUNCE_TICKS = 20L;             // 1s right-click-hold debounce

    private static final long NEVER = Long.MIN_VALUE / 2;
    private static final String KEY_PHENOMENON = "shown_phenomenon";
    private static final String KEY_TARGET = "shown_target";
    private static final String KEY_STALL = "shown_stall_state";
    private static final String KEY_SITE_ANNOUNCED = "site_announced_pos";

    private static final class StepState {
        int failureCount;
        long lastAttemptTick = NEVER;
        long lastPhenomenonTick = NEVER;
        @Nullable String lastPhenomenonState;
        long lastTargetTick = NEVER;
        @Nullable String lastTargetState;
    }

    private static final class PlayerState {
        final Map<String, StepState> steps = new HashMap<>();
        long lastProgressTick = NEVER;
        @Nullable String lastStallStateKey;
    }

    private final Map<UUID, PlayerState> players = new HashMap<>();

    public void recordSuccess(UUID playerId, String stepKey, long currentTick) {
        recordSuccess(playerId, stepKey, currentTick, null);
    }

    public void recordSuccess(
        UUID playerId,
        String stepKey,
        long currentTick,
        @Nullable StoryProgress progress
    ) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(stepKey, "stepKey");
        PlayerState player = players.computeIfAbsent(playerId, ignored -> new PlayerState());
        player.steps.remove(stepKey);
        player.lastProgressTick = currentTick;
        player.lastStallStateKey = null;
        if (progress != null) {
            CompoundTag meta = loadHintMeta(progress);
            if (!meta.getString(KEY_STALL).isEmpty()) {
                meta.putString(KEY_STALL, "");
                saveHintMeta(progress, meta);
            }
        }
    }

    public int recordFailureAndHint(
        UUID playerId,
        String stepKey,
        String stateKey,
        long currentTick,
        String phenomenonLangKey,
        String targetHintLangKey,
        Consumer<Component> messageSink
    ) {
        return recordFailureAndHint(
            playerId, stepKey, stateKey, currentTick,
            phenomenonLangKey, targetHintLangKey, null, messageSink
        );
    }

    /**
     * Records a failed/premature attempt with click-hold debounce, per-step cooldown, and
     * persistent state-change deduplication.
     */
    public int recordFailureAndHint(
        UUID playerId,
        String stepKey,
        String stateKey,
        long currentTick,
        String phenomenonLangKey,
        String targetHintLangKey,
        @Nullable StoryProgress progress,
        Consumer<Component> messageSink
    ) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(stepKey, "stepKey");
        Objects.requireNonNull(stateKey, "stateKey");
        Objects.requireNonNull(phenomenonLangKey, "phenomenonLangKey");
        Objects.requireNonNull(targetHintLangKey, "targetHintLangKey");
        Objects.requireNonNull(messageSink, "messageSink");

        PlayerState player = players.computeIfAbsent(playerId, ignored -> new PlayerState());
        if (player.lastProgressTick == NEVER) {
            player.lastProgressTick = currentTick;
        }
        StepState step = player.steps.computeIfAbsent(stepKey, ignored -> new StepState());

        // Debounce right-click holds / rapid double clicks so they neither spam chat nor jump tiers.
        if (step.lastAttemptTick != NEVER && currentTick - step.lastAttemptTick < ATTEMPT_DEBOUNCE_TICKS) {
            return step.failureCount;
        }
        step.lastAttemptTick = currentTick;
        step.failureCount++;

        CompoundTag persisted = progress != null ? loadHintMeta(progress) : null;

        if (step.failureCount >= TARGET_HINT_THRESHOLD) {
            String priorTarget = persisted != null
                ? persisted.getCompound(KEY_TARGET).getString(stepKey)
                : step.lastTargetState;
            boolean stateChanged = !Objects.equals(stateKey, priorTarget)
                && !Objects.equals(stateKey, step.lastTargetState);
            boolean cooledDown = step.lastTargetTick == NEVER
                || currentTick - step.lastTargetTick >= HINT_COOLDOWN_TICKS;
            if (stateChanged && cooledDown) {
                step.lastTargetState = stateKey;
                step.lastTargetTick = currentTick;
                player.lastStallStateKey = stateKey;
                if (persisted != null) {
                    CompoundTag targetMap = persisted.getCompound(KEY_TARGET);
                    targetMap.putString(stepKey, stateKey);
                    persisted.put(KEY_TARGET, targetMap);
                    persisted.putString(KEY_STALL, stateKey);
                    saveHintMeta(progress, persisted);
                }
                messageSink.accept(Component.translatable(
                    "story.fireflymc.prologue.site.hint_target",
                    Component.translatable(targetHintLangKey)
                ).withStyle(ChatFormatting.AQUA));
            }
            return step.failureCount;
        }

        String priorPhenomenon = persisted != null
            ? persisted.getCompound(KEY_PHENOMENON).getString(stepKey)
            : step.lastPhenomenonState;
        boolean stateChanged = !Objects.equals(stateKey, priorPhenomenon)
            && !Objects.equals(stateKey, step.lastPhenomenonState);
        boolean cooledDown = step.lastPhenomenonTick == NEVER
            || currentTick - step.lastPhenomenonTick >= HINT_COOLDOWN_TICKS;
        if (stateChanged && cooledDown) {
            step.lastPhenomenonState = stateKey;
            step.lastPhenomenonTick = currentTick;
            if (persisted != null) {
                CompoundTag phenMap = persisted.getCompound(KEY_PHENOMENON);
                phenMap.putString(stepKey, stateKey);
                persisted.put(KEY_PHENOMENON, phenMap);
                saveHintMeta(progress, persisted);
            }
            messageSink.accept(Component.translatable(
                "story.fireflymc.prologue.site.hint_phenomenon",
                Component.translatable(phenomenonLangKey)
            ).withStyle(ChatFormatting.YELLOW));
        }
        return step.failureCount;
    }

    /**
     * Clues are emitted strictly once per save when first discovered; repeat clicks or relogins
     * never replay old clues into chat (review belongs in Field Notes and notice boards).
     */
    public boolean shouldEmitClueMessage(
        UUID playerId,
        String clueKey,
        boolean newlyDiscovered,
        long currentTick
    ) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(clueKey, "clueKey");
        return newlyDiscovered;
    }

    public boolean shouldSendStallHint(UUID playerId, String stageStateKey, long currentTick) {
        return shouldSendStallHint(playerId, stageStateKey, currentTick, null);
    }

    /**
     * Returns true at most once per unchanged stage/state (persisted across relogins when
     * {@code progress} is provided) after {@value #STALL_TICKS_BEFORE_HINT} ticks without progress.
     */
    public boolean shouldSendStallHint(
        UUID playerId,
        String stageStateKey,
        long currentTick,
        @Nullable StoryProgress progress
    ) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(stageStateKey, "stageStateKey");
        PlayerState player = players.computeIfAbsent(playerId, ignored -> new PlayerState());
        if (player.lastProgressTick == NEVER) {
            player.lastProgressTick = currentTick;
            return false;
        }
        if (currentTick - player.lastProgressTick < STALL_TICKS_BEFORE_HINT) {
            return false;
        }
        if (Objects.equals(stageStateKey, player.lastStallStateKey)) {
            return false;
        }
        if (progress != null) {
            CompoundTag meta = loadHintMeta(progress);
            if (Objects.equals(stageStateKey, meta.getString(KEY_STALL))) {
                player.lastStallStateKey = stageStateKey;
                return false;
            }
            meta.putString(KEY_STALL, stageStateKey);
            saveHintMeta(progress, meta);
        }
        player.lastStallStateKey = stageStateKey;
        return true;
    }

    /**
     * Persistently tracks the site coordinates announced to a player so relogging never replays
     * the Windbreak Camp coordinate banner, while still announcing once if a broken site was rebuilt.
     */
    public static boolean claimSiteAnnouncement(StoryProgress progress, String siteFingerprint) {
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(siteFingerprint, "siteFingerprint");
        CompoundTag meta = loadHintMeta(progress);
        if (siteFingerprint.equals(meta.getString(KEY_SITE_ANNOUNCED))) {
            return false;
        }
        meta.putString(KEY_SITE_ANNOUNCED, siteFingerprint);
        saveHintMeta(progress, meta);
        return true;
    }

    public int failureCount(UUID playerId, String stepKey) {
        PlayerState player = players.get(playerId);
        if (player == null) {
            return 0;
        }
        StepState step = player.steps.get(stepKey);
        return step == null ? 0 : step.failureCount;
    }

    public void cleanupPlayer(UUID playerId) {
        players.remove(playerId);
    }

    public void clearAll() {
        players.clear();
    }

    private static CompoundTag loadHintMeta(StoryProgress progress) {
        return progress.encounter(PrologueIds.ENCOUNTER_HINT_STATE)
            .map(StoryEncounterCheckpoint::metadata)
            .orElseGet(CompoundTag::new);
    }

    private static void saveHintMeta(StoryProgress progress, CompoundTag meta) {
        progress.putEncounter(
            PrologueIds.ENCOUNTER_HINT_STATE,
            new StoryEncounterCheckpoint("hints", 1.0D, 1.0D, meta)
        );
    }
}
