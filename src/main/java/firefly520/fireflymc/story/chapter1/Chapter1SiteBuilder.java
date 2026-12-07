package firefly520.fireflymc.story.chapter1;

import com.mojang.datafixers.util.Pair;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.Structure;

/**
 * Resolves and binds Chapter 1's Lowland Relay Station per world:
 * <ol>
 *   <li>Prefer an existing, reachable, unoccupied Explorify watchtower ({@code plains},
 *       {@code taiga}, or {@code savanna}), placing station fixtures on an adjacent clear pad
 *       without modifying the tower's interior or loot containers.</li>
 *   <li>When structure generation is disabled, no usable watchtower exists within search range,
 *       or the candidate area is occupied by players, construct a complete original fallback
 *       station with walkable access, vertical cog-block shaft + climbable rope, sealed SAM
 *       maintenance pod, both inspection terminals, host console, speaker, and receipt lamp.</li>
 * </ol>
 */
public final class Chapter1SiteBuilder {
    private static final int WATCHTOWER_SEARCH_CHUNK_RADIUS = 24;
    private static final int HIGH_TERMINAL_ELEVATION = 7;
    private static final String CACHE_BOARD_TITLE = "RLY-04";
    private static final String CACHE_BOARD_AUTHOR = "---";
    private static final List<String> CACHE_BOARD_PAGES = List.of(
        "RLY-04\n#0041\n● → ○ → ○\n[?]",
        "↓ [1]  ↑ [2]\n✕ ⟲\n⚡ → ↑"
    );

    private Chapter1SiteBuilder() {}

    public static Chapter1WorldSites ensureStationBound(ServerLevel level, BlockPos anchorPos) {
        Chapter1WorldSites sites = Chapter1WorldSites.get(level.getServer());
        if (sites.isInitialized()) {
            return sites;
        }

        boolean structuresEnabled =
            level.getServer().getWorldData().worldGenOptions().generateStructures();
        Optional<BlockPos> naturalTower = structuresEnabled
            ? findUnoccupiedWatchtower(level, anchorPos)
            : Optional.empty();

        boolean usedNatural = naturalTower.isPresent();
        BlockPos stationOrigin = naturalTower
            .map(towerPos -> findClearAdjacentPad(level, towerPos))
            .orElseGet(() -> findSafeFallbackOrigin(level, anchorPos));

        BlockPos lowTerminalOrigin = stationOrigin.offset(2, 1, 9);
        BlockPos highTerminalOrigin = stationOrigin.offset(9, 1 + HIGH_TERMINAL_ELEVATION, 2);
        BlockPos fireflyAnchor = stationOrigin.offset(5, 1, 5);
        BlockPos maintenancePodPos = stationOrigin.offset(1, 1, 2);
        BlockPos returnAnchor = stationOrigin.offset(6, 1, 11);

        buildStationDeckAndFixtures(
            level,
            stationOrigin,
            lowTerminalOrigin,
            highTerminalOrigin,
            maintenancePodPos,
            usedNatural,
            sites
        );

        sites.markInitialized(
            usedNatural,
            Chapter1WorldSites.DEFAULT_STATION_CODE,
            level.dimension().location(),
            stationOrigin,
            lowTerminalOrigin,
            highTerminalOrigin,
            fireflyAnchor,
            maintenancePodPos,
            returnAnchor
        );
        return sites;
    }

    /** Re-places any core interactive fixture if a block was broken/missing after reload. */
    public static void repairMissingFixtures(ServerLevel level, Chapter1WorldSites sites) {
        if (!sites.isInitialized()) {
            return;
        }
        for (var entry : sites.allFixtures().entrySet()) {
            BlockPos pos = entry.getValue();
            if (!level.isLoaded(pos)) {
                continue;
            }
            if (level.getBlockState(pos).isAir()) {
                level.setBlock(pos, defaultStateFor(entry.getKey()), Block.UPDATE_ALL);
                if (entry.getKey() == Chapter1FixtureRole.S2_CACHE_BOARD) {
                    populateStationCacheBoard(level, pos);
                }
            }
        }
    }

    private static void buildStationDeckAndFixtures(
        ServerLevel level,
        BlockPos origin,
        BlockPos lowOrigin,
        BlockPos highOrigin,
        BlockPos podOrigin,
        boolean besideNaturalTower,
        Chapter1WorldSites sites
    ) {
        // 1. Safe lowland deck (13x13) with walkable clearance above.
        fillBox(level, sites, origin.offset(0, 0, 0), origin.offset(12, 0, 12),
            Blocks.POLISHED_ANDESITE.defaultBlockState());
        fillBox(level, sites, origin.offset(0, 1, 0), origin.offset(12, 5, 12),
            Blocks.AIR.defaultBlockState());

        // Low perimeter framing + subtle lighting (keeps natural watchtower silhouette intact if adjacent).
        for (int i = 0; i <= 12; i++) {
            if (i < 5 || i > 7) {
                setSiteBlock(level, sites, origin.offset(i, 1, 12), Blocks.STONE_BRICK_WALL.defaultBlockState());
            }
            setSiteBlock(level, sites, origin.offset(i, 1, 0), Blocks.STONE_BRICK_WALL.defaultBlockState());
        }
        if (!besideNaturalTower) {
            // Fallback station rear relay shelter canopy
            fillBox(level, sites, origin.offset(0, 4, 0), origin.offset(7, 4, 5),
                Blocks.SMOOTH_STONE_SLAB.defaultBlockState());
            for (int y = 1; y <= 3; y++) {
                setSiteBlock(level, sites, origin.offset(0, y, 0), Blocks.DEEPSLATE_BRICK_WALL.defaultBlockState());
                setSiteBlock(level, sites, origin.offset(7, y, 0), Blocks.DEEPSLATE_BRICK_WALL.defaultBlockState());
                setSiteBlock(level, sites, origin.offset(0, y, 5), Blocks.DEEPSLATE_BRICK_WALL.defaultBlockState());
            }
        }

        // Stage 1: Arrival perimeter lantern at the south walkway entrance
        setSiteBlock(level, sites, origin.offset(6, 1, 12), Blocks.POLISHED_DEEPSLATE_WALL.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S1_ARRIVAL_LANTERN, origin.offset(6, 2, 12),
            Blocks.LANTERN.defaultBlockState());

        // Stage 2: Old Cache Notice Board + Sealed SAM Maintenance Pod
        BlockPos cacheBoardPos = origin.offset(3, 1, 5);
        placeFixture(level, sites, Chapter1FixtureRole.S2_CACHE_BOARD, cacheBoardPos,
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.noticeBoard(), Direction.SOUTH));
        populateStationCacheBoard(level, cacheBoardPos);

        // Sealed SAM Maintenance Pod (2x3x2 enclosed iron/copper/glass pod beside station)
        fillBox(level, sites, podOrigin, podOrigin.offset(1, 2, 1), Blocks.IRON_BLOCK.defaultBlockState());
        setSiteBlock(level, sites, podOrigin.offset(0, 1, 1), Blocks.TINTED_GLASS.defaultBlockState());
        setSiteBlock(level, sites, podOrigin.offset(1, 1, 1), Blocks.TINTED_GLASS.defaultBlockState());
        setSiteBlock(level, sites, podOrigin.offset(0, 3, 0), Blocks.WAXED_CUT_COPPER_SLAB.defaultBlockState());
        setSiteBlock(level, sites, podOrigin.offset(1, 3, 0), Blocks.WAXED_CUT_COPPER_SLAB.defaultBlockState());
        setSiteBlock(level, sites, podOrigin.offset(0, 3, 1), Blocks.WAXED_CUT_COPPER_SLAB.defaultBlockState());
        setSiteBlock(level, sites, podOrigin.offset(1, 3, 1), Blocks.WAXED_CUT_COPPER_SLAB.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S2_MAINTENANCE_POD, podOrigin.offset(1, 1, 2),
            Blocks.CHISELED_TUFF_BRICKS.defaultBlockState());

        // Stage 3: Lowland Bypass Inspection Terminal (south-west bench)
        fillBox(level, sites, lowOrigin.offset(-1, 0, -1), lowOrigin.offset(4, 0, 1),
            Blocks.POLISHED_DEEPSLATE.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S3_LOW_CRANK, lowOrigin.offset(0, 1, 0),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crank(), Direction.NORTH));
        placeFixture(level, sites, Chapter1FixtureRole.S3_LOW_REMOTE_SWITCH, lowOrigin.offset(1, 1, 0),
            Blocks.LEVER.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S3_LOW_DISPLAY, lowOrigin.offset(2, 1, 0),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crystalDisplay(), Direction.NORTH));
        placeFixture(level, sites, Chapter1FixtureRole.S3_LOW_ILLUMINATOR, lowOrigin.offset(3, 1, 0),
            Chapter1Blocks.redstoneIlluminator().defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S3_LOW_BULB, lowOrigin.offset(4, 1, 0),
            Chapter1Blocks.copperBulb().defaultBlockState());
        Chapter1Blocks.setVoltageLossIndicator(level, lowOrigin.offset(3, 1, 0), false);

        // Vertical Cog-Block Shaft + Climbable Rope & Walkable Staircase up to Highland Terminal
        BlockPos shaftBase = origin.offset(9, 1, 2);
        for (int dy = 0; dy < HIGH_TERMINAL_ELEVATION; dy++) {
            BlockPos cogPos = shaftBase.above(dy);
            setSiteBlock(level, sites, cogPos, Chapter1Blocks.cogBlock().defaultBlockState());
            // Climbable Supplementaries Rope beside the shaft
            setSiteBlock(level, sites, shaftBase.offset(-1, dy, 0), Chapter1Blocks.rope().defaultBlockState());
            // Walkable spiral/step stone walkway on the east flank so Peaceful/all players can walk up too
            setSiteBlock(level, sites, origin.offset(11, 1 + dy, 9 - dy),
                Blocks.STONE_BRICK_SLAB.defaultBlockState());
        }
        // Upper platform at High Terminal
        fillBox(level, sites, highOrigin.offset(-1, -1, -1), highOrigin.offset(3, -1, 3),
            Blocks.POLISHED_ANDESITE.defaultBlockState());
        fillBox(level, sites, highOrigin.offset(-1, 0, -1), highOrigin.offset(3, 3, 3),
            Blocks.AIR.defaultBlockState());

        // Stage 3: Highland External Inspection Terminal (elevated deck)
        placeFixture(level, sites, Chapter1FixtureRole.S3_HIGH_CRANK, highOrigin.offset(0, 0, 1),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crank(), Direction.SOUTH));
        placeFixture(level, sites, Chapter1FixtureRole.S3_HIGH_REMOTE_SWITCH, highOrigin.offset(1, 0, 1),
            Blocks.LEVER.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S3_HIGH_DISPLAY, highOrigin.offset(2, 0, 1),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crystalDisplay(), Direction.SOUTH));
        placeFixture(level, sites, Chapter1FixtureRole.S3_HIGH_ILLUMINATOR, highOrigin.offset(3, 0, 1),
            Chapter1Blocks.redstoneIlluminator().defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S3_HIGH_BULB, highOrigin.offset(2, 0, 2),
            Chapter1Blocks.copperBulb().defaultBlockState());
        Chapter1Blocks.setVoltageLossIndicator(level, highOrigin.offset(3, 0, 1), false);

        // Stage 3 (Hard): Opposite-end One-Way Relayer for Reverse Probe
        placeFixture(level, sites, Chapter1FixtureRole.S3_REVERSE_RELAYER, highOrigin.offset(0, 0, 2),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.relayer(), Direction.WEST));

        // Stage 3 & 4: Lowland Host Console & Sole Power Bus Panel (north-center bench)
        fillBox(level, sites, origin.offset(4, 1, 1), origin.offset(8, 1, 2),
            Blocks.POLISHED_DEEPSLATE.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S3_HOST_VERDICT, origin.offset(4, 2, 1),
            Blocks.CHISELED_COPPER.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S4_BYPASS_ISOLATOR, origin.offset(5, 2, 1),
            Blocks.LEVER.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S4_POWER_BUS_SWITCH, origin.offset(6, 2, 1),
            Blocks.LEVER.defaultBlockState());
        // Bind bottom cog block of vertical shaft as the mechanical coupler
        sites.bindFixture(Chapter1FixtureRole.S4_COG_COUPLER, shaftBase);
        placeFixture(level, sites, Chapter1FixtureRole.S4_CALIBRATION_CRANK, origin.offset(7, 2, 1),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crank(), Direction.SOUTH));
        placeFixture(level, sites, Chapter1FixtureRole.S4_PROTECTION_RESET, origin.offset(8, 2, 1),
            Blocks.POLISHED_BLACKSTONE_BUTTON.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S4_OUTAGE_BREAKER, origin.offset(8, 2, 2),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.relayer(), Direction.SOUTH));
        placeFixture(level, sites, Chapter1FixtureRole.S4_FORMAL_SEND_BUTTON, origin.offset(6, 2, 2),
            Chapter1Blocks.copperBulb().defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S4_BUS_ILLUMINATOR, origin.offset(4, 2, 2),
            Chapter1Blocks.redstoneIlluminator().defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S4_MAINLINE_DISPLAY, origin.offset(5, 2, 2),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crystalDisplay(), Direction.SOUTH));
        placeFixture(level, sites, Chapter1FixtureRole.S4_BYPASS_DISPLAY, origin.offset(7, 2, 2),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crystalDisplay(), Direction.SOUTH));
        Chapter1Blocks.setVoltageLossIndicator(level, origin.offset(4, 2, 2), true);

        // Stage 5: Speaker, Stale Cache Trap, Read-Only Re-check & Formal Receipt Console (east bench)
        fillBox(level, sites, origin.offset(8, 1, 6), origin.offset(10, 1, 10),
            Blocks.POLISHED_DEEPSLATE.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S5_SPEAKER, origin.offset(9, 2, 6),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.speakerBlock(), Direction.WEST));
        placeFixture(level, sites, Chapter1FixtureRole.S5_STALE_CACHE_BUTTON, origin.offset(9, 2, 7),
            Blocks.CRACKED_STONE_BRICKS.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S5_READONLY_RECHECK, origin.offset(9, 2, 8),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.relayer(), Direction.WEST));
        placeFixture(level, sites, Chapter1FixtureRole.S5_RECEIPT_LAMP, origin.offset(9, 2, 9),
            Chapter1Blocks.copperBulb().defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S5_RECEIPT_DISPLAY, origin.offset(10, 2, 9),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crystalDisplay(), Direction.WEST));
        placeFixture(level, sites, Chapter1FixtureRole.S5_RECEIPT_CONSOLE, origin.offset(9, 2, 10),
            Blocks.CHISELED_COPPER.defaultBlockState());
    }

    private static void populateStationCacheBoard(ServerLevel level, BlockPos pos) {
        Chapter1Blocks.populateNoticeBoard(
            level,
            pos,
            CACHE_BOARD_TITLE,
            CACHE_BOARD_AUTHOR,
            CACHE_BOARD_PAGES
        );
    }

    private static BlockState defaultStateFor(Chapter1FixtureRole role) {
        return switch (role) {
            case S1_ARRIVAL_LANTERN -> Blocks.LANTERN.defaultBlockState();
            case S2_CACHE_BOARD -> Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.noticeBoard(), Direction.SOUTH);
            case S2_MAINTENANCE_POD -> Blocks.CHISELED_TUFF_BRICKS.defaultBlockState();
            case S3_LOW_CRANK, S3_HIGH_CRANK, S4_CALIBRATION_CRANK ->
                Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crank(), Direction.SOUTH);
            case S3_LOW_REMOTE_SWITCH, S3_HIGH_REMOTE_SWITCH, S4_BYPASS_ISOLATOR, S4_POWER_BUS_SWITCH ->
                Blocks.LEVER.defaultBlockState();
            case S3_LOW_DISPLAY, S3_HIGH_DISPLAY, S4_MAINLINE_DISPLAY, S4_BYPASS_DISPLAY, S5_RECEIPT_DISPLAY ->
                Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crystalDisplay(), Direction.SOUTH);
            case S3_LOW_ILLUMINATOR, S3_HIGH_ILLUMINATOR, S4_BUS_ILLUMINATOR ->
                Chapter1Blocks.redstoneIlluminator().defaultBlockState();
            case S3_LOW_BULB, S3_HIGH_BULB, S4_FORMAL_SEND_BUTTON, S5_RECEIPT_LAMP ->
                Chapter1Blocks.copperBulb().defaultBlockState();
            case S3_REVERSE_RELAYER, S4_OUTAGE_BREAKER, S5_READONLY_RECHECK ->
                Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.relayer(), Direction.WEST);
            case S3_HOST_VERDICT, S5_RECEIPT_CONSOLE -> Blocks.CHISELED_COPPER.defaultBlockState();
            case S4_COG_COUPLER -> Chapter1Blocks.cogBlock().defaultBlockState();
            case S4_PROTECTION_RESET -> Blocks.POLISHED_BLACKSTONE_BUTTON.defaultBlockState();
            case S5_SPEAKER -> Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.speakerBlock(), Direction.WEST);
            case S5_STALE_CACHE_BUTTON -> Blocks.CRACKED_STONE_BRICKS.defaultBlockState();
        };
    }

    // ---- Natural Watchtower Discovery & Safety Guards ----

    private static Optional<BlockPos> findUnoccupiedWatchtower(ServerLevel level, BlockPos center) {
        Registry<Structure> registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        List<Holder<Structure>> holders = new ArrayList<>();
        for (ResourceLocation id : List.of(
            Chapter1Ids.MOD_EXPLORIFY_WATCHTOWER_PLAINS,
            Chapter1Ids.MOD_EXPLORIFY_WATCHTOWER_TAIGA,
            Chapter1Ids.MOD_EXPLORIFY_WATCHTOWER_SAVANNA
        )) {
            registry.getHolder(ResourceKey.create(Registries.STRUCTURE, id)).ifPresent(holders::add);
        }
        if (holders.isEmpty()) {
            return Optional.empty();
        }
        Pair<BlockPos, Holder<Structure>> found = level.getChunkSource().getGenerator()
            .findNearestMapStructure(
                level,
                HolderSet.direct(holders),
                center,
                WATCHTOWER_SEARCH_CHUNK_RADIUS,
                false
            );
        if (found == null) {
            return Optional.empty();
        }
        BlockPos towerPos = surfacePos(level, found.getFirst());
        if (!isInsideBorderWithMargin(level, towerPos, 24)) {
            return Optional.empty();
        }
        if (isAreaOccupiedByPlayer(level, towerPos, 10)) {
            return Optional.empty();
        }
        return Optional.of(towerPos);
    }

    /** Picks a clear pad beside a natural watchtower so the tower structure & loot stay intact. */
    private static BlockPos findClearAdjacentPad(ServerLevel level, BlockPos towerPos) {
        int[][] offsets = {{14, 0}, {-26, 0}, {0, 14}, {0, -26}};
        for (int[] offset : offsets) {
            BlockPos candidate = surfacePos(level, towerPos.offset(offset[0], 0, offset[1]));
            if (isInsideBorderWithMargin(level, candidate, 16)
                && !isAreaOccupiedByPlayer(level, candidate.offset(6, 0, 6), 8)) {
                return candidate;
            }
        }
        return surfacePos(level, towerPos.offset(16, 0, 0));
    }

    /** Finds a safe, unoccupied fallback surface origin (or safe floating platform in void worlds). */
    private static BlockPos findSafeFallbackOrigin(ServerLevel level, BlockPos anchor) {
        int[][] offsets = {{36, -24}, {-36, 24}, {44, 16}, {-44, -16}, {24, 24}};
        for (int[] offset : offsets) {
            BlockPos candidate = surfacePos(level, anchor.offset(offset[0], 0, offset[1]));
            if (isInsideBorderWithMargin(level, candidate, 16)
                && !isAreaOccupiedByPlayer(level, candidate.offset(6, 0, 6), 8)) {
                return candidate;
            }
        }
        return surfacePos(level, anchor.offset(24, 0, 24));
    }

    private static boolean isInsideBorderWithMargin(ServerLevel level, BlockPos pos, int margin) {
        WorldBorder border = level.getWorldBorder();
        return border.isWithinBounds(pos.offset(-margin, 0, -margin))
            && border.isWithinBounds(pos.offset(margin, 0, margin));
    }

    static boolean isAreaOccupiedByPlayer(ServerLevel level, BlockPos center, int radius) {
        for (int dx = -radius; dx <= radius; dx += 2) {
            for (int dz = -radius; dz <= radius; dz += 2) {
                for (int dy = -2; dy <= 4; dy++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (state.is(BlockTags.BEDS)
                        || state.is(Blocks.CHEST)
                        || state.is(Blocks.BARREL)
                        || state.is(Blocks.FURNACE)
                        || state.is(Blocks.BLAST_FURNACE)
                        || state.is(Blocks.CRAFTING_TABLE)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static BlockPos surfacePos(ServerLevel level, BlockPos xz) {
        level.getChunk(net.minecraft.core.SectionPos.blockToSectionCoord(xz.getX()),
            net.minecraft.core.SectionPos.blockToSectionCoord(xz.getZ()));
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, xz.getX(), xz.getZ());
        int minSafeY = Math.max(level.getMinBuildHeight() + 12, 64);
        int maxSafeY = level.getMaxBuildHeight() - 24;
        int clamped = y <= level.getMinBuildHeight() + 2
            ? Math.min(minSafeY, maxSafeY)
            : Math.clamp(y, level.getMinBuildHeight() + 8, maxSafeY);
        return new BlockPos(xz.getX(), clamped, xz.getZ());
    }

    private static void setSiteBlock(
        ServerLevel level,
        Chapter1WorldSites sites,
        BlockPos pos,
        BlockState state
    ) {
        level.setBlock(pos, state, Block.UPDATE_ALL);
        if (!state.isAir()) {
            sites.protectBlock(pos);
        }
    }

    private static void placeFixture(
        ServerLevel level,
        Chapter1WorldSites sites,
        Chapter1FixtureRole role,
        BlockPos pos,
        BlockState state
    ) {
        level.setBlock(pos, state, Block.UPDATE_ALL);
        sites.bindFixture(role, pos);
    }

    private static void fillBox(
        ServerLevel level,
        Chapter1WorldSites sites,
        BlockPos min,
        BlockPos max,
        BlockState state
    ) {
        for (int x = min.getX(); x <= max.getX(); x++) {
            for (int y = min.getY(); y <= max.getY(); y++) {
                for (int z = min.getZ(); z <= max.getZ(); z++) {
                    setSiteBlock(level, sites, new BlockPos(x, y, z), state);
                }
            }
        }
    }
}
