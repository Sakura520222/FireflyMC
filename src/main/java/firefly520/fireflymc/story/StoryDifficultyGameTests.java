package firefly520.fireflymc.story;

import com.mojang.authlib.GameProfile;
import firefly520.fireflymc.network.ModPayloadHandler;
import firefly520.fireflymc.network.StoryProgressSnapshotPayload;
import firefly520.fireflymc.story.adapter.StoryGameEvents;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.engine.StoryRuntimeSnapshot;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.RequirementProgressKey;
import firefly520.fireflymc.story.progress.StoryAttachments;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.progress.WorldStoryState;
import firefly520.fireflymc.story.sync.StorySyncService;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/**
 * End-to-end server GameTests verifying adaptive story difficulty against real NeoForge commands,
 * gamerules, datapack reloads, player logins, dimension transitions, and existing prologue quests.
 */
@GameTestHolder("fireflymc")
@PrefixGameTestTemplate(false)
public final class StoryDifficultyGameTests {
    private static final ResourceLocation START =
        ResourceLocation.parse("fireflymc:diff_test/start");
    private static final ResourceLocation TRIAL =
        ResourceLocation.parse("fireflymc:diff_test/trial_night");
    private static final ResourceLocation AFTERMATH =
        ResourceLocation.parse("fireflymc:diff_test/aftermath");
    private static final ResourceLocation PROLOGUE_MEMORY =
        ResourceLocation.parse("fireflymc:prologue/find_memory");
    private static final ResourceLocation PROLOGUE_QUIET =
        ResourceLocation.parse("fireflymc:prologue/quiet_night");
    private static final ResourceLocation RELAY_CHECK =
        ResourceLocation.parse("fireflymc:diff_test/relay_check");
    private static final ResourceLocation INSPECT_NODE =
        ResourceLocation.parse("fireflymc:diff_test/inspect_node");

    private StoryDifficultyGameTests() {}

    @GameTest(template = "story_empty", batch = "story-difficulty", timeoutTicks = 600)
    public static void difficultyUpgradeDowngradeMultiplayerAndPrologueCompatibility(
        GameTestHelper helper
    ) throws Exception {
        MinecraftServer server = helper.getLevel().getServer();
        WorldStoryState world = WorldStoryState.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());
        Difficulty difficultyBefore = server.getWorldData().getDifficulty();
        boolean spawningBefore = server.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING);
        List<StoryDifficultyChangeEvent> observedEvents = new ArrayList<>();
        Consumer<StoryDifficultyChangeEvent> listener = observedEvents::add;

        NeoForge.EVENT_BUS.addListener(StoryDifficultyChangeEvent.class, listener);
        try (TemporaryFixturePack ignoredPack = TemporaryFixturePack.install(server)) {
            server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(true, server);
            server.setDifficulty(Difficulty.NORMAL, true);
            flushStory(server);
            observedEvents.clear();

            try (
                PlayerSession alpha = new PlayerSession(helper, UUID.randomUUID(), "diff-alpha");
                PlayerSession beta = new PlayerSession(helper, UUID.randomUUID(), "diff-beta")
            ) {
                StoryProgress progressA = alpha.progress();
                StoryProgress progressB = beta.progress();

                // Both bundled prologue quests and temporary difficulty chapter are live together.
                helper.assertValueEqual(progressA.getQuestState(START), QuestState.COMPLETED,
                    "temp chapter start quest must auto-complete");
                helper.assertValueEqual(progressA.getQuestState(TRIAL), QuestState.ACTIVE,
                    "temp chapter trial quest must become active");
                helper.assertValueEqual(progressA.getQuestState(PROLOGUE_MEMORY), QuestState.ACTIVE,
                    "existing prologue must continue alongside difficulty chapter");

                // Common shared pickup advances both diff_test/trial_night and prologue/find_memory.
                pickupEchoShard(alpha.player);
                pickupEchoShard(beta.player);
                helper.assertValueEqual(progressA.getQuestState(PROLOGUE_QUIET), QuestState.ACTIVE,
                    "existing prologue progresses normally on shard pickup");
                helper.assertValueEqual(
                    progressA.counter(new RequirementProgressKey(TRIAL, "shard_token", 1)),
                    1,
                    "shared pickup requirement recorded for alpha"
                );

                // Kill 2 zombies for alpha and 1 for beta under Normal (threshold 4).
                killZombies(helper, alpha.player, 2);
                killZombies(helper, beta.player, 1);
                helper.assertValueEqual(progressA.getQuestState(TRIAL), QuestState.ACTIVE,
                    "alpha at 2/4 stays active on normal");
                helper.assertValueEqual(progressB.getQuestState(TRIAL), QuestState.ACTIVE,
                    "beta at 1/4 stays active on normal");

                // Online upgrade via real /difficulty hard command: preserves 2 & 1 kills, prompts chat.
                alpha.drainChat();
                beta.drainChat();
                runCommand(server, "difficulty hard");
                runPendingTasksAndFlush(server);
                helper.assertTrue(observedEvents.stream().anyMatch(event ->
                        event.getPrevious().difficulty() == Difficulty.NORMAL
                            && event.getCurrent().difficulty() == Difficulty.HARD),
                    "NeoForge StoryDifficultyChangeEvent must fire with Normal -> Hard");
                helper.assertValueEqual(
                    progressA.counter(new RequirementProgressKey(TRIAL, "kill_zombies", 1)),
                    2,
                    "upgrade must keep alpha kills"
                );
                helper.assertTrue(containsTranslation(alpha.drainChat(),
                        "story.fireflymc.difficulty.changed"),
                    "online difficulty change must notify active players");

                // Check operator /fireflymc story status includes active difficulty and requirement progress.
                String statusOutput = runCommand(server, "fireflymc story status diff-alpha");
                helper.assertTrue(statusOutput.contains("difficulty=hard:spawning=true"),
                    "status must report active server difficulty");
                helper.assertTrue(statusOutput.contains("kill_zombies:2/6"),
                    "status must report personal progress under Hard threshold 6");

                // Online downgrade via /difficulty easy (threshold 2): alpha auto-completes, beta stays 1/2.
                runCommand(server, "difficulty easy");
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(TRIAL), QuestState.COMPLETED,
                    "downgrade to easy completes alpha's trial");
                helper.assertValueEqual(progressA.getQuestState(AFTERMATH), QuestState.ACTIVE,
                    "alpha unlocks aftermath on completion");
                helper.assertValueEqual(progressA.getVar("diff_test.reward_count"), 1,
                    "reward variable incremented once");
                helper.assertValueEqual(progressB.getQuestState(TRIAL), QuestState.ACTIVE,
                    "beta with 1/2 kills remains unaffected by alpha");

                // Upgrade back to hard never regresses completed trial or re-grants rewards.
                runCommand(server, "difficulty hard");
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(progressA.getQuestState(TRIAL), QuestState.COMPLETED,
                    "completed quest never regresses on re-upgrade");
                helper.assertValueEqual(progressA.getVar("diff_test.reward_count"), 1,
                    "rewards never re-trigger after difficulty changes");

                // Beta finishes remaining Hard requirements: 5 more kills (6 total) + relay custom_event.
                killZombies(helper, beta.player, 5);
                StoryTriggers.fireCustomEvent(server, beta.player, RELAY_CHECK, 1);
                flushStory(server);
                helper.assertValueEqual(progressB.getQuestState(TRIAL), QuestState.COMPLETED,
                    "beta completes hard branch with 6 kills and relay check");
                helper.assertValueEqual(progressB.getQuestState(AFTERMATH), QuestState.ACTIVE,
                    "beta unlocks aftermath independently");
            }
        } finally {
            NeoForge.EVENT_BUS.unregister(listener);
            server.setDifficulty(difficultyBefore, true);
            server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(spawningBefore, server);
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-difficulty-flows", timeoutTicks = 600)
    public static void noMobSpawningPeacefulOfflineReloginAndDimensionReconcileWork(
        GameTestHelper helper
    ) throws Exception {
        MinecraftServer server = helper.getLevel().getServer();
        WorldStoryState world = WorldStoryState.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());
        Difficulty difficultyBefore = server.getWorldData().getDifficulty();
        boolean spawningBefore = server.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING);

        try (TemporaryFixturePack ignoredPack = TemporaryFixturePack.install(server)) {
            server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(true, server);
            server.setDifficulty(Difficulty.HARD, true);
            flushStory(server);

            UUID relogId = UUID.randomUUID();
            // 1. Test no_mob_spawning non-combat fallback via /gamerule doMobSpawning false.
            try (PlayerSession playerSession = new PlayerSession(helper, relogId, "diff-flow")) {
                StoryProgress progress = playerSession.progress();
                pickupEchoShard(playerSession.player);
                killZombies(helper, playerSession.player, 2);
                helper.assertValueEqual(progress.getQuestState(TRIAL), QuestState.ACTIVE,
                    "player pauses at 2/6 kills under Hard");

                runCommand(server, "gamerule doMobSpawning false");
                flushStory(server);
                StoryTriggers.fireCustomEvent(server, playerSession.player, INSPECT_NODE, 3);
                flushStory(server);
                helper.assertValueEqual(progress.getQuestState(TRIAL), QuestState.COMPLETED,
                    "no_mob_spawning non-combat path completes without 6 kills");
                helper.assertValueEqual(progress.getQuestState(AFTERMATH), QuestState.ACTIVE,
                    "aftermath activates after no_mob_spawning completion");

                // Restore spawning and leave player on Hard aftermath (needs 8 torches) with only 4.
                runCommand(server, "gamerule doMobSpawning true");
                flushStory(server);
                playerSession.player.getInventory().add(new ItemStack(Items.TORCH, 2));
                flushStory(server);
                helper.assertValueEqual(progress.getQuestState(AFTERMATH), QuestState.ACTIVE,
                    "2 torches < 6/8 stays active before logout");
            }

            // 2. Change server difficulty offline (Hard -> Normal, needs 4 torches), relogin -> prompt!
            server.setDifficulty(Difficulty.NORMAL, true);
            runPendingTasksAndFlush(server);
            try (PlayerSession rejoined = new PlayerSession(helper, relogId, "diff-flow")) {
                StoryProgress restored = rejoined.progress();
                helper.assertTrue(containsTranslation(rejoined.drainChat(),
                        "story.fireflymc.difficulty.offline_changed"),
                    "offline difficulty drift must notify player upon login");
                helper.assertValueEqual(restored.getQuestState(AFTERMATH), QuestState.ACTIVE,
                    "2 torches still below Normal 4-torch requirement");

                // 3. Give 2 more torches passively (now 4), then change dimension -> reconcile finishes!
                rejoined.player.getInventory().add(new ItemStack(Items.TORCH, 2));
                helper.assertValueEqual(restored.getQuestState(AFTERMATH), QuestState.ACTIVE,
                    "before dimension reconcile inventory still unchecked without tick");
                ResourceKey<Level> origin = ResourceKey.create(
                    Registries.DIMENSION,
                    ResourceLocation.parse("minecraft:the_nether")
                );
                NeoForge.EVENT_BUS.post(new PlayerEvent.PlayerChangedDimensionEvent(
                    rejoined.player,
                    origin,
                    helper.getLevel().dimension()
                ));
                helper.assertValueEqual(restored.getQuestState(AFTERMATH), QuestState.COMPLETED,
                    "dimension change reconcile must complete quest under Normal 4-torch rule");
                helper.assertValueEqual(restored.getVar("diff_test.final_done"), 1,
                    "aftermath reward variable set");
            }

            // 4. Verify peaceful non-combat branch completes aftermath with player flag.
            runCommand(server, "difficulty peaceful");
            runPendingTasksAndFlush(server);
            try (PlayerSession peacefulSession = new PlayerSession(helper, UUID.randomUUID(), "diff-peace")) {
                StoryProgress progress = peacefulSession.progress();
                pickupEchoShard(peacefulSession.player);
                peacefulSession.player.getInventory().add(new ItemStack(Items.TORCH, 2));
                StoryTriggers.fireCustomEvent(server, peacefulSession.player, INSPECT_NODE, 2);
                flushStory(server);
                helper.assertValueEqual(progress.getQuestState(TRIAL), QuestState.COMPLETED,
                    "peaceful completes trial via 2 inspect nodes and 2 torches");
                helper.assertValueEqual(progress.getQuestState(AFTERMATH), QuestState.ACTIVE,
                    "peaceful unlocks aftermath");
                runCommand(server, "fireflymc story setflag player diff-peace diff_test.calm_checked true");
                helper.assertValueEqual(progress.getQuestState(AFTERMATH), QuestState.COMPLETED,
                    "peaceful completes aftermath via calm flag");
            }
        } finally {
            server.setDifficulty(difficultyBefore, true);
            server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(spawningBefore, server);
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    private static void pickupEchoShard(ServerPlayer player) {
        ItemEntity shard = new ItemEntity(
            player.level(),
            player.getX(),
            player.getY(),
            player.getZ(),
            new ItemStack(Items.ECHO_SHARD)
        );
        shard.setNoPickUpDelay();
        try {
            shard.playerTouch(player);
        } finally {
            shard.discard();
        }
    }

    private static void killZombies(GameTestHelper helper, ServerPlayer player, int count) {
        for (int i = 0; i < count; i++) {
            Zombie zombie = new Zombie(helper.getLevel());
            zombie.setPos(player.getX(), player.getY(), player.getZ());
            helper.getLevel().addFreshEntity(zombie);
            try {
                helper.assertTrue(
                    zombie.hurt(player.damageSources().playerAttack(player), 1000.0F)
                        && zombie.isDeadOrDying(),
                    "test attack must kill fixture zombie"
                );
            } finally {
                zombie.discard();
            }
        }
    }

    private static String runCommand(MinecraftServer server, String command) {
        RecordingSource output = new RecordingSource();
        var source = server.createCommandSourceStack().withSource(output).withPermission(4);
        server.getCommands().performPrefixedCommand(source, command);
        return String.join("\n", output.lines);
    }

    private static void runPendingTasksAndFlush(MinecraftServer server) {
        for (int i = 0; i < 64 && server.pollTask(); i++) {}
        flushStory(server);
    }

    private static void flushStory(MinecraftServer server) {
        StoryEngine.instance().onServerTick(server);
        StorySyncService.instance().flush(server);
    }

    private static boolean containsTranslation(List<Component> messages, String key) {
        for (Component msg : messages) {
            if (hasTranslationKey(msg, key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasTranslationKey(Component component, String key) {
        if (component.getContents() instanceof TranslatableContents translatable) {
            if (key.equals(translatable.getKey())) {
                return true;
            }
            for (Object arg : translatable.getArgs()) {
                if (arg instanceof Component nested && hasTranslationKey(nested, key)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class RecordingSource implements CommandSource {
        final List<String> lines = new ArrayList<>();

        @Override
        public void sendSystemMessage(Component message) {
            lines.add(message.getString());
        }

        @Override
        public boolean acceptsSuccess() {
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            return true;
        }

        @Override
        public boolean shouldInformAdmins() {
            return false;
        }
    }

    private static final class PlayerSession implements AutoCloseable {
        ServerPlayer player;
        final EmbeddedChannel channel;
        boolean closed;

        PlayerSession(GameTestHelper helper, UUID id, String name) {
            MinecraftServer server = helper.getLevel().getServer();
            var cookie = new CommonListenerCookie(
                new GameProfile(id, name),
                0,
                ClientInformation.createDefault(),
                false,
                ConnectionType.NEOFORGE
            );
            player = new ServerPlayer(
                server,
                helper.getLevel(),
                cookie.gameProfile(),
                cookie.clientInformation()
            );
            Connection connection = new Connection(PacketFlow.SERVERBOUND);
            channel = new EmbeddedChannel(connection);
            NetworkRegistry.configureMockConnection(connection);
            server.getPlayerList().placeNewPlayer(connection, player, cookie);
            player.setGameMode(GameType.SURVIVAL);
            ModPayloadHandler.VERIFIED_PLAYERS.put(id, true);
            ModPayloadHandler.CONFIRMED_PLAYERS.put(id, true);
            ModPayloadHandler.PASSWORD_VERIFIED_PLAYERS.put(id, true);
            if (server.isDedicatedServer()) {
                StoryGameEvents.onJoinCompleted(player);
            }
        }

        StoryProgress progress() {
            return player.getData(StoryAttachments.PROGRESS.get());
        }

        List<Component> drainChat() {
            List<Component> result = new ArrayList<>();
            List<Object> deferred = new ArrayList<>();
            Object packet;
            while ((packet = channel.readOutbound()) != null) {
                if (packet instanceof ClientboundSystemChatPacket chat) {
                    result.add(chat.content());
                } else {
                    deferred.add(packet);
                }
            }
            for (Object other : deferred) {
                if (other instanceof ClientboundCustomPayloadPacket payload
                    && payload.payload() instanceof StoryProgressSnapshotPayload) {
                    continue;
                }
            }
            return result;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            player.server.getPlayerList().remove(player);
            net.neoforged.neoforge.common.IOUtilities.waitUntilIOWorkerComplete();
            StoryEngine.instance().cleanupPlayer(player);
            UUID id = player.getUUID();
            ModPayloadHandler.VERIFIED_PLAYERS.remove(id);
            ModPayloadHandler.CONFIRMED_PLAYERS.remove(id);
            ModPayloadHandler.PASSWORD_VERIFIED_PLAYERS.remove(id);
            channel.finishAndReleaseAll();
        }
    }

    private static final class TemporaryFixturePack implements AutoCloseable {
        private final MinecraftServer server;
        private final List<String> previousSelected;
        private final Path packDir;
        private final StoryRuntimeSnapshot previousSnapshot;

        private TemporaryFixturePack(
            MinecraftServer server,
            List<String> previousSelected,
            Path packDir,
            StoryRuntimeSnapshot previousSnapshot
        ) {
            this.server = server;
            this.previousSelected = previousSelected;
            this.packDir = packDir;
            this.previousSnapshot = previousSnapshot;
        }

        static TemporaryFixturePack install(MinecraftServer server) throws IOException {
            StoryRuntimeSnapshot original = StoryEngine.instance().snapshot();
            List<String> selected = List.copyOf(server.getPackRepository().getSelectedIds());
            Path pack = Files.createTempDirectory(
                server.getWorldPath(LevelResource.DATAPACK_DIR),
                "story-diff-gametest-"
            );
            try {
                Files.writeString(pack.resolve("pack.mcmeta"), """
                    {"pack":{"pack_format":48,"description":"Temporary difficulty test chapter"}}
                    """);
                Path sourceRoot = locateFixtureRoot();
                copyTree(sourceRoot.resolve("data"), pack.resolve("data"));
                server.getPackRepository().reload();
                List<String> withPack = new ArrayList<>(selected);
                withPack.add("file/" + pack.getFileName());
                server.reloadResources(withPack).join();
                StoryEngine.instance().onServerTick(server);
                return new TemporaryFixturePack(server, selected, pack, original);
            } catch (Exception failure) {
                deleteRecursively(pack);
                throw failure instanceof IOException io ? io : new IOException(failure);
            }
        }

        private static Path locateFixtureRoot() throws IOException {
            List<Path> candidates = List.of(
                Path.of("src/test/resources/story_fixture/difficulty"),
                Path.of("../../src/test/resources/story_fixture/difficulty")
            );
            for (Path candidate : candidates) {
                if (Files.isDirectory(candidate.resolve("data"))) {
                    return candidate;
                }
            }
            throw new IOException("Cannot locate story_fixture/difficulty test chapter");
        }

        private static void copyTree(Path source, Path target) throws IOException {
            try (var stream = Files.walk(source)) {
                for (Path file : stream.toList()) {
                    Path relative = source.relativize(file);
                    Path dest = target.resolve(relative.toString());
                    if (Files.isDirectory(file)) {
                        Files.createDirectories(dest);
                    } else {
                        Files.createDirectories(dest.getParent());
                        Files.copy(file, dest);
                    }
                }
            }
        }

        @Override
        public void close() throws IOException {
            try {
                server.reloadResources(previousSelected).join();
            } finally {
                deleteRecursively(packDir);
                server.getPackRepository().reload();
                if (!StoryEngine.instance().snapshot().revision().equals(previousSnapshot.revision())) {
                    StoryEngine.install(previousSnapshot);
                }
            }
        }

        private static void deleteRecursively(Path root) throws IOException {
            if (!Files.exists(root)) {
                return;
            }
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
