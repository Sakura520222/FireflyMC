package firefly520.fireflymc.story.prologue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly520.fireflymc.story.StoryEngine;
import firefly520.fireflymc.story.StoryEngineTestAccess;
import firefly520.fireflymc.story.action.ActionExecutor;
import firefly520.fireflymc.story.action.ActionTypes;
import firefly520.fireflymc.story.condition.ConditionTypes;
import firefly520.fireflymc.story.condition.StoryCondition;
import firefly520.fireflymc.story.definition.QuestDefinition;
import firefly520.fireflymc.story.definition.RequirementDefinition;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.engine.InterestIndex;
import firefly520.fireflymc.story.engine.QuestEvaluator;
import firefly520.fireflymc.story.engine.StoryEvent;
import firefly520.fireflymc.story.engine.StoryEventType;
import firefly520.fireflymc.story.engine.StoryRuntimeSnapshot;
import firefly520.fireflymc.story.loader.PreparedStoryData;
import firefly520.fireflymc.story.loader.StoryGraph;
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
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.loading.LoadingModList;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PrologueMigrationTest {
    private static final UUID PLAYER_ID =
        UUID.fromString("00000000-0000-0000-0000-000000000801");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void brandNewPlayerStartsNormalNewFlowAndPlaysIntroOnce() {
        StoryRuntimeSnapshot snapshot = syntheticNineNodeSnapshot();
        StoryProgress progress = new StoryProgress();
        WorldStoryState world = new WorldStoryState();
        RecordingEffects effects = new RecordingEffects(progress, world);
        StoryEngine engine = StoryEngine.CommandApi.production().isolated();

        StoryEngineTestAccess.reconcile(
            engine, PLAYER_ID, "new-player", progress, world, snapshot, effects,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true)
        );

        assertEquals(PrologueMigration.CURRENT_VERSION, progress.prologueMigrationVersion());
        assertTrue(progress.legacyArchive().isEmpty());
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_FIRST_LIGHT));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        assertEquals(QuestState.LOCKED, progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY));
        assertEquals(1, effects.titlesShown.size());
    }

    @Test
    void legacyPreShardPlayerEntersStageOneWithoutReplayingTitle() {
        StoryRuntimeSnapshot snapshot = syntheticNineNodeSnapshot();
        StoryProgress progress = new StoryProgress();
        progress.activate(PrologueIds.QUEST_FIRST_LIGHT);
        progress.complete(PrologueIds.QUEST_FIRST_LIGHT);
        progress.activate(PrologueIds.QUEST_FIND_MEMORY);

        WorldStoryState world = new WorldStoryState();
        RecordingEffects effects = new RecordingEffects(progress, world);
        StoryEngine engine = StoryEngine.CommandApi.production().isolated();

        StoryEngineTestAccess.reconcile(
            engine, PLAYER_ID, "legacy-pre-shard", progress, world, snapshot, effects,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true)
        );

        assertEquals(PrologueMigration.CURRENT_VERSION, progress.prologueMigrationVersion());
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_FIRST_LIGHT));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        assertEquals(QuestState.LOCKED, progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY));
        assertFalse(progress.getFlag(PrologueIds.FLAG_LEGACY_SHARD_RETAINED));
        assertTrue(effects.titlesShown.isEmpty(), "title must not replay for legacy player");
        assertTrue(progress.legacyArchive().isPresent());
    }

    @Test
    void legacyShardPickedUpPlayerKeepsShardFactAndDoesNotRePickup() {
        StoryRuntimeSnapshot snapshot = syntheticNineNodeSnapshot();
        StoryProgress progress = new StoryProgress();
        progress.activate(PrologueIds.QUEST_FIRST_LIGHT);
        progress.complete(PrologueIds.QUEST_FIRST_LIGHT);
        progress.activate(PrologueIds.QUEST_FIND_MEMORY);
        progress.incrementCounter(
            new RequirementProgressKey(PrologueIds.QUEST_FIND_MEMORY, "memory", 1), 1);
        progress.complete(PrologueIds.QUEST_FIND_MEMORY);
        progress.setFlag(PrologueIds.FLAG_HEARD_VOICE, true);
        progress.activate(PrologueIds.QUEST_HEARD_VOICE);

        WorldStoryState world = new WorldStoryState();
        RecordingEffects effects = new RecordingEffects(progress, world);
        StoryEngine engine = StoryEngine.CommandApi.production().isolated();

        StoryEngineTestAccess.reconcile(
            engine, PLAYER_ID, "legacy-shard", progress, world, snapshot, effects,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true)
        );

        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY));
        assertEquals(QuestState.LOCKED, progress.getQuestState(PrologueIds.QUEST_HEARD_VOICE));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        assertTrue(progress.getFlag(PrologueIds.FLAG_LEGACY_SHARD_RETAINED));
        assertTrue(effects.messages.isEmpty(), "voice must not play prematurely during migration");
    }

    @Test
    void legacyHeardVoiceAndQuietNightInProgressArchivesKillsAndSkipsShardAndVoiceAfterVault() {
        StoryRuntimeSnapshot snapshot = syntheticNineNodeSnapshot();
        StoryProgress progress = new StoryProgress();
        progress.activate(PrologueIds.QUEST_FIRST_LIGHT);
        progress.complete(PrologueIds.QUEST_FIRST_LIGHT);
        progress.activate(PrologueIds.QUEST_FIND_MEMORY);
        progress.complete(PrologueIds.QUEST_FIND_MEMORY);
        progress.setFlag(PrologueIds.FLAG_HEARD_VOICE, true);
        progress.activate(PrologueIds.QUEST_HEARD_VOICE);
        progress.setVar(PrologueIds.VAR_MEMORY_RESONANCE, 1, Integer.MIN_VALUE, Integer.MAX_VALUE);
        progress.complete(PrologueIds.QUEST_HEARD_VOICE);
        progress.activate(PrologueIds.LEGACY_QUIET_NIGHT);
        progress.incrementCounter(
            new RequirementProgressKey(PrologueIds.LEGACY_QUIET_NIGHT, "zombies", 1), 2);

        WorldStoryState world = new WorldStoryState();
        RecordingEffects effects = new RecordingEffects(progress, world);
        StoryEngine engine = StoryEngine.CommandApi.production().isolated();
        StoryDifficultyContext normal = StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true);

        StoryEngineTestAccess.reconcile(
            engine, PLAYER_ID, "legacy-quiet-night", progress, world, snapshot, effects, normal
        );

        // Old kills archived before reconcile, quiet_night retired, NOT converted to boss defeat.
        CompoundTag archive = progress.legacyArchive().orElseThrow().getCompound("prologue_v1");
        assertEquals(2, archive.getInt("legacy_quiet_night_kills"));
        assertTrue(archive.getBoolean("legacy_heard_voice_completed"));
        assertEquals(QuestState.LOCKED, progress.getQuestState(PrologueIds.LEGACY_QUIET_NIGHT));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_FIND_MEMORY));
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_HEARD_VOICE));
        assertEquals(0, progress.counter(
            new RequirementProgressKey(PrologueIds.QUEST_RECOVER_CORE, "combat_defeat_guardian", 1)));

        // Advance Stage 1 -> Stage 2 -> completing open_vault MUST skip find_memory & heard_voice
        // and directly unlock separate_playback without replaying voice!
        StoryEngineTestAccess.dispatch(
            engine, PLAYER_ID, "legacy-quiet-night", progress, world, snapshot, effects, normal,
            new StoryEvent(StoryEventType.CUSTOM_EVENT, PrologueIds.EVT_S1_CONFIRM_ENTRY, 1, Map.of())
        );
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT));

        effects.messages.clear();
        StoryEngineTestAccess.dispatch(
            engine, PLAYER_ID, "legacy-quiet-night", progress, world, snapshot, effects, normal,
            new StoryEvent(StoryEventType.CUSTOM_EVENT, PrologueIds.EVT_S2_OPEN_VAULT, 1, Map.of())
        );
        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_OPEN_VAULT));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_SEPARATE_PLAYBACK));
        assertTrue(effects.messages.stream().noneMatch(msg -> msg.getString().contains("VOICE_REPLAY")),
            "heard_voice must never replay for migrated player");
    }

    @Test
    void legacyOldTrailReadyStillEntersNewFlowAndDoesNotCreditRadioOrGrantBread() {
        StoryRuntimeSnapshot snapshot = syntheticNineNodeSnapshot();
        StoryProgress progress = new StoryProgress();
        progress.activate(PrologueIds.QUEST_FIRST_LIGHT);
        progress.complete(PrologueIds.QUEST_FIRST_LIGHT);
        progress.activate(PrologueIds.QUEST_FIND_MEMORY);
        progress.complete(PrologueIds.QUEST_FIND_MEMORY);
        progress.setFlag(PrologueIds.FLAG_HEARD_VOICE, true);
        progress.activate(PrologueIds.QUEST_HEARD_VOICE);
        progress.complete(PrologueIds.QUEST_HEARD_VOICE);
        progress.activate(PrologueIds.LEGACY_QUIET_NIGHT);
        progress.complete(PrologueIds.LEGACY_QUIET_NIGHT);
        progress.activate(PrologueIds.LEGACY_OLD_TRAIL);

        // Even if another player completed embers_end (world flag is true), this player did NOT.
        WorldStoryState world = new WorldStoryState();
        world.setFlag(PrologueIds.FLAG_AWAITING_FIREFLY, true);
        RecordingEffects effects = new RecordingEffects(progress, world);
        StoryEngine engine = StoryEngine.CommandApi.production().isolated();

        StoryEngineTestAccess.reconcile(
            engine, PLAYER_ID, "legacy-old-trail", progress, world, snapshot, effects,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true)
        );

        CompoundTag archive = progress.legacyArchive().orElseThrow().getCompound("prologue_v1");
        assertTrue(archive.getBoolean("legacy_quiet_night_completed"));
        assertTrue(archive.getBoolean("legacy_old_trail_active"));
        assertEquals(QuestState.ACTIVE, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        assertEquals(QuestState.LOCKED, progress.getQuestState(PrologueIds.QUEST_CALIBRATE_AND_RETURN));
        assertEquals(QuestState.LOCKED, progress.getQuestState(PrologueIds.QUEST_EMBERS_END));
        assertTrue(effects.givenItems.isEmpty(), "bread must not be granted prematurely");
    }

    @Test
    void legacyCompletedEmbersEndPreservesCompletionAndNeverRegrantsBread() {
        StoryRuntimeSnapshot snapshot = syntheticNineNodeSnapshot();
        StoryProgress progress = new StoryProgress();
        for (ResourceLocation quest : List.of(
            PrologueIds.QUEST_FIRST_LIGHT,
            PrologueIds.QUEST_FIND_MEMORY,
            PrologueIds.QUEST_HEARD_VOICE,
            PrologueIds.LEGACY_QUIET_NIGHT,
            PrologueIds.LEGACY_OLD_TRAIL,
            PrologueIds.QUEST_EMBERS_END
        )) {
            progress.activate(quest);
            progress.complete(quest);
        }
        progress.setFlag(PrologueIds.FLAG_HEARD_VOICE, true);

        WorldStoryState world = new WorldStoryState();
        world.setFlag(PrologueIds.FLAG_AWAITING_FIREFLY, true);
        RecordingEffects effects = new RecordingEffects(progress, world);
        StoryEngine engine = StoryEngine.CommandApi.production().isolated();

        StoryEngineTestAccess.reconcile(
            engine, PLAYER_ID, "legacy-done", progress, world, snapshot, effects,
            StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true)
        );
        // Second reconcile (e.g. relogin or difficulty switch) must remain idempotent.
        StoryEngineTestAccess.reconcile(
            engine, PLAYER_ID, "legacy-done", progress, world, snapshot, effects,
            StoryDifficultyContext.of(StoryDifficultyTier.HARD, true)
        );

        assertEquals(QuestState.COMPLETED, progress.getQuestState(PrologueIds.QUEST_EMBERS_END));
        assertEquals(QuestState.LOCKED, progress.getQuestState(PrologueIds.QUEST_VERIFY_ROUTE));
        assertTrue(progress.activeQuests().isEmpty());
        assertTrue(progress.getFlag(PrologueIds.FLAG_PROLOGUE_COMPLETED));
        assertTrue(world.getFlag(PrologueIds.FLAG_AWAITING_FIREFLY));
        assertTrue(effects.givenItems.isEmpty(), "bread must never be re-granted");
        assertTrue(effects.titlesShown.isEmpty(), "ending title must never replay");

        // Verify NBT round-trip preserves migration_version and legacy_archive.
        CompoundTag saved = progress.serializeNBT(RegistryAccess.EMPTY);
        StoryProgress reloaded = new StoryProgress();
        reloaded.deserializeNBT(RegistryAccess.EMPTY, saved);
        assertEquals(PrologueMigration.CURRENT_VERSION, reloaded.prologueMigrationVersion());
        assertTrue(reloaded.legacyArchive().isPresent());
        assertTrue(reloaded.legacyArchive().orElseThrow().getCompound("prologue_v1")
            .getBoolean("legacy_embers_end_completed"));
    }

    private static StoryRuntimeSnapshot syntheticNineNodeSnapshot() {
        Map<ResourceLocation, QuestDefinition> quests = new LinkedHashMap<>();
        quests.put(PrologueIds.QUEST_FIRST_LIGHT, new QuestDefinition(
            PrologueIds.QUEST_FIRST_LIGHT, PrologueIds.CHAPTER,
            Component.literal("First Light"), Component.empty(), List.of(), null, true,
            List.of(),
            List.of(
                new ActionTypes.ShowTitleAction(Component.literal("INTRO"), null, 10, 40, 10),
                new ActionTypes.UnlockQuestAction(PrologueIds.QUEST_VERIFY_ROUTE)
            )
        ));
        quests.put(PrologueIds.QUEST_VERIFY_ROUTE, new QuestDefinition(
            PrologueIds.QUEST_VERIFY_ROUTE, PrologueIds.CHAPTER,
            Component.literal("Verify Route"), Component.empty(), List.of(), null, false,
            List.of(new RequirementDefinition("confirm_shaft_entry", 1,
                new ConditionTypes.CustomEventCondition(PrologueIds.EVT_S1_CONFIRM_ENTRY, 1))),
            List.of(new ActionTypes.UnlockQuestAction(PrologueIds.QUEST_OPEN_VAULT))
        ));
        quests.put(PrologueIds.QUEST_OPEN_VAULT, new QuestDefinition(
            PrologueIds.QUEST_OPEN_VAULT, PrologueIds.CHAPTER,
            Component.literal("Open Vault"), Component.empty(), List.of(), null, false,
            List.of(new RequirementDefinition("unlock_echo_vault", 1,
                new ConditionTypes.CustomEventCondition(PrologueIds.EVT_S2_OPEN_VAULT, 1))),
            List.of(new ActionTypes.UnlockQuestAction(PrologueIds.QUEST_FIND_MEMORY))
        ));
        quests.put(PrologueIds.QUEST_FIND_MEMORY, new QuestDefinition(
            PrologueIds.QUEST_FIND_MEMORY, PrologueIds.CHAPTER,
            Component.literal("Find Memory"), Component.empty(), List.of(), null, false,
            List.of(new RequirementDefinition("memory", 1,
                new ConditionTypes.PickupCondition(ResourceLocation.parse("minecraft:echo_shard"), 1))),
            List.of(
                new ActionTypes.SetFlagAction(PrologueIds.FLAG_HEARD_VOICE, true, StoryCondition.Scope.PLAYER),
                new ActionTypes.UnlockQuestAction(PrologueIds.QUEST_HEARD_VOICE)
            )
        ));
        quests.put(PrologueIds.QUEST_HEARD_VOICE, new QuestDefinition(
            PrologueIds.QUEST_HEARD_VOICE, PrologueIds.CHAPTER,
            Component.literal("Heard Voice"), Component.empty(), List.of(), null, false,
            List.of(new RequirementDefinition("voice", 1,
                new ConditionTypes.FlagCondition(PrologueIds.FLAG_HEARD_VOICE, true, StoryCondition.Scope.PLAYER))),
            List.of(
                new ActionTypes.SendMessageAction(Component.literal("VOICE_REPLAY")),
                new ActionTypes.UnlockQuestAction(PrologueIds.QUEST_SEPARATE_PLAYBACK)
            )
        ));
        quests.put(PrologueIds.QUEST_SEPARATE_PLAYBACK, new QuestDefinition(
            PrologueIds.QUEST_SEPARATE_PLAYBACK, PrologueIds.CHAPTER,
            Component.literal("Separate Playback"), Component.empty(), List.of(), null, false,
            List.of(new RequirementDefinition("verify_playback_order", 1,
                new ConditionTypes.CustomEventCondition(PrologueIds.EVT_S3_VERIFY_ORDER, 1))),
            List.of(new ActionTypes.UnlockQuestAction(PrologueIds.QUEST_RECOVER_CORE))
        ));
        quests.put(PrologueIds.QUEST_RECOVER_CORE, new QuestDefinition(
            PrologueIds.QUEST_RECOVER_CORE, PrologueIds.CHAPTER,
            Component.literal("Recover Core"), Component.empty(), List.of(), null, false,
            List.of(new RequirementDefinition("claim_calibration_core", 1,
                new ConditionTypes.CustomEventCondition(PrologueIds.EVT_S4_CLAIM_CORE, 1))),
            List.of(new ActionTypes.UnlockQuestAction(PrologueIds.QUEST_CALIBRATE_AND_RETURN))
        ));
        quests.put(PrologueIds.QUEST_CALIBRATE_AND_RETURN, new QuestDefinition(
            PrologueIds.QUEST_CALIBRATE_AND_RETURN, PrologueIds.CHAPTER,
            Component.literal("Calibrate and Return"), Component.empty(), List.of(), null, false,
            List.of(new RequirementDefinition("confirm_surface_exit", 1,
                new ConditionTypes.CustomEventCondition(PrologueIds.EVT_S5_SURFACE_EXIT, 1))),
            List.of(new ActionTypes.UnlockQuestAction(PrologueIds.QUEST_EMBERS_END))
        ));
        quests.put(PrologueIds.QUEST_EMBERS_END, new QuestDefinition(
            PrologueIds.QUEST_EMBERS_END, PrologueIds.CHAPTER,
            Component.literal("Embers End"), Component.empty(), List.of(), null, false,
            List.of(),
            List.of(
                new ActionTypes.SetFlagAction(PrologueIds.FLAG_AWAITING_FIREFLY, true, StoryCondition.Scope.WORLD),
                new ActionTypes.GiveItemAction(ResourceLocation.parse("minecraft:bread"), 3)
            )
        ));

        Map<PreparedStoryData.IndexDeclaration, Set<ResourceLocation>> declarations = new LinkedHashMap<>();
        declarations.put(
            new PreparedStoryData.IndexDeclaration(
                PrologueIds.QUEST_VERIFY_ROUTE, "requirements[0]",
                PreparedStoryData.IndexDeclaration.Kind.CUSTOM_EVENT,
                PrologueIds.EVT_S1_CONFIRM_ENTRY.toString()),
            Set.of(PrologueIds.EVT_S1_CONFIRM_ENTRY));
        declarations.put(
            new PreparedStoryData.IndexDeclaration(
                PrologueIds.QUEST_OPEN_VAULT, "requirements[0]",
                PreparedStoryData.IndexDeclaration.Kind.CUSTOM_EVENT,
                PrologueIds.EVT_S2_OPEN_VAULT.toString()),
            Set.of(PrologueIds.EVT_S2_OPEN_VAULT));
        return new StoryRuntimeSnapshot(
            Map.of(),
            quests,
            InterestIndex.fromDeclarations(declarations),
            StoryGraph.fromQuests(quests),
            "c".repeat(64)
        );
    }

    private static final class RecordingEffects implements ActionExecutor.Effects<String> {
        private final StoryProgress progress;
        private final WorldStoryState world;
        final List<Component> titlesShown = new ArrayList<>();
        final List<Component> messages = new ArrayList<>();
        final List<ResourceLocation> givenItems = new ArrayList<>();

        private RecordingEffects(StoryProgress progress, WorldStoryState world) {
            this.progress = progress;
            this.world = world;
        }

        @Override public boolean isServerThread(String player) { return true; }

        @Override
        public boolean setFlag(String player, StoryCondition.Scope scope, String flag, boolean value) {
            return switch (scope) {
                case PLAYER -> progress.setFlag(flag, value);
                case WORLD -> world.setFlag(flag, value);
            };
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
            givenItems.add(item);
            return ItemStack.EMPTY;
        }

        @Override public void dropAtFeet(String player, ItemStack remaining) {}
        @Override public void playSound(String player, ResourceLocation sound, float volume, float pitch) {}
        @Override
        public void showTitle(String player, Component title, @Nullable Component subtitle, int fi, int st, int fo) {
            titlesShown.add(title);
        }
        @Override public void sendMessage(String player, Component message) { messages.add(message); }
        @Override public void executeCommand(String player, String command) {}
        @Override public void teleport(String player, ResourceLocation dim, double x, double y, double z) {}
    }
}
