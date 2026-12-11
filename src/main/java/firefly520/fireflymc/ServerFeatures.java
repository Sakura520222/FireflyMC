package firefly520.fireflymc;

import firefly520.fireflymc.kit.StarterKitManager;
import firefly520.fireflymc.network.JoinPayloads;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

final class ServerFeatures {
    private static final long VERIFY_WINDOW = TimeUnit.SECONDS.toNanos(5);
    private static final long PROTECTION_WINDOW = TimeUnit.SECONDS.toNanos(60);
    private final ServerConfig config;
    private final StarterKitManager starterKit;
    private final Map<ServerGamePacketListenerImpl, Join> joins = new IdentityHashMap<>();
    private final ItemCleanupManager cleanup;

    ServerFeatures(ServerConfig config, StarterKitManager starterKit) {
        this.config = config;
        this.starterKit = starterKit;
        this.cleanup = config.enableItemCleanup() ? new ItemCleanupManager(config, System.nanoTime()) : null;
    }

    void join(ServerGamePacketListenerImpl connection) {
        ServerPlayer player = connection.getPlayer();
        if (!ServerPlayNetworking.canSend(player, JoinPayloads.Handshake.TYPE)
                || !ServerPlayNetworking.canSend(player, JoinPayloads.ShowRules.TYPE)) {
            connection.disconnect(Component.translatableWithFallback("fireflymc.rules.mod_required",
                    "Install FireflyMC Fabric %s to join this server.", FireflyMCMod.version()));
            return;
        }
        joins.put(connection, new Join(System.nanoTime()));
        ServerPlayNetworking.send(player, new JoinPayloads.Handshake());
    }

    void leave(ServerGamePacketListenerImpl connection) {
        joins.remove(connection);
    }

    void verify(ServerPlayer player, String version) {
        Join join = joins.get(player.connection);
        if (join == null || join.phase != Phase.VERIFYING) {
            return;
        }
        if (!FireflyMCMod.version().equals(version)) {
            joins.remove(player.connection);
            player.connection.disconnect(Component.translatable("fireflymc.rules.version_mismatch", FireflyMCMod.version()));
            return;
        }

        if (config.requireRulesConfirmation()) {
            join.phase = Phase.AWAITING_RULES;
            showRules(player);
        } else {
            completeJoin(player, join);
        }
    }

    boolean showRules(ServerPlayer player) {
        Join join = joins.get(player.connection);
        if (join == null || join.phase == Phase.VERIFYING) {
            return false;
        }
        ServerPlayNetworking.send(player, new JoinPayloads.ShowRules(
                join.phase == Phase.AWAITING_RULES, config.rulesText()));
        return true;
    }

    void confirm(ServerPlayer player) {
        Join join = joins.get(player.connection);
        if (join != null && join.phase == Phase.AWAITING_RULES) {
            completeJoin(player, join);
        }
    }

    private void completeJoin(ServerPlayer player, Join join) {
        join.phase = Phase.COMPLETE;
        if (starterKit != null) {
            starterKit.giveStarterKit(player);
        }
    }

    boolean protects(ServerPlayer player) {
        Join join = joins.get(player.connection);
        return config.requireRulesConfirmation() && join != null && join.phase != Phase.COMPLETE
                && System.nanoTime() - join.startedAt < PROTECTION_WINDOW;
    }

    boolean cleanupEnabled() {
        return cleanup != null;
    }

    void tick(MinecraftServer server) {
        long now = System.nanoTime();
        var iterator = joins.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Join join = entry.getValue();
            if (join.phase == Phase.VERIFYING && now - join.startedAt >= VERIFY_WINDOW) {
                var connection = entry.getKey();
                iterator.remove();
                connection.disconnect(Component.translatable("fireflymc.rules.verify_timeout"));
                // The disconnect callback can change the map before the next tick.
                break;
            }
        }
        if (cleanup != null) {
            cleanup.tick(server, now);
        }
    }

    private enum Phase { VERIFYING, AWAITING_RULES, COMPLETE }

    private static final class Join {
        private final long startedAt;
        private Phase phase = Phase.VERIFYING;

        private Join(long startedAt) {
            this.startedAt = startedAt;
        }
    }
}
