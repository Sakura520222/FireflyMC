package firefly520.fireflymc.story.prologue;

import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryEncounterCheckpoint;
import firefly520.fireflymc.story.progress.StoryProgress;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * Server-authoritative state machine for all interactive Prologue contraptions across Stages 1-5.
 *
 * <p>All verified per-player contraption evidence is persisted inside {@link StoryProgress} via the
 * {@link PrologueIds#ENCOUNTER_CONTRAPTION_STATE} checkpoint so death, retreat, disconnects, and
 * difficulty switches never wipe legitimately verified clues or valve states — and already-emitted
 * clue discoveries and success announcements never replay on repeat clicks or relogins.</p>
 */
public final class PrologueContraptionService {
    private final PrologueHintTracker hintTracker;

    public PrologueContraptionService(PrologueHintTracker hintTracker) {
        this.hintTracker = Objects.requireNonNull(hintTracker, "hintTracker");
    }

    /** Outcome returned to the runtime layer so it can update block visuals or move the player. */
    public enum InteractionOutcome {
        HANDLED_PROGRESS,
        HANDLED_FAILED_TRY,
        HANDLED_REQUIRES_ENCOUNTER_START,
        IGNORED
    }

    /** Narrow server-thread callback port keeping contraption rules pure and unit-testable. */
    public interface InteractionPort {
        UUID playerId();

        StoryProgress progress();

        StoryDifficultyContext difficulty();

        long currentTick();

        boolean isWoolGapSealed();

        void emitStoryEvent(ResourceLocation eventId);

        void sendMessage(Component message);

        default void dispenseEchoShard() {}

        default void moveToSafeLedge(int stageNumber) {}

        default void updateMineVisuals(boolean brakeEast, boolean brakeWest, boolean pulleyDone) {}

        default void updateSluiceVisuals(boolean backflowIsolated, boolean lowerLockOpen, boolean bypassRestored) {}

        default void updateRadioVisuals(boolean probed, boolean backupPower) {}

        default void updateAcousticVisuals(boolean forwardOk, boolean reverseOk) {}
    }

    public InteractionOutcome handleWoolPlaced(InteractionPort port) {
        Objects.requireNonNull(port, "port");
        StoryProgress progress = port.progress();
        if (progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK) != QuestState.ACTIVE) {
            return InteractionOutcome.IGNORED;
        }
        if (!port.isWoolGapSealed()) {
            return InteractionOutcome.IGNORED;
        }
        CompoundTag state = loadState(progress);
        boolean newlySealed = !state.getBoolean("s3_wool");
        if (!newlySealed) {
            return InteractionOutcome.IGNORED;
        }
        state.putBoolean("s3_wool", true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), "s3_wool", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s3.wool_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S3_ISOLATE_WOOL);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    public InteractionOutcome interact(PrologueFixtureRole role, InteractionPort port) {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(port, "port");

        InteractionOutcome gate = checkStageGate(role, port);
        if (gate != null) {
            return gate;
        }

        return switch (role) {
            // Stage 1
            case S1_CAMP_BOARD -> handleS1Map(port);
            case S1_INVERTED_SIGN -> handleS1Sign(port);
            case S1_PIER_LANDMARK -> handleS1Pier(port);
            case S1_SLOPE_LANDMARK -> handleS1Slope(port);
            case S1_FORK_STAKE -> handleS1Fork(port);
            case S1_SHAFT_ENTRY -> handleS1Entry(port);
            // Stage 2
            case S2_WORKBENCH_BOARD -> handleS2Workbench(port);
            case S2_BRAKE_EAST -> handleS2BrakeEast(port);
            case S2_BRAKE_WEST -> handleS2BrakeWest(port);
            case S2_BROKEN_SPUR -> handleS2BrokenSpur(port);
            case S2_PULLEY_CRANK -> handleS2Pulley(port);
            case S2_ECHO_VAULT -> handleS2Vault(port);
            // Stage 3
            case S3_WOOL_GAP_1, S3_WOOL_GAP_2 -> handleS3WoolInspect(port);
            case S3_TIMING_ARCHIVE -> handleS3Archive(port);
            case S3_SCULK_TUNER -> handleS3Calibrate(port);
            case S3_FORWARD_CRANK -> handleS3ForwardSend(port);
            case S3_REVERSE_RELAYER -> handleS3ReverseSend(port);
            // Stage 4A: Combat
            case S4_COMBAT_OBSERVE -> handleS4Observe(port);
            case S4_COMBAT_RETREAT -> handleS4Retreat(port);
            case S4_COMBAT_COVER_CIRCUIT -> handleS4CoverCircuit(port);
            case S4_COMBAT_START_BELL -> handleS4StartBell(port);
            case S4_COMBAT_CORE_SAFETY -> handleS4CoreSafety(port);
            case S4_CORE_PEDESTAL_COMBAT -> handleS4ClaimCore(port, true);
            // Stage 4B: Sluice Gate
            case S4_SLUICE_PROTOTYPE -> handleS4SluicePrototype(port);
            case S4_SLUICE_BACKFLOW_VALVE -> handleS4SluiceIsolate(port);
            case S4_SLUICE_PULLEY_LOCK -> handleS4SluicePulley(port);
            case S4_SLUICE_WATER_GAUGE -> handleS4SluiceGauge(port);
            case S4_SLUICE_BYPASS_VALVE -> handleS4SluiceBypass(port);
            case S4_SLUICE_BACKFLOW_CHECK -> handleS4SluiceNoBackflow(port);
            case S4_CORE_PEDESTAL_SLUICE -> handleS4ClaimCore(port, false);
            // Stage 5: Radio
            case S5_RADIO_CORE_SLOT -> handleS5InstallCore(port);
            case S5_RADIO_PROBE_CRANK -> handleS5Probe(port);
            case S5_RADIO_DUAL_DISPLAY -> handleS5DualIndicators(port);
            case S5_RADIO_BACKUP_POWER -> handleS5BackupPower(port);
            case S5_SURFACE_EXIT_LAMP -> handleS5SurfaceExit(port);
        };
    }

    /**
     * Enforces strict stage ordering:
     * <ul>
     *   <li>If the fixture's stage is already {@link QuestState#COMPLETED}, consume the click
     *       silently without ever replaying historical clues or success announcements.</li>
     *   <li>If the fixture's stage is still {@link QuestState#LOCKED}, block premature skipping
     *       with a throttled hint pointing back to the active stage.</li>
     * </ul>
     */
    private InteractionOutcome checkStageGate(PrologueFixtureRole role, InteractionPort port) {
        ResourceLocation questId = stageQuestId(role.stageNumber());
        QuestState state = port.progress().getQuestState(questId);
        if (state == QuestState.COMPLETED) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (state == QuestState.LOCKED) {
            String activeKey = activeStageStateKey(port.progress(), port.difficulty());
            String targetHint = activeStageTargetHintKey(port.progress(), port.difficulty());
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "stage_locked:" + role.stageNumber(),
                activeKey + ":locked:" + role.stageNumber(),
                port.currentTick(),
                "story.fireflymc.prologue.site.stage_locked",
                targetHint != null ? targetHint : "story.fireflymc.prologue.site.stage_locked",
                port.progress(),
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        return null;
    }

    private static ResourceLocation stageQuestId(int stageNumber) {
        return switch (stageNumber) {
            case 1 -> PrologueIds.QUEST_VERIFY_ROUTE;
            case 2 -> PrologueIds.QUEST_OPEN_VAULT;
            case 3 -> PrologueIds.QUEST_SEPARATE_PLAYBACK;
            case 4 -> PrologueIds.QUEST_RECOVER_CORE;
            default -> PrologueIds.QUEST_CALIBRATE_AND_RETURN;
        };
    }

    /** Records boss defeat from PrologueEncounterService into persistent contraption state. */
    public void recordPersonalGuardianDefeated(StoryProgress progress) {
        CompoundTag state = loadState(progress);
        state.putBoolean("s4_guardian_defeated", true);
        saveState(progress, state);
    }

    public boolean isPersonalGuardianDefeated(StoryProgress progress) {
        return loadState(progress).getBoolean("s4_guardian_defeated");
    }

    public boolean canStartCombatEncounter(StoryProgress progress, StoryDifficultyContext diff) {
        CompoundTag state = loadState(progress);
        if (!state.getBoolean("s4_observe")) {
            return false;
        }
        if (isNormalOrHigher(diff.tier()) && !state.getBoolean("s4_retreat")) {
            return false;
        }
        if (isHardOrHardcore(diff.tier()) && !state.getBoolean("s4_cover")) {
            return false;
        }
        return true;
    }

    // ---- Stage 1: Windbreak Camp ----

    private InteractionOutcome handleS1Map(InteractionPort port) {
        return markSimpleClue(port, "s1_map", PrologueIds.EVT_S1_READ_CAMP_MAP,
            "story.fireflymc.prologue.s1.map_read");
    }

    private InteractionOutcome handleS1Sign(InteractionPort port) {
        return markSimpleClue(port, "s1_sign", PrologueIds.EVT_S1_INVERTED_SIGN,
            "story.fireflymc.prologue.s1.sign_checked");
    }

    private InteractionOutcome handleS1Pier(InteractionPort port) {
        return markSimpleClue(port, "s1_pier", PrologueIds.EVT_S1_LANDMARK_PRIMARY,
            "story.fireflymc.prologue.s1.pier_checked");
    }

    private InteractionOutcome handleS1Slope(InteractionPort port) {
        return markSimpleClue(port, "s1_slope", PrologueIds.EVT_S1_LANDMARK_SLOPE,
            "story.fireflymc.prologue.s1.slope_checked");
    }

    private InteractionOutcome handleS1Fork(InteractionPort port) {
        return markSimpleClue(port, "s1_fork", PrologueIds.EVT_S1_CROSS_CHECK_FORK,
            "story.fireflymc.prologue.s1.fork_checked");
    }

    private InteractionOutcome handleS1Entry(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s1_entry")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        StoryDifficultyTier tier = port.difficulty().tier();

        boolean ready = state.getBoolean("s1_map") && state.getBoolean("s1_pier");
        if (tier != StoryDifficultyTier.PEACEFUL) {
            ready &= state.getBoolean("s1_sign");
        }
        if (isNormalOrHigher(tier)) {
            ready &= state.getBoolean("s1_slope");
        }
        if (isHardOrHardcore(tier)) {
            ready &= state.getBoolean("s1_fork");
        }
        if (!ready) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s1_entry",
                stage1StateKey(state, tier),
                port.currentTick(),
                "story.fireflymc.prologue.s1.err_missing",
                stage1TargetHintKey(tier),
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s1_entry", true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), "s1_entry", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s1.entry_confirmed")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S1_CONFIRM_ENTRY);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    // ---- Stage 2: Forked Mineshaft & Echo Vault ----

    private InteractionOutcome handleS2Workbench(InteractionPort port) {
        return markSimpleClue(port, "s2_workbench", PrologueIds.EVT_S2_READ_WORKBENCH,
            "story.fireflymc.prologue.s2.workbench_read");
    }

    private InteractionOutcome handleS2BrakeEast(InteractionPort port) {
        InteractionOutcome outcome = markSimpleClue(port, "s2_brake_east", PrologueIds.EVT_S2_BRAKE_EAST,
            "story.fireflymc.prologue.s2.brake_east");
        CompoundTag state = loadState(port.progress());
        port.updateMineVisuals(state.getBoolean("s2_brake_east"),
            state.getBoolean("s2_brake_west"), state.getBoolean("s2_pulley"));
        return outcome;
    }

    private InteractionOutcome handleS2BrakeWest(InteractionPort port) {
        InteractionOutcome outcome = markSimpleClue(port, "s2_brake_west", PrologueIds.EVT_S2_BRAKE_WEST,
            "story.fireflymc.prologue.s2.brake_west");
        CompoundTag state = loadState(port.progress());
        port.updateMineVisuals(state.getBoolean("s2_brake_east"),
            state.getBoolean("s2_brake_west"), state.getBoolean("s2_pulley"));
        return outcome;
    }

    private InteractionOutcome handleS2BrokenSpur(InteractionPort port) {
        return markSimpleClue(port, "s2_broken_spur", PrologueIds.EVT_S2_CONFIRM_BROKEN_SPUR,
            "story.fireflymc.prologue.s2.broken_spur");
    }

    private InteractionOutcome handleS2Pulley(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s2_pulley")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        StoryDifficultyTier tier = port.difficulty().tier();

        boolean ready = state.getBoolean("s2_workbench");
        if (tier != StoryDifficultyTier.PEACEFUL) {
            ready &= state.getBoolean("s2_brake_east");
        }
        if (isNormalOrHigher(tier)) {
            ready &= state.getBoolean("s2_brake_west");
        }
        if (isHardOrHardcore(tier)) {
            ready &= state.getBoolean("s2_broken_spur");
        }
        if (!ready) {
            port.moveToSafeLedge(2);
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s2_pulley",
                stage2StateKey(state, tier),
                port.currentTick(),
                "story.fireflymc.prologue.s2.pulley_err",
                stage2TargetHintKey(tier),
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s2_pulley", true);
        saveState(progress, state);
        port.updateMineVisuals(state.getBoolean("s2_brake_east"),
            state.getBoolean("s2_brake_west"), true);
        hintTracker.recordSuccess(port.playerId(), "s2_pulley", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s2.pulley_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S2_RETURN_PULLEY);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS2Vault(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s2_vault_opened")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!state.getBoolean("s2_pulley")) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s2_vault",
                stage2StateKey(state, port.difficulty().tier()),
                port.currentTick(),
                "story.fireflymc.prologue.s2.vault_err",
                "story.fireflymc.prologue.s2.vault_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        boolean legacyShardFact = PrologueMigration.hasLegacyShardFact(progress);
        state.putBoolean("s2_vault_opened", true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), "s2_vault", port.currentTick(), progress);

        if (legacyShardFact) {
            port.sendMessage(Component.translatable("story.fireflymc.prologue.s2.vault_opened_legacy")
                .withStyle(ChatFormatting.AQUA));
        } else {
            port.sendMessage(Component.translatable("story.fireflymc.prologue.s2.vault_opened_new")
                .withStyle(ChatFormatting.GREEN));
            port.dispenseEchoShard();
        }
        port.emitStoryEvent(PrologueIds.EVT_S2_OPEN_VAULT);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    // ---- Stage 3: Acoustic Isolation Gallery ----

    private InteractionOutcome handleS3WoolInspect(InteractionPort port) {
        if (port.isWoolGapSealed()) {
            return handleWoolPlaced(port);
        }
        hintTracker.recordFailureAndHint(
            port.playerId(),
            "s3_wool",
            stage3StateKey(loadState(port.progress()), port.isWoolGapSealed(), port.difficulty().tier()),
            port.currentTick(),
            "story.fireflymc.prologue.s3.wool_missing",
            "story.fireflymc.prologue.s3.wool_target",
            port.progress(),
            port::sendMessage
        );
        return InteractionOutcome.HANDLED_FAILED_TRY;
    }

    private InteractionOutcome handleS3Archive(InteractionPort port) {
        return markSimpleClue(port, "s3_archive", PrologueIds.EVT_S3_READ_ARCHIVE,
            "story.fireflymc.prologue.s3.archive_read");
    }

    private InteractionOutcome handleS3Calibrate(InteractionPort port) {
        return markSimpleClue(port, "s3_calibrated", PrologueIds.EVT_S3_CALIBRATE_CHANNEL,
            "story.fireflymc.prologue.s3.calibrated");
    }

    private InteractionOutcome handleS3ForwardSend(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s3_forward_ok")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        StoryDifficultyTier tier = port.difficulty().tier();

        // Always verify live physical wool placement in the bypass gap.
        if (!port.isWoolGapSealed()) {
            port.updateAcousticVisuals(false, false);
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s3_order",
                stage3StateKey(state, false, tier),
                port.currentTick(),
                "story.fireflymc.prologue.s3.wool_missing",
                "story.fireflymc.prologue.s3.wool_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        if (!state.getBoolean("s3_wool")) {
            state.putBoolean("s3_wool", true);
            saveState(progress, state);
            port.emitStoryEvent(PrologueIds.EVT_S3_ISOLATE_WOOL);
        }

        boolean ready = state.getBoolean("s3_archive");
        if (isNormalOrHigher(tier)) {
            ready &= state.getBoolean("s3_calibrated");
        }
        if (!ready) {
            // Preserve verified records, clear only this test send attempt.
            port.updateAcousticVisuals(false, state.getBoolean("s3_reverse"));
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s3_order",
                stage3StateKey(state, true, tier),
                port.currentTick(),
                "story.fireflymc.prologue.s3.order_err",
                "story.fireflymc.prologue.s3.order_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }

        state.putBoolean("s3_forward_ok", true);
        saveState(progress, state);
        port.updateAcousticVisuals(true, state.getBoolean("s3_reverse"));
        hintTracker.recordSuccess(port.playerId(), "s3_order", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s3.order_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S3_VERIFY_ORDER);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS3ReverseSend(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s3_reverse")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!port.isWoolGapSealed() || !state.getBoolean("s3_forward_ok")) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s3_reverse",
                stage3StateKey(state, port.isWoolGapSealed(), port.difficulty().tier()),
                port.currentTick(),
                "story.fireflymc.prologue.s3.reverse_err",
                "story.fireflymc.prologue.s3.reverse_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s3_reverse", true);
        saveState(progress, state);
        port.updateAcousticVisuals(true, true);
        hintTracker.recordSuccess(port.playerId(), "s3_reverse", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s3.reverse_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S3_REVERSE_TEST);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    // ---- Stage 4A: Controlled Gatehouse (Combat Route) ----

    private InteractionOutcome handleS4Observe(InteractionPort port) {
        return markSimpleClue(port, "s4_observe", PrologueIds.EVT_S4_OBSERVE_WEAKNESS,
            "story.fireflymc.prologue.s4.observe_ok");
    }

    private InteractionOutcome handleS4Retreat(InteractionPort port) {
        return markSimpleClue(port, "s4_retreat", PrologueIds.EVT_S4_VERIFY_RETREAT,
            "story.fireflymc.prologue.s4.retreat_ok");
    }

    private InteractionOutcome handleS4CoverCircuit(InteractionPort port) {
        return markSimpleClue(port, "s4_cover", PrologueIds.EVT_S4_WIRE_COVER_CIRCUIT,
            "story.fireflymc.prologue.s4.cover_ok");
    }

    private InteractionOutcome handleS4StartBell(InteractionPort port) {
        StoryProgress progress = port.progress();
        if (!port.difficulty().isCombatAllowed()) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s4_no_mob",
                stage4StateKey(loadState(progress), port.difficulty()),
                port.currentTick(),
                "story.fireflymc.prologue.recover_core.hint.no_mob_spawning",
                "story.fireflymc.prologue.s4.sluice_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        if (isPersonalGuardianDefeated(progress)) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!canStartCombatEncounter(progress, port.difficulty())) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s4_prep",
                stage4StateKey(loadState(progress), port.difficulty()),
                port.currentTick(),
                "story.fireflymc.prologue.s4.encounter_need_prep",
                "story.fireflymc.prologue.s4.combat_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        return InteractionOutcome.HANDLED_REQUIRES_ENCOUNTER_START;
    }

    private InteractionOutcome handleS4CoreSafety(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s4_safety_released")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!state.getBoolean("s4_guardian_defeated")) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s4_safety",
                stage4StateKey(state, port.difficulty()),
                port.currentTick(),
                "story.fireflymc.prologue.s4.safety_err",
                "story.fireflymc.prologue.s4.combat_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s4_safety_released", true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), "s4_safety", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s4.safety_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S4_CORE_SAFETY);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    // ---- Stage 4B: Two-Tier Sluice Gate (Peaceful / No-Mob-Spawning Route) ----

    private InteractionOutcome handleS4SluicePrototype(InteractionPort port) {
        return markSimpleClue(port, "s4_sluice_proto", PrologueIds.EVT_S4_SLUICE_PROTOTYPE,
            "story.fireflymc.prologue.s4.sluice_prototype");
    }

    private InteractionOutcome handleS4SluiceIsolate(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s4_sluice_isolated")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        state.putBoolean("s4_sluice_isolated", true);
        saveState(progress, state);
        port.updateSluiceVisuals(true, state.getBoolean("s4_sluice_pulley"),
            state.getBoolean("s4_sluice_bypass"));
        hintTracker.recordSuccess(port.playerId(), "s4_sluice_isolate", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s4.sluice_isolate")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S4_SLUICE_ISOLATE);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4SluicePulley(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s4_sluice_pulley")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!state.getBoolean("s4_sluice_isolated")) {
            // Reversed water order: close inner door, move to dry escape ledge, preserve verified states!
            port.updateSluiceVisuals(false, false, state.getBoolean("s4_sluice_bypass"));
            port.moveToSafeLedge(4);
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s4_sluice_pulley",
                stage4StateKey(state, port.difficulty()),
                port.currentTick(),
                "story.fireflymc.prologue.s4.sluice_surge",
                "story.fireflymc.prologue.s4.sluice_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s4_sluice_pulley", true);
        saveState(progress, state);
        port.updateSluiceVisuals(true, true, state.getBoolean("s4_sluice_bypass"));
        hintTracker.recordSuccess(port.playerId(), "s4_sluice_pulley", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s4.sluice_pulley")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S4_SLUICE_PULLEY_LOCK);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4SluiceGauge(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s4_sluice_low")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!state.getBoolean("s4_sluice_isolated") || !state.getBoolean("s4_sluice_pulley")) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s4_sluice_low",
                stage4StateKey(state, port.difficulty()),
                port.currentTick(),
                "story.fireflymc.prologue.s4.sluice_surge",
                "story.fireflymc.prologue.s4.sluice_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s4_sluice_low", true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), "s4_sluice_low", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s4.sluice_low_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S4_SLUICE_LOW_LEVEL);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4ClaimCore(InteractionPort port, boolean combatPedestal) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s4_core_claimed")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        StoryDifficultyContext diff = port.difficulty();

        boolean unlocked;
        if (combatPedestal && diff.isCombatAllowed()) {
            unlocked = state.getBoolean("s4_guardian_defeated")
                && (diff.tier() == StoryDifficultyTier.EASY || state.getBoolean("s4_safety_released"));
        } else {
            boolean needLowGauge = diff.tier() != StoryDifficultyTier.EASY || diff.tier() == StoryDifficultyTier.PEACEFUL;
            unlocked = state.getBoolean("s4_sluice_isolated")
                && state.getBoolean("s4_sluice_pulley")
                && (!needLowGauge || state.getBoolean("s4_sluice_low"));
        }

        if (!unlocked) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s4_claim_core",
                stage4StateKey(state, diff),
                port.currentTick(),
                "story.fireflymc.prologue.s4.core_err",
                combatPedestal
                    ? "story.fireflymc.prologue.s4.combat_target"
                    : "story.fireflymc.prologue.s4.sluice_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s4_core_claimed", true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), "s4_claim_core", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s4.core_claimed")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S4_CLAIM_CORE);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4SluiceBypass(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s4_sluice_bypass")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!state.getBoolean("s4_core_claimed")) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s4_sluice_bypass",
                stage4StateKey(state, port.difficulty()),
                port.currentTick(),
                "story.fireflymc.prologue.s4.core_err",
                "story.fireflymc.prologue.s4.sluice_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s4_sluice_bypass", true);
        saveState(progress, state);
        port.updateSluiceVisuals(true, true, true);
        hintTracker.recordSuccess(port.playerId(), "s4_sluice_bypass", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s4.sluice_bypass_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S4_SLUICE_RESTORE_BYPASS);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS4SluiceNoBackflow(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s4_sluice_nobackflow")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!state.getBoolean("s4_sluice_bypass")) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s4_sluice_nobackflow",
                stage4StateKey(state, port.difficulty()),
                port.currentTick(),
                "story.fireflymc.prologue.s4.sluice_surge",
                "story.fireflymc.prologue.s4.sluice_target",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s4_sluice_nobackflow", true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), "s4_sluice_nobackflow", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s4.sluice_nobackflow_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S4_SLUICE_NO_BACKFLOW);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    // ---- Stage 5: Minehead Old Radio ----

    private InteractionOutcome handleS5InstallCore(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s5_installed")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        boolean hasCore = progress.getFlag(PrologueIds.FLAG_CORE_RECOVERED)
            || state.getBoolean("s4_core_claimed");
        if (!hasCore) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s5_install",
                stage5StateKey(state, port.difficulty().tier()),
                port.currentTick(),
                "story.fireflymc.prologue.s5.install_err",
                "story.fireflymc.prologue.s5.target_hint",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s5_installed", true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), "s5_install", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s5.install_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S5_INSTALL_CORE);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS5Probe(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s5_probed")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!state.getBoolean("s5_installed")) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s5_probe",
                stage5StateKey(state, port.difficulty().tier()),
                port.currentTick(),
                "story.fireflymc.prologue.s5.err_order",
                "story.fireflymc.prologue.s5.target_hint",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s5_probed", true);
        saveState(progress, state);
        port.updateRadioVisuals(true, state.getBoolean("s5_backup"));
        hintTracker.recordSuccess(port.playerId(), "s5_probe", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s5.probe_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S5_PROBE_READBACK);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS5DualIndicators(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s5_dual")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!state.getBoolean("s5_probed")) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s5_dual",
                stage5StateKey(state, port.difficulty().tier()),
                port.currentTick(),
                "story.fireflymc.prologue.s5.err_order",
                "story.fireflymc.prologue.s5.target_hint",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s5_dual", true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), "s5_dual", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s5.dual_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S5_DUAL_INDICATORS);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS5BackupPower(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s5_backup")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        if (!state.getBoolean("s5_dual")) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s5_backup",
                stage5StateKey(state, port.difficulty().tier()),
                port.currentTick(),
                "story.fireflymc.prologue.s5.err_order",
                "story.fireflymc.prologue.s5.target_hint",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s5_backup", true);
        saveState(progress, state);
        port.updateRadioVisuals(true, true);
        hintTracker.recordSuccess(port.playerId(), "s5_backup", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s5.backup_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S5_BACKUP_POWER);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private InteractionOutcome handleS5SurfaceExit(InteractionPort port) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s5_exited")) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        StoryDifficultyTier tier = port.difficulty().tier();

        boolean ready = state.getBoolean("s5_installed") && state.getBoolean("s5_probed");
        if (isNormalOrHigher(tier)) {
            ready &= state.getBoolean("s5_dual");
        }
        if (isHardOrHardcore(tier)) {
            ready &= state.getBoolean("s5_backup");
        }
        if (!ready) {
            hintTracker.recordFailureAndHint(
                port.playerId(),
                "s5_exit",
                stage5StateKey(state, tier),
                port.currentTick(),
                "story.fireflymc.prologue.s5.err_order",
                "story.fireflymc.prologue.s5.target_hint",
                progress,
                port::sendMessage
            );
            return InteractionOutcome.HANDLED_FAILED_TRY;
        }
        state.putBoolean("s5_exited", true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), "s5_exit", port.currentTick(), progress);
        port.sendMessage(Component.translatable("story.fireflymc.prologue.s5.exit_ok")
            .withStyle(ChatFormatting.GREEN));
        port.emitStoryEvent(PrologueIds.EVT_S5_SURFACE_EXIT);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    // ---- Helpers ----

    static String stage1TargetHintKey(StoryDifficultyTier tier) {
        return switch (tier) {
            case PEACEFUL -> "story.fireflymc.prologue.s1.target_missing.peaceful";
            case EASY -> "story.fireflymc.prologue.s1.target_missing.easy";
            case NORMAL -> "story.fireflymc.prologue.s1.target_missing.normal";
            case HARD, HARDCORE -> "story.fireflymc.prologue.s1.target_missing.hard";
        };
    }

    static String stage2TargetHintKey(StoryDifficultyTier tier) {
        return switch (tier) {
            case PEACEFUL -> "story.fireflymc.prologue.s2.pulley_target.peaceful";
            case EASY -> "story.fireflymc.prologue.s2.pulley_target.easy";
            case NORMAL -> "story.fireflymc.prologue.s2.pulley_target.normal";
            case HARD, HARDCORE -> "story.fireflymc.prologue.s2.pulley_target.hard";
        };
    }

    static String activeStageTargetHintKey(StoryProgress progress, StoryDifficultyContext difficulty) {
        if (progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE) == QuestState.ACTIVE) {
            return stage1TargetHintKey(difficulty.tier());
        }
        if (progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT) == QuestState.ACTIVE) {
            return stage2TargetHintKey(difficulty.tier());
        }
        if (progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK) == QuestState.ACTIVE) {
            return "story.fireflymc.prologue.s3.order_target";
        }
        if (progress.getQuestState(PrologueIds.QUEST_RECOVER_CORE) == QuestState.ACTIVE) {
            return difficulty.isCombatAllowed()
                ? "story.fireflymc.prologue.s4.combat_target"
                : "story.fireflymc.prologue.s4.sluice_target";
        }
        if (progress.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN) == QuestState.ACTIVE) {
            return "story.fireflymc.prologue.s5.target_hint";
        }
        return null;
    }

    static String activeStageStateKey(StoryProgress progress, StoryDifficultyContext difficulty) {
        CompoundTag state = loadState(progress);
        StoryDifficultyTier tier = difficulty.tier();
        if (progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE) == QuestState.ACTIVE) {
            return stage1StateKey(state, tier);
        }
        if (progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT) == QuestState.ACTIVE) {
            return stage2StateKey(state, tier);
        }
        if (progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK) == QuestState.ACTIVE) {
            return stage3StateKey(state, state.getBoolean("s3_wool"), tier);
        }
        if (progress.getQuestState(PrologueIds.QUEST_RECOVER_CORE) == QuestState.ACTIVE) {
            return stage4StateKey(state, difficulty);
        }
        if (progress.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN) == QuestState.ACTIVE) {
            return stage5StateKey(state, tier);
        }
        return "none";
    }

    private static String stage1StateKey(CompoundTag state, StoryDifficultyTier tier) {
        return "s1:" + tier.name()
            + ":" + b(state, "s1_map") + b(state, "s1_sign") + b(state, "s1_pier")
            + b(state, "s1_slope") + b(state, "s1_fork");
    }

    private static String stage2StateKey(CompoundTag state, StoryDifficultyTier tier) {
        return "s2:" + tier.name()
            + ":" + b(state, "s2_workbench") + b(state, "s2_brake_east")
            + b(state, "s2_brake_west") + b(state, "s2_broken_spur") + b(state, "s2_pulley");
    }

    private static String stage3StateKey(CompoundTag state, boolean woolSealed, StoryDifficultyTier tier) {
        return "s3:" + tier.name()
            + ":" + (woolSealed ? '1' : '0') + b(state, "s3_archive")
            + b(state, "s3_calibrated") + b(state, "s3_forward_ok") + b(state, "s3_reverse");
    }

    private static String stage4StateKey(CompoundTag state, StoryDifficultyContext diff) {
        return "s4:" + diff.storageKey()
            + ":" + b(state, "s4_observe") + b(state, "s4_retreat") + b(state, "s4_cover")
            + b(state, "s4_guardian_defeated") + b(state, "s4_safety_released")
            + b(state, "s4_sluice_isolated") + b(state, "s4_sluice_pulley") + b(state, "s4_sluice_low")
            + b(state, "s4_core_claimed") + b(state, "s4_sluice_bypass");
    }

    private static String stage5StateKey(CompoundTag state, StoryDifficultyTier tier) {
        return "s5:" + tier.name()
            + ":" + b(state, "s5_installed") + b(state, "s5_probed")
            + b(state, "s5_dual") + b(state, "s5_backup");
    }

    private static char b(CompoundTag state, String key) {
        return state.getBoolean(key) ? '1' : '0';
    }

    private InteractionOutcome markSimpleClue(
        InteractionPort port,
        String key,
        ResourceLocation eventId,
        String messageKey
    ) {
        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);
        boolean newlyDiscovered = !state.getBoolean(key);
        if (!newlyDiscovered) {
            return InteractionOutcome.HANDLED_PROGRESS;
        }
        state.putBoolean(key, true);
        saveState(progress, state);
        hintTracker.recordSuccess(port.playerId(), key, port.currentTick(), progress);
        if (hintTracker.shouldEmitClueMessage(port.playerId(), key, true, port.currentTick())) {
            port.sendMessage(Component.translatable(messageKey).withStyle(ChatFormatting.AQUA));
        }
        port.emitStoryEvent(eventId);
        return InteractionOutcome.HANDLED_PROGRESS;
    }

    private static CompoundTag loadState(StoryProgress progress) {
        return progress.encounter(PrologueIds.ENCOUNTER_CONTRAPTION_STATE)
            .map(StoryEncounterCheckpoint::metadata)
            .orElseGet(CompoundTag::new);
    }

    private static void saveState(StoryProgress progress, CompoundTag meta) {
        progress.putEncounter(
            PrologueIds.ENCOUNTER_CONTRAPTION_STATE,
            new StoryEncounterCheckpoint("active", 0.0, 0.0, meta)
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
