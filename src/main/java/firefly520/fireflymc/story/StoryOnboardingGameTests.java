package firefly520.fireflymc.story;

import com.mojang.authlib.GameProfile;
import firefly520.fireflymc.network.ModPayloadHandler;
import firefly520.fireflymc.story.adapter.StoryGameEvents;
import firefly520.fireflymc.story.book.StoryBookService;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryAttachments;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.progress.WorldStoryState;
import firefly520.fireflymc.story.prologue.PrologueContraptionService;
import firefly520.fireflymc.story.prologue.PrologueFixtureRole;
import firefly520.fireflymc.story.prologue.PrologueHintTracker;
import firefly520.fireflymc.story.prologue.PrologueIds;
import firefly520.fireflymc.story.prologue.PrologueRuntime;
import firefly520.fireflymc.story.prologue.PrologueWorldSites;
import firefly520.fireflymc.story.sync.StorySyncService;
import firefly520.fireflymc.story.title.StoryTitleDirector;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/**
 * End-to-end server GameTests verifying the onboarding experience fixes:
 * <ol>
 *   <li>Storybook delivery (once per player, relog does not duplicate, multiplayer isolated,
 *       reclaim via {@code /fireflymc book}, Patchouli soft-dep or vanilla fallback).</li>
 *   <li>Prologue hint cooldown and anti-spam behavior on rapid fixture interactions.</li>
 *   <li>Fullscreen title beat gating, settle delay, idempotency, and legacy save resume.</li>
 * </ol>
 */
@GameTestHolder("fireflymc")
@PrefixGameTestTemplate(false)
public final class StoryOnboardingGameTests {
    private StoryOnboardingGameTests() {}

    @GameTest(template = "story_empty", batch = "story-onboarding-book", timeoutTicks = 400)
    public static void bookGrantedOncePerPlayerSurvivesRelogAndReclaimsViaCommand(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        WorldStoryState world = WorldStoryState.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());
        UUID alphaId = UUID.randomUUID();
        UUID betaId = UUID.randomUUID();

        try {
            try (PlayerSession alpha = new PlayerSession(helper, alphaId, "book-alpha", true)) {
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(countStoryBooks(alpha.player), 1,
                    "New player must receive exactly one guidebook on initial story entry");
                helper.assertTrue(StoryBookService.hasDeliveredInitialBook(alpha.progress()),
                    "Guidebook delivery must be recorded in StoryProgress");
                boolean patchouliLoaded = StoryBookService.isPatchouliAvailable();
                ItemStack grantedBook = findStoryBook(alpha.player);
                if (patchouliLoaded) {
                    helper.assertTrue(!grantedBook.is(Items.WRITTEN_BOOK),
                        "When Patchouli is installed, player must receive Patchouli guidebook rather than fallback");
                    helper.assertTrue(
                        server.getRecipeManager().byKey(StoryBookService.STORY_BOOK_ID).isPresent(),
                        "Conditional Patchouli recipe fireflymc:story_guide must load when Patchouli is present");
                } else {
                    helper.assertTrue(grantedBook.is(Items.WRITTEN_BOOK),
                        "When Patchouli is absent, player must receive vanilla Written Book fallback");
                    helper.assertTrue(
                        server.getRecipeManager().byKey(StoryBookService.STORY_BOOK_ID).isEmpty(),
                        "Conditional Patchouli recipe must be skipped when Patchouli is absent");
                }
                var rootAdv = server.getAdvancements().get(StoryBookService.ADV_ROOT);
                helper.assertTrue(rootAdv != null, "Silent root advancement fireflymc:story/root must load");
                helper.assertTrue(alpha.player.getAdvancements().getOrStartProgress(rootAdv).isDone(),
                    "Silent root advancement must be granted on story sync");

                // Reclaim while already carrying a copy must NOT duplicate!
                StoryBookService.ReclaimResult alreadyOwned =
                    StoryBookService.instance().reclaimBook(alpha.player, alpha.progress());
                helper.assertValueEqual(alreadyOwned, StoryBookService.ReclaimResult.ALREADY_IN_INVENTORY,
                    "Reclaim while carrying the guidebook must not duplicate it");
                helper.assertValueEqual(countStoryBooks(alpha.player), 1,
                    "Book count stays 1 when already owned");

                // Simulate losing the book -> /fireflymc book reclaims exactly one copy!
                clearStoryBooks(alpha.player);
                helper.assertValueEqual(countStoryBooks(alpha.player), 0, "Cleared book before reclaim");
                server.getCommands().performPrefixedCommand(
                    alpha.player.createCommandSourceStack(), "fireflymc book");
                helper.assertValueEqual(countStoryBooks(alpha.player), 1,
                    "/fireflymc book must restore one guidebook");
            }

            // 1. Relogging while carrying the guidebook preserves the single copy (no duplicate grant).
            try (PlayerSession alphaRelogWithBook = new PlayerSession(helper, alphaId, "book-alpha", true)) {
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(countStoryBooks(alphaRelogWithBook.player), 1,
                    "Relogging while carrying the guidebook must keep count at 1");
                // Clear before logging out to simulate storing/losing the book across sessions.
                clearStoryBooks(alphaRelogWithBook.player);
            }

            // 2. Relogging with empty inventory & persisted StoryProgress MUST NOT auto-grant again!
            try (PlayerSession alphaRelogEmpty = new PlayerSession(helper, alphaId, "book-alpha", true)) {
                runPendingTasksAndFlush(server);
                helper.assertTrue(StoryBookService.hasDeliveredInitialBook(alphaRelogEmpty.progress()),
                    "Persisted StoryProgress must retain initial guidebook delivery mark");
                helper.assertValueEqual(countStoryBooks(alphaRelogEmpty.player), 0,
                    "Relogging after losing/storing the guidebook must never auto-grant a second copy");
            }

            // Independent multiplayer check: Beta gets their own initial guidebook!
            try (PlayerSession beta = new PlayerSession(helper, betaId, "book-beta", true)) {
                runPendingTasksAndFlush(server);
                helper.assertValueEqual(countStoryBooks(beta.player), 1,
                    "Second player must independently receive their own guidebook");
            }
        } finally {
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    @GameTest(template = "story_empty", batch = "story-onboarding-hints-titles", timeoutTicks = 400)
    public static void hintCooldownPreventsRapidSpamAndTitleDirectorRespectsSessionGateAndLegacySaves(
        GameTestHelper helper
    ) {
        MinecraftServer server = helper.getLevel().getServer();
        WorldStoryState world = WorldStoryState.get(server);
        PrologueWorldSites sites = PrologueWorldSites.get(server);
        CompoundTag worldBefore = world.serializeNBT(server.registryAccess());
        Difficulty difficultyBefore = server.getWorldData().getDifficulty();

        try {
            sites.clear();
            server.setDifficulty(Difficulty.NORMAL, true);
            runPendingTasksAndFlush(server);

            // 1. Rapid premature Stage 1 clicks do NOT increment/spam within debounce window.
            try (PlayerSession alpha = new PlayerSession(helper, UUID.randomUUID(), "hint-alpha", true)) {
                runPendingTasksAndFlush(server);
                PrologueRuntime runtime = PrologueRuntime.instance();
                PrologueWorldSites built = runtime.ensureSitesForPlayer(alpha.player);
                net.minecraft.core.BlockPos entryPos = built.posOf(PrologueFixtureRole.S1_SHAFT_ENTRY).orElseThrow();
                alpha.player.setPos(entryPos.getX() + 0.5D, entryPos.getY(), entryPos.getZ() + 1.5D);

                // First premature click registers attempt #1.
                helper.assertValueEqual(
                    runtime.interactFixture(alpha.player, PrologueFixtureRole.S1_SHAFT_ENTRY),
                    PrologueContraptionService.InteractionOutcome.HANDLED_FAILED_TRY,
                    "Premature Stage 1 entry fails"
                );
                helper.assertValueEqual(
                    runtime.hintTracker().failureCount(alpha.player.getUUID(), "s1_entry"),
                    1,
                    "First premature click records attempt #1"
                );

                // Immediate repeat clicks on the same tick must be debounced (count stays 1, no spam!).
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S1_SHAFT_ENTRY);
                runtime.interactFixture(alpha.player, PrologueFixtureRole.S1_SHAFT_ENTRY);
                helper.assertValueEqual(
                    runtime.hintTracker().failureCount(alpha.player.getUUID(), "s1_entry"),
                    1,
                    "Rapid clicks within debounce window must not increment failure count or spam"
                );

                // 2. Title director respects session gate and settle delay for live players.
                StoryTitleDirector director = new StoryTitleDirector();
                List<String> shown = new ArrayList<>();
                boolean[] open = {false};
                long[] tick = {0L};
                StoryTitleDirector.TitlePort port = new StoryTitleDirector.TitlePort() {
                    @Override public UUID playerId() { return alpha.player.getUUID(); }
                    @Override public StoryProgress progress() { return alpha.progress(); }
                    @Override public firefly520.fireflymc.story.definition.StoryDifficultyContext difficulty() {
                        return StoryTriggers.currentDifficulty(server);
                    }
                    @Override public boolean sessionOpen() { return open[0]; }
                    @Override public boolean playerAlive() { return alpha.player.isAlive(); }
                    @Override public long currentTick() { return tick[0]; }
                    @Override public void showTitle(StoryTitleDirector.TitleBeat beat) {
                        shown.add(beat.beatId());
                    }
                };
                director.tickPlayer(port);
                helper.assertTrue(shown.isEmpty(), "Closed session gate emits zero titles");

                open[0] = true;
                tick[0] = 50L;
                director.tickPlayer(port);
                helper.assertTrue(shown.isEmpty(), "First open tick waits for settle delay");

                tick[0] = 50L + StoryTitleDirector.TITLE_SETTLE_DELAY_TICKS;
                director.tickPlayer(port);
                helper.assertValueEqual(shown.size(), 1, "Opening title emits after settle delay");
                helper.assertValueEqual(shown.getFirst(), StoryTitleDirector.BEAT_PROLOGUE_OPENING,
                    "Opening title is prologue.opening");

                tick[0] += StoryTitleDirector.TITLE_MIN_SPACING_TICKS;
                director.tickPlayer(port);
                helper.assertValueEqual(shown.size(), 2, "Stage 1 title emits after spacing");
                helper.assertValueEqual(shown.get(1), StoryTitleDirector.BEAT_PROLOGUE_S1,
                    "Second beat is prologue.s1");
            }

            // 3. Legacy player resuming mid-prologue gets opening + current stage title with zero extra rewards.
            try (PlayerSession legacy = new PlayerSession(helper, UUID.randomUUID(), "title-legacy", false)) {
                StoryProgress lp = new StoryProgress();
                lp.activate(PrologueIds.QUEST_FIRST_LIGHT);
                lp.complete(PrologueIds.QUEST_FIRST_LIGHT);
                lp.activate(PrologueIds.QUEST_VERIFY_ROUTE);
                lp.complete(PrologueIds.QUEST_VERIFY_ROUTE);
                lp.activate(PrologueIds.QUEST_OPEN_VAULT);
                legacy.player.setData(StoryAttachments.PROGRESS.get(), lp);
                int breadBefore = legacy.player.getInventory().countItem(Items.BREAD);

                StoryTitleDirector director = new StoryTitleDirector();
                List<String> shown = new ArrayList<>();
                long[] tick = {10L};
                StoryTitleDirector.TitlePort port = new StoryTitleDirector.TitlePort() {
                    @Override public UUID playerId() { return legacy.player.getUUID(); }
                    @Override public StoryProgress progress() { return lp; }
                    @Override public firefly520.fireflymc.story.definition.StoryDifficultyContext difficulty() {
                        return StoryTriggers.currentDifficulty(server);
                    }
                    @Override public boolean sessionOpen() { return true; }
                    @Override public boolean playerAlive() { return true; }
                    @Override public long currentTick() { return tick[0]; }
                    @Override public void showTitle(StoryTitleDirector.TitleBeat beat) {
                        shown.add(beat.beatId());
                    }
                };
                director.tickPlayer(port);
                tick[0] += StoryTitleDirector.TITLE_SETTLE_DELAY_TICKS;
                director.tickPlayer(port);
                tick[0] += StoryTitleDirector.TITLE_MIN_SPACING_TICKS;
                director.tickPlayer(port);

                helper.assertValueEqual(shown,
                    List.of(StoryTitleDirector.BEAT_PROLOGUE_OPENING, StoryTitleDirector.BEAT_PROLOGUE_S2),
                    "Legacy player resuming at Stage 2 sees opening + Stage 2 only");
                helper.assertValueEqual(legacy.player.getInventory().countItem(Items.BREAD), breadBefore,
                    "Title beats never replay item rewards");
                helper.assertValueEqual(lp.getQuestState(PrologueIds.QUEST_OPEN_VAULT), QuestState.ACTIVE,
                    "Title beats never alter quest progression");
            }
        } finally {
            PrologueRuntime.instance().hintTracker().clearAll();
            sites.clear();
            server.setDifficulty(difficultyBefore, true);
            world.deserializeNBT(server.registryAccess(), worldBefore);
            world.setDirty();
        }
        helper.succeed();
    }

    private static int countStoryBooks(ServerPlayer player) {
        int count = 0;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (StoryBookService.isStoryBook(stack)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static ItemStack findStoryBook(ServerPlayer player) {
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (StoryBookService.isStoryBook(stack)) {
                return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    private static void clearStoryBooks(ServerPlayer player) {
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (StoryBookService.isStoryBook(inv.getItem(i))) {
                inv.setItem(i, ItemStack.EMPTY);
            }
        }
    }

    private static void runPendingTasksAndFlush(MinecraftServer server) {
        for (int i = 0; i < 64 && server.pollTask(); i++) {}
        StoryEngine.instance().onServerTick(server);
        StorySyncService.instance().flush(server);
    }

    private static final class PlayerSession implements AutoCloseable {
        final ServerPlayer player;
        final EmbeddedChannel channel;
        boolean closed;

        PlayerSession(GameTestHelper helper, UUID id, String name, boolean triggerJoin) {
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
            if (triggerJoin && server.isDedicatedServer()) {
                StoryGameEvents.onJoinCompleted(player);
            }
        }

        StoryProgress progress() {
            return player.getData(StoryAttachments.PROGRESS.get());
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
}
