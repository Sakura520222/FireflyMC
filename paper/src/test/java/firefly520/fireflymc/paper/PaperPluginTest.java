package firefly520.fireflymc.paper;

import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.command.CommandResult;
import org.mockbukkit.mockbukkit.entity.ItemMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.entity.WitherMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PaperPluginTest {
    private ServerMock server;
    private WorldMock world;
    private Plugin plugin;

    @BeforeEach
    void loadBuiltJar() throws Exception {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("acceptance");
        plugin = MockBukkit.loadJar(new File(System.getProperty("fireflymc.paper.jar")));
        // MockBukkit's JAR loader registers commands but leaves descriptor permissions to the harness.
        try (var descriptor = plugin.getResource("plugin.yml")) {
            for (var permission : new PluginDescriptionFile(descriptor).getPermissions()) {
                server.getPluginManager().addPermission(permission);
            }
        }
        server.getPluginManager().enablePlugin(plugin);
        assertTrue(plugin.isEnabled());
        assertEquals("FireflyMC", plugin.getName());
    }

    @AfterEach
    void unload() {
        MockBukkit.unmock();
    }

    @Test
    void commandsHonorPermissionAndReloadKeepsPreviousSettingsWhenInvalid() throws Exception {
        var regular = new TestPlayer(server, "Regular");
        server.addPlayer(regular);
        var config = plugin.getDataFolder().toPath().resolve("config.yml");
        assertTrue(Files.exists(config));
        regular.nextMessage();
        assertReply(server.execute("fireflymc", regular, "reload"), "你没有执行此命令的权限。");
        var status = server.executeConsole("fireflymc", "status");
        assertTrue(status.hasSucceeded());
        for (int line = 0; line < 3; line++) {
            assertNotNull(status.getSender().nextMessage());
        }

        String initial = Files.readString(config);
        Files.writeString(config, initial.replace("warning-seconds: 60", "warning-seconds: 301"));
        assertReply(server.executeConsole("fireflymc", "reload"), "无法重载，继续使用当前配置：cleanup.warning-seconds 必须是 0 至 299 的整数");
        Files.writeString(config, initial.replace("enabled: true", "enabled: false"));
        assertReply(server.executeConsole("fireflymc", "reload"), "FireflyMC 配置已重载。");
        assertReply(server.execute("fireflymc", regular, "kit"), "新手福利包已停用。");
    }

    @Test
    void kitChecksStorageAndOnlyClaimsOnce() throws Exception {
        var config = plugin.getDataFolder().toPath().resolve("config.yml");
        Files.writeString(config, """
            starter-kit:
              give-on-join: false
              items:
                minecraft:bread: 3
            """);
        assertReply(server.executeConsole("fireflymc", "reload"), "FireflyMC 配置已重载。");
        var player = new TestPlayer(server, "KitPlayer");
        server.addPlayer(player);
        assertEquals(0, player.saves);
        // MockBukkit's InventoryMock checks all slots, including its equipment slots.
        for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
            player.getInventory().setItem(slot, ItemStack.of(Material.STONE, 64));
        }
        player.getInventory().setItem(0, ItemStack.of(Material.BREAD, 63));
        var claim = new NamespacedKey(plugin, "starter_kit_claimed");
        assertReply(server.execute("fireflymc", player, "kit"), "背包空间不足。腾出空间后可用 /fireflymc kit 领取。");
        assertEquals(0, player.saves);
        assertFalse(player.getPersistentDataContainer().has(claim));
        assertEquals(63, player.getInventory().getItem(0).getAmount());

        player.getInventory().clear(0);
        assertReply(server.execute("fireflymc", player, "kit"), "欢迎来到 FireflyMC！新手福利包已放入背包。");
        assertEquals(3, player.getInventory().getItem(0).getAmount());
        assertTrue(player.getPersistentDataContainer().has(claim));
        assertEquals(1, player.saves);
        assertReply(server.execute("fireflymc", player, "kit"), "你已领取过新手福利包。");
        assertEquals(3, player.getInventory().getItem(0).getAmount());
    }

    @Test
    void deathEventPersistsBossCountAndPlaytimeQueryRequiresPermission() throws Exception {
        var player = new TestPlayer(server, "BossPlayer");
        server.addPlayer(player);
        var boss = new WitherMock(server, UUID.randomUUID(), world);
        boss.setKiller(player);
        var damage = DamageSource.builder(DamageType.PLAYER_ATTACK).withCausingEntity(player).build();
        server.getPluginManager().callEvent(new EntityDeathEvent(boss, damage, List.of()));

        var recordsFile = plugin.getDataFolder().toPath().resolve("players.yml");
        assertTrue(Files.readString(recordsFile).contains("minecraft:wither: 1"));
        var regular = new TestPlayer(server, "OtherPlayer");
        server.addPlayer(regular);
        regular.nextMessage();
        assertReply(server.execute("fireflymc", regular, "playtime", player.getName()), "你没有执行此命令的权限。");
        assertTrue(server.executeConsole("fireflymc", "playtime", player.getName()).hasSucceeded());
        assertTrue(server.executeConsole("fireflymc", "bosses", player.getUniqueId().toString()).hasSucceeded());
    }

    @Test
    void cleanupRemovesOnlyOldOrdinaryDrops() {
        var old = drop(true, false);
        var recent = world.dropItem(world.getSpawnLocation(), ItemStack.of(Material.STONE));
        var named = drop(true, false);
        named.customName(Component.text("保留"));
        var permanent = drop(false, false);
        var invulnerable = drop(true, true);
        assertReply(server.executeConsole("fireflymc", "cleanup"), "掉落物清理完成，移除 1 个实体。");
        assertFalse(old.isValid());
        assertTrue(recent.isValid());
        assertTrue(named.isValid());
        assertTrue(permanent.isValid());
        assertTrue(invulnerable.isValid());
    }

    private ItemMock drop(boolean ages, boolean invulnerable) {
        // Supply the Paper entity flags used by the cleanup filter.
        var item = new ItemMock(server, UUID.randomUUID(), ItemStack.of(Material.STONE)) {
            @Override
            public boolean willAge() {
                return ages;
            }

            @Override
            public boolean isUnlimitedLifetime() {
                return false;
            }

            @Override
            public boolean isMarkedInvulnerable() {
                return invulnerable;
            }
        };
        item.setTicksLived(1200);
        return world.addEntity(item);
    }

    @Test
    void originalClientGuideOpensThroughAdventureBook() {
        var player = new TestPlayer(server, "Reader");
        server.addPlayer(player);
        assertTrue(server.execute("fireflymc", player, "story").hasSucceeded());
        assertEquals(3, player.openedBook.pages().size());
    }

    private static void assertReply(CommandResult result, String message) {
        assertTrue(result.hasSucceeded());
        assertEquals(message, result.getSender().nextMessage());
    }

    private static class TestPlayer extends PlayerMock {
        int saves;
        Book openedBook;

        TestPlayer(ServerMock server, String name) {
            super(server, name);
        }

        @Override
        public void saveData() {
            saves++;
        }

        @Override
        public void openBook(Book book) {
            openedBook = book;
        }
    }
}
