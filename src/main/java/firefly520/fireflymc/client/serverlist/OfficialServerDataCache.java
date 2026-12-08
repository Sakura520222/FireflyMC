package firefly520.fireflymc.client.serverlist;

import net.minecraft.client.multiplayer.ServerData;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;

/** Ping results belong to a list widget, just like vanilla's freshly loaded servers.dat entries. */
final class OfficialServerDataCache {
    private WeakReference<Object> owner = new WeakReference<>(null);
    private final Map<String, ServerData> entries = new HashMap<>();

    Map<String, ServerData> forList(Object list) {
        if (owner.get() != list) {
            entries.replaceAll((key, previous) -> {
                ServerData fresh = new ServerData(previous.name, previous.ip, previous.type());
                // copyFrom copies only name/address/icon/pack preference/type, never ping state.
                // A fresh object also isolates late ping callbacks from the previous screen.
                fresh.copyFrom(previous);
                return fresh;
            });
            owner = new WeakReference<>(list);
        }
        return entries;
    }

    Map<String, ServerData> entries() {
        return entries;
    }
}
