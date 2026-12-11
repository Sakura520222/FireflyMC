package firefly520.fireflymc.paper;

import org.bukkit.configuration.InvalidConfigurationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class PlayerRecordsTest {
    @TempDir
    Path directory;

    @Test
    void checkpointsPreserveSessionTimeAndReloadNameAndBossTotals() throws Exception {
        Path file = directory.resolve("players.yml");
        AtomicLong now = new AtomicLong();
        UUID player = UUID.randomUUID();
        var records = new PlayerRecords(file, now::get);
        records.join(player, "OldName");
        now.addAndGet(Duration.ofSeconds(30).toNanos());
        records.checkpoint();
        now.addAndGet(Duration.ofSeconds(12).toNanos());
        records.bossKilled(player, "NewName", "minecraft:wither");
        assertEquals(Duration.ofSeconds(42), records.snapshot(player).session());
        assertEquals(Duration.ofSeconds(42), records.snapshot(player).total());
        records.quit(player);
        records.checkpoint();

        var opened = new PlayerRecords(file, now::get);
        assertEquals(player, opened.find("newname"));
        assertNull(opened.find("OldName"));
        assertEquals(Duration.ZERO, opened.snapshot(player).session());
        assertEquals(Duration.ofSeconds(42), opened.snapshot(player).total());
        assertEquals(Map.of("minecraft:wither", 1L), opened.snapshot(player).bosses());
        opened.join(player, "NewName");
        now.addAndGet(Duration.ofSeconds(18).toNanos());
        opened.checkpoint();
        assertEquals(Duration.ofSeconds(60), opened.snapshot(player).total());
    }

    @Test
    void rejectsInvalidRecordFile() throws Exception {
        Path file = directory.resolve("players.yml");
        Files.writeString(file, "schema: 1\nplayers: false\n");
        assertThrows(InvalidConfigurationException.class, () -> new PlayerRecords(file, System::nanoTime));
    }
}
