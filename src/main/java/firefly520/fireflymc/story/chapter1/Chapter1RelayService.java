package firefly520.fireflymc.story.chapter1;

import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryEncounterCheckpoint;
import firefly520.fireflymc.story.progress.StoryProgress;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * Server-authoritative state machine for Chapter 1's relay station fixtures across Stages 1-5:
 * false loopback contrast, sole power bus protection with lossless reset, dual-notch calibration,
 * simulated power-cut recovery, idempotent personal formal transmission, anonymous speaker vs
 * formal receipt verification, and short-term multiplayer bench leases.
 */
public final class Chapter1RelayService {
    public static final int[] LOW_CRANK_NOTCHES = {5, 9, 12};
    public static final int[] HIGH_CRANK_NOTCHES = {6, 10, 13};
    public static final int PRIMARY_CALIBRATION_NOTCH = 7;
    public static final int SECOND_CALIBRATION_NOTCH = 11;
    public static final int RECOVERY_CALIBRATION_NOTCH = 14;
    public static final long BENCH_LEASE_TICKS = 300L; // 15 seconds
    public static final long ERROR_MESSAGE_COOLDOWN_TICKS = 20L * 10L; // 10s repeat-error throttle

    public static final String FAULT_BACKFEED = "BACKFEED";
    public static final String FAULT_VOLTAGE_LOSS = "VOLTAGE_LOSS";

    public enum BenchGroup {
        LOW_TERMINAL,
        HIGH_TERMINAL,
        HOST_CONSOLE,
        RECEIPT_CONSOLE
    }

    public record BenchLease(UUID holderId, String holderName, long expiresAtTick) {}

    public enum InteractionOutcome {
        HANDLED_PROGRESS,
        HANDLED_FAILED_TRY,
        HANDLED_BUSY,
        IGNORED
    }

    /** Narrow server-thread port keeping all relay mechanics pure and unit-testable. */
    public interface RelayPort {
        UUID playerId();

        String playerName();

        StoryProgress progress();

        StoryDifficultyContext difficulty();

        long currentTick();

        String stationCode();

        void emitStoryEvent(ResourceLocation eventId);

        void sendMessage(Component message);

        default void updateLowTerminalVisuals(int crankPower, boolean remoteOpen, int displayValue, boolean bulbLit) {}

        default void updateHighTerminalVisuals(int crankPower, boolean remoteOpen, int displayValue, boolean bulbLit) {}

        default void updateHostConsoleVisuals(
            boolean bypassIsolated,
            int busTarget,
            boolean cogCoupled,
            boolean faultVoltageLoss,
            int mainlineDisplay,
            int bypassDisplay,
            boolean formalSent
        ) {}

        default void updateReceiptVisuals(boolean bulbLit, int displayValue) {}

        default void emitSpeakerPulse(Component statusText) {}
    }

    private final Map<BenchGroup, BenchLease> activeLeases = new EnumMap<>(BenchGroup.class);
    private final Map<UUID, Map<String, Long>> lastErrorTickByPlayer = new HashMap<>();

    public Optional<BenchLease> currentLease(BenchGroup group, long currentTick) {
        BenchLease lease = activeLeases.get(group);
        if (lease == null || currentTick >= lease.expiresAtTick()) {
            activeLeases.remove(group);
            return Optional.empty();
        }
        return Optional.of(lease);
    }

    public void releaseAllLeases(UUID playerId) {
        activeLeases.entrySet().removeIf(entry -> entry.getValue().holderId().equals(playerId));
        lastErrorTickByPlayer.remove(playerId);
    }

    public void clearAllLeases() {
        activeLeases.clear();
        lastErrorTickByPlayer.clear();
    }

    public static boolean claimStationAnnouncement(StoryProgress progress, String fingerprint) {
        CompoundTag state = loadState(progress);
        if (fingerprint.equals(state.getString("station_announced_pos"))) {
            return false;
        }
        state.putString("station_announced_pos", fingerprint);
        saveState(progress, state);
        return true;
    }

    public static boolean claimStage3EntryHint(StoryProgress progress) {
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s3_entry_hint_shown")) {
            return false;
        }
        state.putBoolean("s3_entry_hint_shown", true);
        saveState(progress, state);
        return true;
    }

    public static boolean claimStage3SubmitReadyPrompt(StoryProgress progress) {
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s3_submit_ready_prompt_shown")) {
            return false;
        }
        state.putBoolean("s3_submit_ready_prompt_shown", true);
        saveState(progress, state);
        return true;
    }

    public static boolean hasLowProof(StoryProgress progress) {
        return loadState(progress).getBoolean("s3_low_proven");
    }

    public static boolean hasHighProof(StoryProgress progress) {
        return loadState(progress).getBoolean("s3_high_proven");
    }

    public static boolean hasReverseProof(StoryProgress progress) {
        return loadState(progress).getBoolean("s3_reverse_proven");
    }

    public static boolean isStage3VerdictAccepted(StoryProgress progress) {
        return loadState(progress).getBoolean("s3_verdict_accepted");
    }

    public static boolean isStage3ReadyToSubmit(StoryProgress progress, StoryDifficultyTier tier) {
        if (!hasLowProof(progress) || !hasHighProof(progress)) {
            return false;
        }
        if (isHardOrHardcore(tier) && !hasReverseProof(progress)) {
            return false;
        }
        return !isStage3VerdictAccepted(progress);
    }

    public static String stage3StateKey(StoryProgress progress, StoryDifficultyTier tier) {
        boolean low = hasLowProof(progress);
        boolean high = hasHighProof(progress);
        boolean reverse = hasReverseProof(progress);
        boolean hard = isHardOrHardcore(tier);
        return "ch1:s3:low=" + low + ":high=" + high + ":rev=" + reverse + ":hard=" + hard;
    }

    public static String stage3StallHintLangKey(StoryProgress progress, StoryDifficultyTier tier) {
        if (!hasLowProof(progress)) {
            return "story.fireflymc.chapter1.s3.stall_need_low";
        }
        if (!hasHighProof(progress)) {
            return "story.fireflymc.chapter1.s3.stall_need_high";
        }
        if (isHardOrHardcore(tier) && !hasReverseProof(progress)) {
            return "story.fireflymc.chapter1.s3.stall_need_reverse";
        }
        return "story.fireflymc.chapter1.s3.stall_ready_submit";
    }

    public static boolean isReceiptClaimed(StoryProgress progress) {
        return loadState(progress).getBoolean("s5_receipt_claimed");
    }

    public static boolean isFormalSent(StoryProgress progress) {
        return loadState(progress).getBoolean("s4_formal_sent");
    }

    public static Optional<String> formalSendSequence(StoryProgress progress) {
        CompoundTag state = loadState(progress);
        if (!state.getBoolean("s4_formal_sent")) {
            return Optional.empty();
        }
        int seq = state.getInt("s4_send_sequence");
        return seq > 0 ? Optional.of(String.format("%04d", seq)) : Optional.empty();
    }

    public InteractionOutcome interact(Chapter1FixtureRole role, RelayPort port) {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(port, "port");

        StoryProgress progress = port.progress();
        if (!Chapter1Entry.isEligible(progress)) {
            sendThrottled(port, "not_eligible",
                Component.translatable("story.fireflymc.chapter1.site.not_eligible")
                    .withStyle(ChatFormatting.YELLOW));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }

        return switch (role) {
            case S1_ARRIVAL_LANTERN -> handleS1Arrival(port);
            case S2_CACHE_BOARD -> handleS2CacheBoard(port);
            case S2_MAINTENANCE_POD -> handleS2MaintenancePod(port);
            // Stage 3: Two Terminals + Reverse Relayer + Host Verdict
            case S3_LOW_CRANK -> handleS3LowCrank(port);
            case S3_LOW_REMOTE_SWITCH -> handleS3LowRemoteSwitch(port);
            case S3_LOW_DISPLAY, S3_LOW_ILLUMINATOR, S3_LOW_BULB -> handleS3LowInspect(port);
            case S3_HIGH_CRANK -> handleS3HighCrank(port);
            case S3_HIGH_REMOTE_SWITCH -> handleS3HighRemoteSwitch(port);
            case S3_HIGH_DISPLAY, S3_HIGH_ILLUMINATOR, S3_HIGH_BULB -> handleS3HighInspect(port);
            case S3_REVERSE_RELAYER -> handleS3ReverseRelayer(port);
            case S3_HOST_VERDICT -> handleS3HostVerdict(port);
            // Stage 4: Sole Power Bus + Isolation + Cog Shaft + Calibration + Formal Send
            case S4_BYPASS_ISOLATOR -> handleS4BypassIsolator(port);
            case S4_POWER_BUS_SWITCH -> handleS4PowerBusSwitch(port);
            case S4_COG_COUPLER -> handleS4CogCoupler(port);
            case S4_CALIBRATION_CRANK -> handleS4CalibrationCrank(port);
            case S4_PROTECTION_RESET -> handleS4ProtectionReset(port);
            case S4_OUTAGE_BREAKER -> handleS4OutageBreaker(port);
            case S4_FORMAL_SEND_BUTTON -> handleS4FormalSend(port);
            case S4_BUS_ILLUMINATOR, S4_MAINLINE_DISPLAY, S4_BYPASS_DISPLAY -> handleS4ReadoutInspect(port);
            // Stage 5: Speaker, Stale Cache Trap, Read-Only Re-check & Formal Receipt
            case S5_SPEAKER -> handleS5Speaker(port);
            case S5_STALE_CACHE_BUTTON -> handleS5StaleCache(port);
            case S5_READONLY_RECHECK -> handleS5ReadonlyRecheck(port);
            case S5_RECEIPT_LAMP, S5_RECEIPT_DISPLAY -> handleS5InspectReceipt(port);
            case S5_RECEIPT_CONSOLE -> handleS5ReceiptConsole(port);
        };
    }

    // ---- Stage 1 & 2 ----

    public InteractionOutcome handleS1Arrival(RelayPort port) {
        StoryProgress progress = port.progress();
        if (progress.getQuestState(Chapter1Ids.QUEST_FIND_STATION) == QuestState.ACTIVE) {
            CompoundTag state = loadState(progress);
            state.putBoolean("s1_arrived", true);
            saveState(progress, state);
            port.sendMessage(Component.translatable(
                "story.fireflymc.chapter1.site.arrival_lamp", port.stationCode())
                .withStyle(ChatFormatting.AQUA));
            port.emitStoryEvent(Chapter1Ids.EVT_S1_REACH_STATION);
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        port.sendMessage(Component.translatable(
            "story.fireflymc.chapter1.site.arrival_lamp", port.stationCode())
            .withStyle(ChatFormatting.GRAY));
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS2CacheBoard(RelayPort port) {
        StoryProgress progress = port.progress();
        if (progress.getQuestState(Chapter1Ids.QUEST_FIND_STATION) == QuestState.ACTIVE) {
            handleS1Arrival(port);
        }
        String key = switch (port.difficulty().tier()) {
            case PEACEFUL -> "story.fireflymc.chapter1.site.cache_board_peaceful";
            case EASY -> "story.fireflymc.chapter1.site.cache_board_easy";
            case NORMAL -> "story.fireflymc.chapter1.site.cache_board_normal";
            case HARD, HARDCORE -> "story.fireflymc.chapter1.site.cache_board_hard";
        };
        CompoundTag state = loadState(progress);
        boolean firstRead = !state.getBoolean("s2_board_read");
        state.putBoolean("s2_board_read", true);
        saveState(progress, state);
        if (firstRead) {
            port.sendMessage(Component.translatable(key).withStyle(ChatFormatting.AQUA));
        } else {
            sendThrottled(port, "s2_cache_board", Component.translatable(key).withStyle(ChatFormatting.AQUA));
        }
        if (progress.getQuestState(Chapter1Ids.QUEST_FIRST_MEETING) == QuestState.ACTIVE) {
            port.emitStoryEvent(Chapter1Ids.EVT_S2_READ_CACHE_BOARD);
        }
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS2MaintenancePod(RelayPort port) {
        sendThrottled(port, "s2_maintenance_pod",
            Component.translatable("story.fireflymc.chapter1.site.maintenance_pod")
                .withStyle(ChatFormatting.AQUA));
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    // ---- Stage 3: False Loopback Contrast ----

    private InteractionOutcome handleS3LowRemoteSwitch(RelayPort port) {
        if (!isStage3OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.LOW_TERMINAL, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        boolean open = !state.getBoolean("s3_low_remote_open");
        state.putBoolean("s3_low_remote_open", open);
        int currentCrank = state.getInt("s3_low_crank");
        boolean bulbLit = state.getBoolean("s3_low_bulb_lit");
        saveState(port.progress(), state);

        // Lowland bypass STILL echoes currentCrank even when remote is open; device visuals are the feedback.
        port.updateLowTerminalVisuals(currentCrank, open, currentCrank, bulbLit);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS3LowCrank(RelayPort port) {
        if (!isStage3OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.LOW_TERMINAL, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        int idx = state.getInt("s3_low_crank_idx");
        int notch = LOW_CRANK_NOTCHES[idx % LOW_CRANK_NOTCHES.length];
        state.putInt("s3_low_crank_idx", idx + 1);
        state.putInt("s3_low_crank", notch);
        state.putBoolean("s3_low_bulb_lit", true);
        boolean remoteOpen = state.getBoolean("s3_low_remote_open");

        if (!remoteOpen) {
            state.putInt("s3_low_closed_val", notch);
            saveState(port.progress(), state);
            port.updateLowTerminalVisuals(notch, false, notch, true);
            return InteractionOutcome.HANDLED_PROGRESS;
        }

        // Remote is OPEN (voltage loss): Lowland false loopback echoes the new notch anyway!
        int closedBaseline = state.getInt("s3_low_closed_val");
        port.updateLowTerminalVisuals(notch, true, notch, true);
        if (closedBaseline > 0 && notch != closedBaseline) {
            boolean newlyProven = !state.getBoolean("s3_low_proven");
            state.putBoolean("s3_low_proven", true);
            saveState(port.progress(), state);
            releaseLease(BenchGroup.LOW_TERMINAL, port.playerId());
            if (newlyProven) {
                port.sendMessage(Component.translatable(
                    "story.fireflymc.chapter1.s3.low_loopback_proven", notch, notch)
                    .withStyle(ChatFormatting.GREEN));
                port.emitStoryEvent(Chapter1Ids.EVT_S3_LOW_LOOPBACK_PROOF);
            }
            return InteractionOutcome.HANDLED_PROGRESS;
        }

        saveState(port.progress(), state);
        if (!state.getBoolean("s3_low_proven")) {
            sendThrottled(port, "s3_low_need_baseline", Component.translatable(
                "story.fireflymc.chapter1.s3.low_crank_open_first")
                .withStyle(ChatFormatting.YELLOW));
        }
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS3LowInspect(RelayPort port) {
        if (!isStage3OrLater(port.progress())) {
            return stageLocked(port);
        }
        CompoundTag state = loadState(port.progress());
        boolean open = state.getBoolean("s3_low_remote_open");
        int crank = state.getInt("s3_low_crank");
        boolean bulbLit = state.getBoolean("s3_low_bulb_lit");
        port.updateLowTerminalVisuals(crank, open, crank, bulbLit);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS3HighRemoteSwitch(RelayPort port) {
        if (!isStage3OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HIGH_TERMINAL, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        boolean open = !state.getBoolean("s3_high_remote_open");
        state.putBoolean("s3_high_remote_open", open);
        int currentCrank = state.getInt("s3_high_crank");
        boolean bulbLit = state.getBoolean("s3_high_bulb_lit");
        saveState(port.progress(), state);

        // True external line drops Crystal Display to 0 while Copper Bulb retains latched state; visuals are the feedback.
        int liveDisplay = open ? 0 : currentCrank;
        port.updateHighTerminalVisuals(currentCrank, open, liveDisplay, bulbLit);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS3HighCrank(RelayPort port) {
        if (!isStage3OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HIGH_TERMINAL, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        int idx = state.getInt("s3_high_crank_idx");
        int notch = HIGH_CRANK_NOTCHES[idx % HIGH_CRANK_NOTCHES.length];
        state.putInt("s3_high_crank_idx", idx + 1);
        state.putInt("s3_high_crank", notch);
        boolean remoteOpen = state.getBoolean("s3_high_remote_open");

        if (!remoteOpen) {
            state.putInt("s3_high_closed_val", notch);
            state.putBoolean("s3_high_bulb_lit", true);
            saveState(port.progress(), state);
            port.updateHighTerminalVisuals(notch, false, notch, true);
            return InteractionOutcome.HANDLED_PROGRESS;
        }

        // Remote is OPEN: live Crystal Display stays 0 while Copper Bulb retains prior pulse!
        int closedBaseline = state.getInt("s3_high_closed_val");
        boolean bulbLit = state.getBoolean("s3_high_bulb_lit");
        port.updateHighTerminalVisuals(notch, true, 0, bulbLit);
        if (closedBaseline > 0 && notch != closedBaseline) {
            boolean newlyProven = !state.getBoolean("s3_high_proven");
            state.putBoolean("s3_high_proven", true);
            saveState(port.progress(), state);
            releaseLease(BenchGroup.HIGH_TERMINAL, port.playerId());
            if (newlyProven) {
                port.sendMessage(Component.translatable(
                    "story.fireflymc.chapter1.s3.high_crank_open_proven", notch)
                    .withStyle(ChatFormatting.GREEN));
                port.emitStoryEvent(Chapter1Ids.EVT_S3_HIGH_EXTERNAL_PROOF);
            }
            return InteractionOutcome.HANDLED_PROGRESS;
        }

        saveState(port.progress(), state);
        if (!state.getBoolean("s3_high_proven")) {
            sendThrottled(port, "s3_high_need_baseline", Component.translatable(
                "story.fireflymc.chapter1.s3.high_crank_open_first")
                .withStyle(ChatFormatting.YELLOW));
        }
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS3HighInspect(RelayPort port) {
        if (!isStage3OrLater(port.progress())) {
            return stageLocked(port);
        }
        CompoundTag state = loadState(port.progress());
        boolean open = state.getBoolean("s3_high_remote_open");
        int crank = state.getInt("s3_high_crank");
        boolean bulbLit = state.getBoolean("s3_high_bulb_lit");
        int liveDisplay = open ? 0 : crank;
        port.updateHighTerminalVisuals(crank, open, liveDisplay, bulbLit);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS3ReverseRelayer(RelayPort port) {
        if (!isStage3OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HIGH_TERMINAL, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        if (!state.getBoolean("s3_low_proven") || !state.getBoolean("s3_high_proven")) {
            sendThrottled(port, "s3_reverse_need_both",
                Component.translatable("story.fireflymc.chapter1.s3.reverse_need_both")
                    .withStyle(ChatFormatting.YELLOW));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        if (state.getBoolean("s3_reverse_proven")) {
            releaseLease(BenchGroup.HIGH_TERMINAL, port.playerId());
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        state.putBoolean("s3_reverse_proven", true);
        saveState(port.progress(), state);
        releaseLease(BenchGroup.HIGH_TERMINAL, port.playerId());
        port.sendMessage(Component.translatable("story.fireflymc.chapter1.s3.reverse_proven")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(Chapter1Ids.EVT_S3_REVERSE_RELAY_PROOF);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS3HostVerdict(RelayPort port) {
        if (!isStage3OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HOST_CONSOLE, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        List<Component> missing = new ArrayList<>();
        if (!state.getBoolean("s3_low_proven")) {
            missing.add(Component.translatable("story.fireflymc.chapter1.s3.verdict_missing_low"));
        }
        if (!state.getBoolean("s3_high_proven")) {
            missing.add(Component.translatable("story.fireflymc.chapter1.s3.verdict_missing_high"));
        }
        if (isHardOrHardcore(port.difficulty().tier()) && !state.getBoolean("s3_reverse_proven")) {
            missing.add(Component.translatable("story.fireflymc.chapter1.s3.verdict_missing_reverse"));
        }
        if (!missing.isEmpty()) {
            sendThrottled(port, "s3_verdict_incomplete:" + missing.size(), Component.translatable(
                "story.fireflymc.chapter1.s3.verdict_incomplete", joinComponents(missing))
                .withStyle(ChatFormatting.YELLOW));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }

        if (state.getBoolean("s3_verdict_accepted")) {
            releaseLease(BenchGroup.HOST_CONSOLE, port.playerId());
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        state.putBoolean("s3_verdict_accepted", true);
        saveState(port.progress(), state);
        releaseLease(BenchGroup.HOST_CONSOLE, port.playerId());
        port.sendMessage(Component.translatable("story.fireflymc.chapter1.s3.verdict_accepted")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(Chapter1Ids.EVT_S3_SUBMIT_VERDICT);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    // ---- Stage 4: Sole Power Bus, Protection Reset, Calibration & Idempotent Formal Send ----

    private InteractionOutcome handleS4BypassIsolator(RelayPort port) {
        if (!isStage4OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HOST_CONSOLE, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        if (isFaultLatched(state, port)) {
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        boolean isolated = !state.getBoolean("s4_bypass_isolated");
        state.putBoolean("s4_bypass_isolated", isolated);
        if (!isolated && state.getInt("s4_bus_target") == 2) {
            // Reconnecting bypass while external bus is live triggers BACKFEED protection!
            return tripFault(state, FAULT_BACKFEED, port);
        }
        saveState(port.progress(), state);
        syncHostVisuals(state, port);
        port.sendMessage(Component.translatable(
            isolated
                ? "story.fireflymc.chapter1.s4.bypass_isolated"
                : "story.fireflymc.chapter1.s4.bypass_reconnected")
            .withStyle(isolated ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        maybeEmitIsolateAndBus(state, port);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4PowerBusSwitch(RelayPort port) {
        if (!isStage4OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HOST_CONSOLE, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        if (isFaultLatched(state, port)) {
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        if (!state.getBoolean("s4_bypass_isolated")) {
            // Powering up the sole bus before isolating the bypass trips BACKFEED!
            return tripFault(state, FAULT_BACKFEED, port);
        }
        int nextTarget = state.getInt("s4_bus_target") == 2 ? 0 : 2;
        state.putInt("s4_bus_target", nextTarget);
        saveState(port.progress(), state);
        syncHostVisuals(state, port);
        port.sendMessage(Component.translatable(
            nextTarget == 2
                ? "story.fireflymc.chapter1.s4.bus_assigned_external"
                : "story.fireflymc.chapter1.s4.bus_off")
            .withStyle(nextTarget == 2 ? ChatFormatting.GREEN : ChatFormatting.AQUA));
        maybeEmitIsolateAndBus(state, port);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4CogCoupler(RelayPort port) {
        if (!isStage4OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HOST_CONSOLE, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        if (isFaultLatched(state, port)) {
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s4_cog_coupled", true);
        saveState(port.progress(), state);
        syncHostVisuals(state, port);
        port.sendMessage(Component.translatable("story.fireflymc.chapter1.s4.cog_coupled")
            .withStyle(ChatFormatting.GREEN));
        maybeEmitIsolateAndBus(state, port);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4ProtectionReset(RelayPort port) {
        if (!isStage4OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HOST_CONSOLE, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        // Lossless reset: clears ONLY fault latch & live bus feed; Stage 3 proof & valid steps stay!
        state.putString("s4_fault_code", "");
        state.putInt("s4_bus_target", 0);
        saveState(port.progress(), state);
        syncHostVisuals(state, port);
        releaseLease(BenchGroup.HOST_CONSOLE, port.playerId());
        port.sendMessage(Component.translatable("story.fireflymc.chapter1.s4.reset_ok")
            .withStyle(ChatFormatting.AQUA));
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4CalibrationCrank(RelayPort port) {
        if (!isStage4OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HOST_CONSOLE, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        if (isFaultLatched(state, port)) {
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        if (!state.getBoolean("s4_bypass_isolated")) {
            return tripFault(state, FAULT_BACKFEED, port);
        }
        if (state.getInt("s4_bus_target") != 2 || !state.getBoolean("s4_cog_coupled")) {
            return tripFault(state, FAULT_VOLTAGE_LOSS, port);
        }

        StoryDifficultyTier tier = port.difficulty().tier();

        // Hard/Hardcore recovery verification after simulated power cut
        if (state.getBoolean("s4_outage_tripped")) {
            state.putBoolean("s4_outage_tripped", false);
            state.putBoolean("s4_outage_recovered", true);
            state.putInt("s4_last_cal_notch", RECOVERY_CALIBRATION_NOTCH);
            saveState(port.progress(), state);
            syncHostVisuals(state, port);
            port.sendMessage(Component.translatable(
                "story.fireflymc.chapter1.s4.outage_recovered", RECOVERY_CALIBRATION_NOTCH)
                .withStyle(ChatFormatting.GREEN));
            port.emitStoryEvent(Chapter1Ids.EVT_S4_OUTAGE_RECOVERY_VERIFY);
            return InteractionOutcome.HANDLED_PROGRESS;
        }

        // Primary calibration notch
        if (state.getInt("s4_primary_notch") == 0) {
            state.putInt("s4_primary_notch", PRIMARY_CALIBRATION_NOTCH);
            state.putInt("s4_last_cal_notch", PRIMARY_CALIBRATION_NOTCH);
            saveState(port.progress(), state);
            syncHostVisuals(state, port);
            Component nextPrompt = isNormalOrHigher(tier)
                ? Component.translatable("story.fireflymc.chapter1.s4.primary_next_second", SECOND_CALIBRATION_NOTCH)
                : Component.translatable("story.fireflymc.chapter1.s4.primary_next_send");
            port.sendMessage(Component.translatable(
                "story.fireflymc.chapter1.s4.primary_ok",
                PRIMARY_CALIBRATION_NOTCH, PRIMARY_CALIBRATION_NOTCH, nextPrompt)
                .withStyle(ChatFormatting.GREEN));
            port.emitStoryEvent(Chapter1Ids.EVT_S4_PRIMARY_CALIBRATE);
            return InteractionOutcome.HANDLED_PROGRESS;
        }

        // Second distinct calibration notch (required on Normal, Hard, Hardcore; also safe to perform early)
        if (state.getInt("s4_second_notch") == 0) {
            state.putInt("s4_second_notch", SECOND_CALIBRATION_NOTCH);
            state.putInt("s4_last_cal_notch", SECOND_CALIBRATION_NOTCH);
            saveState(port.progress(), state);
            syncHostVisuals(state, port);
            Component nextPrompt = isHardOrHardcore(tier)
                ? Component.translatable("story.fireflymc.chapter1.s4.second_next_outage")
                : Component.translatable("story.fireflymc.chapter1.s4.second_next_send");
            port.sendMessage(Component.translatable(
                "story.fireflymc.chapter1.s4.second_ok",
                SECOND_CALIBRATION_NOTCH, SECOND_CALIBRATION_NOTCH, nextPrompt)
                .withStyle(ChatFormatting.GREEN));
            port.emitStoryEvent(Chapter1Ids.EVT_S4_SECOND_NOTCH_VERIFY);
            return InteractionOutcome.HANDLED_PROGRESS;
        }

        // Already calibrated both notches: show current clean tracking.
        int notch = state.getInt("s4_last_cal_notch");
        syncHostVisuals(state, port);
        port.sendMessage(Component.translatable(
            "story.fireflymc.chapter1.s4.second_ok",
            notch, notch,
            isHardOrHardcore(tier) && !state.getBoolean("s4_outage_recovered")
                ? Component.translatable("story.fireflymc.chapter1.s4.second_next_outage")
                : Component.translatable("story.fireflymc.chapter1.s4.second_next_send")
        ).withStyle(ChatFormatting.AQUA));
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4OutageBreaker(RelayPort port) {
        if (!isStage4OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HOST_CONSOLE, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        if (isFaultLatched(state, port)) {
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        if (state.getInt("s4_second_notch") == 0) {
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.s4.outage_need_second")
                .withStyle(ChatFormatting.YELLOW));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        // Simulated power cut: drop bus to OFF (0) and mark outage awaiting power restoration + crank re-check.
        state.putInt("s4_bus_target", 0);
        state.putBoolean("s4_outage_tripped", true);
        saveState(port.progress(), state);
        syncHostVisuals(state, port);
        port.sendMessage(Component.translatable("story.fireflymc.chapter1.s4.outage_tripped")
            .withStyle(ChatFormatting.GOLD));
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4FormalSend(RelayPort port) {
        if (!isStage4OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.HOST_CONSOLE, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());

        // Idempotent formal send: never generates a second sequence or resets existing send!
        if (state.getBoolean("s4_formal_sent")) {
            String seq = String.format("%04d", state.getInt("s4_send_sequence"));
            releaseLease(BenchGroup.HOST_CONSOLE, port.playerId());
            port.sendMessage(Component.translatable(
                "story.fireflymc.chapter1.s4.send_idempotent", port.stationCode(), seq)
                .withStyle(ChatFormatting.AQUA));
            port.emitStoryEvent(Chapter1Ids.EVT_S4_FORMAL_SEND);
            return InteractionOutcome.HANDLED_PROGRESS;
        }

        if (isFaultLatched(state, port)) {
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        if (!state.getBoolean("s4_bypass_isolated")) {
            return tripFault(state, FAULT_BACKFEED, port);
        }
        if (state.getInt("s4_bus_target") != 2 || !state.getBoolean("s4_cog_coupled")) {
            return tripFault(state, FAULT_VOLTAGE_LOSS, port);
        }

        StoryDifficultyTier tier = port.difficulty().tier();
        List<Component> missing = new ArrayList<>();
        if (state.getInt("s4_primary_notch") == 0) {
            missing.add(Component.translatable("story.fireflymc.chapter1.s4.send_missing_primary"));
        }
        if (isNormalOrHigher(tier) && state.getInt("s4_second_notch") == 0) {
            missing.add(Component.translatable("story.fireflymc.chapter1.s4.send_missing_second"));
        }
        if (isHardOrHardcore(tier) && !state.getBoolean("s4_outage_recovered")) {
            missing.add(Component.translatable("story.fireflymc.chapter1.s4.send_missing_outage"));
        }
        if (!missing.isEmpty()) {
            sendThrottled(port, "s4_send_not_ready:" + missing.size(), Component.translatable(
                "story.fireflymc.chapter1.s4.send_not_ready", joinComponents(missing))
                .withStyle(ChatFormatting.YELLOW));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }

        int seqNum = computePersonalSequence(port.playerId());
        String seqStr = String.format("%04d", seqNum);
        state.putBoolean("s4_formal_sent", true);
        state.putInt("s4_send_sequence", seqNum);
        saveState(port.progress(), state);
        syncHostVisuals(state, port);
        port.updateReceiptVisuals(true, state.getInt("s4_last_cal_notch"));
        releaseLease(BenchGroup.HOST_CONSOLE, port.playerId());

        port.sendMessage(Component.translatable(
            "story.fireflymc.chapter1.s4.send_success", port.stationCode(), seqStr)
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(Chapter1Ids.EVT_S4_FORMAL_SEND);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4ReadoutInspect(RelayPort port) {
        if (!isStage4OrLater(port.progress())) {
            return stageLocked(port);
        }
        CompoundTag state = loadState(port.progress());
        syncHostVisuals(state, port);
        if (!state.getString("s4_fault_code").isEmpty()) {
            sendThrottled(port, "s4_fault_locked:" + state.getString("s4_fault_code"), Component.translatable(
                "story.fireflymc.chapter1.s4.fault_locked", localizedFaultName(state.getString("s4_fault_code")))
                .withStyle(ChatFormatting.RED));
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        int notch = state.getInt("s4_last_cal_notch");
        sendThrottled(port, "s4_readout_status", Component.translatable(
            "story.fireflymc.chapter1.s4.readout_status",
            port.stationCode(),
            state.getInt("s4_bus_target") == 2 ? notch : 0,
            Component.translatable(state.getBoolean("s4_bypass_isolated")
                ? "story.fireflymc.chapter1.s4.state_isolated"
                : "story.fireflymc.chapter1.s4.state_connected")
        ).withStyle(ChatFormatting.AQUA));
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    // ---- Stage 5: Anonymous Speaker, Stale Cache Trap, Read-Only Re-check & Formal Receipt ----

    private InteractionOutcome handleS5Speaker(RelayPort port) {
        Component tone = Component.translatable("story.fireflymc.chapter1.s5.speaker_tone")
            .withStyle(ChatFormatting.GRAY);
        port.emitSpeakerPulse(tone);
        sendThrottled(port, "s5_speaker", tone);
        // Intentionally NEVER advances receipt verification or emits any story event!
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS5StaleCache(RelayPort port) {
        if (!isStage5OrLater(port.progress())) {
            return stageLocked(port);
        }
        CompoundTag state = loadState(port.progress());
        if (!state.getBoolean("s4_formal_sent")) {
            sendThrottled(port, "s5_need_send", Component.translatable("story.fireflymc.chapter1.s5.receipt_need_send")
                .withStyle(ChatFormatting.YELLOW));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        // Misread clears ONLY local inspection flag; server-saved formal send & sequence stay intact!
        state.putBoolean("s5_inspected_receipt", false);
        saveState(port.progress(), state);
        String seqStr = String.format("%04d", state.getInt("s4_send_sequence"));
        sendThrottled(port, "s5_stale_cache", Component.translatable(
            "story.fireflymc.chapter1.s5.stale_cache_rejected", port.stationCode(), seqStr)
            .withStyle(ChatFormatting.RED));
        return InteractionOutcome.HANDLED_FAILED_TRY;
    }

    private InteractionOutcome handleS5ReadonlyRecheck(RelayPort port) {
        if (!isStage5OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.RECEIPT_CONSOLE, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        if (!state.getBoolean("s4_formal_sent")) {
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.s5.receipt_need_send")
                .withStyle(ChatFormatting.YELLOW));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        if (!state.getBoolean("s4_bypass_isolated")) {
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.s5.readonly_need_isolation")
                .withStyle(ChatFormatting.RED));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        if (state.getBoolean("s5_readonly_ok")) {
            releaseLease(BenchGroup.RECEIPT_CONSOLE, port.playerId());
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        state.putBoolean("s5_readonly_ok", true);
        saveState(port.progress(), state);
        port.updateReceiptVisuals(true, Math.max(PRIMARY_CALIBRATION_NOTCH, state.getInt("s4_last_cal_notch")));
        releaseLease(BenchGroup.RECEIPT_CONSOLE, port.playerId());
        port.sendMessage(Component.translatable("story.fireflymc.chapter1.s5.readonly_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(Chapter1Ids.EVT_S5_READONLY_RECHECK);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS5InspectReceipt(RelayPort port) {
        if (!isStage5OrLater(port.progress())) {
            return stageLocked(port);
        }
        CompoundTag state = loadState(port.progress());
        if (!state.getBoolean("s4_formal_sent")) {
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.s5.receipt_need_send")
                .withStyle(ChatFormatting.YELLOW));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        int displayVal = Math.max(PRIMARY_CALIBRATION_NOTCH, state.getInt("s4_last_cal_notch"));
        String seqStr = String.format("%04d", state.getInt("s4_send_sequence"));
        state.putBoolean("s5_inspected_receipt", true);
        saveState(port.progress(), state);
        port.updateReceiptVisuals(true, displayVal);
        port.sendMessage(Component.translatable(
            "story.fireflymc.chapter1.s5.receipt_inspect", displayVal, port.stationCode(), seqStr)
            .withStyle(ChatFormatting.AQUA));
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS5ReceiptConsole(RelayPort port) {
        if (!isStage5OrLater(port.progress())) {
            return stageLocked(port);
        }
        if (!acquireLease(BenchGroup.RECEIPT_CONSOLE, port)) {
            return InteractionOutcome.HANDLED_BUSY;
        }
        CompoundTag state = loadState(port.progress());
        if (!state.getBoolean("s4_formal_sent")) {
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.s5.receipt_need_send")
                .withStyle(ChatFormatting.YELLOW));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        String seqStr = String.format("%04d", state.getInt("s4_send_sequence"));
        if (state.getBoolean("s5_receipt_claimed")) {
            releaseLease(BenchGroup.RECEIPT_CONSOLE, port.playerId());
            port.sendMessage(Component.translatable(
                "story.fireflymc.chapter1.s5.receipt_already_claimed", port.stationCode(), seqStr)
                .withStyle(ChatFormatting.AQUA));
            port.emitStoryEvent(Chapter1Ids.EVT_S5_CLAIM_RECEIPT);
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (isHardOrHardcore(port.difficulty().tier()) && !state.getBoolean("s5_readonly_ok")) {
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.s5.receipt_need_readonly")
                .withStyle(ChatFormatting.YELLOW));
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        if (!state.getBoolean("s5_inspected_receipt")) {
            // First click shows dual-indicator + station ID + new sequence readout so player contrasts before claiming.
            return handleS5InspectReceipt(port);
        }

        state.putBoolean("s5_receipt_claimed", true);
        saveState(port.progress(), state);
        releaseLease(BenchGroup.RECEIPT_CONSOLE, port.playerId());
        port.sendMessage(Component.translatable(
            "story.fireflymc.chapter1.s5.receipt_claimed", port.stationCode(), seqStr)
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(Chapter1Ids.EVT_S5_CLAIM_RECEIPT);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    // ---- Helpers ----

    private InteractionOutcome tripFault(CompoundTag state, String faultCode, RelayPort port) {
        state.putString("s4_fault_code", faultCode);
        state.putInt("s4_bus_target", 0);
        saveState(port.progress(), state);
        syncHostVisuals(state, port);
        String msgKey = FAULT_BACKFEED.equals(faultCode)
            ? "story.fireflymc.chapter1.s4.fault_backfeed"
            : "story.fireflymc.chapter1.s4.fault_voltage_loss";
        port.sendMessage(Component.translatable(msgKey).withStyle(ChatFormatting.RED));
        return InteractionOutcome.HANDLED_FAILED_TRY;
    }

    private boolean isFaultLatched(CompoundTag state, RelayPort port) {
        String code = state.getString("s4_fault_code");
        if (!code.isEmpty()) {
            sendThrottled(port, "s4_fault_locked:" + code, Component.translatable(
                "story.fireflymc.chapter1.s4.fault_locked", localizedFaultName(code))
                .withStyle(ChatFormatting.RED));
            return true;
        }
        return false;
    }

    private static Component localizedFaultName(String faultCode) {
        return Component.translatable(FAULT_BACKFEED.equals(faultCode)
            ? "story.fireflymc.chapter1.s4.fault_name_backfeed"
            : "story.fireflymc.chapter1.s4.fault_name_voltage_loss");
    }

    private void maybeEmitIsolateAndBus(CompoundTag state, RelayPort port) {
        if (state.getBoolean("s4_bypass_isolated")
            && state.getInt("s4_bus_target") == 2
            && state.getBoolean("s4_cog_coupled")) {
            if (!state.getBoolean("s4_bus_event_sent")) {
                state.putBoolean("s4_bus_event_sent", true);
                saveState(port.progress(), state);
            }
            port.emitStoryEvent(Chapter1Ids.EVT_S4_ISOLATE_AND_BUS);
        }
    }

    private void syncHostVisuals(CompoundTag state, RelayPort port) {
        boolean isolated = state.getBoolean("s4_bypass_isolated");
        int busTarget = state.getInt("s4_bus_target");
        boolean cogCoupled = state.getBoolean("s4_cog_coupled");
        boolean voltageLost = !state.getString("s4_fault_code").isEmpty()
            || busTarget != 2
            || !cogCoupled
            || state.getBoolean("s4_outage_tripped");
        int mainline = voltageLost ? 0 : state.getInt("s4_last_cal_notch");
        port.updateHostConsoleVisuals(
            isolated,
            busTarget,
            cogCoupled,
            voltageLost,
            mainline,
            0,
            state.getBoolean("s4_formal_sent")
        );
    }

    private boolean acquireLease(BenchGroup group, RelayPort port) {
        long now = port.currentTick();
        Optional<BenchLease> existing = currentLease(group, now);
        if (existing.isPresent() && !existing.get().holderId().equals(port.playerId())) {
            long remSec = Math.max(1L, (existing.get().expiresAtTick() - now + 19L) / 20L);
            sendThrottled(port, "lease_busy:" + group.name(), Component.translatable(
                "story.fireflymc.chapter1.site.lease_busy",
                existing.get().holderName(),
                remSec
            ).withStyle(ChatFormatting.YELLOW));
            return false;
        }
        activeLeases.put(group, new BenchLease(port.playerId(), port.playerName(), now + BENCH_LEASE_TICKS));
        return true;
    }

    private void releaseLease(BenchGroup group, UUID playerId) {
        BenchLease existing = activeLeases.get(group);
        if (existing != null && existing.holderId().equals(playerId)) {
            activeLeases.remove(group);
        }
    }

    private InteractionOutcome stageLocked(RelayPort port) {
        sendThrottled(port, "stage_locked",
            Component.translatable("story.fireflymc.chapter1.site.stage_locked")
                .withStyle(ChatFormatting.YELLOW));
        return InteractionOutcome.HANDLED_FAILED_TRY;
    }

    private void sendThrottled(RelayPort port, String throttleKey, Component message) {
        Map<String, Long> perKey = lastErrorTickByPlayer.computeIfAbsent(
            port.playerId(), ignored -> new HashMap<>());
        Long lastTick = perKey.get(throttleKey);
        long now = port.currentTick();
        if (lastTick != null && now - lastTick < ERROR_MESSAGE_COOLDOWN_TICKS) {
            return;
        }
        perKey.put(throttleKey, now);
        port.sendMessage(message);
    }

    private static boolean isStage3OrLater(StoryProgress progress) {
        return progress.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP) != QuestState.LOCKED;
    }

    private static boolean isStage4OrLater(StoryProgress progress) {
        return progress.getQuestState(Chapter1Ids.QUEST_RESTORE_AND_SEND) != QuestState.LOCKED;
    }

    private static boolean isStage5OrLater(StoryProgress progress) {
        return progress.getQuestState(Chapter1Ids.QUEST_VERIFY_RECEIPT) != QuestState.LOCKED;
    }

    private static int computePersonalSequence(UUID playerId) {
        int raw = Math.floorMod(playerId.hashCode(), 8900) + 1000;
        // Never collide with stale cache sequence #0041 (41 < 1000 already).
        return raw;
    }

    private static Component joinComponents(List<Component> parts) {
        var joined = Component.empty();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                joined.append(Component.literal(" / "));
            }
            joined.append(parts.get(i));
        }
        return joined;
    }

    private static CompoundTag loadState(StoryProgress progress) {
        return progress.encounter(Chapter1Ids.CHECKPOINT_RELAY_STATE)
            .map(StoryEncounterCheckpoint::metadata)
            .orElseGet(CompoundTag::new);
    }

    private static void saveState(StoryProgress progress, CompoundTag meta) {
        progress.putEncounter(
            Chapter1Ids.CHECKPOINT_RELAY_STATE,
            new StoryEncounterCheckpoint("relay", 0.0, 0.0, meta)
        );
    }

    private static boolean isNormalOrHigher(StoryDifficultyTier tier) {
        return tier == StoryDifficultyTier.NORMAL
            || tier == StoryDifficultyTier.HARD
            || tier == StoryDifficultyTier.HARDCORE;
    }

    private static boolean isHardOrHardcore(StoryDifficultyTier tier) {
        return tier == StoryDifficultyTier.HARD || tier == StoryDifficultyTier.HARDCORE;
    }
}
