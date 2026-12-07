package firefly520.fireflymc.story;

import firefly520.fireflymc.story.chapter1.Chapter1WorldSites;
import firefly520.fireflymc.story.prologue.PrologueWorldSites;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.piston.PistonStructureResolver;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityMobGriefingEvent;
import net.neoforged.neoforge.event.entity.living.LivingDestroyBlockEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.level.PistonEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

/**
 * Protects bound Prologue and Chapter 1 interactive fixtures and site structures from survival
 * player breaking, explosions, pistons, and mob griefing (Endermen, Withers, Ravagers), while
 * allowing Creative-mode and Level-4 Operator players to edit/debug freely and leaving all
 * non-story player builds completely untouched.
 */
public final class StoryStructureProtection {
    public static final long WARN_COOLDOWN_TICKS = 20L * 5L; // 5 seconds per player + block
    private static final int MOB_GRIEF_PROTECTION_RADIUS = 6;

    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    private static final StoryStructureProtection INSTANCE = new StoryStructureProtection();

    private final Map<UUID, Map<Long, Long>> lastWarnTickByPlayer = new HashMap<>();

    private StoryStructureProtection() {}

    public static StoryStructureProtection instance() {
        return INSTANCE;
    }

    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, INSTANCE::onBreakBlock);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, INSTANCE::onExplosionDetonate);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, INSTANCE::onPistonPre);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, INSTANCE::onMobGriefing);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, INSTANCE::onLivingDestroyBlock);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onPlayerLoggedOut);
        NeoForge.EVENT_BUS.addListener(INSTANCE::onServerStopping);
    }

    /** Returns true if {@code pos} in the Overworld is a protected Prologue or Chapter 1 site block. */
    public static boolean isProtectedBlock(MinecraftServer server, BlockPos pos) {
        if (server == null || pos == null) {
            return false;
        }
        PrologueWorldSites prologue = PrologueWorldSites.get(server);
        if (prologue.isProtectedBlock(pos)) {
            return true;
        }
        Chapter1WorldSites chapter1 = Chapter1WorldSites.get(server);
        return chapter1.isProtectedBlock(pos);
    }

    /** Returns true if any protected story block lies within {@code radius} of {@code center}. */
    public static boolean hasProtectedBlockNear(MinecraftServer server, BlockPos center, int radius) {
        if (server == null || center == null) {
            return false;
        }
        PrologueWorldSites prologue = PrologueWorldSites.get(server);
        if (prologue.hasProtectedBlockNear(center, radius)) {
            return true;
        }
        Chapter1WorldSites chapter1 = Chapter1WorldSites.get(server);
        return chapter1.hasProtectedBlockNear(center, radius);
    }

    /** Pure bypass check: Creative players and Level-4 Operators may modify story structures. */
    public static boolean canBypassProtection(ServerPlayer player) {
        return player != null && (player.isCreative() || player.hasPermissions(4));
    }

    private void onBreakBlock(BlockEvent.BreakEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (!level.dimension().equals(Level.OVERWORLD)) {
            return;
        }
        if (!(event.getPlayer() instanceof ServerPlayer player)) {
            return;
        }
        if (canBypassProtection(player)) {
            return;
        }
        BlockPos pos = event.getPos();
        if (!isProtectedBlock(level.getServer(), pos)) {
            return;
        }
        event.setCanceled(true);
        sendThrottledWarning(player, pos);
    }

    private void onExplosionDetonate(ExplosionEvent.Detonate event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (!level.dimension().equals(Level.OVERWORLD)) {
            return;
        }
        MinecraftServer server = level.getServer();
        event.getAffectedBlocks().removeIf(pos -> isProtectedBlock(server, pos));
    }

    private void onPistonPre(PistonEvent.Pre event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (!level.dimension().equals(Level.OVERWORLD)) {
            return;
        }
        MinecraftServer server = level.getServer();
        Direction facing = event.getDirection();
        BlockPos facePos = event.getFaceOffsetPos();
        if (isProtectedBlock(server, facePos)) {
            event.setCanceled(true);
            return;
        }
        if (event.getPistonMoveType() == PistonEvent.PistonMoveType.RETRACT) {
            BlockPos pulledPos = event.getPos().relative(facing, 2);
            if (isProtectedBlock(server, pulledPos)) {
                event.setCanceled(true);
                return;
            }
        }
        PistonStructureResolver resolver = event.getStructureHelper();
        if (resolver != null && resolver.resolve()) {
            Direction moveDir = event.getPistonMoveType() == PistonEvent.PistonMoveType.EXTEND
                ? facing
                : facing.getOpposite();
            for (BlockPos pushed : resolver.getToPush()) {
                if (isProtectedBlock(server, pushed)
                    || isProtectedBlock(server, pushed.relative(moveDir))) {
                    event.setCanceled(true);
                    return;
                }
            }
            for (BlockPos destroyed : resolver.getToDestroy()) {
                if (isProtectedBlock(server, destroyed)) {
                    event.setCanceled(true);
                    return;
                }
            }
        }
    }

    private void onMobGriefing(EntityMobGriefingEvent event) {
        Entity entity = event.getEntity();
        if (entity == null || !(entity.level() instanceof ServerLevel level)) {
            return;
        }
        if (!level.dimension().equals(Level.OVERWORLD)) {
            return;
        }
        if (hasProtectedBlockNear(level.getServer(), entity.blockPosition(), MOB_GRIEF_PROTECTION_RADIUS)) {
            event.setCanGrief(false);
        }
    }

    private void onLivingDestroyBlock(LivingDestroyBlockEvent event) {
        if (!(event.getEntity().level() instanceof ServerLevel level)) {
            return;
        }
        if (!level.dimension().equals(Level.OVERWORLD)) {
            return;
        }
        if (isProtectedBlock(level.getServer(), event.getPos())) {
            event.setCanceled(true);
        }
    }

    private void sendThrottledWarning(ServerPlayer player, BlockPos pos) {
        long now = player.server.getTickCount();
        long key = pos.asLong();
        Map<Long, Long> perBlock = lastWarnTickByPlayer.computeIfAbsent(
            player.getUUID(), ignored -> new HashMap<>());
        Long lastTick = perBlock.get(key);
        if (lastTick != null && now - lastTick < WARN_COOLDOWN_TICKS) {
            return;
        }
        perBlock.put(key, now);
        player.sendSystemMessage(Component.translatable("story.fireflymc.protection.cannot_break")
            .withStyle(ChatFormatting.YELLOW));
    }

    private void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            lastWarnTickByPlayer.remove(player.getUUID());
        }
    }

    private void onServerStopping(ServerStoppingEvent event) {
        lastWarnTickByPlayer.clear();
    }

    public void clearCooldowns() {
        lastWarnTickByPlayer.clear();
    }
}
