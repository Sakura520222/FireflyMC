package firefly520.fireflymc.story;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import firefly520.fireflymc.story.action.ActionTypes;
import firefly520.fireflymc.story.condition.ConditionTypes;
import firefly520.fireflymc.story.condition.StoryCondition;
import firefly520.fireflymc.story.definition.QuestDefinition;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.loader.PreparedStoryData;
import firefly520.fireflymc.story.loader.StoryDefinitionLoader;
import firefly520.fireflymc.story.loader.StoryRevision;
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

class StoryPrologueTest {
    private static final List<String> NODES = List.of(
        "first_light",
        "verify_route",
        "open_vault",
        "find_memory",
        "heard_voice",
        "separate_playback",
        "recover_core",
        "calibrate_and_return",
        "embers_end"
    );

    private static final List<String> ADAPTIVE_STAGES = List.of(
        "verify_route",
        "open_vault",
        "separate_playback",
        "recover_core",
        "calibrate_and_return"
    );

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void bundledPrologueHasOneInitialAndCompleteNineNodeChain() throws IOException {
        PreparedStoryData data = StoryDefinitionLoader.prepare(resources());
        assertEquals(1, data.chapters().size());
        assertEquals(9, data.quests().size());
        assertEquals(Set.of(quest("first_light")), data.graph().initialQuests());
        assertTrue(data.quests().get(quest("first_light")).requirements().isEmpty());
        for (int index = 0; index < NODES.size(); index++) {
            assertEquals(
                index + 1 < NODES.size() ? List.of(quest(NODES.get(index + 1))) : List.of(),
                data.graph().outgoing(quest(NODES.get(index))),
                "Expected linear chain edge from " + NODES.get(index)
            );
        }
        var memory = data.quests().get(quest("find_memory")).requirements().getFirst().condition();
        assertInstanceOf(ConditionTypes.PickupCondition.class, memory);
        assertEquals(
            ResourceLocation.parse("minecraft:echo_shard"),
            ((ConditionTypes.PickupCondition) memory).item()
        );
    }

    @Test
    void allFiveStagesCoverAllDifficultiesHardcoreInheritanceAndNoMobSpawningSluice()
        throws IOException {
        PreparedStoryData data = StoryDefinitionLoader.prepare(resources());
        for (String stage : ADAPTIVE_STAGES) {
            QuestDefinition def = data.quests().get(quest(stage));
            assertTrue(def.hasDifficultyVariants(), stage + " must have difficulty_requirements");
            for (StoryDifficultyTier tier : StoryDifficultyTier.values()) {
                var reqs = def.effectiveRequirements(StoryDifficultyContext.of(tier, true));
                assertFalse(reqs.isEmpty(), stage + " must have requirements for " + tier);
                assertNotNull(
                    def.activeDifficultyHint(StoryDifficultyContext.of(tier, true)),
                    stage + " must have hint for " + tier
                );
            }
            // Hardcore inherits hard across all five prologue stages.
            assertEquals(
                def.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.HARD, true)),
                def.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, true)),
                stage + " hardcore must inherit hard requirements"
            );
        }

        // Stage 4 recover_core has combat branches when mob spawning is enabled, and sluice branches
        // on Peaceful and when mob spawning is disabled.
        QuestDefinition recoverCore = data.quests().get(quest("recover_core"));
        assertTrue(recoverCore.effectiveRequirements(
                StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, false))
            .stream().anyMatch(r -> r.id().equals("sluice_isolate_backflow")));
        assertTrue(recoverCore.effectiveRequirements(
                StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true))
            .stream().anyMatch(r -> r.id().equals("combat_defeat_guardian")));
        assertTrue(recoverCore.effectiveRequirements(
                StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, false))
            .stream().anyMatch(r -> r.id().equals("sluice_isolate_backflow")));
        assertTrue(recoverCore.effectiveRequirements(
                StoryDifficultyContext.of(StoryDifficultyTier.HARD, false))
            .stream().anyMatch(r -> r.id().equals("sluice_verify_no_backflow")));
        assertTrue(recoverCore.effectiveRequirements(
                StoryDifficultyContext.of(StoryDifficultyTier.EASY, false))
            .stream().noneMatch(r -> r.id().equals("sluice_verify_no_backflow")));

        // Finale preserves world flag and 3 bread reward.
        QuestDefinition finale = data.quests().get(quest("embers_end"));
        assertTrue(finale.onComplete().stream().anyMatch(action ->
            action instanceof ActionTypes.SetFlagAction flag
                && flag.scope() == StoryCondition.Scope.WORLD
                && flag.flag().equals("prologue.awaiting_firefly") && flag.value()));
        assertTrue(finale.onComplete().stream().anyMatch(action ->
            action instanceof ActionTypes.GiveItemAction give
                && give.item().equals(ResourceLocation.parse("minecraft:bread"))
                && give.count() == 3));
    }

    @Test
    void everyStoryTranslationExistsInBothLanguagesAndKeepsFireflyUnnamedInPrologue()
        throws IOException {
        Map<ResourceLocation, JsonElement> resources = resources();
        JsonObject zh = json("assets/fireflymc/lang/zh_cn.json");
        JsonObject en = json("assets/fireflymc/lang/en_us.json");
        for (JsonObject translations : List.of(zh, en)) {
            resources.values().forEach(value -> assertTranslations(value, translations));
        }

        // All story.fireflymc.prologue.* keys must be mirrored between zh_cn and en_us, and none
        // may prematurely reveal Firefly's name or original game version numbers.
        for (String key : zh.keySet()) {
            if (key.startsWith("story.fireflymc.prologue.")) {
                assertTrue(en.has(key), "Missing en_us translation for " + key);
                String zhVal = zh.get(key).getAsString();
                String enVal = en.get(key).getAsString();
                assertFalse(zhVal.isBlank(), "Blank zh_cn translation for " + key);
                assertFalse(enVal.isBlank(), "Blank en_us translation for " + key);
                assertFalse(zhVal.contains("流萤"), "Prologue must not name Firefly in zh_cn: " + key);
                assertFalse(enVal.toLowerCase().contains("firefly"),
                    "Prologue must not name Firefly in en_us: " + key);
            }
        }
        for (String key : en.keySet()) {
            if (key.startsWith("story.fireflymc.prologue.")) {
                assertTrue(zh.has(key), "Missing zh_cn translation for " + key);
            }
        }
    }

    @Test
    void allEngineCapabilitiesHaveAnIsolatedDatapackFixture() throws IOException {
        Path root = Path.of("src/test/resources/story_fixture/coverage/data/fireflymc");
        Map<ResourceLocation, JsonElement> resources = new LinkedHashMap<>();
        try (var paths = Files.walk(root)) {
            for (Path file : paths.filter(Files::isRegularFile).sorted().toList()) {
                resources.put(ResourceLocation.parse("fireflymc:" + root.relativize(file)
                    .toString().replace('\\', '/')), JsonParser.parseString(Files.readString(file)));
            }
        }
        var data = StoryDefinitionLoader.prepare(resources);
        var probes = data.quests().get(ResourceLocation.parse("fireflymc:coverage/probes"));
        assertEquals(10, probes.requirements().stream().map(r -> r.condition().getClass()).distinct().count());
        assertEquals(9, probes.onComplete().stream().map(Object::getClass).distinct().count());
        assertEquals(ResourceLocation.parse("minecraft:story/mine_stone"),
            ((ConditionTypes.AdvancementCondition) probes.requirements().stream()
                .filter(r -> r.id().equals("advancement")).findFirst().orElseThrow().condition()).advancement());
        assertTrue(StoryDefinitionLoader.prepare(resources()).quests().keySet().stream()
            .noneMatch(id -> id.getPath().startsWith("coverage/")));
    }

    @Test
    void datapackTitleOverrideChangesRevisionWithoutChangingBundledContent() throws IOException {
        Map<ResourceLocation, JsonElement> resources = resources();
        String original = StoryRevision.sha256(StoryDefinitionLoader.prepare(resources));
        ResourceLocation file = ResourceLocation.parse(
            "fireflymc:story/quests/prologue/first_light.json");
        JsonObject override = resources.get(file).deepCopy().getAsJsonObject();
        override.add("title", JsonParser.parseString("{\"text\":\"Datapack override\"}"));
        resources.put(file, override);
        assertNotEquals(original, StoryRevision.sha256(StoryDefinitionLoader.prepare(resources)));
        assertEquals(original, StoryRevision.sha256(StoryDefinitionLoader.prepare(resources())));
    }

    private static void assertTranslations(JsonElement value, JsonObject translations) {
        if (value.isJsonArray()) {
            value.getAsJsonArray().forEach(child -> assertTranslations(child, translations));
        } else if (value.isJsonObject()) {
            JsonObject object = value.getAsJsonObject();
            if (object.has("translate")) {
                String key = object.get("translate").getAsString();
                assertTrue(translations.has(key), () -> "Missing story translation: " + key);
                assertFalse(translations.get(key).getAsString().isBlank());
            }
            object.entrySet().forEach(entry -> assertTranslations(entry.getValue(), translations));
        }
    }

    private static Map<ResourceLocation, JsonElement> resources() throws IOException {
        Map<ResourceLocation, JsonElement> resources = new LinkedHashMap<>();
        String chapter = "story/chapters/prologue.json";
        resources.put(ResourceLocation.parse("fireflymc:" + chapter), json("data/fireflymc/" + chapter));
        for (String node : NODES) {
            String path = "story/quests/prologue/" + node + ".json";
            resources.put(ResourceLocation.parse("fireflymc:" + path), json("data/fireflymc/" + path));
        }
        return resources;
    }

    private static JsonObject json(String path) throws IOException {
        var stream = StoryPrologueTest.class.getClassLoader().getResourceAsStream(path);
        assertNotNull(stream, () -> "Missing bundled resource: " + path);
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static ResourceLocation quest(String name) {
        return ResourceLocation.parse("fireflymc:prologue/" + name);
    }
}
