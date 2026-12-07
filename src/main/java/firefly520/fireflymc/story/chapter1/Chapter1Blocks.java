package firefly520.fireflymc.story.chapter1;

import firefly520.fireflymc.FireflyMCMod;
import java.lang.invoke.MethodType;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.network.Filterable;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CopperBulbBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Runtime resolution of Supplementaries 3.8.3 redstone/functional blocks and vanilla 1.21.1
 * copper bulbs for Chapter 1, with functional vanilla fallbacks when Supplementaries is absent.
 */
public final class Chapter1Blocks {
    private static final String SUPP_NOTICE_BOARD_TILE_CLASS =
        "net.mehvahdjukaar.supplementaries.common.block.tiles.NoticeBoardBlockTile";
    private static final String SUPP_SPEAKER_TILE_CLASS =
        "net.mehvahdjukaar.supplementaries.common.block.tiles.SpeakerBlockTile";

    private static final MethodType SET_WAXED_TYPE = MethodType.methodType(void.class, boolean.class);
    private static final MethodType SET_VOLUME_TYPE = MethodType.methodType(void.class, double.class);
    private static final MethodType SET_MESSAGE_TYPE = MethodType.methodType(void.class, Component.class);

    private Chapter1Blocks() {}

    public static Block noticeBoard() {
        return resolve(Chapter1Ids.MOD_SUPP_NOTICE_BOARD, Blocks.LECTERN);
    }

    public static Block rope() {
        return resolve(Chapter1Ids.MOD_SUPP_ROPE, Blocks.LADDER);
    }

    public static Block crank() {
        return resolve(Chapter1Ids.MOD_SUPP_CRANK, Blocks.LEVER);
    }

    public static Block relayer() {
        return resolve(Chapter1Ids.MOD_SUPP_RELAYER, Blocks.REPEATER);
    }

    public static Block cogBlock() {
        return resolve(Chapter1Ids.MOD_SUPP_COG_BLOCK, Blocks.COPPER_GRATE);
    }

    public static Block redstoneIlluminator() {
        return resolve(Chapter1Ids.MOD_SUPP_REDSTONE_ILLUMINATOR, Blocks.REDSTONE_LAMP);
    }

    public static Block crystalDisplay() {
        return resolve(Chapter1Ids.MOD_SUPP_CRYSTAL_DISPLAY, Blocks.COPPER_BULB);
    }

    public static Block speakerBlock() {
        return resolve(Chapter1Ids.MOD_SUPP_SPEAKER_BLOCK, Blocks.NOTE_BLOCK);
    }

    public static Block copperBulb() {
        return Blocks.COPPER_BULB;
    }

    public static boolean isSupplementariesInstalled() {
        return BuiltInRegistries.BLOCK.containsKey(Chapter1Ids.MOD_SUPP_COG_BLOCK)
            && BuiltInRegistries.BLOCK.containsKey(Chapter1Ids.MOD_SUPP_REDSTONE_ILLUMINATOR);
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

    /** Sets crank or crystal display or cog block analog power (0..15). */
    public static void setAnalogPower(ServerLevel level, BlockPos pos, int power) {
        if (!level.isLoaded(pos)) {
            return;
        }
        int clamped = Math.clamp(power, 0, 15);
        BlockState state = level.getBlockState(pos);
        BlockState updated = state;
        Property<?> powerProp = updated.getBlock().getStateDefinition().getProperty("power");
        if (powerProp instanceof IntegerProperty intProp && intProp.getPossibleValues().contains(clamped)) {
            updated = updated.setValue(intProp, clamped);
        }
        if (updated.hasProperty(BlockStateProperties.POWERED)) {
            updated = updated.setValue(BlockStateProperties.POWERED, clamped > 0);
        }
        if (updated.hasProperty(CopperBulbBlock.LIT)) {
            updated = updated.setValue(CopperBulbBlock.LIT, clamped > 0);
        } else if (updated.hasProperty(BlockStateProperties.LIT)) {
            updated = updated.setValue(BlockStateProperties.LIT, clamped > 0);
        }
        if (updated != state) {
            level.setBlock(pos, updated, Block.UPDATE_ALL);
        }
    }

    /**
     * Updates a Supplementaries Redstone Illuminator (inverted brightness: power 0 = bright
     * voltage-loss warning, power 15 = dark/powered) or vanilla Redstone Lamp fallback.
     */
    public static void setVoltageLossIndicator(
        ServerLevel level,
        BlockPos pos,
        boolean voltageLost
    ) {
        if (!level.isLoaded(pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        BlockState updated = state;
        Property<?> powerProp = updated.getBlock().getStateDefinition().getProperty("power");
        if (powerProp instanceof IntegerProperty intProp) {
            // Supplementaries RedstoneIlluminatorBlock emits light = 15 - power.
            int targetPower = voltageLost ? 0 : 15;
            if (intProp.getPossibleValues().contains(targetPower)) {
                updated = updated.setValue(intProp, targetPower);
            }
        } else if (updated.hasProperty(BlockStateProperties.LIT)) {
            // Vanilla Redstone Lamp fallback: lit == voltageLost warning.
            updated = updated.setValue(BlockStateProperties.LIT, voltageLost);
        }
        if (updated != state) {
            level.setBlock(pos, updated, Block.UPDATE_ALL);
        }
    }

    /** Sets a vanilla Copper Bulb's persistent latch state. */
    public static void setCopperBulbLit(ServerLevel level, BlockPos pos, boolean lit) {
        if (!level.isLoaded(pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        BlockState updated = state;
        if (updated.hasProperty(CopperBulbBlock.LIT)) {
            updated = updated.setValue(CopperBulbBlock.LIT, lit);
        } else if (updated.hasProperty(BlockStateProperties.LIT)) {
            updated = updated.setValue(BlockStateProperties.LIT, lit);
        }
        if (updated != state) {
            level.setBlock(pos, updated, Block.UPDATE_ALL);
        }
    }

    /** Sets a lever or switch's powered state visually. */
    public static void setSwitchPowered(ServerLevel level, BlockPos pos, boolean powered) {
        if (!level.isLoaded(pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        BlockState updated = state;
        if (updated.hasProperty(BlockStateProperties.POWERED)) {
            updated = updated.setValue(BlockStateProperties.POWERED, powered);
        }
        if (updated != state) {
            level.setBlock(pos, updated, Block.UPDATE_ALL);
        }
    }

    /**
     * Populates a Supplementaries NoticeBoardBlockTile (if installed) or vanilla Lectern fallback
     * with a written book displaying the station's old cache summary so players can also view it
     * visually in-world.
     *
     * <p>Uses {@link ServerSafeMemberAccess} instead of {@link Class#getMethod} because
     * {@code NoticeBoardBlockTile} declares client-only {@code Material getCachedPattern()}, which
     * causes {@code Class.getMethod} to throw {@link NoClassDefFoundError} on Dedicated Server.</p>
     */
    public static void populateNoticeBoard(
        ServerLevel level,
        BlockPos pos,
        String title,
        String author,
        List<String> pages
    ) {
        if (!level.isLoaded(pos)) {
            return;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            return;
        }
        ItemStack book = createCacheWrittenBook(title, author, pages);
        populateNoticeBoardBlockEntity(level, pos, be, book);
    }

    static ItemStack createCacheWrittenBook(String title, String author, List<String> pages) {
        ItemStack book = new ItemStack(Items.WRITTEN_BOOK);
        List<Filterable<Component>> bookPages = pages.stream()
            .map(text -> Filterable.passThrough((Component) Component.literal(text)))
            .toList();
        book.set(
            DataComponents.WRITTEN_BOOK_CONTENT,
            new WrittenBookContent(Filterable.passThrough(title), author, 0, bookPages, true)
        );
        return book;
    }

    static void populateNoticeBoardBlockEntity(
        ServerLevel level,
        BlockPos pos,
        BlockEntity be,
        ItemStack book
    ) {
        boolean populated = false;
        if (be instanceof Container container && container.getContainerSize() > 0) {
            container.setItem(0, book);
            populated = true;
        } else if (be instanceof LecternBlockEntity lectern) {
            lectern.setBook(book);
            BlockState state = level.getBlockState(pos);
            if (state.hasProperty(LecternBlock.HAS_BOOK) && !state.getValue(LecternBlock.HAS_BOOK)) {
                level.setBlock(pos, state.setValue(LecternBlock.HAS_BOOK, true), Block.UPDATE_ALL);
            }
            populated = true;
        }
        if (SUPP_NOTICE_BOARD_TILE_CLASS.equals(be.getClass().getName())) {
            boolean waxed = ServerSafeMemberAccess.invokeVoid(be, "setWaxed", SET_WAXED_TYPE, true);
            if (!waxed) {
                FireflyMCMod.LOGGER.debug(
                    "[Chapter1] NoticeBoardBlockTile.setWaxed(boolean) not found; skipping wax flag");
            }
        }
        if (populated) {
            be.setChanged();
        }
    }

    /**
     * Triggers local anonymous equipment status feedback from the station's Supplementaries
     * SpeakerBlock (if installed) plus a gentle equipment chime. Never substitutes for formal receipt.
     */
    public static void emitAnonymousSpeakerPulse(
        ServerLevel level,
        BlockPos pos,
        Component statusText
    ) {
        if (!level.isLoaded(pos)) {
            return;
        }
        level.playSound(
            null,
            pos,
            SoundEvents.NOTE_BLOCK_CHIME.value(),
            SoundSource.BLOCKS,
            0.55F,
            0.9F
        );
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || !SUPP_SPEAKER_TILE_CLASS.equals(be.getClass().getName())) {
            return;
        }
        boolean volumeUpdated = ServerSafeMemberAccess.invokeVoid(be, "setVolume", SET_VOLUME_TYPE, 12.0D);
        boolean messageUpdated = ServerSafeMemberAccess.invokeVoid(be, "setMessage", SET_MESSAGE_TYPE, statusText);
        if (volumeUpdated || messageUpdated) {
            be.setChanged();
        } else {
            FireflyMCMod.LOGGER.debug("[Chapter1] SpeakerBlockTile server-safe update methods unavailable");
        }
    }

    private static Block resolve(ResourceLocation modId, Block fallback) {
        return BuiltInRegistries.BLOCK.getOptional(modId).orElse(fallback);
    }
}
