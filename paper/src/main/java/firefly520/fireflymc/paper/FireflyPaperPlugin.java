package firefly520.fireflymc.paper;

import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.logging.Level;

public final class FireflyPaperPlugin extends JavaPlugin implements Listener {
    private PaperSettings settings;
    private PlayerRecords records;
    private DropCleanup cleanup;
    private NamespacedKey kitClaim;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        try {
            settings = PaperSettings.load(this);
            records = new PlayerRecords(getDataFolder().toPath().resolve("players.yml"), System::nanoTime);
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException e) {
            getLogger().log(Level.SEVERE, "无法读取 FireflyMC 配置或记录，插件已停用", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        kitClaim = new NamespacedKey(this, "starter_kit_claimed");
        cleanup = new DropCleanup(this);
        cleanup.configure(settings.cleanup());
        var handler = new FireflyCommand(this);
        var command = Objects.requireNonNull(getCommand("fireflymc"), "plugin.yml 缺少 fireflymc 命令");
        command.setExecutor(handler);
        command.setTabCompleter(handler);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getOnlinePlayers().forEach(player -> records.join(player.getUniqueId(), player.getName()));
        getServer().getScheduler().runTaskTimer(this, this::checkpoint, 1200L, 1200L);

        getLogger().info(getPluginMeta().getDescription() + " | " + getServer().getVersion());
    }

    @Override
    public void onDisable() {
        if (cleanup != null) {
            cleanup.stop();
        }
        if (records != null) {
            checkpoint();
        }
    }

    PaperSettings settings() {
        return settings;
    }

    PlayerRecords records() {
        return records;
    }

    void reloadSettings() throws IOException, InvalidConfigurationException {
        PaperSettings updated = PaperSettings.load(this);
        cleanup.configure(updated.cleanup());
        settings = updated;
    }

    int cleanDrops() {
        return cleanup.clean();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        records.join(player.getUniqueId(), player.getName());
        if (settings.kitOnJoin() && settings.kitEnabled() && player.hasPermission("fireflymc.kit")
            && !player.getPersistentDataContainer().has(kitClaim)) {
            giveKit(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        records.quit(event.getPlayer().getUniqueId());
        checkpoint();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        var entity = event.getEntity();
        Player killer = entity.getKiller();
        if (killer != null && settings.bosses().contains(entity.getType())) {
            records.bossKilled(killer.getUniqueId(), killer.getName(), entity.getType().getKey().toString());
            checkpoint();
        }
    }

    void giveKit(Player player) {
        if (!settings.kitEnabled()) {
            player.sendMessage(Component.text("新手福利包已停用。"));
            return;
        }
        var data = player.getPersistentDataContainer();
        if (data.has(kitClaim)) {
            player.sendMessage(Component.text("你已领取过新手福利包。"));
            return;
        }

        var inventory = player.getInventory();
        ItemStack[] original = Arrays.stream(inventory.getStorageContents())
            .map(stack -> stack == null ? null : stack.clone()).toArray(ItemStack[]::new);
        ItemStack[] gift = settings.kit().stream().map(ItemStack::clone).toArray(ItemStack[]::new);
        if (!inventory.addItem(gift).isEmpty()) {
            inventory.setStorageContents(original);
            player.sendMessage(Component.text("背包空间不足。腾出空间后可用 /fireflymc kit 领取。"));
            return;
        }
        data.set(kitClaim, PersistentDataType.BOOLEAN, true);
        player.saveData();
        player.sendMessage(Component.text("欢迎来到 FireflyMC！新手福利包已放入背包。"));
    }

    private void checkpoint() {
        try {
            records.checkpoint();
        } catch (IOException e) {
            getLogger().log(Level.SEVERE, "无法保存 FireflyMC 玩家记录", e);
        }
    }
}
