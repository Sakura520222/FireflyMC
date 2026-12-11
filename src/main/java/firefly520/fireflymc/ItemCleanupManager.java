package firefly520.fireflymc;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

final class ItemCleanupManager {
    private final ServerConfig config;
    private final long interval;
    private final boolean warn;
    private final boolean countdown;
    private long deadline;
    private long lastCountdown;
    private boolean warned;

    ItemCleanupManager(ServerConfig config, long now) {
        this.config = config;
        interval = Duration.ofMinutes(config.itemCleanupIntervalMinutes()).toNanos();
        warn = config.itemCleanupWarningSeconds() > 0
                && TimeUnit.SECONDS.toNanos(config.itemCleanupWarningSeconds()) < interval;
        countdown = warn && config.itemCleanupCountdownSeconds() > 0
                && config.itemCleanupCountdownSeconds() <= config.itemCleanupWarningSeconds();
        reset(now);
    }

    void tick(MinecraftServer server, long now) {
        long left = deadline - now;
        if (left <= 0) {
            removeItems(server);
            reset(now);
            return;
        }
        long seconds = TimeUnit.NANOSECONDS.toSeconds(left - 1) + 1;
        if (warn && !warned && seconds <= config.itemCleanupWarningSeconds()) {
            warned = true;
            Component message = Component.translatable("fireflymc.cleanup.warning", seconds).withStyle(ChatFormatting.RED);
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                player.sendSystemMessage(message);
            }
        }
        if (countdown && seconds <= config.itemCleanupCountdownSeconds() && seconds != lastCountdown) {
            lastCountdown = seconds;
            Component message = Component.translatable("fireflymc.cleanup.countdown", seconds).withStyle(ChatFormatting.RED);
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                player.sendSystemMessage(message, true);
            }
        }
    }

    static int removeItems(MinecraftServer server) {
        int count = 0;
        for (var level : server.getAllLevels()) {
            for (ItemEntity item : level.getEntities(EntityTypes.ITEM, entity -> true)) {
                item.discard();
                count++;
            }
        }
        if (count > 0) {
            Component message = Component.translatable("fireflymc.cleanup.removed", count).withStyle(ChatFormatting.GRAY);
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                player.sendSystemMessage(message);
            }
            FireflyMCMod.LOGGER.info("Removed {} dropped item entities", count);
        }
        return count;
    }

    private void reset(long now) {
        deadline = now + interval;
        warned = false;
        lastCountdown = 0;
    }
}
