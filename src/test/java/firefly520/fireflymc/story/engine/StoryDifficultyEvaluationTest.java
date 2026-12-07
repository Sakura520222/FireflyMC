package firefly520.fireflymc.story.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import firefly520.fireflymc.story.condition.ConditionTypes;
import firefly520.fireflymc.story.definition.QuestDefinition;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.loader.PreparedStoryData;
import firefly520.fireflymc.story.loader.StoryDefinitionLoader;
import firefly520.fireflymc.story.loader.StoryReloadListener;
import firefly520.fireflymc.story.loader.StoryValidator;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.RequirementProgressKey;
import firefly520.fireflymc.story.progress.StoryEncounterCheckpoint;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.progress.WorldStoryState;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StoryDifficultyEvaluationTest {
    private static final UUID PLAYER_ID =
        UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final ResourceLocation ZOMBIE =
        ResourceLocation.parse("minecraft:zombie");
    private static final ResourceLocation SLUICE_EVENT =
        ResourceLocation.parse("fireflymc:test/sluice_valve");
    private static final ResourceLocation CHECK_EVENT =
        ResourceLocation.parse("fireflymc:test/hard_recheck");
    private static final ResourceLocation QUEST_ID =
        ResourceLocation.parse("fireflymc:test/adaptive");

    private final QuestEvaluator evaluator = new QuestEvaluator();
    private final WorldStoryState world = new WorldStoryState();

    @BeforeAll
    static void bootstrapMinecraftCodecs() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void inactiveBranchEventsDoNotAdvanceProgressAndSameIdReusesCounterAcrossThresholds() {
        StoryRuntimeSnapshot snapshot = adaptiveSnapshot();
        QuestDefinition quest = snapshot.quests().get(QUEST_ID);
        StoryProgress progress = new StoryProgress();
        progress.activate(QUEST_ID);

        StoryDifficultyContext peaceful = StoryDifficultyContext.of(
            StoryDifficultyTier.PEACEFUL, false);
        StoryDifficultyContext normal = StoryDifficultyContext.of(
            StoryDifficultyTier.NORMAL, true);
        StoryDifficultyContext hard = StoryDifficultyContext.of(
            StoryDifficultyTier.HARD, true);
        StoryDifficultyContext hardcore = StoryDifficultyContext.of(
            StoryDifficultyTier.HARDCORE, true);

        // Peaceful ignores zombie kills and only responds to sluice custom events.
        assertEquals(Set.of(), evaluator.onEvent(
            progress, world, snapshot,
            new StoryEvent(StoryEventType.ENTITY_KILL, ZOMBIE, 1, Map.of()),
            QuestEvaluator.CurrentState.empty(),
            peaceful));
        assertEquals(0, progress.counter(new RequirementProgressKey(QUEST_ID, "zombies", 1)));

        // Advance sluice halfway on Peaceful (1/2).
        assertEquals(Set.of(QUEST_ID), evaluator.onEvent(
            progress, world, snapshot,
            new StoryEvent(StoryEventType.CUSTOM_EVENT, SLUICE_EVENT, 1, Map.of()),
            QuestEvaluator.CurrentState.empty(),
            peaceful));
        assertEquals(1, progress.counter(new RequirementProgressKey(QUEST_ID, "sluice", 1)));
        assertFalse(evaluator.evaluate(
            quest, progress, world, QuestEvaluator.CurrentState.empty(), peaceful));

        // Switch to Normal: sluice event is ignored; zombies advance to 2/3.
        assertEquals(Set.of(), evaluator.onEvent(
            progress, world, snapshot,
            new StoryEvent(StoryEventType.CUSTOM_EVENT, SLUICE_EVENT, 1, Map.of()),
            QuestEvaluator.CurrentState.empty(),
            normal));
        assertEquals(1, progress.counter(new RequirementProgressKey(QUEST_ID, "sluice", 1)));

        assertEquals(Set.of(QUEST_ID), evaluator.onEvent(
            progress, world, snapshot,
            new StoryEvent(StoryEventType.ENTITY_KILL, ZOMBIE, 2, Map.of()),
            QuestEvaluator.CurrentState.empty(),
            normal));
        assertEquals(2, progress.counter(new RequirementProgressKey(QUEST_ID, "zombies", 1)));
        assertFalse(evaluator.evaluate(
            quest, progress, world, QuestEvaluator.CurrentState.empty(), normal));

        // Upgrade to Hard (threshold 5 + recheck): existing 2 kills carry over under the same key!
        assertFalse(evaluator.evaluate(
            quest, progress, world, QuestEvaluator.CurrentState.empty(), hard));
        assertEquals(2, progress.counter(new RequirementProgressKey(QUEST_ID, "zombies", 1)));

        // Kill 1 more on Hard (3/5) and finish recheck, then Hardcore inherits Hard (still incomplete).
        evaluator.onEvent(
            progress, world, snapshot,
            new StoryEvent(StoryEventType.ENTITY_KILL, ZOMBIE, 1, Map.of()),
            QuestEvaluator.CurrentState.empty(),
            hard);
        evaluator.onEvent(
            progress, world, snapshot,
            new StoryEvent(StoryEventType.CUSTOM_EVENT, CHECK_EVENT, 1, Map.of()),
            QuestEvaluator.CurrentState.empty(),
            hard);
        assertEquals(3, progress.counter(new RequirementProgressKey(QUEST_ID, "zombies", 1)));
        assertFalse(evaluator.evaluate(
            quest, progress, world, QuestEvaluator.CurrentState.empty(), hardcore));

        // Reconcile preserves BOTH peaceful sluice progress and hard/normal zombie+recheck progress.
        progress.reconcile(snapshot);
        assertEquals(1, progress.counter(new RequirementProgressKey(QUEST_ID, "sluice", 1)));
        assertEquals(3, progress.counter(new RequirementProgressKey(QUEST_ID, "zombies", 1)));
        assertEquals(1, progress.counter(new RequirementProgressKey(QUEST_ID, "recheck", 1)));

        // Downgrade back to Normal (threshold 3): 3 >= 3 passes immediately!
        assertTrue(evaluator.evaluate(
            quest, progress, world, QuestEvaluator.CurrentState.empty(), normal));
    }

    @Test
    void continuousWatchSetFollowsActiveDifficultyBranch() {
        StoryRuntimeSnapshot snapshot = adaptiveSnapshot();
        StoryProgress progress = new StoryProgress();
        progress.activate(QUEST_ID);
        ContinuousWatchSet watches = new ContinuousWatchSet();

        // Peaceful has a location condition, so it is continuous.
        watches.rebuild(
            PLAYER_ID, snapshot, progress,
            StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, false));
        assertEquals(Set.of(QUEST_ID), watches.watched(PLAYER_ID));

        // Normal only has kill condition, so it needs no polling watch.
        watches.rebuild(
            PLAYER_ID, snapshot, progress,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true));
        assertEquals(Set.of(), watches.watched(PLAYER_ID));

        // No-mob-spawning switches back to the peaceful/sluice location route.
        watches.rebuild(
            PLAYER_ID, snapshot, progress,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, false));
        assertEquals(Set.of(QUEST_ID), watches.watched(PLAYER_ID));
    }

    @Test
    void legacyKillSaveLoadsAndPreservesOldCounterAcrossReloadAndUpgrade() {
        CompoundTag legacySave = new CompoundTag();
        CompoundTag questsTag = new CompoundTag();
        ListTag active = new ListTag();
        active.add(StringTag.valueOf(QUEST_ID.toString()));
        questsTag.put("active", active);
        legacySave.put("quests", questsTag);

        CompoundTag requirements = new CompoundTag();
        CompoundTag questReq = new CompoundTag();
        CompoundTag zombieReq = new CompoundTag();
        zombieReq.putInt("state_version", 1);
        zombieReq.putInt("counter", 2);
        questReq.put("zombies", zombieReq);
        requirements.put(QUEST_ID.toString(), questReq);
        legacySave.put("requirements", requirements);

        StoryProgress restored = new StoryProgress();
        restored.deserializeNBT(RegistryAccess.EMPTY, legacySave);
        assertEquals(QuestState.ACTIVE, restored.getQuestState(QUEST_ID));
        assertEquals(2, restored.counter(new RequirementProgressKey(QUEST_ID, "zombies", 1)));

        // Reconcile while server is on Peaceful MUST NOT delete legacy zombie kills!
        StoryRuntimeSnapshot snapshot = adaptiveSnapshot();
        restored.reconcile(snapshot);
        assertEquals(2, restored.counter(new RequirementProgressKey(QUEST_ID, "zombies", 1)));

        // Easy threshold is 2 -> passes immediately when switched to Easy!
        QuestDefinition quest = snapshot.quests().get(QUEST_ID);
        assertTrue(evaluator.evaluate(
            quest, restored, world, QuestEvaluator.CurrentState.empty(),
            StoryDifficultyContext.of(StoryDifficultyTier.EASY, true)));
        // Normal threshold is 3 -> needs 1 more!
        assertFalse(evaluator.evaluate(
            quest, restored, world, QuestEvaluator.CurrentState.empty(),
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true)));
    }

    @Test
    void encounterCheckpointsAndLastDifficultyKeyRoundTripInNbtWithoutPollutingEmptySaves() {
        StoryProgress clean = new StoryProgress();
        CompoundTag emptyNbt = clean.serializeNBT(RegistryAccess.EMPTY);
        assertFalse(emptyNbt.contains("last_difficulty"));
        assertFalse(emptyNbt.contains("encounters"));

        CompoundTag meta = new CompoundTag();
        meta.putBoolean("weakness_exposed", true);
        StoryEncounterCheckpoint checkpoint =
            new StoryEncounterCheckpoint("phase_2", 142.5D, 250.0D, meta);
        clean.setLastDifficultyKey("hard:spawning=true");
        clean.putEncounter("prologue.guardian", checkpoint);

        CompoundTag saved = clean.serializeNBT(RegistryAccess.EMPTY);
        StoryProgress restored = new StoryProgress();
        restored.deserializeNBT(RegistryAccess.EMPTY, saved);

        assertEquals("hard:spawning=true", restored.lastDifficultyKey().orElseThrow());
        StoryEncounterCheckpoint restoredCheckpoint =
            restored.encounter("prologue.guardian").orElseThrow();
        assertEquals("phase_2", restoredCheckpoint.phase());
        assertEquals(142.5D, restoredCheckpoint.health());
        assertEquals(250.0D, restoredCheckpoint.maxHealth());
        assertTrue(restoredCheckpoint.metadata().getBoolean("weakness_exposed"));
    }

    private static StoryRuntimeSnapshot adaptiveSnapshot() {
        Map<ResourceLocation, JsonElement> resources = Map.of(
            ResourceLocation.parse("fireflymc:story/chapters/test.json"),
            JsonParser.parseString("""
                {"title":{"text":"Test"},"subtitle":{"text":"Sub"},"index":0}
                """),
            ResourceLocation.parse("fireflymc:story/quests/test/intro.json"),
            JsonParser.parseString("""
                {"chapter":"fireflymc:test","title":{"text":"Intro"},"initial":true,"requirements":[]}
                """),
            ResourceLocation.parse("fireflymc:story/quests/test/adaptive.json"),
            JsonParser.parseString("""
                {
                  "chapter": "fireflymc:test",
                  "title": {"text": "Adaptive"},
                  "difficulty_requirements": {
                    "peaceful": [
                      {"id": "sluice", "state_version": 1, "type": "fireflymc:custom_event",
                       "event": "fireflymc:test/sluice_valve", "count": 2},
                      {"id": "sluice_room", "type": "fireflymc:location",
                       "dimension": "minecraft:overworld", "x": 0.0, "y": 64.0, "z": 0.0, "radius": 4.0}
                    ],
                    "easy": [
                      {"id": "zombies", "state_version": 1, "type": "fireflymc:kill",
                       "entity": "minecraft:zombie", "count": 2}
                    ],
                    "normal": [
                      {"id": "zombies", "state_version": 1, "type": "fireflymc:kill",
                       "entity": "minecraft:zombie", "count": 3}
                    ],
                    "hard": [
                      {"id": "zombies", "state_version": 1, "type": "fireflymc:kill",
                       "entity": "minecraft:zombie", "count": 5},
                      {"id": "recheck", "state_version": 1, "type": "fireflymc:custom_event",
                       "event": "fireflymc:test/hard_recheck", "count": 1}
                    ],
                    "no_mob_spawning": [
                      {"id": "sluice", "state_version": 1, "type": "fireflymc:custom_event",
                       "event": "fireflymc:test/sluice_valve", "count": 2},
                      {"id": "sluice_room", "type": "fireflymc:location",
                       "dimension": "minecraft:overworld", "x": 0.0, "y": 64.0, "z": 0.0, "radius": 4.0}
                    ]
                  }
                }
                """));
        PreparedStoryData prepared = StoryDefinitionLoader.prepare(resources);
        Map<PreparedStoryData.IndexDeclaration, Set<ResourceLocation>> resolvedTargets =
            new java.util.LinkedHashMap<>();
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
            "test");
    }
}
