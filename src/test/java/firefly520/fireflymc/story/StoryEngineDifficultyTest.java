package firefly520.fireflymc.story;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import firefly520.fireflymc.story.action.ActionExecutor;
import firefly520.fireflymc.story.action.ActionTypes;
import firefly520.fireflymc.story.condition.StoryCondition;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.engine.InterestIndex;
import firefly520.fireflymc.story.engine.QuestEvaluator;
import firefly520.fireflymc.story.engine.StoryDifficultyMessenger;
import firefly520.fireflymc.story.engine.StoryEvent;
import firefly520.fireflymc.story.engine.StoryEventType;
import firefly520.fireflymc.story.engine.StoryRuntimeSnapshot;
import firefly520.fireflymc.story.loader.PreparedStoryData;
import firefly520.fireflymc.story.loader.StoryDefinitionLoader;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.RequirementProgressKey;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.progress.WorldStoryState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.loading.LoadingModList;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StoryEngineDifficultyTest {
    private static final UUID PLAYER_A =
        UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final UUID PLAYER_B =
        UUID.fromString("00000000-0000-0000-0000-000000000202");
    private static final ResourceLocation TRIAL =
        ResourceLocation.parse("fireflymc:diff/trial");
    private static final ResourceLocation FOLLOWUP =
        ResourceLocation.parse("fireflymc:diff/followup");
    private static final ResourceLocation ZOMBIE =
        ResourceLocation.parse("minecraft:zombie");
    private static final ResourceLocation VALVE_EVENT =
        ResourceLocation.parse("fireflymc:diff/valve");
    private static final ResourceLocation BREAKER_EVENT =
        ResourceLocation.parse("fireflymc:diff/breaker");

    @BeforeAll
    static void bootstrapMinecraftCodecs() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void onlineUpgradeRequiresExtraProgressWithoutResettingAndDowngradeCompletesOnce() {
        StoryRuntimeSnapshot snapshot = twoStageSnapshot();
        StoryEngine engine = new StoryEngine();
        StoryProgress progress = new StoryProgress();
        WorldStoryState world = new WorldStoryState();
        RecordingEffects effects = new RecordingEffects(progress, world);
        StoryDifficultyContext easy = StoryDifficultyContext.of(StoryDifficultyTier.EASY, true);
        StoryDifficultyContext hard = StoryDifficultyContext.of(StoryDifficultyTier.HARD, true);

        engine.reconcileTransaction(tx(PLAYER_A, "a", progress, world, snapshot, effects, easy));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(TRIAL));

        // 1 kill on Easy (needs 2) -> stays active.
        engine.dispatch(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, easy),
            new StoryEvent(StoryEventType.ENTITY_KILL, ZOMBIE, 1, Map.of())
        );
        assertEquals(QuestState.ACTIVE, progress.getQuestState(TRIAL));
        assertEquals(1, progress.counter(new RequirementProgressKey(TRIAL, "zombies", 1)));

        // Online tick 1 at Easy establishes baseline, tick 2 upgrades to Hard (needs 5 + breaker).
        engine.onServerTick(tick(1, List.of(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, easy)), easy));
        effects.messages.clear();
        engine.onServerTick(tick(2, List.of(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, hard)), hard));

        assertEquals(QuestState.ACTIVE, progress.getQuestState(TRIAL));
        assertEquals(1, progress.counter(new RequirementProgressKey(TRIAL, "zombies", 1)));
        assertTrue(effects.messages.stream().anyMatch(msg ->
            hasTranslationKey(msg, "story.fireflymc.difficulty.changed")));

        // Add 2 more kills while Hard (total 3, below Hard threshold 5).
        engine.dispatch(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, hard),
            new StoryEvent(StoryEventType.ENTITY_KILL, ZOMBIE, 2, Map.of())
        );
        assertEquals(QuestState.ACTIVE, progress.getQuestState(TRIAL));
        assertEquals(3, progress.counter(new RequirementProgressKey(TRIAL, "zombies", 1)));

        // Online downgrade back to Easy (threshold 2, already at 3) completes immediately on tick.
        effects.messages.clear();
        engine.onServerTick(tick(3, List.of(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, easy)), easy));

        assertEquals(QuestState.COMPLETED, progress.getQuestState(TRIAL));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(FOLLOWUP));
        assertEquals(1, effects.givenItems.size());

        // Switching back to Hardcore later never regresses completed TRIAL and never re-grants reward.
        StoryDifficultyContext hardcore =
            StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, true);
        engine.onServerTick(tick(4, List.of(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, hardcore)), hardcore));
        assertEquals(QuestState.COMPLETED, progress.getQuestState(TRIAL));
        assertEquals(1, effects.givenItems.size());
    }

    @Test
    void multiplePlayersMaintainIndependentProgressUnderSharedOnlineDifficultyChange() {
        StoryRuntimeSnapshot snapshot = twoStageSnapshot();
        StoryEngine engine = new StoryEngine();
        WorldStoryState world = new WorldStoryState();
        StoryProgress progressA = new StoryProgress();
        StoryProgress progressB = new StoryProgress();
        RecordingEffects effectsA = new RecordingEffects(progressA, world);
        RecordingEffects effectsB = new RecordingEffects(progressB, world);
        StoryDifficultyContext normal = StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true);
        StoryDifficultyContext easy = StoryDifficultyContext.of(StoryDifficultyTier.EASY, true);

        engine.reconcileTransaction(tx(PLAYER_A, "a", progressA, world, snapshot, effectsA, normal));
        engine.reconcileTransaction(tx(PLAYER_B, "b", progressB, world, snapshot, effectsB, normal));

        engine.dispatch(
            tx(PLAYER_A, "a", progressA, world, snapshot, effectsA, normal),
            new StoryEvent(StoryEventType.ENTITY_KILL, ZOMBIE, 2, Map.of())
        );
        engine.dispatch(
            tx(PLAYER_B, "b", progressB, world, snapshot, effectsB, normal),
            new StoryEvent(StoryEventType.ENTITY_KILL, ZOMBIE, 1, Map.of())
        );
        assertEquals(QuestState.ACTIVE, progressA.getQuestState(TRIAL));
        assertEquals(QuestState.ACTIVE, progressB.getQuestState(TRIAL));

        engine.onServerTick(tick(1, List.of(
            tx(PLAYER_A, "a", progressA, world, snapshot, effectsA, normal),
            tx(PLAYER_B, "b", progressB, world, snapshot, effectsB, normal)
        ), normal));
        effectsA.messages.clear();
        effectsB.messages.clear();

        engine.onServerTick(tick(2, List.of(
            tx(PLAYER_A, "a", progressA, world, snapshot, effectsA, easy),
            tx(PLAYER_B, "b", progressB, world, snapshot, effectsB, easy)
        ), easy));

        // Player A met Easy's 2-kill bar; Player B stayed at 1/2.
        assertEquals(QuestState.COMPLETED, progressA.getQuestState(TRIAL));
        assertEquals(QuestState.ACTIVE, progressA.getQuestState(FOLLOWUP));
        assertEquals(QuestState.ACTIVE, progressB.getQuestState(TRIAL));
        assertEquals(QuestState.LOCKED, progressB.getQuestState(FOLLOWUP));
        assertTrue(effectsB.messages.stream().anyMatch(msg ->
            hasTranslationKey(msg, "story.fireflymc.difficulty.requirement.counter")));
    }

    @Test
    void noMobSpawningAndPeacefulSwitchContinuousWatchSetAndAllowNonCombatCompletion() {
        StoryRuntimeSnapshot snapshot = twoStageSnapshot();
        StoryEngine engine = new StoryEngine();
        WorldStoryState world = new WorldStoryState();
        StoryProgress progress = new StoryProgress();
        RecordingEffects effects = new RecordingEffects(progress, world);
        MutableLocationState state = new MutableLocationState();
        StoryDifficultyContext hardCombat =
            StoryDifficultyContext.of(StoryDifficultyTier.HARD, true);
        StoryDifficultyContext peaceful =
            StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, true);
        StoryDifficultyContext normalNoSpawning =
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, false);

        engine.reconcileTransaction(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, state, hardCombat));
        assertTrue(engine.watched(PLAYER_A).isEmpty());

        engine.onServerTick(tick(1, List.of(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, state, hardCombat)
        ), hardCombat));
        engine.onServerTick(tick(2, List.of(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, state, normalNoSpawning)
        ), normalNoSpawning));
        assertTrue(engine.watched(PLAYER_A).contains(TRIAL));

        // Complete non-combat branch while mob spawning is disabled on Normal.
        engine.dispatch(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, state, normalNoSpawning),
            new StoryEvent(StoryEventType.CUSTOM_EVENT, VALVE_EVENT, 2, Map.of())
        );
        assertEquals(QuestState.ACTIVE, progress.getQuestState(TRIAL));
        state.atRoom = true;
        engine.onServerTick(tick(3, List.of(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, state, peaceful)
        ), peaceful));
        assertEquals(QuestState.COMPLETED, progress.getQuestState(TRIAL));
    }

    @Test
    void offlineDifficultyChangePromptsSummaryAndReconcilesOnRelogin() {
        StoryRuntimeSnapshot snapshot = twoStageSnapshot();
        StoryEngine engine = new StoryEngine();
        WorldStoryState world = new WorldStoryState();
        StoryProgress progress = new StoryProgress();
        RecordingEffects effects = new RecordingEffects(progress, world);
        StoryDifficultyContext hard = StoryDifficultyContext.of(StoryDifficultyTier.HARD, true);
        StoryDifficultyContext easy = StoryDifficultyContext.of(StoryDifficultyTier.EASY, true);

        // Player plays under Hard and records 2 kills, then logs off.
        engine.reconcileTransaction(tx(PLAYER_A, "a", progress, world, snapshot, effects, hard));
        assertTrue(effects.messages.stream().anyMatch(msg ->
            hasTranslationKey(msg, "story.fireflymc.difficulty.active_quest")));
        engine.dispatch(
            tx(PLAYER_A, "a", progress, world, snapshot, effects, hard),
            new StoryEvent(StoryEventType.ENTITY_KILL, ZOMBIE, 2, Map.of())
        );
        assertEquals(QuestState.ACTIVE, progress.getQuestState(TRIAL));

        // Player relogs after server switched to Easy while they were offline.
        effects.messages.clear();
        engine.reconcileTransaction(tx(PLAYER_A, "a", progress, world, snapshot, effects, easy));
        assertEquals(QuestState.COMPLETED, progress.getQuestState(TRIAL));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(FOLLOWUP));
        assertEquals(easy.storageKey(), progress.lastDifficultyKey().orElseThrow());
        assertTrue(effects.messages.stream().anyMatch(msg ->
            hasTranslationKey(msg, "story.fireflymc.difficulty.offline_changed")));
    }

    @Test
    void commandApiCounterResolvesDifficultyOnlyRequirementAndMessengerFormatsNoMobSpawning() {
        StoryRuntimeSnapshot snapshot = twoStageSnapshot();
        StoryEngine engine = new StoryEngine();
        engine.installSnapshot(snapshot);
        StoryEngine.CommandApi api = StoryEngine.CommandApi.of(engine);
        WorldStoryState world = new WorldStoryState();
        StoryProgress progress = new StoryProgress();
        progress.activate(TRIAL);
        RecordingEffects effects = new RecordingEffects(progress, world);
        StoryDifficultyContext hard = StoryDifficultyContext.of(StoryDifficultyTier.HARD, true);

        StoryEngine.StoryCommandContext<String> cmd = new StoryEngine.StoryCommandContext<>(
            PLAYER_A,
            "a",
            progress,
            world,
            snapshot,
            QuestEvaluator.CurrentState.empty(),
            effects,
            ignored -> {},
            () -> {},
            () -> true,
            true,
            hard
        );
        // "breaker" exists only in hard/hardcore difficulty_requirements, not shared requirements.
        assertEquals(
            StoryEngine.CommandResult.PERFORMED,
            api.counter(cmd, TRIAL, "breaker", ActionTypes.SetVarAction.Operation.ADD, 1)
        );
        assertEquals(1, progress.counter(new RequirementProgressKey(TRIAL, "breaker", 1)));

        Component label = StoryDifficultyMessenger.formatDifficultyLabel(
            new StoryDifficultyContext(Difficulty.HARD, false, false));
        assertTrue(hasTranslationKey(label, "story.fireflymc.difficulty.with_no_mob_spawning"));
    }

    private static boolean hasTranslationKey(Component component, String expectedKey) {
        if (component.getContents() instanceof TranslatableContents translatable) {
            if (expectedKey.equals(translatable.getKey())) {
                return true;
            }
            for (Object arg : translatable.getArgs()) {
                if (arg instanceof Component nested && hasTranslationKey(nested, expectedKey)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static StoryEngine.TransactionContext<String> tx(
        UUID playerId,
        String player,
        StoryProgress progress,
        WorldStoryState world,
        StoryRuntimeSnapshot snapshot,
        RecordingEffects effects,
        StoryDifficultyContext difficulty
    ) {
        return tx(
            playerId,
            player,
            progress,
            world,
            snapshot,
            effects,
            QuestEvaluator.CurrentState.empty(),
            difficulty
        );
    }

    private static StoryEngine.TransactionContext<String> tx(
        UUID playerId,
        String player,
        StoryProgress progress,
        WorldStoryState world,
        StoryRuntimeSnapshot snapshot,
        RecordingEffects effects,
        QuestEvaluator.CurrentState state,
        StoryDifficultyContext difficulty
    ) {
        return new StoryEngine.TransactionContext<>(
            playerId,
            player,
            progress,
            world,
            snapshot,
            state,
            effects,
            ignored -> {},
            () -> {},
            () -> true,
            true,
            difficulty
        );
    }

    private static StoryEngine.TickContext<String> tick(
        long serverTick,
        List<StoryEngine.TransactionContext<String>> players,
        StoryDifficultyContext difficulty
    ) {
        return new StoryEngine.TickContext<>(
            () -> true,
            serverTick,
            players,
            id -> players.stream()
                .filter(candidate -> candidate.playerId().equals(id))
                .map(StoryEngine.TransactionContext::player)
                .findFirst()
                .orElse(null),
            ignored -> {},
            difficulty
        );
    }

    private static StoryRuntimeSnapshot twoStageSnapshot() {
        Map<ResourceLocation, JsonElement> resources = Map.of(
            ResourceLocation.parse("fireflymc:story/chapters/diff.json"),
            JsonParser.parseString("""
                {"title":{"text":"Diff"},"subtitle":{"text":"Sub"},"index":0}
                """),
            ResourceLocation.parse("fireflymc:story/quests/diff/intro.json"),
            JsonParser.parseString("""
                {
                  "chapter": "fireflymc:diff",
                  "title": {"text": "Intro"},
                  "initial": true,
                  "requirements": [],
                  "on_complete": [
                    {"type": "fireflymc:unlock_quest", "quest": "fireflymc:diff/trial"}
                  ]
                }
                """),
            ResourceLocation.parse("fireflymc:story/quests/diff/trial.json"),
            JsonParser.parseString("""
                {
                  "chapter": "fireflymc:diff",
                  "title": {"text": "Trial"},
                  "difficulty_hints": {
                    "easy": {"text": "Easy mode"},
                    "hard": {"text": "Hard mode"},
                    "no_mob_spawning": {"text": "Use valve"}
                  },
                  "difficulty_requirements": {
                    "peaceful": [
                      {"id": "valve", "state_version": 1, "label": {"text": "Valves"},
                       "type": "fireflymc:custom_event", "event": "fireflymc:diff/valve", "count": 2},
                      {"id": "room", "type": "fireflymc:location",
                       "dimension": "minecraft:overworld", "x": 0.0, "y": 64.0, "z": 0.0, "radius": 4.0}
                    ],
                    "easy": [
                      {"id": "zombies", "state_version": 1, "label": {"text": "Zombies"},
                       "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 2}
                    ],
                    "normal": [
                      {"id": "zombies", "state_version": 1, "label": {"text": "Zombies"},
                       "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 3}
                    ],
                    "hard": [
                      {"id": "zombies", "state_version": 1, "label": {"text": "Zombies"},
                       "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 5},
                      {"id": "breaker", "state_version": 1, "label": {"text": "Breaker"},
                       "type": "fireflymc:custom_event", "event": "fireflymc:diff/breaker", "count": 1}
                    ],
                    "no_mob_spawning": [
                      {"id": "valve", "state_version": 1, "label": {"text": "Valves"},
                       "type": "fireflymc:custom_event", "event": "fireflymc:diff/valve", "count": 2},
                      {"id": "room", "type": "fireflymc:location",
                       "dimension": "minecraft:overworld", "x": 0.0, "y": 64.0, "z": 0.0, "radius": 4.0}
                    ]
                  },
                  "on_complete": [
                    {"type": "fireflymc:give_item", "item": "minecraft:torch", "count": 4},
                    {"type": "fireflymc:unlock_quest", "quest": "fireflymc:diff/followup"}
                  ]
                }
                """),
            ResourceLocation.parse("fireflymc:story/quests/diff/followup.json"),
            JsonParser.parseString("""
                {
                  "chapter": "fireflymc:diff",
                  "title": {"text": "Followup"},
                  "difficulty_requirements": {
                    "peaceful": [
                      {"id": "torch", "type": "fireflymc:inventory", "item": "minecraft:torch", "count": 1}
                    ],
                    "easy": [
                      {"id": "torch", "type": "fireflymc:inventory", "item": "minecraft:torch", "count": 2}
                    ],
                    "normal": [
                      {"id": "torch", "type": "fireflymc:inventory", "item": "minecraft:torch", "count": 4}
                    ],
                    "hard": [
                      {"id": "torch", "type": "fireflymc:inventory", "item": "minecraft:torch", "count": 8}
                    ]
                  }
                }
                """));
        PreparedStoryData prepared = StoryDefinitionLoader.prepare(resources);
        Map<PreparedStoryData.IndexDeclaration, Set<ResourceLocation>> resolvedTargets =
            new LinkedHashMap<>();
        for (PreparedStoryData.IndexDeclaration declaration : prepared.indexDeclarations()) {
            resolvedTargets.put(
                declaration,
                Set.of(ResourceLocation.parse(declaration.target()))
            );
        }
        return new StoryRuntimeSnapshot(
            prepared.chapters(),
            prepared.quests(),
            InterestIndex.fromDeclarations(resolvedTargets),
            prepared.graph(),
            "diff-test");
    }

    private static final class MutableLocationState implements QuestEvaluator.CurrentState {
        boolean atRoom;

        @Override
        public int inventoryCount(ResourceLocation item) {
            return 0;
        }

        @Override
        public boolean inDimension(ResourceLocation id) {
            return true;
        }

        @Override
        public boolean inBiome(ResourceLocation id) {
            return false;
        }

        @Override
        public boolean inBiomeTag(ResourceLocation id) {
            return false;
        }

        @Override
        public boolean inStructure(ResourceLocation id) {
            return false;
        }

        @Override
        public boolean inStructureTag(ResourceLocation id) {
            return false;
        }

        @Override
        public boolean atLocation(
            ResourceLocation dimension,
            double x,
            double y,
            double z,
            float radius
        ) {
            return atRoom;
        }

        @Override
        public boolean advancementDone(ResourceLocation id) {
            return false;
        }
    }

    private static final class RecordingEffects implements ActionExecutor.Effects<String> {
        private final StoryProgress progress;
        private final WorldStoryState world;
        final List<Component> messages = new ArrayList<>();
        final List<ResourceLocation> givenItems = new ArrayList<>();

        private RecordingEffects(StoryProgress progress, WorldStoryState world) {
            this.progress = progress;
            this.world = world;
        }

        @Override
        public boolean isServerThread(String player) {
            return true;
        }

        @Override
        public boolean setFlag(
            String player,
            StoryCondition.Scope scope,
            String flag,
            boolean value
        ) {
            return switch (scope) {
                case PLAYER -> progress.setFlag(flag, value);
                case WORLD -> world.setFlag(flag, value);
            };
        }

        @Override
        public boolean setPlayerVar(
            String player,
            String var,
            ActionTypes.SetVarAction.Operation operation,
            int amount,
            @Nullable Integer min,
            @Nullable Integer max
        ) {
            int lower = min == null ? Integer.MIN_VALUE : min;
            int upper = max == null ? Integer.MAX_VALUE : max;
            return switch (operation) {
                case SET -> progress.setVar(var, amount, lower, upper);
                case ADD -> progress.addVar(var, amount, lower, upper);
            };
        }

        @Override
        public void unlockQuest(String player, ResourceLocation quest) {
            progress.activate(quest);
        }

        @Override
        public ItemStack addToInventory(String player, ResourceLocation item, int count) {
            givenItems.add(item);
            return ItemStack.EMPTY;
        }

        @Override
        public void dropAtFeet(String player, ItemStack remaining) {}

        @Override
        public void playSound(String player, ResourceLocation sound, float volume, float pitch) {}

        @Override
        public void showTitle(
            String player,
            Component title,
            @Nullable Component subtitle,
            int fadeIn,
            int stay,
            int fadeOut
        ) {}

        @Override
        public void sendMessage(String player, Component message) {
            messages.add(message);
        }

        @Override
        public void executeCommand(String player, String command) {}

        @Override
        public void teleport(
            String player,
            ResourceLocation dimension,
            double x,
            double y,
            double z
        ) {}
    }
}
