package firefly520.fireflymc.client.serverlist;

import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OfficialServerDataCacheTest {
    @BeforeAll static void detectVersion() {
        SharedConstants.tryDetectVersion();
    }

    @Test void freshListRepingsSuccessfulUnreachableAndInterruptedEntriesWithoutBackendChanges() {
        for (ServerData.State state : ServerData.State.values()) {
            OfficialServerDataCache cache = new OfficialServerDataCache();
            Object oldList = new Object();
            ServerData old = new ServerData("FireflyMC-1服", "example.invalid", ServerData.Type.OTHER);
            old.setState(state);
            old.ping = 999;
            old.motd = Component.literal("stale");
            old.status = Component.literal("0/20");
            old.playerList = java.util.List.of(Component.literal("stale player"));
            old.setResourcePackStatus(ServerData.ServerPackStatus.ENABLED);
            byte[] icon = {1, 2, 3};
            old.setIconBytes(icon);
            cache.forList(oldList).put("example.invalid:25565", old);

            ServerData fresh = cache.forList(new Object()).get("example.invalid:25565");
            assertNotSame(old, fresh, "new list must not inherit an old ping object: " + state);
            assertEquals(ServerData.State.INITIAL, fresh.state(), "vanilla render schedules ping only for INITIAL");
            assertNull(fresh.status);
            assertNull(fresh.motd);
            assertEquals(0, fresh.ping);
            assertTrue(fresh.playerList.isEmpty());
            assertEquals(old.name, fresh.name);
            assertEquals(old.ip, fresh.ip);
            assertArrayEquals(icon, fresh.getIconBytes());
            assertEquals(ServerData.ServerPackStatus.ENABLED, fresh.getResourcePackStatus());

            // removeAll does not prevent every old async callback; object replacement isolates them.
            old.setState(ServerData.State.UNREACHABLE);
            old.status = Component.literal("late result");
            assertEquals(ServerData.State.INITIAL, fresh.state());
            assertNull(fresh.status);
        }
    }

    @Test void lanOrBackendRebuildInSameListKeepsInFlightPingAndPreferences() {
        OfficialServerDataCache cache = new OfficialServerDataCache();
        Object list = new Object();
        Map<String, ServerData> entries = cache.forList(list);
        ServerData data = new ServerData("FireflyMC-2服", "other.invalid", ServerData.Type.OTHER);
        data.setState(ServerData.State.PINGING);
        entries.put(data.ip, data);
        assertSame(data, cache.forList(list).get(data.ip));
        data.setState(ServerData.State.SUCCESSFUL);
        assertSame(data, cache.forList(list).get(data.ip));
        assertEquals(ServerData.State.SUCCESSFUL, cache.forList(list).get(data.ip).state());
    }
}
