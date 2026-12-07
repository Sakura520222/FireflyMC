package firefly520.fireflymc.story.prologue;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CopperBulbBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Resolves modpack Supplementaries contraption blocks at runtime when installed, falling back to
 * functionally equivalent vanilla blocks in vanilla dev/GameTest environments without adding
 * compile-time mod dependencies.
 */
public final class PrologueBlocks {
    private PrologueBlocks() {}

    public static Block noticeBoard() {
        return resolve(PrologueIds.MOD_SUPP_NOTICE_BOARD, Blocks.LECTERN);
    }

    public static Block crank() {
        return resolve(PrologueIds.MOD_SUPP_CRANK, Blocks.LEVER);
    }

    public static Block pulley() {
        return resolve(PrologueIds.MOD_SUPP_PULLEY, Blocks.GRINDSTONE);
    }

    public static Block rope() {
        return resolve(PrologueIds.MOD_SUPP_ROPE, Blocks.CHAIN);
    }

    public static Block relayer() {
        return resolve(PrologueIds.MOD_SUPP_RELAYER, Blocks.REPEATER);
    }

    public static Block crystalDisplay() {
        return resolve(PrologueIds.MOD_SUPP_CRYSTAL_DISPLAY, Blocks.COPPER_BULB);
    }

    public static boolean isSupplementariesInstalled() {
        return BuiltInRegistries.BLOCK.containsKey(PrologueIds.MOD_SUPP_NOTICE_BOARD);
    }

    public static boolean isWool(BlockState state) {
        return state != null && state.is(BlockTags.WOOL);
    }

    public static BlockState withHorizontalFacing(Block block, Direction facing) {
        BlockState state = block.defaultBlockState();
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return state.setValue(BlockStateProperties.HORIZONTAL_FACING, facing);
        }
        if (state.hasProperty(BlockStateProperties.FACING)) {
            return state.setValue(BlockStateProperties.FACING, facing);
        }
        return state;
    }

    /** Updates a copper bulb, crystal display, lever, or relayer block to show visual feedback. */
    public static void setIndicatorState(
        ServerLevel level,
        BlockPos pos,
        boolean lit,
        int displayPower
    ) {
        if (!level.isLoaded(pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        BlockState updated = state;
        if (updated.hasProperty(CopperBulbBlock.LIT)) {
            updated = updated.setValue(CopperBulbBlock.LIT, lit);
        }
        if (updated.hasProperty(BlockStateProperties.LIT)) {
            updated = updated.setValue(BlockStateProperties.LIT, lit);
        }
        if (updated.hasProperty(BlockStateProperties.POWERED)) {
            updated = updated.setValue(BlockStateProperties.POWERED, lit);
        }
        Property<?> powerProp = updated.getBlock().getStateDefinition().getProperty("power");
        if (powerProp instanceof IntegerProperty intProp) {
            int clamped = Math.clamp(displayPower, 0, 15);
            if (intProp.getPossibleValues().contains(clamped)) {
                updated = updated.setValue(intProp, clamped);
            }
        }
        if (updated != state) {
            level.setBlock(pos, updated, Block.UPDATE_ALL);
        }
    }

    private static Block resolve(ResourceLocation modId, Block fallback) {
        return BuiltInRegistries.BLOCK.getOptional(modId).orElse(fallback);
    }
}
