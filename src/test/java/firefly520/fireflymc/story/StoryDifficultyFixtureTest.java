package firefly520.fireflymc.story;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import firefly520.fireflymc.story.condition.ConditionTypes;
import firefly520.fireflymc.story.definition.QuestDefinition;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.engine.InterestIndex;
import firefly520.fireflymc.story.engine.QuestEvaluator;
import firefly520.fireflymc.story.engine.StoryEvent;
import firefly520.fireflymc.story.engine.StoryEventType;
import firefly520.fireflymc.story.engine.StoryRuntimeSnapshot;
import firefly520.fireflymc.story.loader.PreparedStoryData;
import firefly520.fireflymc.story.loader.StoryDefinitionLoader;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.RequirementProgressKey;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.progress.WorldStoryState;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StoryDifficultyFixtureTest {
    private static final ResourceLocation TRIAL =
        ResourceLocation.parse("fireflymc:diff_test/trial_night");
    private static final ResourceLocation AFTERMATH =
        ResourceLocation.parse("fireflymc:diff_test/aftermath");
    private static final ResourceLocation ZOMBIE =
        ResourceLocation.parse("minecraft:zombie");
    private static final ResourceLocation SHARD =
        ResourceLocation.parse("minecraft:echo_shard");

    @BeforeAll
    static void bootstrapMinecraftCodecs() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void temporaryDifficultyFixtureLoadsAlongsideBundledPrologueAndCoversAllTiers()
        throws IOException {
        Map<ResourceLocation, JsonElement> combined = loadCombinedResources();
        PreparedStoryData prepared = StoryDefinitionLoader.prepare(combined);

        assertTrue(prepared.chapters().containsKey(ResourceLocation.parse("fireflymc:prologue")));
        assertTrue(prepared.chapters().containsKey(ResourceLocation.parse("fireflymc:chapter1")));
        assertTrue(prepared.chapters().containsKey(ResourceLocation.parse("fireflymc:diff_test")));
        assertEquals(17, prepared.quests().size());

        QuestDefinition trial = prepared.quests().get(TRIAL);
        QuestDefinition aftermath = prepared.quests().get(AFTERMATH);
        assertEquals(3, trial.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, false)).size());
        assertEquals(2, trial.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.EASY, true)).size());
        assertEquals(2, trial.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true)).size());
        assertEquals(3, trial.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.HARD, true)).size());
        // Trial omits hardcore, so it inherits hard requirements (shard_token, kill_zombies, hard_relay).
        assertEquals(
            trial.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.HARD, true)),
            trial.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, true))
        );
        // Aftermath explicitly overrides hardcore (12 torches + oath vs hard's 8 torches).
        assertEquals(1, aftermath.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.HARD, true)).size());
        assertEquals(2, aftermath.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, true)).size());
        // No-mob-spawning object variant overrides per tier on aftermath.
        var noSpawnEasyReq = aftermath.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.EASY, false)).getFirst().condition();
        assertEquals(2, ((ConditionTypes.InventoryCondition) noSpawnEasyReq).count());
        // Trial has 2 requirements when spawning disabled (shard_token + inspect_nodes x3).
        assertEquals(2, trial.effectiveRequirements(
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, false)).size());
    }

    @Test
    void reloadAfterThresholdAdjustmentsPreservesCrossDifficultyCounters() throws IOException {
        PreparedStoryData initialData = StoryDefinitionLoader.prepare(loadCombinedResources());
        StoryRuntimeSnapshot v1 = snapshot(initialData, "rev1");
        StoryRuntimeSnapshot v2 = snapshot(initialData, "rev2");
        StoryProgress progress = new StoryProgress();
        WorldStoryState world = new WorldStoryState();
        QuestEvaluator evaluator = new QuestEvaluator();
        StoryDifficultyContext easy = StoryDifficultyContext.of(StoryDifficultyTier.EASY, true);
        StoryDifficultyContext hard = StoryDifficultyContext.of(StoryDifficultyTier.HARD, true);

        progress.activate(TRIAL);
        evaluator.onEvent(progress, world, v1,
            new StoryEvent(StoryEventType.ITEM_PICKUP, SHARD, 1, Map.of()),
            QuestEvaluator.CurrentState.empty(), hard);
        evaluator.onEvent(progress, world, v1,
            new StoryEvent(StoryEventType.ENTITY_KILL, ZOMBIE, 3, Map.of()),
            QuestEvaluator.CurrentState.empty(), hard);

        assertEquals(QuestState.ACTIVE, progress.getQuestState(TRIAL));
        progress.reconcile(v2);
        assertEquals(3, progress.counter(new RequirementProgressKey(TRIAL, "kill_zombies", 1)));
        assertFalse(evaluator.evaluate(v2.quests().get(TRIAL), progress, world,
            QuestEvaluator.CurrentState.empty(), hard));
        assertTrue(evaluator.evaluate(v2.quests().get(TRIAL), progress, world,
            QuestEvaluator.CurrentState.empty(), easy));
    }

    private static Map<ResourceLocation, JsonElement> loadCombinedResources() throws IOException {
        Map<ResourceLocation, JsonElement> resources = new LinkedHashMap<>();
        Path bundledRoot = Path.of("src/main/resources/data/fireflymc");
        collectJsonFiles(bundledRoot, resources);
        Path fixtureRoot = Path.of("src/test/resources/story_fixture/difficulty/data/fireflymc");
        collectJsonFiles(fixtureRoot, resources);
        return resources;
    }

    private static void collectJsonFiles(
        Path root,
        Map<ResourceLocation, JsonElement> out
    ) throws IOException {
        try (var paths = Files.walk(root)) {
            for (Path file : paths.filter(Files::isRegularFile).sorted().toList()) {
                String relative = root.relativize(file).toString().replace('\\', '/');
                try (var reader = new InputStreamReader(Files.newInputStream(file),
                    StandardCharsets.UTF_8)) {
                    out.put(ResourceLocation.parse("fireflymc:" + relative),
                        JsonParser.parseReader(reader));
                }
            }
        }
    }

    private static StoryRuntimeSnapshot snapshot(PreparedStoryData prepared, String revision) {
        Map<PreparedStoryData.IndexDeclaration, Set<ResourceLocation>> resolved =
            new LinkedHashMap<>();
        for (PreparedStoryData.IndexDeclaration declaration : prepared.indexDeclarations()) {
            resolved.put(declaration, Set.of(ResourceLocation.parse(declaration.target())));
        }
        return new StoryRuntimeSnapshot(
            prepared.chapters(),
            prepared.quests(),
            InterestIndex.fromDeclarations(resolved),
            prepared.graph(),
            revision);
    }
}
