package firefly520.fireflymc.story.prologue;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * Tiered, state-aware hint tracker for the five Prologue stages with anti-spam cooldowns:
 * <ol>
 *   <li>Click-hold debounce ({@value #ATTEMPT_DEBOUNCE_TICKS} ticks) prevents holding right-click on
 *       a fixture from counting as multiple rapid failures.</li>
 *   <li>First failure in a given state emits one short plain hint and will not repeat while the
 *       player's state is unchanged or within {@value #HINT_COOLDOWN_TICKS} ticks.</li>
 *   <li>After {@value #TARGET_HINT_THRESHOLD} distinct failures (or {@value #STALL_TICKS_BEFORE_HINT}
 *       ticks without progress), emits one clearer next-step hint, at most once per unchanged state.</li>
 * </ol>
 */
public final class PrologueHintTracker {
    public static final int TARGET_HINT_THRESHOLD = 3;
    public static final long STALL_TICKS_BEFORE_HINT = 20L * 180L;     // 3 minutes without progress
    public static final long HINT_COOLDOWN_TICKS = 20L * 20L;          // 20s per-player per-step cooldown
    public static final long ATTEMPT_DEBOUNCE_TICKS = 20L;             // 1s right-click-hold debounce
    public static final long CLUE_REPEAT_COOLDOWN_TICKS = 20L * 15L;   // 15s cooldown for re-reading clues

    private static final long NEVER = Long.MIN_VALUE / 2;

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
        final Map<String, Long> lastClueTick = new HashMap<>();
        long lastProgressTick = NEVER;
        @Nullable String lastStallStateKey;
    }

    private final Map<UUID, PlayerState> players = new HashMap<>();

    public void recordSuccess(UUID playerId, String stepKey, long currentTick) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(stepKey, "stepKey");
        PlayerState player = players.computeIfAbsent(playerId, ignored -> new PlayerState());
        player.steps.remove(stepKey);
        player.lastProgressTick = currentTick;
        player.lastStallStateKey = null;
    }

    /**
     * Records a failed/premature attempt with click-hold debounce, per-step cooldown, and
     * state-change deduplication.
     *
     * <p>Tier 1 emits a single short line on the first failure in the current state. Tier 2 emits
     * one clearer next-step line once {@value #TARGET_HINT_THRESHOLD} distinct attempts occur, and
     * suppresses repeats until the player's state changes.</p>
     */
    public int recordFailureAndHint(
        UUID playerId,
        String stepKey,
        String stateKey,
        long currentTick,
        String phenomenonLangKey,
        String targetHintLangKey,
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

        if (step.failureCount >= TARGET_HINT_THRESHOLD) {
            boolean stateChanged = !Objects.equals(stateKey, step.lastTargetState);
            boolean cooledDown = step.lastTargetTick == NEVER
                || currentTick - step.lastTargetTick >= HINT_COOLDOWN_TICKS;
            if (stateChanged && cooledDown) {
                step.lastTargetState = stateKey;
                step.lastTargetTick = currentTick;
                player.lastStallStateKey = stateKey;
                messageSink.accept(Component.translatable(
                    "story.fireflymc.prologue.site.hint_target",
                    Component.translatable(targetHintLangKey)
                ).withStyle(ChatFormatting.AQUA));
            }
            return step.failureCount;
        }

        boolean stateChanged = !Objects.equals(stateKey, step.lastPhenomenonState);
        boolean cooledDown = step.lastPhenomenonTick == NEVER
            || currentTick - step.lastPhenomenonTick >= HINT_COOLDOWN_TICKS;
        if (stateChanged && cooledDown) {
            step.lastPhenomenonState = stateKey;
            step.lastPhenomenonTick = currentTick;
            messageSink.accept(Component.translatable(
                "story.fireflymc.prologue.site.hint_phenomenon",
                Component.translatable(phenomenonLangKey)
            ).withStyle(ChatFormatting.YELLOW));
        }
        return step.failureCount;
    }

    /**
     * Returns true if a clue discovery or reminder message should be shown in chat.
     * Newly discovered clues always show once; repeated clicks on an already-checked clue are
     * suppressed for {@value #CLUE_REPEAT_COOLDOWN_TICKS} ticks.
     */
    public boolean shouldEmitClueMessage(
        UUID playerId,
        String clueKey,
        boolean newlyDiscovered,
        long currentTick
    ) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(clueKey, "clueKey");
        PlayerState player = players.computeIfAbsent(playerId, ignored -> new PlayerState());
        if (newlyDiscovered) {
            player.lastClueTick.put(clueKey, currentTick);
            return true;
        }
        Long lastTick = player.lastClueTick.get(clueKey);
        if (lastTick != null && currentTick - lastTick < CLUE_REPEAT_COOLDOWN_TICKS) {
            return false;
        }
        player.lastClueTick.put(clueKey, currentTick);
        return true;
    }

    /**
     * Returns true at most once per unchanged stage/state when a player has stalled for
     * {@value #STALL_TICKS_BEFORE_HINT} ticks without progress. Never loops repeatedly while the
     * player remains in the same state.
     */
    public boolean shouldSendStallHint(UUID playerId, String stageStateKey, long currentTick) {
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
        player.lastStallStateKey = stageStateKey;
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
}
