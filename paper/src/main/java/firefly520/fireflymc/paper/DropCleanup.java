package firefly520.fireflymc.paper;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Item;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

final class DropCleanup {
    private final JavaPlugin plugin;
    private BukkitTask task;
    private PaperSettings.Cleanup settings;
    private int secondsRemaining;

    DropCleanup(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    void configure(PaperSettings.Cleanup config) {
        stop();
        settings = config;
        secondsRemaining = config.interval();
        if (config.enabled()) {
            task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
        }
    }

    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    private void tick() {
        secondsRemaining--;
        if (secondsRemaining == 0) {
            int removed = clean();
            if (removed > 0) {
                plugin.getLogger().info("自动清理了 " + removed + " 个掉落物实体");
            }
            secondsRemaining = settings.interval();
            return;
        }
        if (secondsRemaining == settings.warning()) {
            plugin.getServer().broadcast(Component.text("[FireflyMC] " + secondsRemaining + " 秒后清理掉落物，请及时拾取。"));
        }
        if (secondsRemaining <= settings.countdown()) {
            Component notice = Component.text("掉落物清理倒计时：" + secondsRemaining + " 秒");
            plugin.getServer().getOnlinePlayers().forEach(player -> player.sendActionBar(notice));
        }
    }

    int clean() {
        int removed = 0;
        for (var world : plugin.getServer().getWorlds()) {
            for (Item item : world.getEntitiesByClass(Item.class)) {
                if (item.isValid() && item.getTicksLived() >= settings.minimumAge() * 20
                    && item.customName() == null && !item.isMarkedInvulnerable() && item.willAge() && !item.isUnlimitedLifetime()) {
                    item.remove();
                    removed++;
                }
            }
        }
        return removed;
    }
}
