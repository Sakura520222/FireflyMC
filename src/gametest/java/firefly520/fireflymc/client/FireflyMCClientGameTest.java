package firefly520.fireflymc.client;

import firefly520.fireflymc.FireflyMCMod;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;

@SuppressWarnings("UnstableApiUsage")
public final class FireflyMCClientGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        TestWorldSave save;
        try (var world = context.worldBuilder().create()) {
            assertBread(world, 0);
            save = world.getWorldSave();
        }
        writeConfig(save, """
                {
                  "enableInSingleplayer": true,
                  "rulesText": "Keep the spawn clear.",
                  "itemCleanupIntervalMinutes": 1,
                  "itemCleanupWarningSeconds": 5,
                  "itemCleanupCountdownSeconds": 3
                }
                """);

        UUID playerId;
        try (var world = save.open()) {
            context.waitForScreen(RulesScreen.class);
            assertBread(world, 0);
            context.takeScreenshot("fireflymc-rules");
            acceptRules(context, world);
            world.getServer().runOnServer(server -> assertFullKit(server.getPlayerList().getPlayers().getFirst()));
            playerId = world.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().getFirst().getUUID());

            context.runOnClient(client -> client.getConnection().sendCommand("fireflymc rules"));
            context.waitForScreen(RulesScreen.class);
            context.clickScreenButton("gui.done");
            assertBread(world, 32);
            testCleanup(world);
            FireflyMCMod.LOGGER.info("GameTest: rules packet, confirmation, full nine-stack kit, and cleanup command passed");
        }

        try (var world = save.open()) {
            context.waitForScreen(RulesScreen.class);
            var rejoinedId = world.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().getFirst().getUUID());
            if (!playerId.equals(rejoinedId)) {
                throw new AssertionError("Reopening the world changed the player UUID");
            }
            assertBread(world, 32);
            acceptRules(context, world);
            assertBread(world, 32);
            FireflyMCMod.LOGGER.info("GameTest: same UUID kept 32 bread after reconnect and rules confirmation");
        }

        testDisabledKit(context);
    }

    private static void acceptRules(ClientGameTestContext context, TestSingleplayerContext world) {
        context.clickScreenButton("fireflymc.rules.accept");
        world.getConnection().waitForServerboundPackets();
    }

    private static void testDisabledKit(ClientGameTestContext context) {
        TestWorldSave save;
        try (var world = context.worldBuilder().create()) {
            save = world.getWorldSave();
        }
        writeConfig(save, """
                {"enableInSingleplayer": true, "starterKitEnabled": false, "enableItemCleanup": false}
                """);
        try (var world = save.open()) {
            context.waitForScreen(RulesScreen.class);
            acceptRules(context, world);
            assertBread(world, 0);
            FireflyMCMod.LOGGER.info("GameTest: disabled starter kit delivered zero items");
        }
    }

    private static void testCleanup(TestSingleplayerContext world) {
        world.getServer().runOnServer(server -> {
            var player = server.getPlayerList().getPlayers().getFirst();
            var item = new ItemEntity(player.level(), player.getX(), player.getY(), player.getZ(),
                    new ItemStack(Items.COBBLESTONE));
            item.setNeverPickUp();
            if (!player.level().addFreshEntity(item)) {
                throw new AssertionError("Unable to spawn the cleanup test item");
            }
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "fireflymc cleanup now");
            if (!item.isRemoved()) {
                throw new AssertionError("The cleanup command did not remove the dropped item");
            }
        });
    }

    private static void assertFullKit(ServerPlayer player) {
        assertCount(player, Items.STONE_SWORD, 1);
        assertCount(player, Items.STONE_PICKAXE, 1);
        assertCount(player, Items.STONE_AXE, 1);
        assertCount(player, Items.STONE_SHOVEL, 1);
        assertCount(player, Items.BREAD, 32);
        assertCount(player, Items.TORCH, 64);
        assertCount(player, Items.OAK_PLANKS, 64);
        assertCount(player, Items.BED.red(), 1);
        assertCount(player, Items.CHEST, 1);
    }

    private static void assertBread(TestSingleplayerContext world, int expected) {
        world.getServer().runOnServer(server -> assertCount(server.getPlayerList().getPlayers().getFirst(), Items.BREAD, expected));
    }

    private static void assertCount(ServerPlayer player, Item item, int expected) {
        var inventory = player.getInventory();
        int count = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (stack.is(item)) {
                count += stack.getCount();
            }
        }
        if (count != expected) {
            throw new AssertionError("Expected " + expected + " of " + item + ", got " + count);
        }
    }

    private static void writeConfig(TestWorldSave save, String config) {
        try {
            Files.writeString(save.getSaveDirectory().resolve("fireflymc-fabric-server.json"), config);
        } catch (IOException exception) {
            throw new AssertionError("Cannot configure temporary Minecraft world", exception);
        }
    }
}
