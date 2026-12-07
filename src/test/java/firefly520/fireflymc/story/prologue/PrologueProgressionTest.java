package firefly520.fireflymc.story.prologue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import firefly520.fireflymc.story.StoryEngine;
import firefly520.fireflymc.story.StoryEngineTestAccess;
import firefly520.fireflymc.story.action.ActionExecutor;
import firefly520.fireflymc.story.action.ActionTypes;
import firefly520.fireflymc.story.condition.StoryCondition;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.engine.InterestIndex;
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
import java.util.ArrayList;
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

class PrologueProgressionTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000811");
    private static final ResourceLocation ECHO_SHARD =
        ResourceLocation.parse("minecraft:echo_shard");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void peacefulFullFiveStagePlaythroughCompletesViaSluiceAndGrantsBreadOnce() throws IOException {
        runCompletePlaythrough(StoryDifficultyContext.of(StoryDifficultyTier.PEACEFUL, false), true);
    }

    @Test
    void easyFullFiveStagePlaythroughCompletesViaCombat() throws IOException {
        runCompletePlaythrough(StoryDifficultyContext.of(StoryDifficultyTier.EASY, true), false);
    }

    @Test
    void normalFullFiveStagePlaythroughCompletesViaCombat() throws IOException {
        runCompletePlaythrough(StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true), false);
    }

    @Test
    void hardAndHardcorePlaythroughsRequireFullHardEvidence() throws IOException {
        runCompletePlaythrough(StoryDifficultyContext.of(StoryDifficultyTier.HARD, true), false);
        runCompletePlaythrough(StoryDifficultyContext.of(StoryDifficultyTier.HARDCORE, true), false);
    }

    @Test
    void normalNoMobSpawningCompletesStageFourViaSluiceGate() throws IOException {
        runCompletePlaythrough(StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, false), true);
    }

    @Test
    void midStageDifficultySwitchRetainsProgressAndCompletesImmediatelyOnDowngrade()
        throws IOException {
        StoryRuntimeSnapshot snapshot = bundledPrologueSnapshot();
        StoryEngine engine = StoryEngine.CommandApi.production().isolated();
        StoryProgress progress = new StoryProgress();
        WorldStoryState world = new WorldStoryState();
        RecordingEffects effects = new RecordingEffects(progress, world);
        StoryDifficultyContext hard = StoryDifficultyContext.of(StoryDifficultyTier.HARD, true);
        StoryDifficultyContext easy = StoryDifficultyContext.of(StoryDifficultyTier.EASY, true);

        StoryEngineTestAccess.reconcile(engine, PLAYER, "p", progress, world, snapshot, effects, hard);
        StoryEngineTestAccess.tick(engine, 1, PLAYER, "p", progress, world, snapshot, effects, hard);

        // Under Hard Stage 1, complete Easy's 4 requirements (map, sign, pier, entry) but omit
        // slope + fork cross-check.
        for (ResourceLocation evt : List.of(
            PrologueIds.EVT_S1_READ_CAMP_MAP,
            PrologueIds.EVT_S1_INVERTED_SIGN,
            PrologueIds.EVT_S1_LANDMARK_PRIMARY,
            PrologueIds.EVT_S1_CONFIRM_ENTRY
        )) {
            StoryEngineTestAccess.dispatch(
                engine, PLAYER, "p", progress, world, snapshot, effects, hard,
                new StoryEvent(StoryEventType.CUSTOM_EVENT, evt, 1, Map.of()));
        }
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE),
            "Missing slope & fork checks keeps Stage 1 active under Hard");
        assertEquals(1, progress.counter(
            new RequirementProgressKey(PrologueIds.QUEST_VERIFY_ROUTE, "read_camp_map", 1)));

        // Switch server difficulty online to Easy: preserved progress immediately satisfies Easy!
        StoryEngineTestAccess.tick(engine, 2, PLAYER, "p", progress, world, snapshot, effects, easy);
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT));

        // Switch back to Hard: completed Stage 1 never regresses!
        StoryEngineTestAccess.tick(engine, 3, PLAYER, "p", progress, world, snapshot, effects, hard);
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT));
    }

    private static void runCompletePlaythrough(
        StoryDifficultyContext diff,
        boolean expectSluice
    ) throws IOException {
        StoryRuntimeSnapshot snapshot = bundledPrologueSnapshot();
        StoryEngine engine = StoryEngine.CommandApi.production().isolated();
        StoryProgress progress = new StoryProgress();
        WorldStoryState world = new WorldStoryState();
        RecordingEffects effects = new RecordingEffects(progress, world);

        StoryEngineTestAccess.reconcile(engine, PLAYER, "p", progress, world, snapshot, effects, diff);
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_FIRST_LIGHT));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));

        // Stage 1: Verify Route
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S1_READ_CAMP_MAP);
        if (diff.tier() != StoryDifficultyTier.PEACEFUL) {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S1_INVERTED_SIGN);
        }
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S1_LANDMARK_PRIMARY);
        if (diff.tier() == StoryDifficultyTier.NORMAL
            || diff.tier() == StoryDifficultyTier.HARD
            || diff.tier() == StoryDifficultyTier.HARDCORE) {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S1_LANDMARK_SLOPE);
        }
        if (diff.tier() == StoryDifficultyTier.HARD || diff.tier() == StoryDifficultyTier.HARDCORE) {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S1_CROSS_CHECK_FORK);
        }
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S1_CONFIRM_ENTRY);
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT));

        // Stage 2: Open Vault -> Find Memory -> Heard Voice
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S2_READ_WORKBENCH);
        if (diff.tier() != StoryDifficultyTier.PEACEFUL) {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S2_BRAKE_EAST);
        }
        if (diff.tier() == StoryDifficultyTier.NORMAL
            || diff.tier() == StoryDifficultyTier.HARD
            || diff.tier() == StoryDifficultyTier.HARDCORE) {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S2_BRAKE_WEST);
        }
        if (diff.tier() == StoryDifficultyTier.HARD || diff.tier() == StoryDifficultyTier.HARDCORE) {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S2_CONFIRM_BROKEN_SPUR);
        }
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S2_RETURN_PULLEY);
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S2_OPEN_VAULT);
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY));

        StoryEngineTestAccess.dispatch(
            engine, PLAYER, "p", progress, world, snapshot, effects, diff,
            new StoryEvent(StoryEventType.ITEM_PICKUP, ECHO_SHARD, 1, Map.of()));
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY));
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_HEARD_VOICE));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK));

        // Stage 3: Separate Playback
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S3_ISOLATE_WOOL);
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S3_READ_ARCHIVE);
        if (diff.tier() == StoryDifficultyTier.NORMAL
            || diff.tier() == StoryDifficultyTier.HARD
            || diff.tier() == StoryDifficultyTier.HARDCORE) {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S3_CALIBRATE_CHANNEL);
        }
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S3_VERIFY_ORDER);
        if (diff.tier() == StoryDifficultyTier.HARD || diff.tier() == StoryDifficultyTier.HARDCORE) {
            assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK));
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S3_REVERSE_TEST);
        }
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_RECOVER_CORE));

        // Stage 4: Recover Core (Sluice vs Combat)
        if (expectSluice) {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_SLUICE_PROTOTYPE);
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_SLUICE_ISOLATE);
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_SLUICE_PULLEY_LOCK);
            if (diff.tier() != StoryDifficultyTier.EASY) {
                fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_SLUICE_LOW_LEVEL);
            }
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_CLAIM_CORE);
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_SLUICE_RESTORE_BYPASS);
            if (diff.tier() == StoryDifficultyTier.HARD || diff.tier() == StoryDifficultyTier.HARDCORE) {
                fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_SLUICE_NO_BACKFLOW);
            }
        } else {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_OBSERVE_WEAKNESS);
            if (diff.tier() != StoryDifficultyTier.EASY) {
                fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_VERIFY_RETREAT);
            }
            if (diff.tier() == StoryDifficultyTier.HARD || diff.tier() == StoryDifficultyTier.HARDCORE) {
                fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_WIRE_COVER_CIRCUIT);
            }
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_DEFEAT_GUARDIAN);
            if (diff.tier() != StoryDifficultyTier.EASY) {
                fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_CORE_SAFETY);
            }
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S4_CLAIM_CORE);
        }
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_RECOVER_CORE));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN));

        // Stage 5: Calibrate and Return -> Embers End
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S5_INSTALL_CORE);
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S5_PROBE_READBACK);
        if (diff.tier() == StoryDifficultyTier.NORMAL
            || diff.tier() == StoryDifficultyTier.HARD
            || diff.tier() == StoryDifficultyTier.HARDCORE) {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S5_DUAL_INDICATORS);
        }
        if (diff.tier() == StoryDifficultyTier.HARD || diff.tier() == StoryDifficultyTier.HARDCORE) {
            fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S5_BACKUP_POWER);
        }
        fire(engine, progress, world, snapshot, effects, diff, PrologueIds.EVT_S5_SURFACE_EXIT);

        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN));
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_EMBERS_END));
        assertEquals(9, progress.completedQuests().size());
        assertTrue(world.getFlag(PrologueIds.FLAG_AWAITING_FIREFLY));
        assertEquals(1, effects.breadGrants, "bread must be granted exactly once at embers_end");
    }

    private static void fire(
        StoryEngine engine,
        StoryProgress progress,
        WorldStoryState world,
        StoryRuntimeSnapshot snapshot,
        RecordingEffects effects,
        StoryDifficultyContext diff,
        ResourceLocation eventId
    ) {
        StoryEngineTestAccess.dispatch(
            engine, PLAYER, "p", progress, world, snapshot, effects, diff,
            new StoryEvent(StoryEventType.CUSTOM_EVENT, eventId, 1, Map.of()));
    }

    private static StoryRuntimeSnapshot bundledPrologueSnapshot() throws IOException {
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
        PreparedStoryData prepared = StoryDefinitionLoader.prepare(resources);
        Map<PreparedStoryData.IndexDeclaration, Set<ResourceLocation>> resolved = new LinkedHashMap<>();
        for (PreparedStoryData.IndexDeclaration decl : prepared.indexDeclarations()) {
            resolved.put(decl, Set.of(ResourceLocation.parse(decl.target())));
        }
        return new StoryRuntimeSnapshot(
            prepared.chapters(),
            prepared.quests(),
            InterestIndex.fromDeclarations(resolved),
            prepared.graph(),
            "d".repeat(64)
        );
    }

    private static final class RecordingEffects implements ActionExecutor.Effects<String> {
        private final StoryProgress progress;
        private final WorldStoryState world;
        int breadGrants;
        final List<Component> messages = new ArrayList<>();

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
        @Override
        public ItemStack addToInventory(String player, ResourceLocation item, int count) {
            if (item.equals(ResourceLocation.parse("minecraft:bread")) && count == 3) {
                breadGrants++;
            }
            return ItemStack.EMPTY;
        }
        @Override public void dropAtFeet(String player, ItemStack remaining) {}
        @Override public void playSound(String player, ResourceLocation sound, float volume, float pitch) {}
        @Override public void showTitle(String player, Component t, @Nullable Component s, int fi, int st, int fo) {}
        @Override public void sendMessage(String player, Component message) { messages.add(message); }
        @Override public void executeCommand(String player, String command) {}
        @Override public void teleport(String player, ResourceLocation dim, double x, double y, double z) {}
    }
}
