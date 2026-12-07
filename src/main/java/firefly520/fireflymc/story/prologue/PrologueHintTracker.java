package firefly520.fireflymc.story.prologue;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/**
 * Tiered hint system for the five Prologue stages:
 * <ol>
 *   <li>Initial mistakes explain which physical observation contradicts the site record.</li>
 *   <li>Repeated mistakes (threshold {@value #TARGET_HINT_THRESHOLD}) or prolonged stalls point
 *       directly toward the candidate contraption/fixture without solving it for the player.</li>
 * </ol>
 */
public final class PrologueHintTracker {
    public static final int TARGET_HINT_THRESHOLD = 3;
    public static final long STALL_TICKS_BEFORE_HINT = 20L * 180L; // 3 minutes without progress

    private final Map<UUID, Map<String, Integer>> failureCounts = new HashMap<>();
    private final Map<UUID, Long> lastProgressTick = new HashMap<>();
    private final Map<UUID, Long> lastStallHintTick = new HashMap<>();

    public void recordSuccess(UUID playerId, String stepKey, long currentTick) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(stepKey, "stepKey");
        Map<String, Integer> perStep = failureCounts.get(playerId);
        if (perStep != null) {
            perStep.remove(stepKey);
        }
        lastProgressTick.put(playerId, currentTick);
        lastStallHintTick.remove(playerId);
    }

    /**
     * Records a failed/premature attempt and emits tiered diagnostic feedback:
     * always describes the contradicting phenomenon, and adds the candidate target hint once
     * {@value #TARGET_HINT_THRESHOLD} failures have occurred on the same step.
     */
    public int recordFailureAndHint(
        UUID playerId,
        String stepKey,
        String phenomenonLangKey,
        String targetHintLangKey,
        Consumer<Component> messageSink
    ) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(stepKey, "stepKey");
        int count = failureCounts
            .computeIfAbsent(playerId, ignored -> new HashMap<>())
            .merge(stepKey, 1, Integer::sum);

        messageSink.accept(Component.translatable(
            "story.fireflymc.prologue.site.hint_phenomenon",
            Component.translatable(phenomenonLangKey)
        ).withStyle(ChatFormatting.YELLOW));

        if (count >= TARGET_HINT_THRESHOLD) {
            messageSink.accept(Component.translatable(
                "story.fireflymc.prologue.site.hint_target",
                Component.translatable(targetHintLangKey)
            ).withStyle(ChatFormatting.AQUA));
        }
        return count;
    }

    /** Returns true if a player has stalled long enough to receive a gentle candidate-target nudge. */
    public boolean shouldSendStallHint(UUID playerId, long currentTick) {
        long lastProgress = lastProgressTick.computeIfAbsent(playerId, ignored -> currentTick);
        if (currentTick - lastProgress < STALL_TICKS_BEFORE_HINT) {
            return false;
        }
        long lastNudge = lastStallHintTick.getOrDefault(playerId, Long.MIN_VALUE / 2);
        if (currentTick - lastNudge < STALL_TICKS_BEFORE_HINT) {
            return false;
        }
        lastStallHintTick.put(playerId, currentTick);
        return true;
    }

    public int failureCount(UUID playerId, String stepKey) {
        Map<String, Integer> perStep = failureCounts.get(playerId);
        return perStep == null ? 0 : perStep.getOrDefault(stepKey, 0);
    }

    public void cleanupPlayer(UUID playerId) {
        failureCounts.remove(playerId);
        lastProgressTick.remove(playerId);
        lastStallHintTick.remove(playerId);
    }

    public void clearAll() {
        failureCounts.clear();
        lastProgressTick.clear();
        lastStallHintTick.clear();
    }
}
