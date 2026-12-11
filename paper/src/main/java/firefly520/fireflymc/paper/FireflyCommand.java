package firefly520.fireflymc.paper;

import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

final class FireflyCommand implements TabExecutor {
    private static final Map<String, String> USAGE = new LinkedHashMap<>();
    private static final Book GUIDE = Book.book(Component.text("流萤的故事导览"), Component.text("FireflyMC"), List.of(
        Component.text("序章\n\n循着遗迹里的回声，搜寻记忆碎片，找回核心，完成校准并归还。"),
        Component.text("第一章\n\n与流萤相遇，寻找低地中继站，调查错误回路，核验回执，修复设备并发送消息。"),
        Component.text("Paper 导览\n\n这本书提供故事梗概。地图、任务触发、NPC 和剧情进度由原整合包提供。")));

    static {
        USAGE.put("status", "查看在线人数、平台和配置状态");
        USAGE.put("reload", "重载配置");
        USAGE.put("kit", "领取新手福利包");
        USAGE.put("playtime", "查看在线时长");
        USAGE.put("bosses", "查看首领击杀");
        USAGE.put("cleanup", "清理符合条件的掉落物");
        USAGE.put("rules", "查看服务器规则");
        USAGE.put("story", "打开剧情导览");
    }

    private final FireflyPaperPlugin plugin;

    FireflyCommand(FireflyPaperPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        if ("help".equals(sub) || !USAGE.containsKey(sub)) {
            USAGE.forEach((name, description) -> {
                if (permitted(sender, name) || canTarget(sender, name)) {
                    send(sender, "/" + label + " " + name + (canTarget(sender, name) ? " [玩家/UUID]" : "") + " · " + description);
                }
            });
            return true;
        }
        boolean other = args.length > 1 && supportsTarget(sub);
        if (!(other ? sender.hasPermission("fireflymc." + sub + ".others") : permitted(sender, sub))) {
            send(sender, "你没有执行此命令的权限。");
            return true;
        }
        if (args.length > (other ? 2 : 1)) {
            send(sender, "用法：/" + label + " " + sub + (canTarget(sender, sub) ? " [玩家/UUID]" : ""));
            return true;
        }

        switch (sub) {
            case "status" -> showStatus(sender);
            case "reload" -> reload(sender);
            case "rules" -> {
                if (plugin.settings().rules().isEmpty()) {
                    send(sender, "管理员尚未设置服务器规则。");
                }
                plugin.settings().rules().forEach(rule -> send(sender, rule));
            }
            case "cleanup" -> send(sender, "掉落物清理完成，移除 " + plugin.cleanDrops() + " 个实体。");
            case "playtime", "bosses" -> showRecord(sender, sub, other ? args[1] : null);
            case "kit", "story" -> {
                if (sender instanceof Player player) {
                    if ("kit".equals(sub)) {
                        plugin.giveKit(player);
                    } else {
                        player.openBook(GUIDE);
                    }
                } else {
                    send(sender, "此命令需要由游戏内玩家执行。");
                }
            }
            default -> throw new IllegalStateException("未知 FireflyMC 命令：" + sub);
        }
        return true;
    }

    private void showStatus(CommandSender sender) {
        var server = plugin.getServer();
        var settings = plugin.settings();
        send(sender, plugin.getPluginMeta().getDescription() + " v" + plugin.getPluginMeta().getVersion()
            + " · " + server.getBukkitVersion());
        send(sender, "在线 " + server.getOnlinePlayers().size() + "/" + server.getMaxPlayers()
            + " · 已记录玩家 " + plugin.records().size());
        send(sender, "新手包：" + (settings.kitEnabled() ? "开启" : "关闭")
            + " · 定时清理：" + (settings.cleanup().enabled() ? settings.cleanup().interval() + " 秒" : "关闭")
            + " · 追踪首领类型 " + settings.bosses().size());
    }

    private void reload(CommandSender sender) {
        try {
            plugin.reloadSettings();
            send(sender, "FireflyMC 配置已重载。");
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException e) {
            send(sender, "无法重载，继续使用当前配置：" + e.getMessage());
        }
    }

    private void showRecord(CommandSender sender, String sub, String target) {
        UUID id;
        if (target == null) {
            if (!(sender instanceof Player player)) {
                send(sender, "请指定玩家名或 UUID。");
                return;
            }
            id = player.getUniqueId();
        } else {
            try {
                Player online = plugin.getServer().getPlayerExact(target);
                id = online != null ? online.getUniqueId() : plugin.records().find(target);
            } catch (IllegalArgumentException e) {
                send(sender, e.getMessage());
                return;
            }
        }

        var record = plugin.records().snapshot(id);
        if (record == null) {
            send(sender, "没有找到该玩家的 FireflyMC 记录。");
        } else if ("playtime".equals(sub)) {
            send(sender, record.name() + " · 累计在线 " + format(record.total()) + " · 本次会话 " + format(record.session()));
        } else {
            send(sender, record.name() + " · 首领击杀记录");
            if (record.bosses().isEmpty()) {
                send(sender, "暂无记录。");
            }
            record.bosses().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .forEach(entry -> send(sender, entry.getKey() + " × " + entry.getValue()));
        }
    }

    private static String format(Duration time) {
        return time.toHours() + " 小时 " + time.toMinutesPart() + " 分 " + time.toSecondsPart() + " 秒";
    }

    private static boolean supportsTarget(String sub) {
        return "playtime".equals(sub) || "bosses".equals(sub);
    }

    private static boolean canTarget(CommandSender sender, String sub) {
        return supportsTarget(sub) && sender.hasPermission("fireflymc." + sub + ".others");
    }

    private static boolean permitted(CommandSender sender, String sub) {
        return sender.hasPermission("fireflymc." + sub);
    }

    private static void send(CommandSender sender, String text) {
        sender.sendMessage(Component.text(text));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return USAGE.keySet().stream()
                .filter(name -> name.startsWith(prefix) && (permitted(sender, name) || canTarget(sender, name))).toList();
        }
        if (args.length == 2 && canTarget(sender, args[0].toLowerCase(Locale.ROOT))) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return plugin.getServer().getOnlinePlayers().stream().map(Player::getName)
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix)).sorted().toList();
        }
        return List.of();
    }
}
