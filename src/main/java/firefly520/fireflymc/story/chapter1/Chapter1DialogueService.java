package firefly520.fireflymc.story.chapter1;

import firefly520.fireflymc.story.chapter1.network.Chapter1DialogueOpenPayload;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryEncounterCheckpoint;
import firefly520.fireflymc.story.progress.StoryProgress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * Server-authoritative branching dialogue state machine for Chapter 1 (Firefly).
 *
 * <p>Validates session ownership, node IDs, option IDs, talk distance, and quest stage on the
 * server thread. Persists each player's chosen branches inside {@link StoryProgress} via
 * {@link Chapter1Ids#CHECKPOINT_DIALOGUE_STATE} so deferring, closing, or reconnecting seamlessly
 * preserves conversation history.</p>
 */
public final class Chapter1DialogueService {
    public static final String NODE_S2_OPEN = "s2_open";
    public static final String NODE_S2_SHARD = "s2_shard";
    public static final String NODE_S2_DISTRESS = "s2_distress";
    public static final String NODE_S3_GUIDE = "s3_guide";
    public static final String NODE_S4_GUIDE = "s4_guide";
    public static final String NODE_S5_WAIT = "s5_wait";
    public static final String NODE_S5_OPEN = "s5_open";
    public static final String NODE_S5_OUTPOST = "s5_outpost";
    public static final String NODE_S5_OLD_VOICE = "s5_old_voice";
    public static final String NODE_CH1_DONE = "ch1_done";

    public static final String OPT_TOPIC_SHARD = "topic_shard";
    public static final String OPT_TOPIC_DISTRESS = "topic_distress";
    public static final String OPT_AGREE_INSPECT = "agree_inspect";
    public static final String OPT_DEFER = "defer";
    public static final String OPT_ASK_OUTPOST = "ask_outpost";
    public static final String OPT_ASK_OLD_VOICE = "ask_old_voice";
    public static final String OPT_CONFIRM_RENDEZVOUS = "confirm_rendezvous";
    public static final String OPT_CLOSE = "close";

    public record ActiveSession(String sessionId, String nodeId, long openedTick) {}

    public enum ChoiceResult {
        TRANSITIONED,
        COMPLETED_AND_CLOSED,
        CLOSED,
        REJECTED_INVALID,
        REJECTED_TOO_FAR
    }

    /** Narrow server-thread port keeping dialogue branching pure and unit-testable. */
    public interface DialoguePort {
        UUID playerId();

        StoryProgress progress();

        StoryDifficultyContext difficulty();

        long currentTick();

        boolean isWithinTalkRange();

        boolean isReceiptClaimed();

        void openDialogueScreen(Chapter1DialogueOpenPayload payload);

        void emitStoryEvent(ResourceLocation eventId);

        void sendMessage(Component message);

        default void playFireflyAnim(String animName, int durationTicks) {}

        default void stopFireflyAnim() {}
    }

    private final Map<UUID, ActiveSession> sessions = new LinkedHashMap<>();

    public Optional<ActiveSession> activeSession(UUID playerId) {
        return Optional.ofNullable(sessions.get(playerId));
    }

    public void clearSession(UUID playerId) {
        sessions.remove(playerId);
    }

    public void clearAll() {
        sessions.clear();
    }

    /** Opens the stage-appropriate dialogue window for {@code player}. */
    public Optional<Chapter1DialogueOpenPayload> openDialogue(DialoguePort port) {
        Objects.requireNonNull(port, "port");
        StoryProgress progress = port.progress();
        if (!Chapter1Entry.isEligible(progress)) {
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.site.not_eligible")
                .withStyle(ChatFormatting.YELLOW));
            return Optional.empty();
        }
        if (!port.isWithinTalkRange()) {
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.dialogue.too_far")
                .withStyle(ChatFormatting.YELLOW));
            return Optional.empty();
        }

        String nodeId = resolveEntryNode(progress, port.isReceiptClaimed());
        String sessionId = UUID.randomUUID().toString();
        sessions.put(port.playerId(), new ActiveSession(sessionId, nodeId, port.currentTick()));

        playEntryAnim(nodeId, port);
        Chapter1DialogueOpenPayload payload = buildNodePayload(sessionId, nodeId, progress, port.difficulty());
        port.openDialogueScreen(payload);
        return Optional.of(payload);
    }

    /** Handles a server-validated option selection from the client dialogue UI. */
    public ChoiceResult handleChoice(
        String sessionId,
        String nodeId,
        String optionId,
        DialoguePort port
    ) {
        Objects.requireNonNull(port, "port");
        ActiveSession current = sessions.get(port.playerId());
        if (current == null
            || !current.sessionId().equals(sessionId)
            || !current.nodeId().equals(nodeId)) {
            return ChoiceResult.REJECTED_INVALID;
        }
        if (optionId == null || optionId.isBlank() || OPT_CLOSE.equals(optionId)) {
            sessions.remove(port.playerId());
            port.stopFireflyAnim();
            return ChoiceResult.CLOSED;
        }
        if (!port.isWithinTalkRange()) {
            sessions.remove(port.playerId());
            port.stopFireflyAnim();
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.dialogue.too_far")
                .withStyle(ChatFormatting.YELLOW));
            port.openDialogueScreen(Chapter1DialogueOpenPayload.close(sessionId));
            return ChoiceResult.REJECTED_TOO_FAR;
        }

        StoryProgress progress = port.progress();
        CompoundTag state = loadState(progress);

        return switch (nodeId) {
            case NODE_S2_OPEN -> handleS2Open(sessionId, optionId, state, progress, port);
            case NODE_S2_SHARD -> handleS2Branch(sessionId, optionId, true, state, progress, port);
            case NODE_S2_DISTRESS -> handleS2Branch(sessionId, optionId, false, state, progress, port);
            case NODE_S5_OPEN -> handleS5Open(sessionId, optionId, state, progress, port);
            case NODE_S5_OUTPOST -> handleS5Branch(sessionId, optionId, true, state, progress, port);
            case NODE_S5_OLD_VOICE -> handleS5Branch(sessionId, optionId, false, state, progress, port);
            case NODE_S3_GUIDE, NODE_S4_GUIDE, NODE_S5_WAIT, NODE_CH1_DONE -> {
                sessions.remove(port.playerId());
                port.stopFireflyAnim();
                port.openDialogueScreen(Chapter1DialogueOpenPayload.close(sessionId));
                yield ChoiceResult.CLOSED;
            }
            default -> ChoiceResult.REJECTED_INVALID;
        };
    }

    /** Returns the first topic chosen in Stage 2 ("shard" or "distress"), if recorded. */
    public static Optional<String> openingTopicChoice(StoryProgress progress) {
        String topic = loadState(progress).getString("s2_opening_topic");
        return topic.isBlank() ? Optional.empty() : Optional.of(topic);
    }

    /** Returns the farewell topic chosen in Stage 5 ("outpost" or "old_voice"), if recorded. */
    public static Optional<String> farewellTopicChoice(StoryProgress progress) {
        String topic = loadState(progress).getString("s5_farewell_topic");
        return topic.isBlank() ? Optional.empty() : Optional.of(topic);
    }

    public static boolean hasAgreedToInspect(StoryProgress progress) {
        return loadState(progress).getBoolean("s2_agreed");
    }

    public static boolean hasCompletedFarewell(StoryProgress progress) {
        return loadState(progress).getBoolean("s5_completed");
    }

    private ChoiceResult handleS2Open(
        String sessionId,
        String optionId,
        CompoundTag state,
        StoryProgress progress,
        DialoguePort port
    ) {
        return switch (optionId) {
            case OPT_TOPIC_SHARD -> {
                if (state.getString("s2_opening_topic").isBlank()) {
                    state.putString("s2_opening_topic", "shard");
                }
                state.putBoolean("s2_asked_shard", true);
                saveState(progress, state);
                port.playFireflyAnim(FireflyNpcService.ANIM_HAIR_TUCK, FireflyNpcService.HAIR_TUCK_TICKS);
                transitionTo(sessionId, NODE_S2_SHARD, progress, port);
                yield ChoiceResult.TRANSITIONED;
            }
            case OPT_TOPIC_DISTRESS -> {
                if (state.getString("s2_opening_topic").isBlank()) {
                    state.putString("s2_opening_topic", "distress");
                }
                state.putBoolean("s2_asked_distress", true);
                saveState(progress, state);
                port.playFireflyAnim(FireflyNpcService.ANIM_HEADSHAKE, FireflyNpcService.DEFAULT_HOLD_TICKS);
                transitionTo(sessionId, NODE_S2_DISTRESS, progress, port);
                yield ChoiceResult.TRANSITIONED;
            }
            case OPT_DEFER -> {
                state.putBoolean("s2_deferred_once", true);
                saveState(progress, state);
                sessions.remove(port.playerId());
                port.stopFireflyAnim();
                port.sendMessage(Component.translatable("story.fireflymc.chapter1.dialogue.s2.deferred")
                    .withStyle(ChatFormatting.AQUA));
                port.openDialogueScreen(Chapter1DialogueOpenPayload.close(sessionId));
                yield ChoiceResult.CLOSED;
            }
            default -> ChoiceResult.REJECTED_INVALID;
        };
    }

    private ChoiceResult handleS2Branch(
        String sessionId,
        String optionId,
        boolean onShardNode,
        CompoundTag state,
        StoryProgress progress,
        DialoguePort port
    ) {
        if (OPT_AGREE_INSPECT.equals(optionId)) {
            state.putBoolean("s2_agreed", true);
            saveState(progress, state);
            sessions.remove(port.playerId());
            port.playFireflyAnim(FireflyNpcService.ANIM_NOD, FireflyNpcService.DEFAULT_HOLD_TICKS);
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.dialogue.s2.agreed")
                .withStyle(ChatFormatting.GREEN));
            port.openDialogueScreen(Chapter1DialogueOpenPayload.close(sessionId));
            port.emitStoryEvent(Chapter1Ids.EVT_S2_TALK_FIREFLY);
            return ChoiceResult.COMPLETED_AND_CLOSED;
        }
        if (onShardNode && OPT_TOPIC_DISTRESS.equals(optionId)) {
            state.putBoolean("s2_asked_distress", true);
            saveState(progress, state);
            port.playFireflyAnim(FireflyNpcService.ANIM_HEADSHAKE, FireflyNpcService.DEFAULT_HOLD_TICKS);
            transitionTo(sessionId, NODE_S2_DISTRESS, progress, port);
            return ChoiceResult.TRANSITIONED;
        }
        if (!onShardNode && OPT_TOPIC_SHARD.equals(optionId)) {
            state.putBoolean("s2_asked_shard", true);
            saveState(progress, state);
            port.playFireflyAnim(FireflyNpcService.ANIM_HAIR_TUCK, FireflyNpcService.HAIR_TUCK_TICKS);
            transitionTo(sessionId, NODE_S2_SHARD, progress, port);
            return ChoiceResult.TRANSITIONED;
        }
        if (OPT_DEFER.equals(optionId)) {
            sessions.remove(port.playerId());
            port.stopFireflyAnim();
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.dialogue.s2.deferred")
                .withStyle(ChatFormatting.AQUA));
            port.openDialogueScreen(Chapter1DialogueOpenPayload.close(sessionId));
            return ChoiceResult.CLOSED;
        }
        return ChoiceResult.REJECTED_INVALID;
    }

    private ChoiceResult handleS5Open(
        String sessionId,
        String optionId,
        CompoundTag state,
        StoryProgress progress,
        DialoguePort port
    ) {
        return switch (optionId) {
            case OPT_ASK_OUTPOST -> {
                if (state.getString("s5_farewell_topic").isBlank()) {
                    state.putString("s5_farewell_topic", "outpost");
                }
                state.putBoolean("s5_asked_outpost", true);
                saveState(progress, state);
                port.playFireflyAnim(FireflyNpcService.ANIM_NOD, FireflyNpcService.DEFAULT_HOLD_TICKS);
                transitionTo(sessionId, NODE_S5_OUTPOST, progress, port);
                yield ChoiceResult.TRANSITIONED;
            }
            case OPT_ASK_OLD_VOICE -> {
                if (state.getString("s5_farewell_topic").isBlank()) {
                    state.putString("s5_farewell_topic", "old_voice");
                }
                state.putBoolean("s5_asked_old_voice", true);
                saveState(progress, state);
                port.playFireflyAnim(FireflyNpcService.ANIM_HAIR_TUCK, FireflyNpcService.HAIR_TUCK_TICKS);
                transitionTo(sessionId, NODE_S5_OLD_VOICE, progress, port);
                yield ChoiceResult.TRANSITIONED;
            }
            default -> ChoiceResult.REJECTED_INVALID;
        };
    }

    private ChoiceResult handleS5Branch(
        String sessionId,
        String optionId,
        boolean onOutpostNode,
        CompoundTag state,
        StoryProgress progress,
        DialoguePort port
    ) {
        if (OPT_CONFIRM_RENDEZVOUS.equals(optionId)) {
            state.putBoolean("s5_completed", true);
            saveState(progress, state);
            sessions.remove(port.playerId());
            port.playFireflyAnim(FireflyNpcService.ANIM_NOD, FireflyNpcService.DEFAULT_HOLD_TICKS);
            port.sendMessage(Component.translatable("story.fireflymc.chapter1.dialogue.s5.done")
                .withStyle(ChatFormatting.GREEN));
            port.openDialogueScreen(Chapter1DialogueOpenPayload.close(sessionId));
            port.emitStoryEvent(Chapter1Ids.EVT_S5_FAREWELL_TALK);
            return ChoiceResult.COMPLETED_AND_CLOSED;
        }
        if (onOutpostNode && OPT_ASK_OLD_VOICE.equals(optionId)) {
            state.putBoolean("s5_asked_old_voice", true);
            saveState(progress, state);
            port.playFireflyAnim(FireflyNpcService.ANIM_HAIR_TUCK, FireflyNpcService.HAIR_TUCK_TICKS);
            transitionTo(sessionId, NODE_S5_OLD_VOICE, progress, port);
            return ChoiceResult.TRANSITIONED;
        }
        if (!onOutpostNode && OPT_ASK_OUTPOST.equals(optionId)) {
            state.putBoolean("s5_asked_outpost", true);
            saveState(progress, state);
            port.playFireflyAnim(FireflyNpcService.ANIM_NOD, FireflyNpcService.DEFAULT_HOLD_TICKS);
            transitionTo(sessionId, NODE_S5_OUTPOST, progress, port);
            return ChoiceResult.TRANSITIONED;
        }
        return ChoiceResult.REJECTED_INVALID;
    }

    private void transitionTo(
        String sessionId,
        String nextNodeId,
        StoryProgress progress,
        DialoguePort port
    ) {
        sessions.put(port.playerId(), new ActiveSession(sessionId, nextNodeId, port.currentTick()));
        port.openDialogueScreen(buildNodePayload(sessionId, nextNodeId, progress, port.difficulty()));
    }

    private String resolveEntryNode(StoryProgress progress, boolean receiptClaimed) {
        if (progress.getQuestState(Chapter1Ids.QUEST_VERIFY_RECEIPT) == QuestState.COMPLETED) {
            return NODE_CH1_DONE;
        }
        if (progress.getQuestState(Chapter1Ids.QUEST_VERIFY_RECEIPT) == QuestState.ACTIVE) {
            return receiptClaimed ? NODE_S5_OPEN : NODE_S5_WAIT;
        }
        if (progress.getQuestState(Chapter1Ids.QUEST_RESTORE_AND_SEND) == QuestState.ACTIVE) {
            return NODE_S4_GUIDE;
        }
        if (progress.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP) == QuestState.ACTIVE) {
            return NODE_S3_GUIDE;
        }
        // Stage 1 (if arrived right next to her) or Stage 2 first meeting:
        CompoundTag state = loadState(progress);
        if (state.getBoolean("s2_agreed")) {
            return NODE_S3_GUIDE;
        }
        return NODE_S2_OPEN;
    }

    private static void playEntryAnim(String nodeId, DialoguePort port) {
        switch (nodeId) {
            case NODE_S2_OPEN, NODE_S5_OPEN, NODE_S3_GUIDE ->
                port.playFireflyAnim(FireflyNpcService.ANIM_WAVE, FireflyNpcService.DEFAULT_HOLD_TICKS);
            case NODE_S4_GUIDE, NODE_CH1_DONE ->
                port.playFireflyAnim(FireflyNpcService.ANIM_NOD, FireflyNpcService.DEFAULT_HOLD_TICKS);
            default -> {}
        }
    }

    private static Chapter1DialogueOpenPayload buildNodePayload(
        String sessionId,
        String nodeId,
        StoryProgress progress,
        StoryDifficultyContext difficulty
    ) {
        CompoundTag state = loadState(progress);
        Component speaker = Component.translatable("story.fireflymc.chapter1.npc.firefly_name");
        List<Component> lines = new ArrayList<>();
        List<Chapter1DialogueOpenPayload.OptionEntry> options = new ArrayList<>();

        switch (nodeId) {
            case NODE_S2_OPEN -> {
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s2.open.line1"));
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s2.open.line2"));
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s2.open.line3"));
                options.add(option(OPT_TOPIC_SHARD, "story.fireflymc.chapter1.dialogue.s2.opt.shard",
                    state.getBoolean("s2_asked_shard")));
                options.add(option(OPT_TOPIC_DISTRESS, "story.fireflymc.chapter1.dialogue.s2.opt.distress",
                    state.getBoolean("s2_asked_distress")));
                options.add(option(OPT_DEFER, "story.fireflymc.chapter1.dialogue.s2.opt.defer", false));
            }
            case NODE_S2_SHARD -> {
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s2.shard.line1"));
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s2.shard.line2"));
                options.add(option(OPT_AGREE_INSPECT, "story.fireflymc.chapter1.dialogue.s2.opt.agree", false));
                if (!state.getBoolean("s2_asked_distress")) {
                    options.add(option(OPT_TOPIC_DISTRESS,
                        "story.fireflymc.chapter1.dialogue.s2.opt.switch_distress", false));
                }
                options.add(option(OPT_DEFER, "story.fireflymc.chapter1.dialogue.s2.opt.defer", false));
            }
            case NODE_S2_DISTRESS -> {
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s2.distress.line1"));
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s2.distress.line2"));
                options.add(option(OPT_AGREE_INSPECT, "story.fireflymc.chapter1.dialogue.s2.opt.agree", false));
                if (!state.getBoolean("s2_asked_shard")) {
                    options.add(option(OPT_TOPIC_SHARD,
                        "story.fireflymc.chapter1.dialogue.s2.opt.switch_shard", false));
                }
                options.add(option(OPT_DEFER, "story.fireflymc.chapter1.dialogue.s2.opt.defer", false));
            }
            case NODE_S3_GUIDE -> {
                boolean low = Chapter1RelayService.hasLowProof(progress);
                boolean high = Chapter1RelayService.hasHighProof(progress);
                boolean reverse = Chapter1RelayService.hasReverseProof(progress);
                boolean hard = difficulty.tier() == firefly520.fireflymc.story.definition.StoryDifficultyTier.HARD
                    || difficulty.tier() == firefly520.fireflymc.story.definition.StoryDifficultyTier.HARDCORE;
                if (low && high && (!hard || reverse)) {
                    lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s3.guide.ready.line1"));
                    lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s3.guide.ready.line2"));
                } else if (low && high) {
                    lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s3.guide.reverse.line1"));
                    lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s3.guide.reverse.line2"));
                } else if (low) {
                    lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s3.guide.need_high.line1"));
                    lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s3.guide.need_high.line2"));
                } else if (high) {
                    lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s3.guide.need_low.line1"));
                    lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s3.guide.need_low.line2"));
                } else {
                    lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s3.guide.line1"));
                    lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s3.guide.line2"));
                }
                options.add(option(OPT_CLOSE, "story.fireflymc.chapter1.dialogue.close", false));
            }
            case NODE_S4_GUIDE -> {
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s4.guide.line1"));
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s4.guide.line2"));
                options.add(option(OPT_CLOSE, "story.fireflymc.chapter1.dialogue.close", false));
            }
            case NODE_S5_WAIT -> {
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s5.wait.line1"));
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s5.wait.line2"));
                options.add(option(OPT_CLOSE, "story.fireflymc.chapter1.dialogue.close", false));
            }
            case NODE_S5_OPEN -> {
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s5.open.line1"));
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s5.open.line2"));
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s5.open.line3"));
                options.add(option(OPT_ASK_OUTPOST, "story.fireflymc.chapter1.dialogue.s5.opt.outpost",
                    state.getBoolean("s5_asked_outpost")));
                options.add(option(OPT_ASK_OLD_VOICE, "story.fireflymc.chapter1.dialogue.s5.opt.old_voice",
                    state.getBoolean("s5_asked_old_voice")));
            }
            case NODE_S5_OUTPOST -> {
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s5.outpost.line1"));
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s5.outpost.line2"));
                options.add(option(OPT_CONFIRM_RENDEZVOUS, "story.fireflymc.chapter1.dialogue.s5.opt.rendezvous", false));
                if (!state.getBoolean("s5_asked_old_voice")) {
                    options.add(option(OPT_ASK_OLD_VOICE, "story.fireflymc.chapter1.dialogue.s5.opt.old_voice", false));
                }
            }
            case NODE_S5_OLD_VOICE -> {
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s5.old_voice.line1"));
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.s5.old_voice.line2"));
                options.add(option(OPT_CONFIRM_RENDEZVOUS, "story.fireflymc.chapter1.dialogue.s5.opt.rendezvous", false));
                if (!state.getBoolean("s5_asked_outpost")) {
                    options.add(option(OPT_ASK_OUTPOST, "story.fireflymc.chapter1.dialogue.s5.opt.outpost", false));
                }
            }
            default -> {
                lines.add(Component.translatable("story.fireflymc.chapter1.dialogue.done.line1"));
                options.add(option(OPT_CLOSE, "story.fireflymc.chapter1.dialogue.close", false));
            }
        }
        return new Chapter1DialogueOpenPayload(sessionId, nodeId, speaker, lines, options, false);
    }

    private static Component difficultyHintLine(String questName, StoryDifficultyContext difficulty) {
        String tierKey = switch (difficulty.tier()) {
            case PEACEFUL -> "peaceful";
            case EASY -> "easy";
            case NORMAL -> "normal";
            case HARD, HARDCORE -> "hard";
        };
        return Component.translatable("story.fireflymc.chapter1." + questName + ".hint." + tierKey)
            .withStyle(ChatFormatting.GRAY);
    }

    private static Chapter1DialogueOpenPayload.OptionEntry option(
        String id,
        String translationKey,
        boolean visited
    ) {
        return new Chapter1DialogueOpenPayload.OptionEntry(id, Component.translatable(translationKey), visited);
    }

    private static CompoundTag loadState(StoryProgress progress) {
        return progress.encounter(Chapter1Ids.CHECKPOINT_DIALOGUE_STATE)
            .map(StoryEncounterCheckpoint::metadata)
            .orElseGet(CompoundTag::new);
    }

    private static void saveState(StoryProgress progress, CompoundTag meta) {
        progress.putEncounter(
            Chapter1Ids.CHECKPOINT_DIALOGUE_STATE,
            new StoryEncounterCheckpoint("dialogue", 0.0, 0.0, meta)
        );
    }
}
