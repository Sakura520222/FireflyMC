package firefly520.fireflymc.story.chapter1;

import com.mojang.datafixers.util.Pair;
import firefly520.fireflymc.FireflyMCMod;
import firefly520.fireflymc.story.prologue.PrologueSiteBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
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
 *       station with walkable access, solid continuous stairs + vertical cog-block shaft, sealed
 *       SAM maintenance pod, both inspection terminals, host console, speaker, and receipt lamp.</li>
 *   <li>Verify 3D BFS walkability across all key routes and stair continuity on every bind;
 *       existing saves with broken stairs or missing blocks self-heal in place automatically.</li>
 * </ol>
 */
public final class Chapter1SiteBuilder {
    private static final int WATCHTOWER_SEARCH_CHUNK_RADIUS = 24;
    public static final int HIGH_TERMINAL_ELEVATION = 6;
    public static final int STAIR_COLUMN_X = 11;
    public static final int STAIR_START_Z = 10;

    private static final String CACHE_BOARD_TITLE = "RLY-04";
    private static final String CACHE_BOARD_AUTHOR = "---";
    private static final List<String> CACHE_BOARD_PAGES = List.of(
        "RLY-04\n#0041\n● → ○ → ○\n[?]",
        "↓ [1]  ↑ [2]\n✕ ⟲\n⚡ → ↑"
    );

    private Chapter1SiteBuilder() {}

    /** Integrity verification result for a bound Chapter 1 relay station. */
    public record IntegrityReport(boolean valid, List<String> failures) {
        public static IntegrityReport ok() {
            return new IntegrityReport(true, List.of());
        }

        public static IntegrityReport fail(List<String> failures) {
            return new IntegrityReport(false, List.copyOf(failures));
        }
    }

    public static Chapter1WorldSites ensureStationBound(ServerLevel level, BlockPos anchorPos) {
        Chapter1WorldSites sites = Chapter1WorldSites.get(level.getServer());
        if (sites.isInitialized()) {
            IntegrityReport existingReport = validateSiteIntegrity(level, sites);
            if (existingReport.valid()) {
                return sites;
            }
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Existing station integrity check failed ({}); rebuilding in place to self-heal",
                String.join("; ", existingReport.failures()));
            BlockPos existingOrigin = sites.stationOrigin()
                .orElseGet(() -> findSafeFallbackOrigin(level, anchorPos));
            boolean usedNatural = sites.usedNaturalWatchtower();
            boolean relocated = false;
            rebuildStationAtOrigin(level, sites, existingOrigin, usedNatural);
            IntegrityReport rebuiltReport = validateSiteIntegrity(level, sites);
            if (!rebuiltReport.valid()) {
                FireflyMCMod.LOGGER.warn(
                    "[Chapter1] In-place station rebuild at {} still failed integrity ({}); relocating to safe fallback pad",
                    existingOrigin.toShortString(), String.join("; ", rebuiltReport.failures()));
                BlockPos safeOrigin = findSafeFallbackOrigin(level, anchorPos);
                rebuildStationAtOrigin(level, sites, safeOrigin, false);
                relocated = true;
            }
            Chapter1Runtime.instance().fireflyNpc().ensureFireflyAfterSiteRebuild(level, sites, relocated);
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

        rebuildStationAtOrigin(level, sites, stationOrigin, usedNatural);
        IntegrityReport report = validateSiteIntegrity(level, sites);
        if (!report.valid()) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] Initial station build at {} failed integrity ({}); rebuilding on fallback pad",
                stationOrigin.toShortString(), String.join("; ", report.failures()));
            BlockPos fallback = findSafeFallbackOrigin(level, anchorPos);
            rebuildStationAtOrigin(level, sites, fallback, false);
        }
        return sites;
    }

    private static void rebuildStationAtOrigin(
        ServerLevel level,
        Chapter1WorldSites sites,
        BlockPos stationOrigin,
        boolean usedNatural
    ) {
        sites.resetBindingsForRebuild();
        BlockPos lowTerminalOrigin = stationOrigin.offset(2, 1, 9);
        BlockPos highTerminalOrigin = stationOrigin.offset(8, 1 + HIGH_TERMINAL_ELEVATION, 1);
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
    }

    /**
     * Verifies that all Chapter 1 station fixtures exist, the east staircase to the high terminal
     * is solid/continuous with no floating blocks or headroom obstructions, and all key areas
     * (entrance, Firefly deck, cache board, low terminal, high terminal, host console, receipt
     * console) are walkably connected via 3D BFS without placing any blocks.
     */
    public static IntegrityReport validateSiteIntegrity(ServerLevel level, Chapter1WorldSites sites) {
        List<String> failures = new ArrayList<>();
        if (!sites.isInitialized()) {
            return IntegrityReport.fail(List.of("station not initialized"));
        }
        Optional<BlockPos> originOpt = sites.stationOrigin();
        Optional<BlockPos> fireflyOpt = sites.fireflyAnchor();
        Optional<BlockPos> lowOpt = sites.lowTerminalOrigin();
        Optional<BlockPos> highOpt = sites.highTerminalOrigin();
        if (originOpt.isEmpty() || fireflyOpt.isEmpty() || lowOpt.isEmpty() || highOpt.isEmpty()) {
            return IntegrityReport.fail(List.of("missing station anchor(s)"));
        }
        BlockPos origin = originOpt.get();
        BlockPos fireflyAnchor = fireflyOpt.get();

        // 1. Verify all fixtures are bound and non-air.
        for (Chapter1FixtureRole role : Chapter1FixtureRole.values()) {
            Optional<BlockPos> posOpt = sites.posOf(role);
            if (posOpt.isEmpty()) {
                failures.add("missing fixture binding: " + role.name());
                continue;
            }
            BlockPos pos = posOpt.get();
            loadChunk(level, pos);
            if (level.getBlockState(pos).isAir()) {
                failures.add("missing block at fixture " + role.name() + " @" + pos.toShortString());
            }
        }
        if (!failures.isEmpty()) {
            return IntegrityReport.fail(failures);
        }

        // 2. Verify staircase steps 1..HIGH_TERMINAL_ELEVATION are real Stairs facing NORTH,
        //    supported underneath by solid non-air blocks, with >= 2 blocks of clear headroom,
        //    and meeting the upper platform flush at (11, HIGH_TERMINAL_ELEVATION, 4).
        for (int step = 1; step <= HIGH_TERMINAL_ELEVATION; step++) {
            BlockPos stairPos = origin.offset(STAIR_COLUMN_X, step, STAIR_START_Z + 1 - step);
            loadChunk(level, stairPos);
            BlockState stairState = level.getBlockState(stairPos);
            if (!(stairState.getBlock() instanceof StairBlock)
                || stairState.getValue(StairBlock.FACING) != Direction.NORTH) {
                failures.add("stair step " + step + " at " + stairPos.toShortString()
                    + " is not a NORTH-facing stair block");
            }
            BlockPos supportPos = stairPos.below();
            BlockState supportState = level.getBlockState(supportPos);
            if (supportState.isAir() || supportState.getCollisionShape(level, supportPos).isEmpty()) {
                failures.add("stair step " + step + " at " + stairPos.toShortString() + " is floating (no solid support)");
            }
            if (!level.getBlockState(stairPos.above()).getCollisionShape(level, stairPos.above()).isEmpty()
                || !level.getBlockState(stairPos.above(2)).getCollisionShape(level, stairPos.above(2)).isEmpty()) {
                failures.add("stair step " + step + " at " + stairPos.toShortString() + " lacks 2-block headroom");
            }
        }
        BlockPos topLandingFloor = origin.offset(STAIR_COLUMN_X, HIGH_TERMINAL_ELEVATION, 4);
        loadChunk(level, topLandingFloor);
        if (level.getBlockState(topLandingFloor).isAir()
            || level.getBlockState(topLandingFloor).getCollisionShape(level, topLandingFloor).isEmpty()) {
            failures.add("upper platform landing missing at " + topLandingFloor.toShortString());
        }

        // 3. 3D BFS walkability across all key Chapter 1 routes.
        checkWalkable(level, sites.posOf(Chapter1FixtureRole.S1_ARRIVAL_LANTERN).orElseThrow(),
            fireflyAnchor, "arrival lantern -> station deck", failures);
        checkWalkable(level, fireflyAnchor,
            sites.posOf(Chapter1FixtureRole.S2_CACHE_BOARD).orElseThrow(),
            "station deck -> cache board", failures);
        checkWalkable(level, fireflyAnchor,
            sites.posOf(Chapter1FixtureRole.S3_LOW_CRANK).orElseThrow(),
            "station deck -> low terminal", failures);
        checkWalkable(level, fireflyAnchor,
            sites.posOf(Chapter1FixtureRole.S3_HIGH_CRANK).orElseThrow(),
            "station deck -> high terminal (via stairs)", failures);
        checkWalkable(level, fireflyAnchor,
            sites.posOf(Chapter1FixtureRole.S3_HOST_VERDICT).orElseThrow(),
            "station deck -> host console verdict", failures);
        checkWalkable(level, fireflyAnchor,
            sites.posOf(Chapter1FixtureRole.S4_FORMAL_SEND_BUTTON).orElseThrow(),
            "station deck -> formal send console", failures);
        checkWalkable(level, fireflyAnchor,
            sites.posOf(Chapter1FixtureRole.S5_RECEIPT_CONSOLE).orElseThrow(),
            "station deck -> receipt console", failures);
        checkWalkable(level,
            sites.posOf(Chapter1FixtureRole.S3_LOW_CRANK).orElseThrow(),
            sites.posOf(Chapter1FixtureRole.S3_HIGH_CRANK).orElseThrow(),
            "low terminal -> high terminal", failures);

        return failures.isEmpty() ? IntegrityReport.ok() : IntegrityReport.fail(failures);
    }

    private static void checkWalkable(
        ServerLevel level,
        BlockPos from,
        BlockPos to,
        String label,
        List<String> failures
    ) {
        if (!PrologueSiteBuilder.isWalkablyConnected(level, from, to)) {
            failures.add("not walkably connected: " + label
                + " (" + from.toShortString() + " -> " + to.toShortString() + ")");
        }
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
                sites.protectBlock(pos);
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
        // 1. Safe lowland deck (13x13) with full vertical clearance so in-place rebuilds remove any
        //    old floating slabs, elevated platforms, or stray blocks cleanly.
        fillBox(level, sites, origin.offset(0, -1, 0), origin.offset(12, -1, 12),
            Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        fillBox(level, sites, origin.offset(0, 0, 0), origin.offset(12, 0, 12),
            Blocks.POLISHED_ANDESITE.defaultBlockState());
        fillBox(level, sites, origin.offset(0, 1, 0), origin.offset(12, 11, 12),
            Blocks.AIR.defaultBlockState());

        // Low perimeter framing + subtle lighting (keeps natural watchtower silhouette intact if adjacent).
        for (int i = 0; i <= 12; i++) {
            if (i < 5 || i > 7) {
                setSiteBlock(level, sites, origin.offset(i, 1, 12), Blocks.STONE_BRICK_WALL.defaultBlockState());
            }
            if (i < 8) {
                setSiteBlock(level, sites, origin.offset(i, 1, 0), Blocks.STONE_BRICK_WALL.defaultBlockState());
            }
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
            setSiteBlock(level, sites, origin.offset(3, 3, 2), Blocks.LANTERN.defaultBlockState());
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

        // Stage 3: Lowland Bypass Inspection Terminal (south-west bench, L-01)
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
        setSiteBlock(level, sites, lowOrigin.offset(-1, 1, 0), Blocks.LANTERN.defaultBlockState());

        // Vertical Cog-Block Shaft + Climbable Rope connecting host console up into high platform floor
        BlockPos shaftBase = origin.offset(9, 1, 2);
        for (int dy = 0; dy < HIGH_TERMINAL_ELEVATION - 1; dy++) {
            BlockPos cogPos = shaftBase.above(dy);
            setSiteBlock(level, sites, cogPos, Chapter1Blocks.cogBlock().defaultBlockState());
            setSiteBlock(level, sites, shaftBase.offset(0, dy, 1), Chapter1Blocks.rope().defaultBlockState());
        }

        // Solid, continuous, flush east staircase from deck (11,0,11) up to high platform (11,6,4):
        // Step k (k=1..6) sits at (11, k, 11-k) facing NORTH, backed by solid stone bricks down to y=0,
        // with an east parapet wall and lanterns at x=12 so no step floats or has gaps.
        BlockState northStair = Blocks.STONE_BRICK_STAIRS.defaultBlockState()
            .setValue(StairBlock.FACING, Direction.NORTH);
        for (int step = 1; step <= HIGH_TERMINAL_ELEVATION; step++) {
            int z = STAIR_START_Z + 1 - step; // z = 10, 9, 8, 7, 6, 5
            // Solid foundation column beneath each stair tread
            fillBox(level, sites,
                origin.offset(STAIR_COLUMN_X, 0, z),
                origin.offset(STAIR_COLUMN_X, step - 1, z),
                Blocks.STONE_BRICKS.defaultBlockState());
            setSiteBlock(level, sites, origin.offset(STAIR_COLUMN_X, step, z), northStair);
            // Clear >= 4 blocks of headroom above each step
            fillBox(level, sites,
                origin.offset(STAIR_COLUMN_X, step + 1, z),
                origin.offset(STAIR_COLUMN_X, step + 4, z),
                Blocks.AIR.defaultBlockState());
            // East solid support + stone brick wall guardrail along x=12
            fillBox(level, sites,
                origin.offset(12, 0, z),
                origin.offset(12, step, z),
                Blocks.STONE_BRICKS.defaultBlockState());
            setSiteBlock(level, sites, origin.offset(12, step + 1, z),
                Blocks.STONE_BRICK_WALL.defaultBlockState());
            if (step == 2 || step == 5) {
                setSiteBlock(level, sites, origin.offset(12, step + 2, z),
                    Blocks.LANTERN.defaultBlockState());
            }
        }
        // Clear approach landing at foot of stairs (11, 1..4, 11)
        fillBox(level, sites, origin.offset(11, 1, 11), origin.offset(11, 4, 11),
            Blocks.AIR.defaultBlockState());

        // Upper platform at High Terminal (x=8..12, y=6, z=0..4; flush with Step 6 at (11,6,5)!)
        // Corner support pillars under upper platform (at x=8,z=0 and x=12,z=0 and x=12,z=4)
        fillBox(level, sites, origin.offset(8, 1, 0), origin.offset(8, HIGH_TERMINAL_ELEVATION - 1, 0),
            Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        fillBox(level, sites, origin.offset(12, 1, 0), origin.offset(12, HIGH_TERMINAL_ELEVATION - 1, 0),
            Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        fillBox(level, sites, origin.offset(12, 1, 4), origin.offset(12, HIGH_TERMINAL_ELEVATION - 1, 4),
            Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        // Upper floor at y = HIGH_TERMINAL_ELEVATION (y = 6), walkable standing height y = 7
        fillBox(level, sites,
            origin.offset(8, HIGH_TERMINAL_ELEVATION, 0),
            origin.offset(12, HIGH_TERMINAL_ELEVATION, 4),
            Blocks.POLISHED_ANDESITE.defaultBlockState());
        fillBox(level, sites,
            origin.offset(8, HIGH_TERMINAL_ELEVATION + 1, 0),
            origin.offset(12, HIGH_TERMINAL_ELEVATION + 4, 4),
            Blocks.AIR.defaultBlockState());
        // Safety railings along north and east edges of upper platform
        for (int x = 8; x <= 12; x++) {
            setSiteBlock(level, sites, origin.offset(x, HIGH_TERMINAL_ELEVATION + 1, 0),
                Blocks.STONE_BRICK_WALL.defaultBlockState());
        }
        for (int z = 1; z <= 4; z++) {
            setSiteBlock(level, sites, origin.offset(12, HIGH_TERMINAL_ELEVATION + 1, z),
                Blocks.STONE_BRICK_WALL.defaultBlockState());
        }
        setSiteBlock(level, sites, origin.offset(8, HIGH_TERMINAL_ELEVATION + 2, 0),
            Blocks.LANTERN.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(12, HIGH_TERMINAL_ELEVATION + 2, 0),
            Blocks.LANTERN.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(12, HIGH_TERMINAL_ELEVATION + 2, 4),
            Blocks.LANTERN.defaultBlockState());

        // Stage 3: Highland External Inspection Terminal (H-02) on north edge of upper platform,
        // leaving z=3..4 (x=8..11) completely unobstructed as a wide landing off the stairs.
        placeFixture(level, sites, Chapter1FixtureRole.S3_HIGH_CRANK, highOrigin.offset(0, 0, 0),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crank(), Direction.SOUTH));
        placeFixture(level, sites, Chapter1FixtureRole.S3_HIGH_REMOTE_SWITCH, highOrigin.offset(1, 0, 0),
            Blocks.LEVER.defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S3_HIGH_DISPLAY, highOrigin.offset(2, 0, 0),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.crystalDisplay(), Direction.SOUTH));
        placeFixture(level, sites, Chapter1FixtureRole.S3_HIGH_ILLUMINATOR, highOrigin.offset(3, 0, 0),
            Chapter1Blocks.redstoneIlluminator().defaultBlockState());
        placeFixture(level, sites, Chapter1FixtureRole.S3_HIGH_BULB, highOrigin.offset(3, 0, 1),
            Chapter1Blocks.copperBulb().defaultBlockState());
        Chapter1Blocks.setVoltageLossIndicator(level, highOrigin.offset(3, 0, 0), false);

        // Stage 3 (Hard): Opposite-end One-Way Relayer for Reverse Probe
        placeFixture(level, sites, Chapter1FixtureRole.S3_REVERSE_RELAYER, highOrigin.offset(0, 0, 1),
            Chapter1Blocks.withHorizontalFacing(Chapter1Blocks.relayer(), Direction.EAST));

        // Stage 3 & 4: Lowland Host Console & Sole Power Bus Panel (north-center bench, RLY-04)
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

        // Symbolic wayfinding signposts at key junctions (arrows + station codes, zero prose)
        placeSymbolicSign(level, sites, origin.offset(6, 1, 7),
            "RLY-04", "[S] ↓ L-01", "[E] ↑ H-02", "[N] ★");
        placeSymbolicSign(level, sites, origin.offset(10, 1, 11),
            "[N] ↑ H-02", "↑  ↑  ↑", "", "");
        placeSymbolicSign(level, sites, origin.offset(1, 1, 7),
            "L-01", "[N] ↑ RLY-04", "", "");
        placeSymbolicSign(level, sites, origin.offset(3, 1, 2),
            "RLY-04", "[E] ★", "", "");
        placeSymbolicSign(level, sites, origin.offset(9, HIGH_TERMINAL_ELEVATION + 1, 4),
            "H-02", "[S] ↓ RLY-04", "", "");
    }

    private static void placeSymbolicSign(
        ServerLevel level,
        Chapter1WorldSites sites,
        BlockPos pos,
        String line1,
        String line2,
        String line3,
        String line4
    ) {
        setSiteBlock(level, sites, pos, Blocks.OAK_SIGN.defaultBlockState());
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof SignBlockEntity sign) {
            SignText text = new SignText()
                .setMessage(0, Component.literal(line1))
                .setMessage(1, Component.literal(line2))
                .setMessage(2, Component.literal(line3))
                .setMessage(3, Component.literal(line4));
            sign.setText(text, true);
            sign.setText(text, false);
            sign.setWaxed(true);
            sign.setChanged();
        }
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
        loadChunk(level, xz);
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, xz.getX(), xz.getZ());
        int minSafeY = Math.max(level.getMinBuildHeight() + 12, 64);
        int maxSafeY = level.getMaxBuildHeight() - 24;
        int clamped = y <= level.getMinBuildHeight() + 2
            ? Math.min(minSafeY, maxSafeY)
            : Math.clamp(y, level.getMinBuildHeight() + 8, maxSafeY);
        return new BlockPos(xz.getX(), clamped, xz.getZ());
    }

    private static void loadChunk(ServerLevel level, BlockPos pos) {
        level.getChunk(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
    }

    private static void setSiteBlock(
        ServerLevel level,
        Chapter1WorldSites sites,
        BlockPos pos,
        BlockState state
    ) {
        level.setBlock(pos, state, Block.UPDATE_ALL);
        if (state.isAir()) {
            sites.unprotectBlock(pos);
        } else {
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
