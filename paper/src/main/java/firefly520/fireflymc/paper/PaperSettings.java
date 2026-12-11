package firefly520.fireflymc.paper;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

record PaperSettings(boolean kitEnabled, boolean kitOnJoin, List<ItemStack> kit, Cleanup cleanup,
                     Set<EntityType> bosses, List<String> rules) {
    record Cleanup(boolean enabled, int interval, int warning, int countdown, int minimumAge) {}

    static PaperSettings load(JavaPlugin plugin) throws IOException, InvalidConfigurationException {
        YamlConfiguration defaults = new YamlConfiguration();
        try (var reader = new InputStreamReader(plugin.getResource("config.yml"), StandardCharsets.UTF_8)) {
            defaults.load(reader);
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(plugin.getDataFolder().toPath().resolve("config.yml").toFile());
        for (String key : List.of("starter-kit", "cleanup", "bosses", "starter-kit.items")) {
            if (yaml.contains(key) && !yaml.isConfigurationSection(key)) {
                throw new IllegalArgumentException(key + " 必须是配置节");
            }
        }

        ConfigurationSection items = yaml.getConfigurationSection("starter-kit.items");
        if (items == null) {
            items = defaults.getConfigurationSection("starter-kit.items");
        }
        yaml.setDefaults(defaults);
        boolean kitEnabled = bool(yaml, "starter-kit.enabled");
        List<ItemStack> kit = readInventory(items);
        if (kitEnabled && kit.isEmpty()) {
            throw new IllegalArgumentException("启用新手包时，starter-kit.items 至少需要一种物品");
        }

        int interval = integer(yaml, "cleanup.interval-seconds", 1, 86400);
        int warning = integer(yaml, "cleanup.warning-seconds", 0, interval - 1);
        int countdown = integer(yaml, "cleanup.countdown-seconds", 0, warning);
        var cleanup = new Cleanup(bool(yaml, "cleanup.enabled"), interval, warning, countdown,
            integer(yaml, "cleanup.minimum-age-seconds", 0, 86400));

        var bosses = new LinkedHashSet<EntityType>();
        for (String id : strings(yaml, "bosses.tracked")) {
            NamespacedKey key = NamespacedKey.fromString(id);
            EntityType type = key == null ? null : Registry.ENTITY_TYPE.get(key);
            if (type == null || !type.isAlive() || type == EntityType.PLAYER) {
                throw new IllegalArgumentException("bosses.tracked 含有无效的生物 ID：" + id);
            }
            bosses.add(type);
        }
        return new PaperSettings(kitEnabled, bool(yaml, "starter-kit.give-on-join"), List.copyOf(kit), cleanup,
            Set.copyOf(bosses), strings(yaml, "rules"));
    }

    private static List<ItemStack> readInventory(ConfigurationSection section) {
        List<ItemStack> items = new ArrayList<>();
        for (String id : section.getKeys(false)) {
            Material type = Material.matchMaterial(id);
            if (type == null || !type.isItem() || type.isAir() || !type.getKey().toString().equals(id)) {
                throw new IllegalArgumentException("starter-kit.items 含有无效的原版物品 ID：" + id);
            }
            int remaining = integer(section, id, 1, 2304);
            int maxStack = type.getMaxStackSize();
            while (remaining > 0) {
                int amount = Math.min(maxStack, remaining);
                items.add(ItemStack.of(type, amount));
                if (items.size() > 36) {
                    throw new IllegalArgumentException("starter-kit.items 共需超过 36 格背包");
                }
                remaining -= amount;
            }
        }
        return items;
    }

    private static boolean bool(ConfigurationSection yaml, String path) {
        if (!(yaml.get(path) instanceof Boolean value)) {
            throw new IllegalArgumentException(path + " 必须是布尔值");
        }
        return value;
    }

    private static int integer(ConfigurationSection yaml, String path, int min, int max) {
        if (!(yaml.get(path) instanceof Integer value) || value < min || value > max) {
            throw new IllegalArgumentException(path + " 必须是 " + min + " 至 " + max + " 的整数");
        }
        return value;
    }

    private static List<String> strings(ConfigurationSection yaml, String path) {
        if (!(yaml.get(path) instanceof List<?> list)
            || list.stream().anyMatch(entry -> !(entry instanceof String text) || text.isBlank())) {
            throw new IllegalArgumentException(path + " 必须是非空字符串组成的列表");
        }
        return list.stream().map(String.class::cast).toList();
    }
}
