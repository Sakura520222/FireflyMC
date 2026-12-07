package firefly520.fireflymc.story.chapter1;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import firefly520.fireflymc.story.StoryEngine;
import firefly520.fireflymc.story.StoryEngineTestAccess;
import firefly520.fireflymc.story.action.ActionExecutor;
import firefly520.fireflymc.story.action.ActionTypes;
import firefly520.fireflymc.story.condition.ConditionTypes;
import firefly520.fireflymc.story.condition.StoryCondition;
import firefly520.fireflymc.story.definition.QuestDefinition;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.engine.InterestIndex;
import firefly520.fireflymc.story.engine.StoryEvent;
import firefly520.fireflymc.story.engine.StoryEventType;
import firefly520.fireflymc.story.engine.StoryRuntimeSnapshot;
import firefly520.fireflymc.story.loader.PreparedStoryData;
import firefly520.fireflymc.story.loader.StoryDefinitionLoader;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.progress.WorldStoryState;
import firefly520.fireflymc.story.prologue.PrologueIds;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.loading.LoadingModList;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StoryChapter1DataTest {
    private static final UUID PLAYER_A = UUID.fromString("00000000-0000-0000-0000-000000000901");
    private static final UUID PLAYER_B = UUID.fromString("00000000-0000-0000-0000-000000000902");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void chapter1LoadsFiveNodeChainAllDifficultiesHardcoreInheritanceAndNoForcedCombat()
        throws IOException {
        PreparedStoryData data = StoryDefinitionLoader.prepare(bundledResources());
        assertTrue(data.chapters().containsKey(Chapter1Ids.CHAPTER));

        List<ResourceLocation> nodes = Chapter1Ids.ALL_QUESTS;
        assertEquals(5, nodes.size());
        for (int i = 0; i < nodes.size(); i++) {
            ResourceLocation nodeId = nodes.get(i);
            QuestDefinition def = data.quests().get(nodeId);
            assertNotNull(def, "Missing quest definition: " + nodeId);
            assertFalse(def.initial(), "Chapter 1 quest must not be initial: " + nodeId);
            assertTrue(def.hasDifficultyVariants(), "Chapter 1 quest must declare difficulty variants: " + nodeId);

            List<ResourceLocation> expectedOutgoing =
                i + 1 < nodes.size() ? List.of(nodes.get(i + 1)) : List.of();
            assertEquals(expectedOutgoing, data.graph().outgoing(nodeId),
                "Expected linear chain edge from " + nodeId);

            for (StoryDifficultyTier tier : StoryDifficultyTier.values()) {
                var ctx = StoryDifficultyContext.of(tier, true);
                var reqs = def.effectiveRequirements(ctx);
                assertFalse(reqs.isEmpty(), nodeId + " must have active requirements for " + tier);
                assertNotNull(def.activeDifficultyHint(ctx), nodeId + " must have hint for " + tier);
                // Zero forced combat on any difficulty!
                assertTrue(
                    reqs.stream().noneMatch(r -> r.condition() instanceof ConditionTypes.KillCondition),
                    nodeId + " must never require forced combat under " + tier
                );
            }

            // Hardcore inherits Hard across all five Chapter 1 quests.
            assertEquals(
                def.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.HARD, true)),
                def.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, true)),
                nodeId + " hardcore must inherit hard"
            );
        }

        // Verify progressive requirements across Stages 3-5 match the approved difficulty table.
        QuestDefinition s3 = data.quests().get(Chapter1Ids.QUEST_FIND_FALSE_LOOP);
        assertTrue(s3.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true))
            .stream().noneMatch(r -> r.id().equals("reverse_relay_proof")));
        assertTrue(s3.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.HARD, true))
            .stream().anyMatch(r -> r.id().equals("reverse_relay_proof")));

        QuestDefinition s4 = data.quests().get(Chapter1Ids.QUEST_RESTORE_AND_SEND);
        assertTrue(s4.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.EASY, true))
            .stream().noneMatch(r -> r.id().equals("second_notch_verify")));
        assertTrue(s4.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true))
            .stream().anyMatch(r -> r.id().equals("second_notch_verify")));
        assertTrue(s4.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true))
            .stream().noneMatch(r -> r.id().equals("outage_recovery_verify")));
        assertTrue(s4.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.HARD, true))
            .stream().anyMatch(r -> r.id().equals("outage_recovery_verify")));

        QuestDefinition s5 = data.quests().get(Chapter1Ids.QUEST_VERIFY_RECEIPT);
        assertTrue(s5.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true))
            .stream().noneMatch(r -> r.id().equals("readonly_recheck")));
        assertTrue(s5.effectiveRequirements(StoryDifficultyContext.of(StoryDifficultyTier.HARD, true))
            .stream().anyMatch(r -> r.id().equals("readonly_recheck")));
    }

    @Test
    void everyChapter1TranslationKeyExistsInBothZhCnAndEnUs() throws IOException {
        Map<ResourceLocation, JsonElement> resources = bundledResources();
        JsonObject zh = langJson("zh_cn.json");
        JsonObject en = langJson("en_us.json");

        for (var entry : resources.entrySet()) {
            if (entry.getKey().getPath().contains("chapter1")) {
                assertTranslationsPresent(entry.getValue(), zh, "zh_cn");
                assertTranslationsPresent(entry.getValue(), en, "en_us");
            }
        }
        int chapter1Keys = 0;
        for (String key : zh.keySet()) {
            if (key.startsWith("story.fireflymc.chapter1.")) {
                chapter1Keys++;
                assertTrue(en.has(key), "Missing en_us key: " + key);
                assertFalse(zh.get(key).getAsString().isBlank(), "Blank zh_cn key: " + key);
                assertFalse(en.get(key).getAsString().isBlank(), "Blank en_us key: " + key);
            }
        }
        assertTrue(chapter1Keys >= 120, "Expected comprehensive Chapter 1 localization keys");
        for (String key : en.keySet()) {
            if (key.startsWith("story.fireflymc.chapter1.")) {
                assertTrue(zh.has(key), "Missing zh_cn key: " + key);
            }
        }
    }

    @Test
    void entryGateRequiresPersonalEmbersEndNotWorldFlagAndDifficultySwitchRetainsProgress()
        throws IOException {
        StoryRuntimeSnapshot snapshot = bundledSnapshot();
        StoryEngine engine = StoryEngine.CommandApi.production().isolated();
        WorldStoryState world = new WorldStoryState();
        world.setFlag(PrologueIds.FLAG_AWAITING_FIREFLY, true);

        // Player B has NOT completed personal embers_end -> Chapter 1 MUST remain LOCKED!
        StoryProgress progressB = new StoryProgress();
        RecordingEffects effectsB = new RecordingEffects(progressB, world);
        StoryDifficultyContext hard = StoryDifficultyContext.of(StoryDifficultyTier.HARD, true);
        StoryDifficultyContext normal = StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true);

        StoryEngineTestAccess.reconcile(engine, PLAYER_B, "beta", progressB, world, snapshot, effectsB, hard);
        assertEquals(QuestState.LOCKED, progressB.getQuestState(Chapter1Ids.QUEST_FIND_STATION),
            "World flag alone must never unlock Chapter 1 for another player");

        // Player A personally completed embers_end (legacy or new) -> Chapter 1 activates on reconcile!
        StoryProgress progressA = new StoryProgress();
        progressA.activate(PrologueIds.QUEST_FIRST_LIGHT);
        progressA.complete(PrologueIds.QUEST_FIRST_LIGHT);
        progressA.activate(PrologueIds.QUEST_EMBERS_END);
        progressA.complete(PrologueIds.QUEST_EMBERS_END);
        RecordingEffects effectsA = new RecordingEffects(progressA, world);

        StoryEngineTestAccess.reconcile(engine, PLAYER_A, "alpha", progressA, world, snapshot, effectsA, hard);
        StoryEngineTestAccess.tick(engine, 1, PLAYER_A, "alpha", progressA, world, snapshot, effectsA, hard);
        assertEquals(QuestState.ACTIVE, progressA.getQuestState(Chapter1Ids.QUEST_FIND_STATION));

        // Advance to Stage 3 under Hard, complete Normal's requirements (low, high, verdict) but NOT reverse probe.
        fire(engine, PLAYER_A, progressA, world, snapshot, effectsA, hard, Chapter1Ids.EVT_S1_REACH_STATION);
        fire(engine, PLAYER_A, progressA, world, snapshot, effectsA, hard, Chapter1Ids.EVT_S2_TALK_FIREFLY);
        fire(engine, PLAYER_A, progressA, world, snapshot, effectsA, hard, Chapter1Ids.EVT_S2_READ_CACHE_BOARD);
        assertEquals(QuestState.ACTIVE, progressA.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP));

        fire(engine, PLAYER_A, progressA, world, snapshot, effectsA, hard, Chapter1Ids.EVT_S3_LOW_LOOPBACK_PROOF);
        fire(engine, PLAYER_A, progressA, world, snapshot, effectsA, hard, Chapter1Ids.EVT_S3_HIGH_EXTERNAL_PROOF);
        fire(engine, PLAYER_A, progressA, world, snapshot, effectsA, hard, Chapter1Ids.EVT_S3_SUBMIT_VERDICT);
        assertEquals(QuestState.ACTIVE, progressA.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP),
            "Hard requires reverse_relay_proof before completing Stage 3");

        // Downgrade online Hard -> Normal: preserved evidence immediately completes Stage 3!
        StoryEngineTestAccess.tick(engine, 2, PLAYER_A, "alpha", progressA, world, snapshot, effectsA, normal);
        assertEquals(QuestState.COMPLETED, progressA.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP));
        assertEquals(QuestState.ACTIVE, progressA.getQuestState(Chapter1Ids.QUEST_RESTORE_AND_SEND));

        // Upgrade back Normal -> Hard: completed Stage 3 NEVER regresses!
        StoryEngineTestAccess.tick(engine, 3, PLAYER_A, "alpha", progressA, world, snapshot, effectsA, hard);
        assertEquals(QuestState.COMPLETED, progressA.getQuestState(Chapter1Ids.QUEST_FIND_FALSE_LOOP));
        assertEquals(QuestState.ACTIVE, progressA.getQuestState(Chapter1Ids.QUEST_RESTORE_AND_SEND));
    }

    private static void fire(
        StoryEngine engine,
        UUID playerId,
        StoryProgress progress,
        WorldStoryState world,
        StoryRuntimeSnapshot snapshot,
        RecordingEffects effects,
        StoryDifficultyContext diff,
        ResourceLocation eventId
    ) {
        StoryEngineTestAccess.dispatch(
            engine, playerId, "p", progress, world, snapshot, effects, diff,
            new StoryEvent(StoryEventType.CUSTOM_EVENT, eventId, 1, Map.of()));
    }

    private static void assertTranslationsPresent(JsonElement element, JsonObject lang, String langName) {
        if (element.isJsonArray()) {
            element.getAsJsonArray().forEach(child -> assertTranslationsPresent(child, lang, langName));
        } else if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            if (obj.has("translate")) {
                String key = obj.get("translate").getAsString();
                assertTrue(lang.has(key), "Missing " + langName + " translation: " + key);
                assertFalse(lang.get(key).getAsString().isBlank(), "Blank " + langName + " translation: " + key);
            }
            obj.entrySet().forEach(e -> assertTranslationsPresent(e.getValue(), lang, langName));
        }
    }

    private static Map<ResourceLocation, JsonElement> bundledResources() throws IOException {
        Map<ResourceLocation, JsonElement> resources = new LinkedHashMap<>();
        Path root = Path.of("src/main/resources/data/fireflymc/story");
        try (var paths = Files.walk(root)) {
            for (Path file : paths.filter(Files::isRegularFile).sorted().toList()) {
                String relative = "story/" + root.relativize(file).toString().replace('\\', '/');
                try (var reader = new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8)) {
                    resources.put(ResourceLocation.parse("fireflymc:" + relative), JsonParser.parseReader(reader));
                }
            }
        }
        return resources;
    }

    private static StoryRuntimeSnapshot bundledSnapshot() throws IOException {
        PreparedStoryData prepared = StoryDefinitionLoader.prepare(bundledResources());
        Map<PreparedStoryData.IndexDeclaration, Set<ResourceLocation>> resolved = new LinkedHashMap<>();
        for (PreparedStoryData.IndexDeclaration decl : prepared.indexDeclarations()) {
            resolved.put(decl, Set.of(ResourceLocation.parse(decl.target())));
        }
        return new StoryRuntimeSnapshot(
            prepared.chapters(),
            prepared.quests(),
            InterestIndex.fromDeclarations(resolved),
            prepared.graph(),
            "e".repeat(64)
        );
    }

    private static JsonObject langJson(String name) throws IOException {
        Path path = Path.of("src/main/resources/assets/fireflymc/lang/" + name);
        try (var reader = new InputStreamReader(Files.newInputStream(path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static final class RecordingEffects implements ActionExecutor.Effects<String> {
        private final StoryProgress progress;
        private final WorldStoryState world;

        private RecordingEffects(StoryProgress progress, WorldStoryState world) {
            this.progress = progress;
            this.world = world;
        }

        @Override public boolean isServerThread(String player) { return true; }
        @Override
        public boolean setFlag(String player, StoryCondition.Scope scope, String flag, boolean value) {
            return scope == StoryCondition.Scope.PLAYER
                ? progress.setFlag(flag, value)
                : world.setFlag(flag, value);
        }
        @Override
        public boolean setPlayerVar(
            String player, String var, ActionTypes.SetVarAction.Operation op,
            int amount, @Nullable Integer min, @Nullable Integer max
        ) {
            int lo = min == null ? Integer.MIN_VALUE : min;
            int hi = max == null ? Integer.MAX_VALUE : max;
            return op == ActionTypes.SetVarAction.Operation.SET
                ? progress.setVar(var, amount, lo, hi)
                : progress.addVar(var, amount, lo, hi);
        }
        @Override
        public void unlockQuest(String player, ResourceLocation quest) {
            if (progress.getQuestState(quest) == QuestState.LOCKED) {
                progress.activate(quest);
            }
        }
        @Override public ItemStack addToInventory(String player, ResourceLocation item, int count) { return ItemStack.EMPTY; }
        @Override public void dropAtFeet(String player, ItemStack remaining) {}
        @Override public void playSound(String player, ResourceLocation sound, float volume, float pitch) {}
        @Override public void showTitle(String player, Component t, @Nullable Component s, int fi, int st, int fo) {}
        @Override public void sendMessage(String player, Component message) {}
        @Override public void executeCommand(String player, String command) {}
        @Override public void teleport(String player, ResourceLocation dim, double x, double y, double z) {}
    }
}
