package firefly520.fireflymc.story.prologue;

import com.mojang.datafixers.util.Pair;
import firefly520.fireflymc.story.chapter1.Chapter1Blocks;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.jetbrains.annotations.Nullable;

/**
 * Resolves natural modpack structures (Explorify Campsite/Guide Post, YUNG's Better Mineshafts)
 * first, and builds complete, playable original fallback sites whenever structure generation is
 * disabled, no reachable candidate exists, or the natural area is already occupied by players.
 */
public final class PrologueSiteBuilder {
    private static final int STRUCTURE_SEARCH_CHUNK_RADIUS = 16;

    private PrologueSiteBuilder() {}

    /** Ensures all five Prologue sites exist and are bound in {@link PrologueWorldSites}. */
    public static PrologueWorldSites ensureSitesBuilt(ServerLevel level, BlockPos anchorPos) {
        PrologueWorldSites sites = PrologueWorldSites.get(level.getServer());
        if (sites.isInitialized()) {
            return sites;
        }

        boolean structuresEnabled =
            level.getServer().getWorldData().worldGenOptions().generateStructures();

        // Stage 1: Prefer natural Explorify campsite / guide post if reachable & unoccupied.
        Optional<BlockPos> naturalCamp = structuresEnabled
            ? findUnoccupiedStructure(level, anchorPos, List.of(
                PrologueIds.MOD_EXPLORIFY_CAMPSITE,
                PrologueIds.MOD_EXPLORIFY_GUIDE_COLD,
                PrologueIds.MOD_EXPLORIFY_GUIDE_WARM
            ))
            : Optional.empty();
        boolean usedNaturalCamp = naturalCamp.isPresent();
        BlockPos campOrigin = naturalCamp.orElseGet(() -> findClearSurfaceOrigin(level, anchorPos, 28, 0));

        // Stage 2: Prefer reachable YUNG's Better Mineshafts / vanilla mineshaft segment.
        Optional<BlockPos> naturalMine = structuresEnabled
            ? findUnoccupiedStructureTag(level, campOrigin, List.of(
                PrologueIds.MOD_YUNG_MINESHAFTS_TAG,
                PrologueIds.VANILLA_MINESHAFT_TAG
            ))
            : Optional.empty();
        boolean usedNaturalMine = naturalMine.isPresent();

        int undergroundY = Math.max(level.getMinBuildHeight() + 16, Math.min(campOrigin.getY() - 14, 42));
        BlockPos mineOrigin = usedNaturalMine
            ? new BlockPos(naturalMine.get().getX(), undergroundY, naturalMine.get().getZ())
            : new BlockPos(campOrigin.getX(), undergroundY, campOrigin.getZ());
        BlockPos galleryOrigin = mineOrigin.offset(24, 0, 0);
        BlockPos stage4Origin = galleryOrigin.offset(24, 0, 0);
        BlockPos radioOrigin = campOrigin.offset(0, 0, 18);

        buildStage1Camp(level, campOrigin, sites);
        buildStage2Mineshaft(level, mineOrigin, sites);
        buildStage3Gallery(level, galleryOrigin, sites);
        buildStage4SluiceAndDeck(level, stage4Origin, sites);
        ensureArenaSlotBuilt(level, sites, 0);
        buildStage5Radio(level, radioOrigin, sites);

        sites.markInitialized(
            usedNaturalCamp,
            usedNaturalMine,
            campOrigin,
            mineOrigin,
            galleryOrigin,
            stage4Origin,
            radioOrigin
        );
        return sites;
    }

    /** Allocates or retrieves a reusable controlled Stage 4 Gatehouse arena slot. */
    public static BlockPos ensureArenaSlotBuilt(
        ServerLevel level,
        PrologueWorldSites sites,
        int slotIndex
    ) {
        Optional<BlockPos> existing = sites.arenaSlot(slotIndex);
        if (existing.isPresent()) {
            return existing.get();
        }
        BlockPos base = sites.stage4Origin()
            .orElseGet(() -> new BlockPos(0, Math.max(level.getMinBuildHeight() + 20, 36), 0));
        // Space slots 28 blocks apart along +Z so concurrent encounters never overlap.
        BlockPos slotOrigin = base.offset(0, 0, 26 + slotIndex * 28);
        buildGatehouseArenaSlot(level, slotOrigin);
        sites.registerArenaSlot(slotIndex, slotOrigin);
        return slotOrigin;
    }

    /** Updates physical water and iron-bar gate blocks in Stage 4B Sluice Gate. */
    public static void updateSluiceWaterAndLock(
        ServerLevel level,
        PrologueWorldSites sites,
        boolean backflowIsolated,
        boolean lowerLockOpen,
        boolean bypassRestored
    ) {
        sites.stage4Origin().ifPresent(origin -> {
            BlockPos waterPos = origin.offset(6, 5, 3);
            BlockPos lockPos1 = origin.offset(6, 1, 5);
            BlockPos lockPos2 = origin.offset(6, 2, 5);
            BlockPos exitPos1 = origin.offset(11, 1, 5);
            BlockPos exitPos2 = origin.offset(11, 2, 5);

            if (level.isLoaded(waterPos)) {
                level.setBlock(waterPos,
                    backflowIsolated ? Blocks.AIR.defaultBlockState() : Blocks.WATER.defaultBlockState(),
                    Block.UPDATE_ALL);
            }
            if (level.isLoaded(lockPos1)) {
                BlockState gate = lowerLockOpen
                    ? Blocks.AIR.defaultBlockState()
                    : Blocks.IRON_BARS.defaultBlockState();
                level.setBlock(lockPos1, gate, Block.UPDATE_ALL);
                level.setBlock(lockPos2, gate, Block.UPDATE_ALL);
            }
            if (level.isLoaded(exitPos1)) {
                BlockState exit = bypassRestored
                    ? Blocks.AIR.defaultBlockState()
                    : Blocks.IRON_BARS.defaultBlockState();
                level.setBlock(exitPos1, exit, Block.UPDATE_ALL);
                level.setBlock(exitPos2, exit, Block.UPDATE_ALL);
            }
            sites.posOf(PrologueFixtureRole.S4_SLUICE_WATER_GAUGE).ifPresent(pos ->
                PrologueBlocks.setIndicatorState(level, pos, backflowIsolated && lowerLockOpen,
                    backflowIsolated ? 2 : 12));
        });
    }

    /** Toggles Hard-mode cover baffles inside a controlled Gatehouse arena slot. */
    public static void setArenaCoverBaffles(ServerLevel level, BlockPos slotOrigin, boolean raised) {
        BlockState block = raised
            ? Blocks.DEEPSLATE_BRICK_WALL.defaultBlockState()
            : Blocks.AIR.defaultBlockState();
        int[][] offsets = {{4, 4}, {12, 4}, {4, 12}, {12, 12}};
        for (int[] offset : offsets) {
            BlockPos base = slotOrigin.offset(offset[0], 1, offset[1]);
            if (level.isLoaded(base)) {
                level.setBlock(base, block, Block.UPDATE_ALL);
                level.setBlock(base.above(), block, Block.UPDATE_ALL);
            }
        }
    }

    public static boolean isWoolGapSealed(ServerLevel level, PrologueWorldSites sites) {
        Optional<BlockPos> gap1 = sites.posOf(PrologueFixtureRole.S3_WOOL_GAP_1);
        Optional<BlockPos> gap2 = sites.posOf(PrologueFixtureRole.S3_WOOL_GAP_2);
        if (gap1.isEmpty() || gap2.isEmpty()) {
            return false;
        }
        return PrologueBlocks.isWool(level.getBlockState(gap1.get()))
            && PrologueBlocks.isWool(level.getBlockState(gap2.get()));
    }

    // ---- Stage 1: Windbreak Camp ----

    private static void buildStage1Camp(
        ServerLevel level,
        BlockPos origin,
        PrologueWorldSites sites
    ) {
        // Clear & level compact Windbreak Camp platform (15x6x13)
        fillBox(level, origin.offset(-1, 0, -1), origin.offset(13, 0, 11), Blocks.COBBLESTONE.defaultBlockState());
        fillBox(level, origin.offset(-1, 1, -1), origin.offset(13, 5, 11), Blocks.AIR.defaultBlockState());

        // Notice board with camp map
        BlockPos campBoard = origin.offset(2, 1, 2);
        placeFixture(level, sites, PrologueFixtureRole.S1_CAMP_BOARD, campBoard,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.SOUTH));
        Chapter1Blocks.populateNoticeBoard(
            level, campBoard, "Camp Map", "Surveyor",
            List.of("Maintenance line runs past the stone pier and downhill.\n\nOld west rail spur is broken. Do not trust the fallen signpost.")
        );
        level.setBlock(origin.offset(2, 1, 1), Blocks.CAMPFIRE.defaultBlockState(), Block.UPDATE_ALL);

        // Inverted guide post + short dead-end broken-rail loop (west)
        BlockPos signPos = origin.offset(0, 1, 5);
        level.setBlock(origin.offset(0, 1, 6), Blocks.RAIL.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(origin.offset(0, 1, 7), Blocks.CRACKED_STONE_BRICKS.defaultBlockState(), Block.UPDATE_ALL);
        placeFixture(level, sites, PrologueFixtureRole.S1_INVERTED_SIGN, signPos,
            Blocks.OAK_SIGN.defaultBlockState());
        populateSign(level, signPos, "<- SHAFT (OLD)", "RAIL BROKEN", "Check pier &", "slope east");

        // Stone bridge pier landmark (north-east)
        fillBox(level, origin.offset(8, 1, 1), origin.offset(9, 3, 2), Blocks.MOSSY_STONE_BRICKS.defaultBlockState());
        BlockPos pierPos = origin.offset(8, 1, 3);
        placeFixture(level, sites, PrologueFixtureRole.S1_PIER_LANDMARK, pierPos,
            Blocks.CHISELED_STONE_BRICKS.defaultBlockState());

        // Terrain slope drainage channel landmark (south-east)
        level.setBlock(origin.offset(10, 0, 6), Blocks.STONE_BRICK_STAIRS.defaultBlockState(), Block.UPDATE_ALL);
        BlockPos slopePos = origin.offset(10, 1, 6);
        placeFixture(level, sites, PrologueFixtureRole.S1_SLOPE_LANDMARK, slopePos,
            Blocks.POLISHED_ANDESITE.defaultBlockState());

        // Misleading fork stake (Hard cross-check)
        BlockPos forkPos = origin.offset(5, 1, 9);
        placeFixture(level, sites, PrologueFixtureRole.S1_FORK_STAKE, forkPos,
            Blocks.OAK_FENCE.defaultBlockState());

        // Maintenance shaft entrance terminal
        BlockPos entryPos = origin.offset(11, 1, 3);
        placeFixture(level, sites, PrologueFixtureRole.S1_SHAFT_ENTRY, entryPos,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.WEST));
        level.setBlock(origin.offset(12, 2, 3), Blocks.LANTERN.defaultBlockState(), Block.UPDATE_ALL);
    }

    // ---- Stage 2: Forked Mineshaft & Echo Vault ----

    private static void buildStage2Mineshaft(
        ServerLevel level,
        BlockPos origin,
        PrologueWorldSites sites
    ) {
        // Enclosed underground chamber (15x6x13)
        buildHollowRoom(level, origin, 15, 6, 13, Blocks.DEEPSLATE_BRICKS.defaultBlockState());

        // Workbench room with route & brake schematic
        BlockPos benchBoard = origin.offset(2, 1, 2);
        placeFixture(level, sites, PrologueFixtureRole.S2_WORKBENCH_BOARD, benchBoard,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.SOUTH));
        Chapter1Blocks.populateNoticeBoard(
            level, benchBoard, "Mine Brake Log", "Mine Crew",
            List.of("1. Check rail brake marks.\n2. Tension return rope at center pulley.\n3. Open Echo Vault under the soul lantern.")
        );
        level.setBlock(origin.offset(3, 1, 2), Blocks.CRAFTING_TABLE.defaultBlockState(), Block.UPDATE_ALL);

        // East & West minecart spurs with brake stations
        for (int x = 4; x <= 11; x++) {
            level.setBlock(origin.offset(x, 1, 3), Blocks.RAIL.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(origin.offset(x, 1, 9), Blocks.RAIL.defaultBlockState(), Block.UPDATE_ALL);
        }
        placeFixture(level, sites, PrologueFixtureRole.S2_BRAKE_EAST, origin.offset(12, 1, 3),
            Blocks.LEVER.defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S2_BRAKE_WEST, origin.offset(12, 1, 9),
            Blocks.LEVER.defaultBlockState());

        // Hard-mode misleading broken spur
        placeFixture(level, sites, PrologueFixtureRole.S2_BROKEN_SPUR, origin.offset(7, 1, 11),
            Blocks.CRACKED_DEEPSLATE_BRICKS.defaultBlockState());

        // Reversible pulley + rope + crank return assembly
        level.setBlock(origin.offset(7, 4, 6), PrologueBlocks.pulley().defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(origin.offset(7, 3, 6), PrologueBlocks.rope().defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(origin.offset(7, 2, 6), PrologueBlocks.rope().defaultBlockState(), Block.UPDATE_ALL);
        placeFixture(level, sites, PrologueFixtureRole.S2_PULLEY_CRANK, origin.offset(6, 1, 6),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.EAST));

        // Personal Echo Vault pedestal
        level.setBlock(origin.offset(12, 1, 6), Blocks.POLISHED_DEEPSLATE.defaultBlockState(), Block.UPDATE_ALL);
        placeFixture(level, sites, PrologueFixtureRole.S2_ECHO_VAULT, origin.offset(12, 2, 6),
            Blocks.CHISELED_TUFF_BRICKS.defaultBlockState());
        level.setBlock(origin.offset(12, 4, 6), Blocks.SOUL_LANTERN.defaultBlockState(), Block.UPDATE_ALL);
    }

    // ---- Stage 3: Acoustic Isolation Gallery ----

    private static void buildStage3Gallery(
        ServerLevel level,
        BlockPos origin,
        PrologueWorldSites sites
    ) {
        buildHollowRoom(level, origin, 15, 6, 11, Blocks.POLISHED_DEEPSLATE.defaultBlockState());

        // North bypass acoustic gap framed in chiseled stone — left as AIR so player places real wool!
        BlockPos gap1 = origin.offset(6, 1, 1);
        BlockPos gap2 = origin.offset(7, 1, 1);
        level.setBlock(gap1, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(gap2, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(origin.offset(5, 1, 1), Blocks.WHITE_WOOL.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(origin.offset(8, 1, 1), Blocks.WHITE_WOOL.defaultBlockState(), Block.UPDATE_ALL);
        sites.bindFixture(PrologueFixtureRole.S3_WOOL_GAP_1, gap1);
        sites.bindFixture(PrologueFixtureRole.S3_WOOL_GAP_2, gap2);

        // Archive notice board
        BlockPos archiveBoard = origin.offset(2, 1, 5);
        placeFixture(level, sites, PrologueFixtureRole.S3_TIMING_ARCHIVE, archiveBoard,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.EAST));
        Chapter1Blocks.populateNoticeBoard(
            level, archiveBoard, "Timing Log", "Acoustic Crew",
            List.of("End A received first.\nEnd B replayed several beats later.\n\nSeal north wool gap before testing.")
        );

        // Amethyst resonance + Calibrated Sculk Sensor tuner
        level.setBlock(origin.offset(7, 1, 5), Blocks.AMETHYST_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
        placeFixture(level, sites, PrologueFixtureRole.S3_SCULK_TUNER, origin.offset(7, 2, 5),
            Blocks.CALIBRATED_SCULK_SENSOR.defaultBlockState());

        // Forward send crank + readback lamp (End A)
        placeFixture(level, sites, PrologueFixtureRole.S3_FORWARD_CRANK, origin.offset(4, 1, 8),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.NORTH));
        level.setBlock(origin.offset(5, 1, 8), PrologueBlocks.crystalDisplay().defaultBlockState(), Block.UPDATE_ALL);

        // Reverse-end relayer (End B, Hard backfeed check)
        placeFixture(level, sites, PrologueFixtureRole.S3_REVERSE_RELAYER, origin.offset(11, 1, 8),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.relayer(), Direction.WEST));
        level.setBlock(origin.offset(12, 1, 8), Blocks.COPPER_BULB.defaultBlockState(), Block.UPDATE_ALL);
    }

    // ---- Stage 4: Two-Tier Sluice Gate & Combat Observation Deck ----

    private static void buildStage4SluiceAndDeck(
        ServerLevel level,
        BlockPos origin,
        PrologueWorldSites sites
    ) {
        // Two-tier sluice room (14x8x11): lower basin y=1..3, upper gallery y=4..7
        buildHollowRoom(level, origin, 14, 8, 11, Blocks.STONE_BRICKS.defaultBlockState());
        // Upper catwalk at y=4
        fillBox(level, origin.offset(1, 4, 1), origin.offset(12, 4, 3), Blocks.DEEPSLATE_TILE_SLAB.defaultBlockState());

        // Upper gallery sluice controls
        BlockPos sluiceBoard = origin.offset(2, 5, 2);
        placeFixture(level, sites, PrologueFixtureRole.S4_SLUICE_PROTOTYPE, sluiceBoard,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.SOUTH));
        Chapter1Blocks.populateNoticeBoard(
            level, sluiceBoard, "Sluice Order", "Gate Crew",
            List.of("1. Close backflow valve\n2. Wind lower lock pulley\n3. Check low water gauge\n4. Claim core\n5. Restore bypass for exit")
        );
        placeFixture(level, sites, PrologueFixtureRole.S4_SLUICE_BACKFLOW_VALVE, origin.offset(5, 5, 2),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.SOUTH));
        level.setBlock(origin.offset(6, 5, 3), Blocks.WATER.defaultBlockState(), Block.UPDATE_ALL);

        level.setBlock(origin.offset(8, 6, 2), PrologueBlocks.pulley().defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(origin.offset(8, 5, 2), PrologueBlocks.rope().defaultBlockState(), Block.UPDATE_ALL);
        placeFixture(level, sites, PrologueFixtureRole.S4_SLUICE_PULLEY_LOCK, origin.offset(9, 5, 2),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.SOUTH));

        // Lower chamber lock bars, gauge, core pedestal, bypass & Hard check
        level.setBlock(origin.offset(6, 1, 5), Blocks.IRON_BARS.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(origin.offset(6, 2, 5), Blocks.IRON_BARS.defaultBlockState(), Block.UPDATE_ALL);
        placeFixture(level, sites, PrologueFixtureRole.S4_SLUICE_WATER_GAUGE, origin.offset(4, 1, 7),
            PrologueBlocks.crystalDisplay().defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S4_CORE_PEDESTAL_SLUICE, origin.offset(8, 1, 7),
            Blocks.CHISELED_COPPER.defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S4_SLUICE_BYPASS_VALVE, origin.offset(10, 1, 7),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.WEST));
        placeFixture(level, sites, PrologueFixtureRole.S4_SLUICE_BACKFLOW_CHECK, origin.offset(11, 1, 7),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.relayer(), Direction.WEST));

        // Combat observation deck fixtures on south side (z=9)
        BlockPos combatBoard = origin.offset(2, 1, 9);
        placeFixture(level, sites, PrologueFixtureRole.S4_COMBAT_OBSERVE, combatBoard,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.NORTH));
        Chapter1Blocks.populateNoticeBoard(
            level, combatBoard, "Gatehouse Note", "Watch",
            List.of("Frontal strikes bounce off.\n\nWait for the heavy axe slam to stick in the floor, then hit its back.")
        );
        placeFixture(level, sites, PrologueFixtureRole.S4_COMBAT_RETREAT, origin.offset(4, 1, 9),
            Blocks.IRON_DOOR.defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S4_COMBAT_COVER_CIRCUIT, origin.offset(6, 1, 9),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.NORTH));
        placeFixture(level, sites, PrologueFixtureRole.S4_COMBAT_START_BELL, origin.offset(8, 1, 9),
            Blocks.BELL.defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S4_COMBAT_CORE_SAFETY, origin.offset(10, 1, 9),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.relayer(), Direction.NORTH));
        placeFixture(level, sites, PrologueFixtureRole.S4_CORE_PEDESTAL_COMBAT, origin.offset(12, 1, 9),
            Blocks.CHISELED_COPPER.defaultBlockState());
    }

    private static void buildGatehouseArenaSlot(ServerLevel level, BlockPos origin) {
        // 17x9x17 stone-brick controlled arena with perimeter lighting
        buildHollowRoom(level, origin, 17, 9, 17, Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        level.setBlock(origin.offset(2, 5, 2), Blocks.LANTERN.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(origin.offset(14, 5, 2), Blocks.LANTERN.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(origin.offset(2, 5, 14), Blocks.LANTERN.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(origin.offset(14, 5, 14), Blocks.LANTERN.defaultBlockState(), Block.UPDATE_ALL);
    }

    // ---- Stage 5: Minehead Old Radio ----

    private static void buildStage5Radio(
        ServerLevel level,
        BlockPos origin,
        PrologueWorldSites sites
    ) {
        fillBox(level, origin.offset(-1, 0, -1), origin.offset(9, 0, 7), Blocks.SMOOTH_STONE.defaultBlockState());
        fillBox(level, origin.offset(-1, 1, -1), origin.offset(9, 4, 7), Blocks.AIR.defaultBlockState());

        placeFixture(level, sites, PrologueFixtureRole.S5_RADIO_CORE_SLOT, origin.offset(2, 1, 2),
            Blocks.CHISELED_COPPER.defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S5_RADIO_PROBE_CRANK, origin.offset(3, 1, 2),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.SOUTH));
        placeFixture(level, sites, PrologueFixtureRole.S5_RADIO_DUAL_DISPLAY, origin.offset(4, 1, 2),
            PrologueBlocks.crystalDisplay().defaultBlockState());
        level.setBlock(origin.offset(5, 1, 2), Blocks.COPPER_BULB.defaultBlockState(), Block.UPDATE_ALL);
        placeFixture(level, sites, PrologueFixtureRole.S5_RADIO_BACKUP_POWER, origin.offset(6, 1, 2),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.relayer(), Direction.SOUTH));
        placeFixture(level, sites, PrologueFixtureRole.S5_SURFACE_EXIT_LAMP, origin.offset(4, 1, 5),
            Blocks.COPPER_BULB.defaultBlockState());
    }

    // ---- Natural Structure Discovery & Occupancy Protection ----

    private static Optional<BlockPos> findUnoccupiedStructure(
        ServerLevel level,
        BlockPos center,
        List<ResourceLocation> structureIds
    ) {
        Registry<Structure> registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        List<Holder<Structure>> holders = new ArrayList<>();
        for (ResourceLocation id : structureIds) {
            registry.getHolder(ResourceKey.create(Registries.STRUCTURE, id)).ifPresent(holders::add);
        }
        if (holders.isEmpty()) {
            return Optional.empty();
        }
        Pair<BlockPos, Holder<Structure>> found = level.getChunkSource().getGenerator()
            .findNearestMapStructure(level, HolderSet.direct(holders), center,
                STRUCTURE_SEARCH_CHUNK_RADIUS, false);
        if (found == null) {
            return Optional.empty();
        }
        BlockPos surface = surfacePos(level, found.getFirst());
        if (isAreaOccupiedByPlayer(level, surface, 6)) {
            return Optional.empty();
        }
        return Optional.of(surface);
    }

    private static Optional<BlockPos> findUnoccupiedStructureTag(
        ServerLevel level,
        BlockPos center,
        List<ResourceLocation> tagIds
    ) {
        Registry<Structure> registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        for (ResourceLocation tagId : tagIds) {
            Optional<HolderSet.Named<Structure>> tag =
                registry.getTag(TagKey.create(Registries.STRUCTURE, tagId));
            if (tag.isEmpty()) {
                continue;
            }
            Pair<BlockPos, Holder<Structure>> found = level.getChunkSource().getGenerator()
                .findNearestMapStructure(level, tag.get(), center,
                    STRUCTURE_SEARCH_CHUNK_RADIUS, false);
            if (found != null) {
                return Optional.of(found.getFirst());
            }
        }
        return Optional.empty();
    }

    /** Conservative check so we never overwrite a player's existing base/bed/storage. */
    static boolean isAreaOccupiedByPlayer(ServerLevel level, BlockPos center, int radius) {
        for (int dx = -radius; dx <= radius; dx += 2) {
            for (int dz = -radius; dz <= radius; dz += 2) {
                for (int dy = -2; dy <= 3; dy++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (state.is(BlockTags.BEDS)
                        || state.is(Blocks.CHEST)
                        || state.is(Blocks.BARREL)
                        || state.is(Blocks.FURNACE)
                        || state.is(Blocks.BLAST_FURNACE)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static BlockPos findClearSurfaceOrigin(
        ServerLevel level,
        BlockPos anchor,
        int dx,
        int dz
    ) {
        BlockPos candidate = anchor.offset(dx, 0, dz);
        return surfacePos(level, candidate);
    }

    private static BlockPos surfacePos(ServerLevel level, BlockPos xz) {
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, xz.getX(), xz.getZ());
        int clamped = Math.max(level.getMinBuildHeight() + 8, Math.min(y, level.getMaxBuildHeight() - 16));
        return new BlockPos(xz.getX(), clamped, xz.getZ());
    }

    private static void populateSign(
        ServerLevel level,
        BlockPos pos,
        String l1,
        String l2,
        String l3,
        String l4
    ) {
        if (!level.isLoaded(pos)) {
            return;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof SignBlockEntity sign) {
            SignText front = sign.getFrontText()
                .setMessage(0, Component.literal(l1))
                .setMessage(1, Component.literal(l2))
                .setMessage(2, Component.literal(l3))
                .setMessage(3, Component.literal(l4));
            sign.setText(front, true);
            sign.setWaxed(true);
            sign.setChanged();
        }
    }

    private static void placeFixture(
        ServerLevel level,
        PrologueWorldSites sites,
        PrologueFixtureRole role,
        BlockPos pos,
        BlockState state
    ) {
        level.setBlock(pos, state, Block.UPDATE_ALL);
        sites.bindFixture(role, pos);
    }

    private static void buildHollowRoom(
        ServerLevel level,
        BlockPos origin,
        int sizeX,
        int sizeY,
        int sizeZ,
        BlockState wall
    ) {
        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    boolean boundary = x == 0 || x == sizeX - 1
                        || y == 0 || y == sizeY - 1
                        || z == 0 || z == sizeZ - 1;
                    level.setBlock(
                        origin.offset(x, y, z),
                        boundary ? wall : Blocks.AIR.defaultBlockState(),
                        Block.UPDATE_ALL
                    );
                }
            }
        }
    }

    private static void fillBox(
        ServerLevel level,
        BlockPos min,
        BlockPos max,
        BlockState state
    ) {
        for (int x = min.getX(); x <= max.getX(); x++) {
            for (int y = min.getY(); y <= max.getY(); y++) {
                for (int z = min.getZ(); z <= max.getZ(); z++) {
                    level.setBlock(new BlockPos(x, y, z), state, Block.UPDATE_ALL);
                }
            }
        }
    }
}
