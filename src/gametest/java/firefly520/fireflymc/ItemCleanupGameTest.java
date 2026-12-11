package firefly520.fireflymc;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Items;

import java.time.Duration;

public final class ItemCleanupGameTest {
    @GameTest
    public void scheduledCleanupRemovesDropsAtTheDeadline(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var config = ServerConfig.parse("""
                {
                  "itemCleanupIntervalMinutes": 1,
                  "itemCleanupWarningSeconds": 5,
                  "itemCleanupCountdownSeconds": 3
                }
                """);
        var cleanup = new ItemCleanupManager(config, 0);
        var item = helper.spawnItem(Items.COBBLESTONE, new BlockPos(2, 2, 2));
        long deadline = Duration.ofMinutes(1).toNanos();
        cleanup.tick(server, deadline - 1);
        helper.assertFalse(item.isRemoved(), "Item must survive the warning and countdown");

        cleanup.tick(server, deadline);
        helper.assertTrue(item.isRemoved(), "The elapsed cleanup cycle must remove the drop");

        var nextItem = helper.spawnItem(Items.COBBLESTONE, new BlockPos(2, 2, 2));
        cleanup.tick(server, deadline + 1);
        helper.assertFalse(nextItem.isRemoved(), "The next cycle must wait for its own deadline");
        helper.succeed();
        FireflyMCMod.LOGGER.info("GameTest: headless server-side cleanup obeys the configured deadline");
    }
}
