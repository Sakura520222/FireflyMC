package firefly520.fireflymc.story.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import firefly520.fireflymc.story.condition.ConditionTypes;
import firefly520.fireflymc.story.definition.StoryCodecs.StoryDefinitionException;
import firefly520.fireflymc.story.loader.PreparedStoryData;
import firefly520.fireflymc.story.loader.StoryDefinitionLoader;
import firefly520.fireflymc.story.loader.StoryReloadListener;
import firefly520.fireflymc.story.loader.StoryValidator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.Difficulty;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StoryDifficultyDefinitionTest {
    private static final ResourceLocation CHAPTER_PATH =
        ResourceLocation.parse("fireflymc:story/chapters/test.json");
    private static final ResourceLocation INITIAL_PATH =
        ResourceLocation.parse("fireflymc:story/quests/test/intro.json");
    private static final ResourceLocation QUEST_PATH =
        ResourceLocation.parse("fireflymc:story/quests/test/trial.json");
    private static final ResourceLocation QUEST_ID =
        ResourceLocation.parse("fireflymc:test/trial");

    @BeforeAll
    static void bootstrapMinecraftCodecs() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void contextMapsFourDifficultiesHardcoreAndMobSpawning() {
        var peaceful = new StoryDifficultyContext(Difficulty.PEACEFUL, false, false);
        var easy = new StoryDifficultyContext(Difficulty.EASY, false, true);
        var normal = new StoryDifficultyContext(Difficulty.NORMAL, false, true);
        var hard = new StoryDifficultyContext(Difficulty.HARD, false, true);
        var hardcore = new StoryDifficultyContext(Difficulty.HARD, true, true);
        var normalNoSpawn = new StoryDifficultyContext(Difficulty.NORMAL, false, false);

        assertEquals(StoryDifficultyTier.PEACEFUL, peaceful.tier());
        assertFalse(peaceful.isCombatAllowed());

        assertEquals(StoryDifficultyTier.EASY, easy.tier());
        assertTrue(easy.isCombatAllowed());

        assertEquals(StoryDifficultyTier.NORMAL, normal.tier());
        assertTrue(normal.isCombatAllowed());

        assertEquals(StoryDifficultyTier.HARD, hard.tier());
        assertTrue(hard.isCombatAllowed());

        assertEquals(StoryDifficultyTier.HARDCORE, hardcore.tier());
        assertTrue(hardcore.isCombatAllowed());

        assertEquals(StoryDifficultyTier.NORMAL, normalNoSpawn.tier());
        assertFalse(normalNoSpawn.isCombatAllowed());

        assertEquals(
            new StoryDifficultyContext(Difficulty.PEACEFUL, false, true).storageKey(),
            peaceful.storageKey());
    }

    @Test
    void parsesAllFourTiersHardcoreInheritanceAndNoMobSpawningBranches() {
        QuestDefinition quest = StoryCodecs.parseQuest(QUEST_ID, JsonParser.parseString("""
            {
              "chapter": "fireflymc:test",
              "title": {"text": "Trial"},
              "requirements": [
                {"id": "arrive", "type": "fireflymc:custom_event", "event": "fireflymc:arrive", "count": 1,
                 "label": {"text": "Reach site"}}
              ],
              "difficulty_requirements": {
                "peaceful": [
                  {"id": "sluice", "type": "fireflymc:custom_event", "event": "fireflymc:sluice", "count": 1}
                ],
                "easy": [
                  {"id": "zombies", "state_version": 1, "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 2}
                ],
                "normal": [
                  {"id": "zombies", "state_version": 1, "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 3}
                ],
                "hard": [
                  {"id": "zombies", "state_version": 1, "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 5},
                  {"id": "recheck", "type": "fireflymc:custom_event", "event": "fireflymc:recheck", "count": 1}
                ],
                "no_mob_spawning": {
                  "easy": [
                    {"id": "sluice_easy", "type": "fireflymc:custom_event", "event": "fireflymc:sluice_easy", "count": 1}
                  ],
                  "normal": [
                    {"id": "sluice_normal", "type": "fireflymc:custom_event", "event": "fireflymc:sluice_normal", "count": 1}
                  ],
                  "hard": [
                    {"id": "sluice_hard", "type": "fireflymc:custom_event", "event": "fireflymc:sluice_hard", "count": 1}
                  ]
                }
              },
              "difficulty_hints": {
                "peaceful": {"text": "Peaceful hint"},
                "hard": {"text": "Hard hint"},
                "no_mob_spawning": {"text": "No-spawn hint"}
              },
              "on_complete": []
            }
            """));

        assertTrue(quest.hasDifficultyVariants());
        assertEquals("Reach site", quest.requirements().getFirst().label().getString());

        var peaceful = quest.effectiveRequirementEntries(
            StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, false));
        assertEquals(List.of("arrive", "sluice"),
            peaceful.stream().map(entry -> entry.requirement().id()).toList());
        assertEquals("difficulty_requirements.peaceful[0]", peaceful.get(1).fieldPath());
        assertEquals("Peaceful hint", quest.activeDifficultyHint(
            StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, false)).getString());

        var easy = quest.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.EASY, true));
        assertEquals(2, ((ConditionTypes.KillCondition) easy.get(1).condition()).count());
        assertNull(quest.activeDifficultyHint(
            StoryDifficultyContext.of(StoryDifficultyTier.EASY, true)));

        var normal = quest.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true));
        assertEquals(3, ((ConditionTypes.KillCondition) normal.get(1).condition()).count());

        var hard = quest.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.HARD, true));
        assertEquals(3, hard.size());
        assertEquals(5, ((ConditionTypes.KillCondition) hard.get(1).condition()).count());
        assertEquals("Hard hint", quest.activeDifficultyHint(
            StoryDifficultyContext.of(StoryDifficultyTier.HARD, true)).getString());

        // Hardcore inherits Hard requirements and Hard hint when hardcore is not overridden.
        var hardcore = quest.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, true));
        assertEquals(hard, hardcore);
        assertEquals("Hard hint", quest.activeDifficultyHint(
            StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, true)).getString());

        // No-mob-spawning picks per-tier sluice gate and hardcore inherits hard sluice gate.
        var normalNoSpawn = quest.effectiveRequirementEntries(
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, false));
        assertEquals("sluice_normal", normalNoSpawn.get(1).requirement().id());
        assertEquals("difficulty_requirements.no_mob_spawning.normal[0]",
            normalNoSpawn.get(1).fieldPath());
        assertEquals("No-spawn hint", quest.activeDifficultyHint(
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, false)).getString());

        var hardcoreNoSpawn = quest.effectiveRequirementEntries(
            StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, false));
        assertEquals("sluice_hard", hardcoreNoSpawn.get(1).requirement().id());
    }

    @Test
    void sharedNoMobSpawningArrayAppliesToAllCombatDifficulties() {
        QuestDefinition quest = StoryCodecs.parseQuest(QUEST_ID, JsonParser.parseString("""
            {
              "chapter": "fireflymc:test",
              "title": {"text": "Shared fallback"},
              "difficulty_requirements": {
                "peaceful": [
                  {"id": "peaceful_step", "type": "fireflymc:custom_event", "event": "fireflymc:p", "count": 1}
                ],
                "easy": [
                  {"id": "combat", "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 1}
                ],
                "normal": [
                  {"id": "combat", "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 2}
                ],
                "hard": [
                  {"id": "combat", "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 3}
                ],
                "hardcore": [
                  {"id": "combat", "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 4}
                ],
                "no_mob_spawning": [
                  {"id": "fallback", "type": "fireflymc:custom_event", "event": "fireflymc:fallback", "count": 1}
                ]
              }
            }
            """));

        assertEquals(4, ((ConditionTypes.KillCondition) quest.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, true)).getFirst().condition()).count());
        assertEquals("fallback", quest.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.EASY, false)).getFirst().id());
        assertEquals("fallback", quest.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, false)).getFirst().id());
        assertEquals("peaceful_step", quest.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, false)).getFirst().id());
    }

    @Test
    void rejectsMissingTiersIncompatibleSharedIdsAndInitialRequirements() {
        var missingHard = assertThrowsExactly(StoryDefinitionException.class, () ->
            StoryCodecs.parseQuest(QUEST_ID, JsonParser.parseString("""
                {
                  "chapter": "fireflymc:test",
                  "title": {"text": "Bad"},
                  "difficulty_requirements": {
                    "peaceful": [],
                    "easy": [],
                    "normal": []
                  }
                }
                """)));
        assertTrue(missingHard.getMessage().contains("difficulty_requirements.hard is required"));

        var versionConflict = assertThrowsExactly(StoryDefinitionException.class, () ->
            StoryCodecs.parseQuest(QUEST_ID, JsonParser.parseString("""
                {
                  "chapter": "fireflymc:test",
                  "title": {"text": "Bad"},
                  "difficulty_requirements": {
                    "peaceful": [],
                    "easy": [{"id": "zombies", "state_version": 1, "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 1}],
                    "normal": [{"id": "zombies", "state_version": 2, "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 2}],
                    "hard": []
                  }
                }
                """)));
        assertTrue(versionConflict.getMessage().contains("state_version conflicts"));

        var persistenceConflict = assertThrowsExactly(StoryDefinitionException.class, () ->
            StoryCodecs.parseQuest(QUEST_ID, JsonParser.parseString("""
                {
                  "chapter": "fireflymc:test",
                  "title": {"text": "Bad"},
                  "difficulty_requirements": {
                    "peaceful": [{"id": "shared", "type": "fireflymc:location", "dimension": "minecraft:overworld", "x": 0, "y": 64, "z": 0, "radius": 2}],
                    "easy": [{"id": "shared", "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 1}],
                    "normal": [],
                    "hard": []
                  }
                }
                """)));
        assertTrue(persistenceConflict.getMessage().contains("persistence"));

        var duplicateCommon = assertThrowsExactly(StoryDefinitionException.class, () ->
            StoryCodecs.parseQuest(QUEST_ID, JsonParser.parseString("""
                {
                  "chapter": "fireflymc:test",
                  "title": {"text": "Bad"},
                  "requirements": [{"id": "shared", "type": "fireflymc:custom_event", "event": "fireflymc:a", "count": 1}],
                  "difficulty_requirements": {
                    "peaceful": [{"id": "shared", "type": "fireflymc:custom_event", "event": "fireflymc:b", "count": 1}],
                    "easy": [],
                    "normal": [],
                    "hard": []
                  }
                }
                """)));
        assertTrue(duplicateCommon.getMessage().contains("duplicates common requirement"));

        Map<ResourceLocation, JsonElement> initialResources = Map.of(
            CHAPTER_PATH, JsonParser.parseString("""
                {"title":{"text":"Test"},"subtitle":{"text":"Sub"},"index":1}
                """),
            INITIAL_PATH, JsonParser.parseString("""
                {
                  "chapter": "fireflymc:test",
                  "title": {"text": "Intro"},
                  "initial": true,
                  "difficulty_requirements": {
                    "peaceful": [{"id": "p", "type": "fireflymc:custom_event", "event": "fireflymc:p", "count": 1}],
                    "easy": [],
                    "normal": [],
                    "hard": []
                  }
                }
                """));
        var initialErr = assertThrowsExactly(StoryDefinitionException.class,
            () -> StoryDefinitionLoader.prepare(initialResources));
        assertTrue(initialErr.getMessage().contains("initial quest requirements must be empty"));
    }

    @Test
    void validatorChecksResourcesAcrossAllFourDifficultyBranches() {
        Map<ResourceLocation, JsonElement> resources = Map.of(
            CHAPTER_PATH, JsonParser.parseString("""
                {"title":{"text":"Test"},"subtitle":{"text":"Sub"},"index":1}
                """),
            INITIAL_PATH, JsonParser.parseString("""
                {"chapter":"fireflymc:test","title":{"text":"Intro"},"initial":true,"requirements":[]}
                """),
            QUEST_PATH, JsonParser.parseString("""
                {
                  "chapter": "fireflymc:test",
                  "title": {"text": "Trial"},
                  "difficulty_requirements": {
                    "peaceful": [{"id": "p", "type": "fireflymc:pickup", "item": "minecraft:echo_shard", "count": 1}],
                    "easy": [{"id": "e", "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 1}],
                    "normal": [{"id": "n", "type": "fireflymc:kill", "entity": "minecraft:zombie", "count": 2}],
                    "hard": [{"id": "h", "type": "fireflymc:kill", "entity": "minecraft:missing_boss", "count": 1}]
                  }
                }
                """));
        PreparedStoryData prepared = StoryDefinitionLoader.prepare(resources);
        assertTrue(prepared.indexDeclarations().stream().anyMatch(d ->
            d.field().equals("difficulty_requirements.hard[0]")));

        StoryReloadListener.ReferenceResolver resolver = new StoryReloadListener.ReferenceResolver() {
            @Override
            public boolean exists(PreparedStoryData.IndexDeclaration.Kind kind, ResourceLocation target) {
                return target.equals(ResourceLocation.parse("minecraft:echo_shard"))
                    || target.equals(ResourceLocation.parse("minecraft:zombie"));
            }

            @Override
            public Set<ResourceLocation> tagMembers(PreparedStoryData.IndexDeclaration.Kind kind, ResourceLocation target) {
                return Set.of();
            }

            @Override
            public boolean tagExists(PreparedStoryData.IndexDeclaration.Kind kind, ResourceLocation target) {
                return false;
            }

            @Override
            public boolean advancementExists(ResourceLocation target) {
                return false;
            }
        };

        var exception = assertThrowsExactly(StoryDefinitionException.class,
            () -> invokeValidateResources(prepared, resolver));
        assertTrue(exception.getMessage().contains("difficulty_requirements.hard[0]"),
            exception.getMessage());
        assertTrue(exception.getMessage().contains("minecraft:missing_boss"),
            exception.getMessage());
    }

    private static void invokeValidateResources(
        PreparedStoryData prepared,
        StoryReloadListener.ReferenceResolver resolver
    ) {
        try {
            var method = StoryValidator.class.getDeclaredMethod(
                "validateResources",
                PreparedStoryData.class,
                StoryReloadListener.ReferenceResolver.class);
            method.setAccessible(true);
            method.invoke(null, prepared, resolver);
        } catch (java.lang.reflect.InvocationTargetException wrapped) {
            if (wrapped.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new RuntimeException(wrapped.getCause());
        } catch (ReflectiveOperationException exception) {
            throw new RuntimeException(exception);
        }
    }
}
