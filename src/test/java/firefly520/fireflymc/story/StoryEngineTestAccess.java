package firefly520.fireflymc.story;

import firefly520.fireflymc.story.action.ActionExecutor;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.engine.QuestEvaluator;
import firefly520.fireflymc.story.engine.StoryEvent;
import firefly520.fireflymc.story.engine.StoryRuntimeSnapshot;
import firefly520.fireflymc.story.engine.SyncSink;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.progress.WorldStoryState;
import java.util.List;
import java.util.UUID;

/** Test-only bridge for tests written in subpackages of {@code story}. */
public final class StoryEngineTestAccess {
    private StoryEngineTestAccess() {}

    public static StoryEngine instance() {
        return StoryEngine.instance();
    }

    public static boolean consumePendingReconcile(StoryEngine engine) {
        return engine.consumePendingReconcile();
    }

    public static boolean hasPendingReconcile(StoryEngine engine) {
        return engine.hasPendingReconcile();
    }

    public static void markAllPlayersForReconcile(StoryEngine engine) {
        engine.markAllPlayersForReconcile();
    }

    public static void setSyncSink(StoryEngine engine, SyncSink sink) {
        engine.setSyncSink(sink);
    }

    public static void onServerStarted(StoryEngine engine, boolean storySyncInstalled) {
        engine.onServerStarted(storySyncInstalled);
    }

    public static <P> void reconcile(
        StoryEngine engine,
        UUID playerId,
        P player,
        StoryProgress progress,
        WorldStoryState world,
        StoryRuntimeSnapshot snapshot,
        ActionExecutor.Effects<? super P> effects,
        StoryDifficultyContext difficulty
    ) {
        engine.reconcileTransaction(new StoryEngine.TransactionContext<>(
            playerId, player, progress, world, snapshot,
            QuestEvaluator.CurrentState.empty(), effects,
            ignored -> {}, () -> {}, () -> true, true, difficulty
        ));
    }

    public static <P> void dispatch(
        StoryEngine engine,
        UUID playerId,
        P player,
        StoryProgress progress,
        WorldStoryState world,
        StoryRuntimeSnapshot snapshot,
        ActionExecutor.Effects<? super P> effects,
        StoryDifficultyContext difficulty,
        StoryEvent event
    ) {
        engine.dispatch(new StoryEngine.TransactionContext<>(
            playerId, player, progress, world, snapshot,
            QuestEvaluator.CurrentState.empty(), effects,
            ignored -> {}, () -> {}, () -> true, true, difficulty
        ), event);
    }

    public static <P> void tick(
        StoryEngine engine,
        long serverTick,
        UUID playerId,
        P player,
        StoryProgress progress,
        WorldStoryState world,
        StoryRuntimeSnapshot snapshot,
        ActionExecutor.Effects<? super P> effects,
        StoryDifficultyContext difficulty
    ) {
        StoryEngine.TransactionContext<P> tx = new StoryEngine.TransactionContext<>(
            playerId, player, progress, world, snapshot,
            QuestEvaluator.CurrentState.empty(), effects,
            ignored -> {}, () -> {}, () -> true, true, difficulty
        );
        engine.onServerTick(new StoryEngine.TickContext<>(
            () -> true, serverTick, List.of(tx),
            id -> id.equals(playerId) ? player : null,
            ignored -> {}, difficulty
        ));
    }
}
