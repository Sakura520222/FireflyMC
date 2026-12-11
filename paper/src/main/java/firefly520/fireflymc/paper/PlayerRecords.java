package firefly520.fireflymc.paper;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

final class PlayerRecords {
    private final Path file;
    private final LongSupplier nanoTime;
    private final Map<UUID, Record> players = new HashMap<>();
    private final Map<UUID, Session> sessions = new HashMap<>();
    private boolean dirty;

    record Snapshot(String name, Duration total, Duration session, Map<String, Long> bosses) {}

    private static final class Record {
        String name;
        long onlineMillis;
        final Map<String, Long> bosses = new HashMap<>();

        Record(String name) {
            this.name = name;
        }
    }

    private static final class Session {
        final long started;
        long checkpoint;

        Session(long now) {
            started = now;
            checkpoint = now;
        }
    }

    PlayerRecords(Path file, LongSupplier nanoTime) throws IOException, InvalidConfigurationException {
        this.file = file;
        this.nanoTime = nanoTime;
        if (!Files.exists(file)) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file.toFile());
        ConfigurationSection stored = yaml.getConfigurationSection("players");
        if (yaml.getInt("schema") != 1 || stored == null) {
            throw new InvalidConfigurationException("players.yml 数据格式错误或版本不受支持");
        }
        for (String id : stored.getKeys(false)) {
            ConfigurationSection node = stored.getConfigurationSection(id);
            if (node == null || !(node.get("name") instanceof String name) || name.isBlank()) {
                throw new InvalidConfigurationException("players.yml 包含无效的玩家记录：" + id);
            }
            Record record = new Record(name);
            record.onlineMillis = readCounter(node, "online-millis");
            ConfigurationSection bosses = node.getConfigurationSection("bosses");
            if (bosses == null) {
                throw new InvalidConfigurationException("players.yml 缺少首领记录节：" + id);
            }
            for (String boss : bosses.getKeys(false)) {
                record.bosses.put(boss, readCounter(bosses, boss));
            }
            players.put(UUID.fromString(id), record);
        }
    }

    private static long readCounter(ConfigurationSection node, String key) throws InvalidConfigurationException {
        Object raw = node.get(key);
        if ((raw instanceof Long || raw instanceof Integer) && ((Number) raw).longValue() >= 0) {
            return ((Number) raw).longValue();
        }
        throw new InvalidConfigurationException("players.yml 包含无效计数：" + node.getCurrentPath() + "." + key);
    }

    void join(UUID id, String name) {
        Record record = players.get(id);
        if (record == null) {
            players.put(id, new Record(name));
            dirty = true;
        } else if (!record.name.equals(name)) {
            record.name = name;
            dirty = true;
        }
        sessions.computeIfAbsent(id, ignored -> new Session(nanoTime.getAsLong()));
    }

    void quit(UUID id) {
        Session session = sessions.remove(id);
        if (session != null) {
            accumulate(id, session, nanoTime.getAsLong());
        }
    }

    void bossKilled(UUID id, String name, String boss) {
        join(id, name);
        players.get(id).bosses.merge(boss, 1L, Long::sum);
        dirty = true;
    }

    UUID find(String query) {
        try {
            UUID id = UUID.fromString(query);
            return players.containsKey(id) ? id : null;
        } catch (IllegalArgumentException ignored) {
            UUID found = null;
            for (var entry : players.entrySet()) {
                if (!entry.getValue().name.equalsIgnoreCase(query)) {
                    continue;
                }
                if (found != null) {
                    throw new IllegalArgumentException("有多条同名记录，请使用玩家 UUID");
                }
                found = entry.getKey();
            }
            return found;
        }
    }

    Snapshot snapshot(UUID id) {
        Record record = players.get(id);
        if (record == null) {
            return null;
        }
        Session session = sessions.get(id);
        long now = nanoTime.getAsLong();
        Duration total = Duration.ofMillis(record.onlineMillis);
        Duration sessionTime = Duration.ZERO;
        if (session != null) {
            total = total.plusNanos(now - session.checkpoint);
            sessionTime = Duration.ofNanos(now - session.started);
        }
        return new Snapshot(record.name, total, sessionTime, Map.copyOf(record.bosses));
    }

    int size() {
        return players.size();
    }

    void checkpoint() throws IOException {
        long now = nanoTime.getAsLong();
        sessions.forEach((id, session) -> accumulate(id, session, now));
        save();
    }

    private void accumulate(UUID id, Session session, long now) {
        long elapsed = Duration.ofNanos(now - session.checkpoint).toMillis();
        if (elapsed > 0) {
            players.get(id).onlineMillis += elapsed;
            session.checkpoint += Duration.ofMillis(elapsed).toNanos();
            dirty = true;
        }
    }

    private void save() throws IOException {
        if (!dirty) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema", 1);
        ConfigurationSection stored = yaml.createSection("players");
        players.forEach((id, record) -> {
            ConfigurationSection node = stored.createSection(id.toString());
            node.set("name", record.name);
            node.set("online-millis", record.onlineMillis);
            node.createSection("bosses", record.bosses);
        });
        Path temporary = Files.createTempFile(file.getParent(), "players-", ".tmp");
        try {
            yaml.save(temporary.toFile());
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
