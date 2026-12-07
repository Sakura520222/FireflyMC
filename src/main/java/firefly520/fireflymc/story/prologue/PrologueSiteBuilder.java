package firefly520.fireflymc.story.prologue;

import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import firefly520.fireflymc.story.chapter1.Chapter1Blocks;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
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
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Resolves natural modpack structures (Explorify Campsite/Guide Post, YUNG's Better Mineshafts)
 * first with strict distance and terrain/cavity validation, and constructs a fully connected,
 * walkable five-stage Prologue complex whenever natural structures are disabled, unreachable,
 * too close to bedrock, or occupied by players.
 *
 * <p>Binding always validates physical integrity (bedrock clearance, fixtures in place, and
 * 3D walkable connectivity from Stage 1 camp -> shaft stairwell -> Stage 2 forked mineshaft ->
 * Stage 3 acoustic gallery -> Stage 4 sluice/gatehouse -> Stage 5 surface radio).</p>
 */
public final class PrologueSiteBuilder {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final int STRUCTURE_SEARCH_CELL_RADIUS = 8;
    public static final int MAX_NATURAL_CAMP_DISTANCE = 256;
    public static final int MAX_NATURAL_MINE_DISTANCE = 48;
    public static final int MIN_BEDROCK_CLEARANCE = 10;
    public static final int DEFAULT_SHAFT_DEPTH = 16;
    public static final int MIN_SHAFT_DEPTH = 10;
    private static final int MAX_BFS_NODES = 12000;

    private PrologueSiteBuilder() {}

    /** Integrity verification result for a bound Prologue site complex. */
    public record IntegrityReport(boolean valid, List<String> failures) {
        public static IntegrityReport ok() {
            return new IntegrityReport(true, List.of());
        }

        public static IntegrityReport fail(List<String> failures) {
            return new IntegrityReport(false, List.copyOf(failures));
        }
    }

    /** Ensures all five Prologue sites exist, are connected, and pass integrity validation. */
    public static PrologueWorldSites ensureSitesBuilt(ServerLevel level, BlockPos anchorPos) {
        boolean structuresEnabled =
            level.getServer().getWorldData().worldGenOptions().generateStructures();
        return ensureSitesBuilt(level, anchorPos, structuresEnabled);
    }

    /**
     * Builds or validates the Prologue sites with explicit control over natural structure search
     * (used by tests to cover the guaranteed fallback path deterministically).
     */
    public static PrologueWorldSites ensureSitesBuilt(
        ServerLevel level,
        BlockPos anchorPos,
        boolean allowNaturalSearch
    ) {
        PrologueWorldSites sites = PrologueWorldSites.get(level.getServer());
        if (sites.isInitialized()) {
            IntegrityReport report = validateSiteIntegrity(level, sites);
            if (report.valid()) {
                return sites;
            }
            LOGGER.warn("[Prologue] Existing bound site failed integrity validation ({}); rebuilding.",
                String.join("; ", report.failures()));
            sites.clear();
        }

        Optional<BlockPos> naturalCamp = allowNaturalSearch
            ? findUnoccupiedStructure(level, anchorPos, List.of(
                PrologueIds.MOD_EXPLORIFY_CAMPSITE,
                PrologueIds.MOD_EXPLORIFY_GUIDE_COLD,
                PrologueIds.MOD_EXPLORIFY_GUIDE_WARM
            ))
            : Optional.empty();
        BlockPos campOrigin = naturalCamp.orElseGet(() -> findClearSurfaceOrigin(level, anchorPos, 28, 0));
        campOrigin = ensureSafeCampElevation(level, campOrigin);

        Optional<BlockPos> naturalMineHint = allowNaturalSearch
            ? findUnoccupiedStructureTag(level, campOrigin, List.of(
                PrologueIds.MOD_YUNG_MINESHAFTS_TAG,
                PrologueIds.VANILLA_MINESHAFT_TAG
            ))
            : Optional.empty();

        return buildAndValidate(
            level,
            sites,
            anchorPos,
            campOrigin,
            naturalCamp.isPresent(),
            naturalMineHint.orElse(null)
        );
    }

    /**
     * Testable entry point that accepts an injected natural mineshaft candidate (real or simulated)
     * and runs the exact production binding validation + fallback logic.
     */
    public static PrologueWorldSites ensureSitesBuiltWithNaturalMineCandidate(
        ServerLevel level,
        BlockPos anchorPos,
        @Nullable BlockPos naturalMineCandidate
    ) {
        PrologueWorldSites sites = PrologueWorldSites.get(level.getServer());
        sites.clear();
        BlockPos campOrigin = ensureSafeCampElevation(level, findClearSurfaceOrigin(level, anchorPos, 28, 0));
        return buildAndValidate(level, sites, anchorPos, campOrigin, false, naturalMineCandidate);
    }

    private static PrologueWorldSites buildAndValidate(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos anchorPos,
        BlockPos campOrigin,
        boolean usedNaturalCamp,
        @Nullable BlockPos naturalMineCandidate
    ) {
        int minUndergroundY = minUndergroundFloorY(level);
        Optional<BlockPos> validatedNaturalMine = naturalMineCandidate == null
            ? Optional.empty()
            : validateNaturalMineshaftCandidate(level, naturalMineCandidate, campOrigin, minUndergroundY);

        boolean usedNaturalMine = validatedNaturalMine.isPresent();
        if (naturalMineCandidate != null && !usedNaturalMine) {
            LOGGER.info("[Prologue] Rejected natural mineshaft candidate at {} (missing/unreachable/too low); using original fallback mineshaft.",
                naturalMineCandidate);
        }

        buildComplex(level, sites, campOrigin, usedNaturalCamp, usedNaturalMine, validatedNaturalMine.orElse(null));
        IntegrityReport report = validateSiteIntegrity(level, sites);
        if (report.valid()) {
            return sites;
        }

        // Binding = validation rule: if the natural-integrated layout failed integrity, rebuild
        // cleanly using the deterministic self-contained fallback layout and re-verify.
        LOGGER.warn("[Prologue] Site integrity validation failed ({}); falling back to self-contained site.",
            String.join("; ", report.failures()));
        sites.clear();
        BlockPos fallbackCamp = ensureSafeCampElevation(level, findClearSurfaceOrigin(level, anchorPos, 28, 0));
        buildComplex(level, sites, fallbackCamp, false, false, null);
        IntegrityReport fallbackReport = validateSiteIntegrity(level, sites);
        if (!fallbackReport.valid()) {
            LOGGER.error("[Prologue] Fallback site still reported integrity warnings: {}",
                String.join("; ", fallbackReport.failures()));
        }
        return sites;
    }

    private static void buildComplex(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos campOrigin,
        boolean usedNaturalCamp,
        boolean usedNaturalMine,
        @Nullable BlockPos validatedNaturalMine
    ) {
        int minUndergroundY = minUndergroundFloorY(level);
        int mineY = validatedNaturalMine != null
            ? Math.clamp(validatedNaturalMine.getY(), minUndergroundY, campOrigin.getY() - MIN_SHAFT_DEPTH)
            : Math.max(minUndergroundY, campOrigin.getY() - DEFAULT_SHAFT_DEPTH);
        int shaftDepth = campOrigin.getY() - mineY;

        // Default mineOrigin sits directly at the foot of Stage 1's east descending staircase.
        BlockPos defaultMineOrigin = new BlockPos(
            campOrigin.getX() + 15 + shaftDepth + 1,
            mineY,
            campOrigin.getZ() - 3
        );
        BlockPos mineOrigin = defaultMineOrigin;
        if (usedNaturalMine && validatedNaturalMine != null) {
            // Anchor Stage 2 near the validated natural mineshaft while keeping clear of the shaft stairs.
            int natX = Math.max(defaultMineOrigin.getX(), validatedNaturalMine.getX());
            int natZ = validatedNaturalMine.getZ() - 6;
            mineOrigin = new BlockPos(natX, mineY, natZ);
        }

        BlockPos galleryOrigin = mineOrigin.offset(24, 0, 2);
        BlockPos stage4Origin = galleryOrigin.offset(24, 0, 0);

        // Compute Stage 5 surface radio position flush with the top of Stage 4's ascending exit stairs.
        BlockPos approxRadioXZ = new BlockPos(stage4Origin.getX() + 14 + shaftDepth, 0, stage4Origin.getZ() + 6);
        BlockPos radioSurface = surfacePos(level, approxRadioXZ);
        int radioY = Math.max(stage4Origin.getY() + 8, Math.min(radioSurface.getY(), stage4Origin.getY() + 32));
        int exitClimb = radioY - stage4Origin.getY();
        BlockPos radioOrigin = new BlockPos(stage4Origin.getX() + 14 + exitClimb + 1, radioY, stage4Origin.getZ() + 3);

        buildStage1Camp(level, campOrigin, sites);
        BlockPos shaftBottom = buildStage1To2Shaft(level, sites, campOrigin, mineY);
        if (!mineOrigin.equals(defaultMineOrigin)) {
            buildHorizontalConnectorTunnel(
                level,
                sites,
                shaftBottom,
                new BlockPos(mineOrigin.getX(), mineY, mineOrigin.getZ() + 6)
            );
        }
        buildStage2Mineshaft(level, mineOrigin, usedNaturalMine, sites);
        buildCorridorX(level, sites, mineOrigin.offset(12, 0, 8), galleryOrigin.offset(0, 0, 6));
        buildStage3Gallery(level, galleryOrigin, sites);
        buildCorridorX(level, sites, galleryOrigin.offset(14, 0, 6), stage4Origin.offset(0, 0, 6));
        buildStage4SluiceAndDeck(level, stage4Origin, sites);
        buildStage4To5ExitStairs(level, sites, stage4Origin, radioY);
        buildStage5Radio(level, radioOrigin, Math.max(radioY + 6, radioSurface.getY() + 2), sites);

        // Record initialized origins before building arena slot 0 (which reads stage4Origin).
        sites.markInitialized(
            usedNaturalCamp,
            usedNaturalMine,
            campOrigin,
            mineOrigin,
            galleryOrigin,
            stage4Origin,
            radioOrigin
        );
        ensureArenaSlotBuilt(level, sites, 0);
    }

    /**
     * Self-healing safeguard: checks all bound Prologue fixtures (or only those for {@code stageNumber}
     * when {@code stageNumber > 0}) and silently rebuilds any that became air/missing.
     *
     * @return number of fixtures repaired
     */
    public static int repairMissingFixtures(
        ServerLevel level,
        PrologueWorldSites sites,
        int stageNumber
    ) {
        if (!sites.isInitialized()) {
            return 0;
        }
        int repaired = 0;
        for (Map.Entry<PrologueFixtureRole, BlockPos> entry : sites.allFixtures().entrySet()) {
            PrologueFixtureRole role = entry.getKey();
            if (stageNumber > 0 && role.stageNumber() != stageNumber) {
                continue;
            }
            if (role == PrologueFixtureRole.S3_WOOL_GAP_1 || role == PrologueFixtureRole.S3_WOOL_GAP_2) {
                continue;
            }
            BlockPos pos = entry.getValue();
            if (!level.isLoaded(pos)) {
                continue;
            }
            if (level.getBlockState(pos).isAir()) {
                level.setBlock(pos, defaultStateFor(role), Block.UPDATE_ALL);
                repopulateFixtureContent(level, role, pos);
                sites.protectBlock(pos);
                repaired++;
            }
        }
        return repaired;
    }

    public static int repairMissingFixtures(ServerLevel level, PrologueWorldSites sites) {
        return repairMissingFixtures(level, sites, 0);
    }

    private static BlockState defaultStateFor(PrologueFixtureRole role) {
        return switch (role) {
            case S1_CAMP_BOARD -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.EAST);
            case S1_INVERTED_SIGN -> Blocks.OAK_SIGN.defaultBlockState();
            case S1_PIER_LANDMARK -> Blocks.CHISELED_STONE_BRICKS.defaultBlockState();
            case S1_SLOPE_LANDMARK -> Blocks.POLISHED_ANDESITE.defaultBlockState();
            case S1_FORK_STAKE -> Blocks.OAK_FENCE.defaultBlockState();
            case S1_SHAFT_ENTRY -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.WEST);
            case S2_WORKBENCH_BOARD -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.SOUTH);
            case S2_BRAKE_EAST, S2_BRAKE_WEST -> Blocks.LEVER.defaultBlockState();
            case S2_BROKEN_SPUR -> Blocks.CRACKED_DEEPSLATE_BRICKS.defaultBlockState();
            case S2_PULLEY_CRANK -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.WEST);
            case S2_ECHO_VAULT -> Blocks.CHISELED_TUFF_BRICKS.defaultBlockState();
            case S3_WOOL_GAP_1, S3_WOOL_GAP_2 -> Blocks.AIR.defaultBlockState();
            case S3_TIMING_ARCHIVE -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.EAST);
            case S3_SCULK_TUNER -> Blocks.CALIBRATED_SCULK_SENSOR.defaultBlockState();
            case S3_FORWARD_CRANK -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.NORTH);
            case S3_REVERSE_RELAYER -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.relayer(), Direction.WEST);
            case S4_COMBAT_OBSERVE -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.NORTH);
            case S4_COMBAT_RETREAT -> Blocks.IRON_DOOR.defaultBlockState();
            case S4_COMBAT_COVER_CIRCUIT -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.NORTH);
            case S4_COMBAT_START_BELL -> Blocks.BELL.defaultBlockState();
            case S4_COMBAT_CORE_SAFETY -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.relayer(), Direction.NORTH);
            case S4_CORE_PEDESTAL_COMBAT, S4_CORE_PEDESTAL_SLUICE, S5_RADIO_CORE_SLOT ->
                Blocks.CHISELED_COPPER.defaultBlockState();
            case S4_SLUICE_PROTOTYPE -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.SOUTH);
            case S4_SLUICE_BACKFLOW_VALVE, S4_SLUICE_PULLEY_LOCK ->
                PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.SOUTH);
            case S4_SLUICE_WATER_GAUGE, S5_RADIO_DUAL_DISPLAY -> PrologueBlocks.crystalDisplay().defaultBlockState();
            case S4_SLUICE_BYPASS_VALVE -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.WEST);
            case S4_SLUICE_BACKFLOW_CHECK -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.relayer(), Direction.WEST);
            case S5_RADIO_PROBE_CRANK -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.SOUTH);
            case S5_RADIO_BACKUP_POWER -> PrologueBlocks.withHorizontalFacing(PrologueBlocks.relayer(), Direction.SOUTH);
            case S5_SURFACE_EXIT_LAMP -> Blocks.COPPER_BULB.defaultBlockState();
        };
    }

    private static void repopulateFixtureContent(ServerLevel level, PrologueFixtureRole role, BlockPos pos) {
        switch (role) {
            case S1_CAMP_BOARD -> Chapter1Blocks.populateNoticeBoard(
                level, pos, "I", "---", List.of("    ▲ [NE]\n[W] ✗ → [E] ↓\n    ↓ ↘ [SE]"));
            case S1_INVERTED_SIGN -> populateSign(level, pos, "← ✗", "━━ ✕ ━━", "↩ [E]", "");
            case S2_WORKBENCH_BOARD -> Chapter1Blocks.populateNoticeBoard(
                level, pos, "II", "---", List.of("1. [E] / [W] ⚙\n2. ⟳\n3. ★"));
            case S3_TIMING_ARCHIVE -> Chapter1Blocks.populateNoticeBoard(
                level, pos, "III", "---", List.of("[N] ■■\nA ● → B ○\n[A] → [B]"));
            case S4_SLUICE_PROTOTYPE -> Chapter1Blocks.populateNoticeBoard(
                level, pos, "IV-B", "---", List.of("1. ✕ ≈≈\n2. ⟳ ↑\n3. ↓ ▁\n4. ★\n5. →"));
            case S4_COMBAT_OBSERVE -> Chapter1Blocks.populateNoticeBoard(
                level, pos, "IV-A", "---", List.of("⚔ ✕\n⚒ ↓ → ↻ ★\n🔔 → ⚔"));
            default -> {}
        }
    }

    /**
     * Validates that a natural mineshaft candidate is close enough to Stage 1, loaded, above the
     * bedrock safety floor, below the camp surface, unoccupied by players, and actually contains a
     * mineshaft structure start or genuine underground mineshaft cavity.
     */
    public static Optional<BlockPos> validateNaturalMineshaftCandidate(
        ServerLevel level,
        BlockPos candidate,
        BlockPos campOrigin,
        int minUndergroundY
    ) {
        if (!isInsideBorderWithMargin(level, candidate, 48)) {
            return Optional.empty();
        }
        double dx = candidate.getX() - campOrigin.getX();
        double dz = candidate.getZ() - campOrigin.getZ();
        if (dx * dx + dz * dz > (double) MAX_NATURAL_MINE_DISTANCE * MAX_NATURAL_MINE_DISTANCE) {
            return Optional.empty();
        }

        int maxMineY = campOrigin.getY() - MIN_SHAFT_DEPTH;
        if (maxMineY < minUndergroundY) {
            return Optional.empty();
        }

        ChunkAccess chunk = level.getChunk(
            SectionPos.blockToSectionCoord(candidate.getX()),
            SectionPos.blockToSectionCoord(candidate.getZ())
        );

        // 1. Check real StructureStart matching YUNG's Better Mineshafts or vanilla mineshaft tags.
        Integer verifiedY = findMineshaftStructureFloorY(level, chunk, minUndergroundY, maxMineY);
        // 2. Also accept a verified physical mineshaft cavity (3+ air column with planks/rails/fences)
        //    so injected/simulated natural mineshafts in tests or modpacks work identically.
        if (verifiedY == null) {
            verifiedY = scanPhysicalMineshaftCavityY(level, candidate, minUndergroundY, maxMineY);
        }
        if (verifiedY == null) {
            return Optional.empty();
        }

        BlockPos resolved = new BlockPos(candidate.getX(), verifiedY, candidate.getZ());
        if (isAreaOccupiedByPlayer(level, resolved, 6)) {
            return Optional.empty();
        }
        return Optional.of(resolved);
    }

    @Nullable
    private static Integer findMineshaftStructureFloorY(
        ServerLevel level,
        ChunkAccess chunk,
        int minY,
        int maxY
    ) {
        Registry<Structure> registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        TagKey<Structure> yungTag = TagKey.create(Registries.STRUCTURE, PrologueIds.MOD_YUNG_MINESHAFTS_TAG);
        TagKey<Structure> vanillaTag = TagKey.create(Registries.STRUCTURE, PrologueIds.VANILLA_MINESHAFT_TAG);
        for (Map.Entry<Structure, StructureStart> entry : chunk.getAllStarts().entrySet()) {
            StructureStart start = entry.getValue();
            if (start == null || !start.isValid()) {
                continue;
            }
            Optional<Holder.Reference<Structure>> holder = registry.getResourceKey(entry.getKey())
                .flatMap(registry::getHolder);
            boolean matchesTag = holder.isPresent()
                && (holder.get().is(yungTag) || holder.get().is(vanillaTag));
            if (!matchesTag) {
                continue;
            }
            BoundingBox box = start.getBoundingBox();
            int floorY = Math.clamp(box.minY() + 1, minY, maxY);
            if (box.minY() <= maxY && box.maxY() >= minY + 3) {
                return floorY;
            }
        }
        return null;
    }

    @Nullable
    private static Integer scanPhysicalMineshaftCavityY(
        ServerLevel level,
        BlockPos center,
        int minY,
        int maxY
    ) {
        for (int y = maxY; y >= minY; y--) {
            BlockPos probe = new BlockPos(center.getX(), y, center.getZ());
            if (!isSupport(level, probe, level.getBlockState(probe))) {
                continue;
            }
            if (!isPassable(level, probe.above(), level.getBlockState(probe.above()))
                || !isPassable(level, probe.above(2), level.getBlockState(probe.above(2)))
                || !isPassable(level, probe.above(3), level.getBlockState(probe.above(3)))) {
                continue;
            }
            if (hasNearbyMineshaftMarkerBlocks(level, probe.above(), 5)) {
                return y;
            }
        }
        return null;
    }

    private static boolean hasNearbyMineshaftMarkerBlocks(ServerLevel level, BlockPos center, int radius) {
        int markers = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -1; dy <= 3; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    BlockState state = level.getBlockState(center.offset(dx, dy, dz));
                    if (state.is(BlockTags.PLANKS)
                        || state.is(BlockTags.FENCES)
                        || state.is(BlockTags.RAILS)
                        || state.is(Blocks.CHAIN)) {
                        markers++;
                        if (markers >= 4) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * Verifies that all bound Prologue sites are safely above bedrock, contain their required
     * fixture blocks, and have real walkable paths connecting Stage 1 -> Stage 2 -> Stage 3 ->
     * Stage 4 -> Stage 5.
     */
    public static IntegrityReport validateSiteIntegrity(ServerLevel level, PrologueWorldSites sites) {
        List<String> failures = new ArrayList<>();
        if (!sites.isInitialized()) {
            return IntegrityReport.fail(List.of("sites not initialized"));
        }

        Optional<BlockPos> campOpt = sites.campOrigin();
        Optional<BlockPos> mineOpt = sites.mineOrigin();
        Optional<BlockPos> galleryOpt = sites.galleryOrigin();
        Optional<BlockPos> stage4Opt = sites.stage4Origin();
        Optional<BlockPos> radioOpt = sites.radioOrigin();
        if (campOpt.isEmpty() || mineOpt.isEmpty() || galleryOpt.isEmpty()
            || stage4Opt.isEmpty() || radioOpt.isEmpty()) {
            return IntegrityReport.fail(List.of("missing stage origin(s)"));
        }

        BlockPos camp = campOpt.get();
        BlockPos mine = mineOpt.get();
        BlockPos gallery = galleryOpt.get();
        BlockPos stage4 = stage4Opt.get();
        BlockPos radio = radioOpt.get();

        int minSafeY = level.getMinBuildHeight() + 6;
        if (camp.getY() < minSafeY + MIN_SHAFT_DEPTH) {
            failures.add("campOrigin too low (" + camp.getY() + ")");
        }
        if (mine.getY() < minSafeY) {
            failures.add("mineOrigin too close to bedrock (" + mine.getY() + ")");
        }
        if (mine.getY() > camp.getY() - MIN_SHAFT_DEPTH) {
            failures.add("mineOrigin not underground below camp (campY=" + camp.getY()
                + ", mineY=" + mine.getY() + ")");
        }
        if (gallery.getY() < minSafeY || stage4.getY() < minSafeY || radio.getY() < minSafeY) {
            failures.add("underground/surface stage below bedrock floor");
        }

        // Verify all bound fixtures exist and have non-air blocks (except S3 wool gaps which start air).
        for (PrologueFixtureRole role : PrologueFixtureRole.values()) {
            Optional<BlockPos> posOpt = sites.posOf(role);
            if (posOpt.isEmpty()) {
                failures.add("missing fixture binding: " + role.name());
                continue;
            }
            BlockPos pos = posOpt.get();
            level.getChunk(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
            if (role != PrologueFixtureRole.S3_WOOL_GAP_1 && role != PrologueFixtureRole.S3_WOOL_GAP_2) {
                if (level.getBlockState(pos).isAir()) {
                    failures.add("missing block at fixture " + role.name() + " @" + pos);
                }
            }
        }
        if (!failures.isEmpty()) {
            return IntegrityReport.fail(failures);
        }

        // Verify actual mineshaft air space below entrance / inside Stage 2 chamber.
        int mineAirBlocks = 0;
        for (int dx = 1; dx <= 11; dx++) {
            for (int dy = 1; dy <= 3; dy++) {
                for (int dz = 1; dz <= 11; dz++) {
                    if (level.getBlockState(mine.offset(dx, dy, dz)).isAir()) {
                        mineAirBlocks++;
                    }
                }
            }
        }
        if (mineAirBlocks < 120) {
            failures.add("Stage 2 mineshaft interior cavity too small (" + mineAirBlocks + " air blocks)");
        }

        // Real 3D walkability checks across all stages and key branches.
        checkWalkable(level, sites, PrologueFixtureRole.S1_CAMP_BOARD, PrologueFixtureRole.S1_SHAFT_ENTRY,
            "Stage 1 camp board -> shaft entry", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S1_CAMP_BOARD, PrologueFixtureRole.S1_INVERTED_SIGN,
            "Stage 1 camp board -> west broken-rail sign", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S1_CAMP_BOARD, PrologueFixtureRole.S1_PIER_LANDMARK,
            "Stage 1 camp board -> northeast pier", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S1_SHAFT_ENTRY, PrologueFixtureRole.S2_WORKBENCH_BOARD,
            "Stage 1 shaft entry -> Stage 2 mineshaft workbench", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S2_WORKBENCH_BOARD, PrologueFixtureRole.S2_BRAKE_EAST,
            "Stage 2 workbench -> east brake lever", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S2_WORKBENCH_BOARD, PrologueFixtureRole.S2_BRAKE_WEST,
            "Stage 2 workbench -> west brake lever", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S2_WORKBENCH_BOARD, PrologueFixtureRole.S2_PULLEY_CRANK,
            "Stage 2 workbench -> center pulley", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S2_WORKBENCH_BOARD, PrologueFixtureRole.S2_ECHO_VAULT,
            "Stage 2 workbench -> Echo Vault", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S2_ECHO_VAULT, PrologueFixtureRole.S3_TIMING_ARCHIVE,
            "Stage 2 Echo Vault -> Stage 3 acoustic gallery", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S3_TIMING_ARCHIVE, PrologueFixtureRole.S4_COMBAT_OBSERVE,
            "Stage 3 gallery -> Stage 4 lower deck", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S4_COMBAT_OBSERVE, PrologueFixtureRole.S4_SLUICE_PROTOTYPE,
            "Stage 4 lower deck -> upper sluice catwalk", failures);
        checkWalkable(level, sites, PrologueFixtureRole.S4_COMBAT_OBSERVE, PrologueFixtureRole.S5_RADIO_CORE_SLOT,
            "Stage 4 exit -> Stage 5 surface radio", failures);

        return failures.isEmpty() ? IntegrityReport.ok() : IntegrityReport.fail(failures);
    }

    private static void checkWalkable(
        ServerLevel level,
        PrologueWorldSites sites,
        PrologueFixtureRole fromRole,
        PrologueFixtureRole toRole,
        String label,
        List<String> failures
    ) {
        Optional<BlockPos> fromOpt = sites.posOf(fromRole);
        Optional<BlockPos> toOpt = sites.posOf(toRole);
        if (fromOpt.isEmpty() || toOpt.isEmpty()) {
            failures.add(label + ": missing role pos");
            return;
        }
        if (!isWalkablyConnected(level, fromOpt.get(), toOpt.get())) {
            failures.add("not walkably connected: " + label
                + " (" + fromOpt.get().toShortString() + " -> " + toOpt.get().toShortString() + ")");
        }
    }

    /**
     * 3D player-walkability BFS between two world positions (using standable positions adjacent to
     * each target block, supporting flat walking, ±1 step-up/step-down stairs, and ladders).
     */
    public static boolean isWalkablyConnected(ServerLevel level, BlockPos fromTarget, BlockPos toTarget) {
        List<BlockPos> starts = findAdjacentStandPositions(level, fromTarget);
        Set<BlockPos> goals = new HashSet<>(findAdjacentStandPositions(level, toTarget));
        if (starts.isEmpty() || goals.isEmpty()) {
            return false;
        }

        Queue<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> visited = new HashSet<>();
        for (BlockPos s : starts) {
            if (goals.contains(s)) {
                return true;
            }
            if (visited.add(s)) {
                queue.add(s);
            }
        }

        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        int explored = 0;
        while (!queue.isEmpty() && explored < MAX_BFS_NODES) {
            BlockPos curr = queue.poll();
            explored++;

            for (int[] d : dirs) {
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos next = curr.offset(d[0], dy, d[1]);
                    if (visited.contains(next)) {
                        continue;
                    }
                    if (!isStandable(level, next)) {
                        continue;
                    }
                    // Stepping up 1 requires headroom above current position so player does not bonk ceiling.
                    if (dy == 1 && !isPassable(level, curr.above(2), level.getBlockState(curr.above(2)))) {
                        continue;
                    }
                    // Stepping down 1 requires headroom at next's upper block.
                    if (dy == -1 && !isPassable(level, next.above(2), level.getBlockState(next.above(2)))) {
                        continue;
                    }
                    if (goals.contains(next)) {
                        return true;
                    }
                    visited.add(next);
                    queue.add(next);
                }
            }
        }
        return false;
    }

    private static List<BlockPos> findAdjacentStandPositions(ServerLevel level, BlockPos target) {
        List<BlockPos> result = new ArrayList<>();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (Math.abs(dx) + Math.abs(dz) > 2) {
                    continue;
                }
                for (int dy = -1; dy <= 1; dy++) {
                    BlockPos candidate = target.offset(dx, dy, dz);
                    if (isStandable(level, candidate)) {
                        result.add(candidate.immutable());
                    }
                }
            }
        }
        return result;
    }

    private static boolean isStandable(ServerLevel level, BlockPos feetPos) {
        if (feetPos.getY() <= level.getMinBuildHeight() + 1 || feetPos.getY() >= level.getMaxBuildHeight() - 2) {
            return false;
        }
        level.getChunk(SectionPos.blockToSectionCoord(feetPos.getX()), SectionPos.blockToSectionCoord(feetPos.getZ()));
        BlockPos belowPos = feetPos.below();
        BlockPos headPos = feetPos.above();
        BlockState below = level.getBlockState(belowPos);
        BlockState feet = level.getBlockState(feetPos);
        BlockState head = level.getBlockState(headPos);
        return isSupport(level, belowPos, below)
            && isPassable(level, feetPos, feet)
            && isPassable(level, headPos, head);
    }

    private static boolean isPassable(ServerLevel level, BlockPos pos, BlockState state) {
        return state.isAir()
            || state.is(BlockTags.RAILS)
            || state.is(BlockTags.SIGNS)
            || state.is(BlockTags.ALL_SIGNS)
            || state.is(BlockTags.WOOL_CARPETS)
            || state.is(BlockTags.PRESSURE_PLATES)
            || state.is(Blocks.TORCH)
            || state.is(Blocks.WALL_TORCH)
            || state.is(Blocks.SOUL_TORCH)
            || state.is(Blocks.LEVER)
            || state.is(Blocks.REDSTONE_WIRE)
            || state.getCollisionShape(level, pos).isEmpty();
    }

    private static boolean isSupport(ServerLevel level, BlockPos pos, BlockState state) {
        return !state.isAir()
            && !state.getFluidState().isSource()
            && (state.is(BlockTags.STAIRS)
                || state.is(BlockTags.SLABS)
                || !state.getCollisionShape(level, pos).isEmpty());
    }

    public static final BlockPos ARENA_RETREAT_LEVER_OFFSET = new BlockPos(4, 1, 1);
    public static final BlockPos ARENA_EXIT_GATE_CENTER_OFFSET = new BlockPos(7, 1, 0);

    public static BlockPos arenaRetreatLeverPos(BlockPos slotOrigin) {
        return slotOrigin.offset(ARENA_RETREAT_LEVER_OFFSET);
    }

    public static BlockPos arenaExitGateCenter(BlockPos slotOrigin) {
        return slotOrigin.offset(ARENA_EXIT_GATE_CENTER_OFFSET);
    }

    public static boolean isInsideArenaSlot(BlockPos pos, BlockPos slotOrigin) {
        int dx = pos.getX() - slotOrigin.getX();
        int dy = pos.getY() - slotOrigin.getY();
        int dz = pos.getZ() - slotOrigin.getZ();
        return dx >= 1 && dx <= 15 && dy >= 1 && dy <= 7 && dz >= 1 && dz <= 15;
    }

    /** Opens (AIR) or seals (IRON_BARS) an arena slot's physical north exit gate back to Stage 4. */
    public static void setArenaExitGateOpen(ServerLevel level, BlockPos slotOrigin, boolean open) {
        BlockState gateState = open
            ? Blocks.AIR.defaultBlockState()
            : Blocks.IRON_BARS.defaultBlockState();
        for (int dx = 6; dx <= 8; dx++) {
            for (int dy = 1; dy <= 3; dy++) {
                BlockPos gatePos = slotOrigin.offset(dx, dy, 0);
                if (level.isLoaded(gatePos)) {
                    level.setBlock(gatePos, gateState, Block.UPDATE_ALL);
                }
            }
        }
    }

    /** Allocates or retrieves a reusable controlled Stage 4 Gatehouse arena slot (auto-upgrading legacy boxes). */
    public static BlockPos ensureArenaSlotBuilt(
        ServerLevel level,
        PrologueWorldSites sites,
        int slotIndex
    ) {
        BlockPos base = sites.stage4Origin()
            .orElseGet(() -> new BlockPos(0, Math.max(level.getMinBuildHeight() + 20, 36), 0));
        Optional<BlockPos> existing = sites.arenaSlot(slotIndex);
        if (existing.isPresent()) {
            BlockPos slotOrigin = existing.get();
            BlockPos retreatPos = arenaRetreatLeverPos(slotOrigin);
            BlockPos stage4Door = base.offset(7, 1, 10);
            level.getChunk(SectionPos.blockToSectionCoord(retreatPos.getX()),
                SectionPos.blockToSectionCoord(retreatPos.getZ()));
            level.getChunk(SectionPos.blockToSectionCoord(stage4Door.getX()),
                SectionPos.blockToSectionCoord(stage4Door.getZ()));
            boolean hasRetreatLever = level.getBlockState(retreatPos).is(Blocks.LEVER);
            boolean hasStage4Door = level.getBlockState(stage4Door).isAir();
            if (hasRetreatLever && hasStage4Door) {
                return slotOrigin;
            }
            LOGGER.info("[Prologue] Upgrading legacy Stage 4 arena slot #{} at {} with retreat switch & walkable exit corridor",
                slotIndex, slotOrigin.toShortString());
            buildGatehouseArenaSlot(level, sites, base, slotIndex, slotOrigin);
            return slotOrigin;
        }
        // Space slots 28 blocks apart along +Z so concurrent encounters never overlap.
        BlockPos slotOrigin = base.offset(0, 0, 26 + slotIndex * 28);
        buildGatehouseArenaSlot(level, sites, base, slotIndex, slotOrigin);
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

    // ---- Stage 1: Windbreak Camp (Spread-Out Walkable Outdoor Camp + Real Shaft Entrance) ----

    private static void buildStage1Camp(
        ServerLevel level,
        BlockPos origin,
        PrologueWorldSites sites
    ) {
        // 1. Central camp pad (7x7) with clear air above
        fillBox(level, sites, origin.offset(0, -1, 0), origin.offset(6, 0, 6), Blocks.COBBLESTONE.defaultBlockState());
        fillBox(level, sites, origin.offset(0, 1, 0), origin.offset(6, 6, 6), Blocks.AIR.defaultBlockState());

        // Campfire + notice board (symbolic diagram only; localized text via chat + Field Notes)
        BlockPos campBoard = origin.offset(2, 1, 3);
        placeFixture(level, sites, PrologueFixtureRole.S1_CAMP_BOARD, campBoard,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.EAST));
        Chapter1Blocks.populateNoticeBoard(
            level, campBoard, "I", "---",
            List.of("    ▲ [NE]\n[W] ✗ → [E] ↓\n    ↓ ↘ [SE]")
        );
        setSiteBlock(level, sites, origin.offset(3, 1, 2), Blocks.CAMPFIRE.defaultBlockState());
        placeSymbolicSign(level, sites, origin.offset(4, 1, 3), "▲ [NE]  ↘ [SE]", "[W] ✗", "[E] → ↓", "");

        // 2. West Broken-Rail Short Loop (10 blocks west + return loop back to camp)
        fillBox(level, sites, origin.offset(-11, -1, 2), origin.offset(-1, 0, 8), Blocks.COBBLESTONE.defaultBlockState());
        fillBox(level, sites, origin.offset(-11, 1, 2), origin.offset(-1, 5, 8), Blocks.AIR.defaultBlockState());
        // Broken west rail track going from (-1, 1, 3) to (-9, 1, 3) and curving south to (-9, 1, 5)
        for (int x = -1; x >= -9; x--) {
            if (x != -6) { // visible rail gap
                setSiteBlock(level, sites, origin.offset(x, 1, 3), Blocks.RAIL.defaultBlockState());
            }
        }
        setSiteBlock(level, sites, origin.offset(-9, 1, 4), Blocks.RAIL.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(-9, 1, 5), Blocks.RAIL.defaultBlockState());
        // Collapsed rubble dead-end blocking west rail
        fillBox(level, sites, origin.offset(-11, 1, 2), origin.offset(-10, 3, 7), Blocks.CRACKED_STONE_BRICKS.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(-10, 2, 4), Blocks.GRAVEL.defaultBlockState());
        // Return loop walkway along z=7 back to central camp
        for (int x = -8; x <= 0; x++) {
            setSiteBlock(level, sites, origin.offset(x, 0, 7), Blocks.MOSSY_COBBLESTONE.defaultBlockState());
        }
        placeSymbolicSign(level, sites, origin.offset(-1, 1, 2), "← [W] ?", "━━ ✕ ━━", "", "");
        BlockPos signPos = origin.offset(-8, 1, 6);
        placeFixture(level, sites, PrologueFixtureRole.S1_INVERTED_SIGN, signPos,
            Blocks.OAK_SIGN.defaultBlockState());
        populateSign(level, signPos, "← ✗", "━━ ✕ ━━", "↩ [E]", "");

        // 3. Northeast Stone Bridge Pier (~12 blocks NE of camp board)
        fillBox(level, sites, origin.offset(5, -1, -9), origin.offset(12, 0, 0), Blocks.COBBLESTONE.defaultBlockState());
        fillBox(level, sites, origin.offset(5, 1, -9), origin.offset(12, 6, 0), Blocks.AIR.defaultBlockState());
        fillBox(level, sites, origin.offset(10, 1, -9), origin.offset(11, 4, -8), Blocks.MOSSY_STONE_BRICKS.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(10, 5, -8), Blocks.LANTERN.defaultBlockState());
        BlockPos pierPos = origin.offset(10, 1, -7);
        placeFixture(level, sites, PrologueFixtureRole.S1_PIER_LANDMARK, pierPos,
            Blocks.CHISELED_STONE_BRICKS.defaultBlockState());
        placeSymbolicSign(level, sites, origin.offset(11, 1, -7), "▲", "→ [E] ↓", "", "");

        // 4. Southeast Sloped Drainage Channel (~11 blocks SE of camp board)
        fillBox(level, sites, origin.offset(5, -1, 6), origin.offset(13, 0, 11), Blocks.COBBLESTONE.defaultBlockState());
        fillBox(level, sites, origin.offset(5, 1, 6), origin.offset(13, 5, 11), Blocks.AIR.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(9, 0, 9),
            Blocks.STONE_BRICK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.WEST));
        setSiteBlock(level, sites, origin.offset(10, 0, 9),
            Blocks.STONE_BRICK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.WEST));
        BlockPos slopePos = origin.offset(11, 1, 9);
        placeFixture(level, sites, PrologueFixtureRole.S1_SLOPE_LANDMARK, slopePos,
            Blocks.POLISHED_ANDESITE.defaultBlockState());
        placeSymbolicSign(level, sites, origin.offset(11, 1, 8), "↘ [E]", "↓", "", "");

        // 5. South Collapsed Fork (~10 blocks south of camp board; Hard cross-check)
        fillBox(level, sites, origin.offset(1, -1, 7), origin.offset(5, 0, 14), Blocks.COBBLESTONE.defaultBlockState());
        fillBox(level, sites, origin.offset(1, 1, 7), origin.offset(5, 5, 14), Blocks.AIR.defaultBlockState());
        fillBox(level, sites, origin.offset(1, 1, 13), origin.offset(5, 3, 14), Blocks.CRACKED_DEEPSLATE_BRICKS.defaultBlockState());
        BlockPos forkPos = origin.offset(3, 1, 12);
        placeFixture(level, sites, PrologueFixtureRole.S1_FORK_STAKE, forkPos,
            Blocks.OAK_FENCE.defaultBlockState());
        placeSymbolicSign(level, sites, origin.offset(2, 1, 12), "↓ ✗", "↑ → [E]", "", "");

        // 6. East Walkway + Maintenance Shaft Entrance House
        fillBox(level, sites, origin.offset(7, -1, 1), origin.offset(15, 0, 5), Blocks.STONE_BRICKS.defaultBlockState());
        fillBox(level, sites, origin.offset(7, 1, 1), origin.offset(15, 5, 5), Blocks.AIR.defaultBlockState());
        // Stone minehead portal pillars & lintel framing the east descent
        for (int y = 1; y <= 4; y++) {
            setSiteBlock(level, sites, origin.offset(13, y, 1), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            setSiteBlock(level, sites, origin.offset(13, y, 5), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            setSiteBlock(level, sites, origin.offset(15, y, 1), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            setSiteBlock(level, sites, origin.offset(15, y, 5), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        }
        fillBox(level, sites, origin.offset(13, 5, 1), origin.offset(15, 5, 5), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(13, 4, 3), Blocks.LANTERN.defaultBlockState());

        BlockPos entryPos = origin.offset(14, 1, 2);
        placeFixture(level, sites, PrologueFixtureRole.S1_SHAFT_ENTRY, entryPos,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.WEST));
        placeSymbolicSign(level, sites, origin.offset(14, 1, 4), "→ ↓ II", "[E] ↓", "", "");
    }

    /**
     * Builds an enclosed, lit, smoothly walkable descending stone staircase tunnel from Stage 1's
     * east entrance house straight down to {@code mineY}.
     *
     * @return floor center position at the bottom of the shaft (flush with Stage 2's west doorway)
     */
    private static BlockPos buildStage1To2Shaft(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos campOrigin,
        int mineY
    ) {
        int depth = campOrigin.getY() - mineY;
        int startX = campOrigin.getX() + 15;
        int centerZ = campOrigin.getZ() + 3;

        for (int step = 0; step <= depth; step++) {
            int x = startX + step;
            int floorY = campOrigin.getY() - step;

            // Solid deepslate outer shell (z-2..z+2, floorY-1..floorY+5)
            for (int dz = -2; dz <= 2; dz++) {
                setSiteBlock(level, sites, new BlockPos(x, floorY - 1, centerZ + dz),
                    Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                setSiteBlock(level, sites, new BlockPos(x, floorY + 5, centerZ + dz),
                    Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                if (Math.abs(dz) == 2) {
                    for (int dy = 0; dy <= 4; dy++) {
                        setSiteBlock(level, sites, new BlockPos(x, floorY + dy, centerZ + dz),
                            Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                    }
                }
            }
            // Walkable 3-wide step floor (stairs on slope steps, flat stone on landings)
            BlockState stepFloor = (step == 0 || step == depth)
                ? Blocks.STONE_BRICKS.defaultBlockState()
                : Blocks.STONE_BRICK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.WEST);
            for (int dz = -1; dz <= 1; dz++) {
                setSiteBlock(level, sites, new BlockPos(x, floorY, centerZ + dz), stepFloor);
                for (int dy = 1; dy <= 4; dy++) {
                    setSiteBlock(level, sites, new BlockPos(x, floorY + dy, centerZ + dz),
                        Blocks.AIR.defaultBlockState());
                }
            }
            // Recessed lighting every 4 steps
            if (step % 4 == 0) {
                setSiteBlock(level, sites, new BlockPos(x, floorY + 2, centerZ - 2),
                    Blocks.SHROOMLIGHT.defaultBlockState());
            }
        }

        return new BlockPos(startX + depth, mineY, centerZ);
    }

    /** Carves an L-shaped lit horizontal deepslate connector tunnel at constant Y. */
    private static void buildHorizontalConnectorTunnel(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos fromFloor,
        BlockPos toFloor
    ) {
        int y = fromFloor.getY();
        int x1 = fromFloor.getX();
        int z1 = fromFloor.getZ();
        int x2 = toFloor.getX();
        int z2 = toFloor.getZ();

        int stepX = x2 >= x1 ? 1 : -1;
        for (int x = x1; x != x2 + stepX; x += stepX) {
            carveTunnelSliceZ(level, sites, x, y, z1);
        }
        int stepZ = z2 >= z1 ? 1 : -1;
        for (int z = z1; z != z2 + stepZ; z += stepZ) {
            carveTunnelSliceX(level, sites, x2, y, z);
        }
    }

    private static void carveTunnelSliceZ(
        ServerLevel level,
        PrologueWorldSites sites,
        int x,
        int y,
        int centerZ
    ) {
        for (int dz = -2; dz <= 2; dz++) {
            setSiteBlock(level, sites, new BlockPos(x, y, centerZ + dz), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            setSiteBlock(level, sites, new BlockPos(x, y + 4, centerZ + dz), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            for (int dy = 1; dy <= 3; dy++) {
                BlockState state = Math.abs(dz) == 2
                    ? Blocks.DEEPSLATE_BRICKS.defaultBlockState()
                    : Blocks.AIR.defaultBlockState();
                setSiteBlock(level, sites, new BlockPos(x, y + dy, centerZ + dz), state);
            }
        }
        if (Math.floorMod(x, 6) == 0) {
            setSiteBlock(level, sites, new BlockPos(x, y + 2, centerZ - 2), Blocks.SHROOMLIGHT.defaultBlockState());
        }
    }

    private static void carveTunnelSliceX(
        ServerLevel level,
        PrologueWorldSites sites,
        int centerX,
        int y,
        int z
    ) {
        for (int dx = -2; dx <= 2; dx++) {
            setSiteBlock(level, sites, new BlockPos(centerX + dx, y, z), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            setSiteBlock(level, sites, new BlockPos(centerX + dx, y + 4, z), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            for (int dy = 1; dy <= 3; dy++) {
                BlockState state = Math.abs(dx) == 2
                    ? Blocks.DEEPSLATE_BRICKS.defaultBlockState()
                    : Blocks.AIR.defaultBlockState();
                setSiteBlock(level, sites, new BlockPos(centerX + dx, y + dy, z), state);
            }
        }
        if (Math.floorMod(z, 6) == 0) {
            setSiteBlock(level, sites, new BlockPos(centerX - 2, y + 2, z), Blocks.SHROOMLIGHT.defaultBlockState());
        }
    }

    // ---- Stage 2: Real Forked Mineshaft & Echo Vault ----

    private static void buildStage2Mineshaft(
        ServerLevel level,
        BlockPos origin,
        boolean openToNaturalMine,
        PrologueWorldSites sites
    ) {
        // 1. Central Mineshaft Hub & Workbench Chamber (13x6x13)
        buildHollowRoom(level, sites, origin, 13, 6, 13, Blocks.DEEPSLATE_BRICKS.defaultBlockState());

        // West entrance doorway connecting from Stage 1's shaft stairwell (z=5..7)
        openDoorwayX(level, sites, origin.offset(0, 1, 6));
        // Timber mine arch accents + ceiling lanterns
        setSiteBlock(level, sites, origin.offset(3, 4, 3), Blocks.LANTERN.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(9, 4, 3), Blocks.LANTERN.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(3, 4, 9), Blocks.LANTERN.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(9, 4, 9), Blocks.LANTERN.defaultBlockState());

        // Junction wayfinding sign right inside the entrance
        placeSymbolicSign(level, sites, origin.offset(2, 1, 4), "← ↑ I", "[E] ⚙  [W] ⚙", "[S] ✗", "[E] → III");

        // Workbench room with symbolic route & brake board
        BlockPos benchBoard = origin.offset(3, 1, 2);
        placeFixture(level, sites, PrologueFixtureRole.S2_WORKBENCH_BOARD, benchBoard,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.SOUTH));
        Chapter1Blocks.populateNoticeBoard(
            level, benchBoard, "II", "---",
            List.of("1. [E] / [W] ⚙\n2. ⟳\n3. ★")
        );
        setSiteBlock(level, sites, origin.offset(4, 1, 2), Blocks.CRAFTING_TABLE.defaultBlockState());

        // 2. Real East Branch Tunnel (runs EAST 10 blocks from hub NE opening, z=1..5)
        openDoorwayX(level, sites, origin.offset(12, 1, 3));
        buildMineBranchX(level, sites, origin.offset(13, 0, 3), 10, 1);
        placeSymbolicSign(level, sites, origin.offset(11, 1, 2), "[E] ⚙ →", "", "", "");
        placeFixture(level, sites, PrologueFixtureRole.S2_BRAKE_EAST, origin.offset(21, 1, 3),
            Blocks.LEVER.defaultBlockState());

        // 3. Real West Branch Tunnel (runs WEST 10 blocks from hub SW opening, z=8..12)
        openDoorwayX(level, sites, origin.offset(0, 1, 10));
        buildMineBranchX(level, sites, origin.offset(-1, 0, 10), 10, -1);
        placeSymbolicSign(level, sites, origin.offset(2, 1, 9), "← [W] ⚙", "", "", "");
        placeFixture(level, sites, PrologueFixtureRole.S2_BRAKE_WEST, origin.offset(-9, 1, 10),
            Blocks.LEVER.defaultBlockState());

        // 4. Real South Collapsed Spur (runs SOUTH 7 blocks from hub south wall, Hard cross-check)
        openDoorwayZ(level, sites, origin.offset(6, 1, 12));
        buildMineBranchZ(level, sites, origin.offset(6, 0, 13), 7);
        placeSymbolicSign(level, sites, origin.offset(5, 1, 11), "[S] ↓ ✗", "", "", "");
        placeFixture(level, sites, PrologueFixtureRole.S2_BROKEN_SPUR, origin.offset(6, 1, 18),
            Blocks.CRACKED_DEEPSLATE_BRICKS.defaultBlockState());

        // 5. Central reversible pulley + rope + crank return assembly
        setSiteBlock(level, sites, origin.offset(7, 4, 6), PrologueBlocks.pulley().defaultBlockState());
        setSiteBlock(level, sites, origin.offset(7, 3, 6), PrologueBlocks.rope().defaultBlockState());
        setSiteBlock(level, sites, origin.offset(7, 2, 6), PrologueBlocks.rope().defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S2_PULLEY_CRANK, origin.offset(6, 1, 6),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.WEST));

        // 6. Personal Echo Vault pedestal under soul lantern
        setSiteBlock(level, sites, origin.offset(10, 1, 6), Blocks.POLISHED_DEEPSLATE.defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S2_ECHO_VAULT, origin.offset(10, 2, 6),
            Blocks.CHISELED_TUFF_BRICKS.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(10, 4, 6), Blocks.SOUL_LANTERN.defaultBlockState());

        // 7. East doorway to Stage 3 Acoustic Gallery (z=7..9)
        openDoorwayX(level, sites, origin.offset(12, 1, 8));
        placeSymbolicSign(level, sites, origin.offset(11, 1, 9), "[E] → III", "", "", "");

        // When integrated with a validated natural mineshaft, open a north gallery arch into it.
        if (openToNaturalMine) {
            openDoorwayZ(level, sites, origin.offset(7, 1, 0));
        }
    }

    private static void buildMineBranchX(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos startCenter,
        int length,
        int dirX
    ) {
        int y = startCenter.getY();
        int cz = startCenter.getZ();
        for (int i = 0; i < length; i++) {
            int x = startCenter.getX() + i * dirX;
            boolean endCap = (i == length - 1);
            for (int dz = -2; dz <= 2; dz++) {
                setSiteBlock(level, sites, new BlockPos(x, y, cz + dz), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                setSiteBlock(level, sites, new BlockPos(x, y + 4, cz + dz), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                for (int dy = 1; dy <= 3; dy++) {
                    boolean wall = endCap || Math.abs(dz) == 2;
                    setSiteBlock(level, sites, new BlockPos(x, y + dy, cz + dz),
                        wall ? Blocks.DEEPSLATE_BRICKS.defaultBlockState() : Blocks.AIR.defaultBlockState());
                }
            }
            if (!endCap) {
                // Wooden mine supports every 3 blocks + rails down the center
                if (i % 3 == 1) {
                    setSiteBlock(level, sites, new BlockPos(x, y + 1, cz - 1), Blocks.OAK_FENCE.defaultBlockState());
                    setSiteBlock(level, sites, new BlockPos(x, y + 2, cz - 1), Blocks.OAK_FENCE.defaultBlockState());
                    setSiteBlock(level, sites, new BlockPos(x, y + 1, cz + 1), Blocks.OAK_FENCE.defaultBlockState());
                    setSiteBlock(level, sites, new BlockPos(x, y + 2, cz + 1), Blocks.OAK_FENCE.defaultBlockState());
                    setSiteBlock(level, sites, new BlockPos(x, y + 3, cz - 1), Blocks.OAK_PLANKS.defaultBlockState());
                    setSiteBlock(level, sites, new BlockPos(x, y + 3, cz), Blocks.OAK_PLANKS.defaultBlockState());
                    setSiteBlock(level, sites, new BlockPos(x, y + 3, cz + 1), Blocks.OAK_PLANKS.defaultBlockState());
                }
                if (i < length - 2) {
                    setSiteBlock(level, sites, new BlockPos(x, y + 1, cz), Blocks.RAIL.defaultBlockState());
                }
                if (i % 4 == 2) {
                    setSiteBlock(level, sites, new BlockPos(x, y + 2, cz - 2), Blocks.SHROOMLIGHT.defaultBlockState());
                }
            }
        }
    }

    private static void buildMineBranchZ(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos startCenter,
        int length
    ) {
        int y = startCenter.getY();
        int cx = startCenter.getX();
        for (int i = 0; i < length; i++) {
            int z = startCenter.getZ() + i;
            boolean endCap = (i == length - 1);
            for (int dx = -2; dx <= 2; dx++) {
                setSiteBlock(level, sites, new BlockPos(cx + dx, y, z), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                setSiteBlock(level, sites, new BlockPos(cx + dx, y + 4, z), Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                for (int dy = 1; dy <= 3; dy++) {
                    boolean wall = endCap || Math.abs(dx) == 2;
                    setSiteBlock(level, sites, new BlockPos(cx + dx, y + dy, z),
                        wall ? Blocks.DEEPSLATE_BRICKS.defaultBlockState() : Blocks.AIR.defaultBlockState());
                }
            }
            if (!endCap && i < length - 2) {
                if (i % 2 == 0) {
                    setSiteBlock(level, sites, new BlockPos(cx, y + 1, z), Blocks.RAIL.defaultBlockState());
                }
                if (i == 2) {
                    setSiteBlock(level, sites, new BlockPos(cx - 2, y + 2, z), Blocks.SHROOMLIGHT.defaultBlockState());
                }
            }
        }
    }

    // ---- Stage 3: Acoustic Isolation Gallery ----

    private static void buildStage3Gallery(
        ServerLevel level,
        BlockPos origin,
        PrologueWorldSites sites
    ) {
        buildHollowRoom(level, sites, origin, 15, 6, 11, Blocks.POLISHED_DEEPSLATE.defaultBlockState());
        openDoorwayX(level, sites, origin.offset(0, 1, 6));
        openDoorwayX(level, sites, origin.offset(14, 1, 6));

        setSiteBlock(level, sites, origin.offset(3, 4, 5), Blocks.LANTERN.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(11, 4, 5), Blocks.LANTERN.defaultBlockState());
        placeSymbolicSign(level, sites, origin.offset(13, 1, 4), "[E] → IV", "", "", "");

        // North bypass acoustic gap framed in white wool — left as AIR & unprotected so player places real wool!
        BlockPos gap1 = origin.offset(6, 1, 1);
        BlockPos gap2 = origin.offset(7, 1, 1);
        setSiteBlock(level, sites, gap1, Blocks.AIR.defaultBlockState());
        setSiteBlock(level, sites, gap2, Blocks.AIR.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(5, 1, 1), Blocks.WHITE_WOOL.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(8, 1, 1), Blocks.WHITE_WOOL.defaultBlockState());
        sites.bindFixture(PrologueFixtureRole.S3_WOOL_GAP_1, gap1);
        sites.bindFixture(PrologueFixtureRole.S3_WOOL_GAP_2, gap2);

        // Archive notice board (clear of west doorway at z=5..7)
        BlockPos archiveBoard = origin.offset(2, 1, 3);
        placeFixture(level, sites, PrologueFixtureRole.S3_TIMING_ARCHIVE, archiveBoard,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.EAST));
        Chapter1Blocks.populateNoticeBoard(
            level, archiveBoard, "III", "---",
            List.of("[N] ■■\nA ● → B ○\n[A] → [B]")
        );

        // Amethyst resonance + Calibrated Sculk Sensor tuner
        setSiteBlock(level, sites, origin.offset(7, 1, 5), Blocks.AMETHYST_BLOCK.defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S3_SCULK_TUNER, origin.offset(7, 2, 5),
            Blocks.CALIBRATED_SCULK_SENSOR.defaultBlockState());

        // Forward send crank + readback lamp (End A)
        placeFixture(level, sites, PrologueFixtureRole.S3_FORWARD_CRANK, origin.offset(4, 1, 8),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.NORTH));
        setSiteBlock(level, sites, origin.offset(5, 1, 8), PrologueBlocks.crystalDisplay().defaultBlockState());

        // Reverse-end relayer (End B, Hard backfeed check)
        placeFixture(level, sites, PrologueFixtureRole.S3_REVERSE_RELAYER, origin.offset(11, 1, 8),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.relayer(), Direction.WEST));
        setSiteBlock(level, sites, origin.offset(12, 1, 8), Blocks.COPPER_BULB.defaultBlockState());
    }

    // ---- Stage 4: Two-Tier Sluice Gate & Combat Observation Deck ----

    private static void buildStage4SluiceAndDeck(
        ServerLevel level,
        BlockPos origin,
        PrologueWorldSites sites
    ) {
        // Two-tier sluice room (14x8x11): lower basin y=1..3, upper gallery y=4..7
        buildHollowRoom(level, sites, origin, 14, 8, 11, Blocks.STONE_BRICKS.defaultBlockState());
        openDoorwayX(level, sites, origin.offset(0, 1, 6));
        openDoorwayX(level, sites, origin.offset(13, 1, 6));

        // Upper catwalk at y=4 (solid tiles so walking & stairs are flush)
        fillBox(level, sites, origin.offset(1, 4, 1), origin.offset(12, 4, 3), Blocks.DEEPSLATE_TILES.defaultBlockState());

        // Walkable cardinal staircase from lower floor (1,1,5) up to upper catwalk (4,5,3)
        setSiteBlock(level, sites, origin.offset(1, 1, 4), Blocks.STONE_BRICKS.defaultBlockState());
        fillBox(level, sites, origin.offset(2, 1, 4), origin.offset(2, 2, 4), Blocks.STONE_BRICKS.defaultBlockState());
        fillBox(level, sites, origin.offset(3, 1, 4), origin.offset(3, 3, 4), Blocks.STONE_BRICKS.defaultBlockState());
        fillBox(level, sites, origin.offset(4, 1, 4), origin.offset(4, 4, 4), Blocks.STONE_BRICKS.defaultBlockState());

        // Lighting
        setSiteBlock(level, sites, origin.offset(3, 6, 2), Blocks.LANTERN.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(10, 6, 2), Blocks.LANTERN.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(3, 3, 8), Blocks.LANTERN.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(10, 3, 8), Blocks.LANTERN.defaultBlockState());
        placeSymbolicSign(level, sites, origin.offset(12, 1, 4), "[E] ↑ V", "", "", "");

        // Upper gallery sluice controls
        BlockPos sluiceBoard = origin.offset(2, 5, 2);
        placeFixture(level, sites, PrologueFixtureRole.S4_SLUICE_PROTOTYPE, sluiceBoard,
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.noticeBoard(), Direction.SOUTH));
        Chapter1Blocks.populateNoticeBoard(
            level, sluiceBoard, "IV-B", "---",
            List.of("1. ✕ ≈≈\n2. ⟳ ↑\n3. ↓ ▁\n4. ★\n5. →")
        );
        placeFixture(level, sites, PrologueFixtureRole.S4_SLUICE_BACKFLOW_VALVE, origin.offset(5, 5, 2),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.SOUTH));
        setSiteBlock(level, sites, origin.offset(6, 5, 3), Blocks.WATER.defaultBlockState());

        setSiteBlock(level, sites, origin.offset(8, 6, 2), PrologueBlocks.pulley().defaultBlockState());
        setSiteBlock(level, sites, origin.offset(8, 5, 2), PrologueBlocks.rope().defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S4_SLUICE_PULLEY_LOCK, origin.offset(9, 5, 2),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.SOUTH));

        // Lower chamber lock bars, gauge, core pedestal, bypass & Hard check
        setSiteBlock(level, sites, origin.offset(6, 1, 5), Blocks.IRON_BARS.defaultBlockState());
        setSiteBlock(level, sites, origin.offset(6, 2, 5), Blocks.IRON_BARS.defaultBlockState());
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
            level, combatBoard, "IV-A", "---",
            List.of("⚔ ✕\n⚒ ↓ → ↻ ★\n🔔 → ⚔")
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

    /** Builds an enclosed ascending stone staircase from Stage 4's east exit up to Stage 5 surface radio. */
    private static void buildStage4To5ExitStairs(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos stage4Origin,
        int radioY
    ) {
        int climb = radioY - stage4Origin.getY();
        int startX = stage4Origin.getX() + 14;
        int centerZ = stage4Origin.getZ() + 6;

        for (int step = 0; step <= climb; step++) {
            int x = startX + step;
            int floorY = stage4Origin.getY() + step;

            for (int dz = -2; dz <= 2; dz++) {
                setSiteBlock(level, sites, new BlockPos(x, floorY - 1, centerZ + dz),
                    Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                setSiteBlock(level, sites, new BlockPos(x, floorY + 5, centerZ + dz),
                    Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                if (Math.abs(dz) == 2) {
                    for (int dy = 0; dy <= 4; dy++) {
                        setSiteBlock(level, sites, new BlockPos(x, floorY + dy, centerZ + dz),
                            Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                    }
                }
            }
            BlockState stepFloor = (step == 0 || step == climb)
                ? Blocks.STONE_BRICKS.defaultBlockState()
                : Blocks.STONE_BRICK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST);
            for (int dz = -1; dz <= 1; dz++) {
                setSiteBlock(level, sites, new BlockPos(x, floorY, centerZ + dz), stepFloor);
                for (int dy = 1; dy <= 4; dy++) {
                    setSiteBlock(level, sites, new BlockPos(x, floorY + dy, centerZ + dz),
                        Blocks.AIR.defaultBlockState());
                }
            }
            if (step % 4 == 0) {
                setSiteBlock(level, sites, new BlockPos(x, floorY + 2, centerZ - 2),
                    Blocks.SHROOMLIGHT.defaultBlockState());
            }
        }
    }

    private static void buildGatehouseArenaSlot(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos stage4Origin,
        int slotIndex,
        BlockPos origin
    ) {
        // Silently clear the full arena footprint (including block entities/containers) before
        // rebuilding walls so overlapping old structures never pop books/doors/lanterns onto the floor.
        for (int dx = 0; dx <= 16; dx++) {
            for (int dy = 0; dy <= 8; dy++) {
                for (int dz = 0; dz <= 16; dz++) {
                    BlockPos clearPos = origin.offset(dx, dy, dz);
                    level.removeBlockEntity(clearPos);
                    level.setBlock(clearPos, Blocks.AIR.defaultBlockState(),
                        Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            }
        }
        // 17x9x17 stone-brick controlled arena with ceiling-hung perimeter lighting (attached to y=8 ceiling)
        buildHollowRoom(level, sites, origin, 17, 9, 17, Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        BlockState hangingLantern = Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true);
        setSiteBlock(level, sites, origin.offset(2, 7, 2), hangingLantern);
        setSiteBlock(level, sites, origin.offset(14, 7, 2), hangingLantern);
        setSiteBlock(level, sites, origin.offset(2, 7, 14), hangingLantern);
        setSiteBlock(level, sites, origin.offset(14, 7, 14), hangingLantern);

        // Inside-arena retreat switch on north wall near player spawn (always reachable on all difficulties)
        BlockPos retreatPos = arenaRetreatLeverPos(origin);
        BlockState retreatLever = Blocks.LEVER.defaultBlockState()
            .setValue(LeverBlock.FACE, AttachFace.WALL)
            .setValue(LeverBlock.FACING, Direction.SOUTH);
        setSiteBlock(level, sites, retreatPos, retreatLever);
        sites.protectBlock(retreatPos);
        setSiteBlock(level, sites, origin.offset(4, 2, 0), Blocks.SHROOMLIGHT.defaultBlockState());
        placeSymbolicSign(level, sites, origin.offset(3, 1, 1), "[N] ↩ IV", "⚔ → ↩", "", "");

        // Symbolic victory exit sign + flush wall light beside the north exit gate (x=6..8, z=0)
        setSiteBlock(level, sites, origin.offset(10, 2, 0), Blocks.SHROOMLIGHT.defaultBlockState());
        placeSymbolicSign(level, sites, origin.offset(10, 1, 1), "[N] ↑ IV", "★ → V", "", "");

        // Physical lit return corridor connecting this arena slot back to Stage 4 observation deck
        buildArenaReturnCorridor(level, sites, stage4Origin, slotIndex, origin);

        // Seal north exit gate with iron bars initially; victory unlocks it to AIR without teleporting.
        for (int dx = 6; dx <= 8; dx++) {
            for (int dy = 1; dy <= 3; dy++) {
                sites.unprotectBlock(origin.offset(dx, dy, 0));
            }
        }
        setArenaExitGateOpen(level, origin, false);
    }

    /**
     * Carves an enclosed, lit, 3D-BFS-walkable return corridor from an arena slot's north exit gate
     * directly to Stage 4's observation deck south doorway ({@code stage4Origin + (7,1,10)}).
     * Slot 0 runs straight north; slots >= 1 route via an isolated west flank corridor ({@code x=-3})
     * so concurrent arenas never intersect.
     */
    private static void buildArenaReturnCorridor(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos stage4Origin,
        int slotIndex,
        BlockPos slotOrigin
    ) {
        int floorY = stage4Origin.getY();
        int gateCenterX = stage4Origin.getX() + 7;
        int stage4SouthZ = stage4Origin.getZ() + 10;

        if (slotIndex == 0) {
            int zStart = stage4SouthZ + 1;
            int zEnd = slotOrigin.getZ() - 1;
            buildCorridorShellZ(level, sites, gateCenterX, floorY, zStart, zEnd);
            carveCorridorAirZ(level, sites, gateCenterX, floorY, zStart, zEnd);
        } else {
            int trunkEndZ = stage4SouthZ + 8; // z = stage4 + 18, stops safely north of slot 0 (z = +26)
            int junctionZ = stage4SouthZ + 6; // z = stage4 + 16
            int flankX = stage4Origin.getX() - 3; // west of all arena x=0..16 footprints
            int turnZ = slotOrigin.getZ() - 2; // inside the 11-block gap north of this slot

            // Pass 1: enclosing walls/floor/ceiling for all segments
            buildCorridorShellZ(level, sites, gateCenterX, floorY, stage4SouthZ + 1, trunkEndZ);
            buildCorridorShellX(level, sites, junctionZ, floorY, flankX, gateCenterX);
            buildCorridorShellZ(level, sites, flankX, floorY, junctionZ, turnZ);
            buildCorridorShellX(level, sites, turnZ, floorY, flankX, gateCenterX);
            buildCorridorShellZ(level, sites, gateCenterX, floorY, turnZ, slotOrigin.getZ() - 1);

            // Pass 2: carve clear 3x3 interior air so junctions never block each other
            carveCorridorAirZ(level, sites, gateCenterX, floorY, stage4SouthZ + 1, trunkEndZ);
            carveCorridorAirX(level, sites, junctionZ, floorY, flankX, gateCenterX);
            carveCorridorAirZ(level, sites, flankX, floorY, junctionZ, turnZ);
            carveCorridorAirX(level, sites, turnZ, floorY, flankX, gateCenterX);
            carveCorridorAirZ(level, sites, gateCenterX, floorY, turnZ, slotOrigin.getZ() - 1);
        }

        // Open clean 1x3 arch in Stage 4 south wall at (7, 1..3, 10) between cover crank (6,1,9) and bell (8,1,9)
        setSiteBlock(level, sites, new BlockPos(gateCenterX, floorY, stage4SouthZ),
            Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        for (int dy = 1; dy <= 3; dy++) {
            BlockPos archPos = new BlockPos(gateCenterX, floorY + dy, stage4SouthZ);
            sites.unprotectBlock(archPos);
            level.setBlock(archPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        }
        // Keep the floor tile directly inside Stage 4 at (7, 0, 9) solid and air above clear
        setSiteBlock(level, sites, new BlockPos(gateCenterX, floorY, stage4SouthZ - 1),
            Blocks.STONE_BRICKS.defaultBlockState());
    }

    private static void buildCorridorShellZ(
        ServerLevel level,
        PrologueWorldSites sites,
        int centerX,
        int floorY,
        int zStart,
        int zEnd
    ) {
        int minZ = Math.min(zStart, zEnd);
        int maxZ = Math.max(zStart, zEnd);
        for (int z = minZ; z <= maxZ; z++) {
            for (int dx = -2; dx <= 2; dx++) {
                setSiteBlock(level, sites, new BlockPos(centerX + dx, floorY, z),
                    Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                setSiteBlock(level, sites, new BlockPos(centerX + dx, floorY + 4, z),
                    Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                if (Math.abs(dx) == 2) {
                    for (int dy = 1; dy <= 3; dy++) {
                        setSiteBlock(level, sites, new BlockPos(centerX + dx, floorY + dy, z),
                            Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                    }
                }
            }
            if ((z - minZ) % 5 == 2) {
                setSiteBlock(level, sites, new BlockPos(centerX - 2, floorY + 2, z),
                    Blocks.SHROOMLIGHT.defaultBlockState());
                setSiteBlock(level, sites, new BlockPos(centerX + 2, floorY + 2, z),
                    Blocks.SHROOMLIGHT.defaultBlockState());
            }
        }
    }

    private static void carveCorridorAirZ(
        ServerLevel level,
        PrologueWorldSites sites,
        int centerX,
        int floorY,
        int zStart,
        int zEnd
    ) {
        int minZ = Math.min(zStart, zEnd);
        int maxZ = Math.max(zStart, zEnd);
        for (int z = minZ; z <= maxZ; z++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = 1; dy <= 3; dy++) {
                    BlockPos pos = new BlockPos(centerX + dx, floorY + dy, z);
                    sites.unprotectBlock(pos);
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                }
            }
        }
    }

    private static void buildCorridorShellX(
        ServerLevel level,
        PrologueWorldSites sites,
        int centerZ,
        int floorY,
        int xStart,
        int xEnd
    ) {
        int minX = Math.min(xStart, xEnd);
        int maxX = Math.max(xStart, xEnd);
        for (int x = minX; x <= maxX; x++) {
            for (int dz = -2; dz <= 2; dz++) {
                setSiteBlock(level, sites, new BlockPos(x, floorY, centerZ + dz),
                    Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                setSiteBlock(level, sites, new BlockPos(x, floorY + 4, centerZ + dz),
                    Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                if (Math.abs(dz) == 2) {
                    for (int dy = 1; dy <= 3; dy++) {
                        setSiteBlock(level, sites, new BlockPos(x, floorY + dy, centerZ + dz),
                            Blocks.DEEPSLATE_BRICKS.defaultBlockState());
                    }
                }
            }
            if ((x - minX) % 5 == 2) {
                setSiteBlock(level, sites, new BlockPos(x, floorY + 2, centerZ - 2),
                    Blocks.SHROOMLIGHT.defaultBlockState());
                setSiteBlock(level, sites, new BlockPos(x, floorY + 2, centerZ + 2),
                    Blocks.SHROOMLIGHT.defaultBlockState());
            }
        }
    }

    private static void carveCorridorAirX(
        ServerLevel level,
        PrologueWorldSites sites,
        int centerZ,
        int floorY,
        int xStart,
        int xEnd
    ) {
        int minX = Math.min(xStart, xEnd);
        int maxX = Math.max(xStart, xEnd);
        for (int x = minX; x <= maxX; x++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 1; dy <= 3; dy++) {
                    BlockPos pos = new BlockPos(x, floorY + dy, centerZ + dz);
                    sites.unprotectBlock(pos);
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                }
            }
        }
    }

    // ---- Stage 5: Minehead Old Radio ----

    private static void buildStage5Radio(
        ServerLevel level,
        BlockPos origin,
        int clearTopY,
        PrologueWorldSites sites
    ) {
        fillBox(level, sites, origin.offset(-1, -1, -1), origin.offset(9, 0, 7), Blocks.SMOOTH_STONE.defaultBlockState());
        int airHeight = Math.max(5, clearTopY - origin.getY());
        fillBox(level, sites, origin.offset(-1, 1, -1), origin.offset(9, airHeight, 7), Blocks.AIR.defaultBlockState());

        placeSymbolicSign(level, sites, origin.offset(0, 1, 1), "V", "1→2→3→4", "↓ ★", "");
        setSiteBlock(level, sites, origin.offset(0, 2, 5), Blocks.LANTERN.defaultBlockState());

        placeFixture(level, sites, PrologueFixtureRole.S5_RADIO_CORE_SLOT, origin.offset(2, 1, 2),
            Blocks.CHISELED_COPPER.defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S5_RADIO_PROBE_CRANK, origin.offset(3, 1, 2),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.crank(), Direction.SOUTH));
        placeFixture(level, sites, PrologueFixtureRole.S5_RADIO_DUAL_DISPLAY, origin.offset(4, 1, 2),
            PrologueBlocks.crystalDisplay().defaultBlockState());
        setSiteBlock(level, sites, origin.offset(5, 1, 2), Blocks.COPPER_BULB.defaultBlockState());
        placeFixture(level, sites, PrologueFixtureRole.S5_RADIO_BACKUP_POWER, origin.offset(6, 1, 2),
            PrologueBlocks.withHorizontalFacing(PrologueBlocks.relayer(), Direction.SOUTH));
        placeFixture(level, sites, PrologueFixtureRole.S5_SURFACE_EXIT_LAMP, origin.offset(4, 1, 5),
            Blocks.COPPER_BULB.defaultBlockState());
    }

    // ---- Corridor & Doorway Helpers ----

    private static void buildCorridorX(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos fromDoorCenter,
        BlockPos toDoorCenter
    ) {
        int y = fromDoorCenter.getY();
        int cz = fromDoorCenter.getZ();
        int minX = Math.min(fromDoorCenter.getX(), toDoorCenter.getX());
        int maxX = Math.max(fromDoorCenter.getX(), toDoorCenter.getX());
        for (int x = minX; x <= maxX; x++) {
            carveTunnelSliceZ(level, sites, x, y, cz);
        }
    }

    private static void openDoorwayX(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos floorPlusOneCenter
    ) {
        for (int dz = -1; dz <= 1; dz++) {
            setSiteBlock(level, sites, floorPlusOneCenter.offset(0, -1, dz),
                Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            for (int dy = 0; dy <= 2; dy++) {
                setSiteBlock(level, sites, floorPlusOneCenter.offset(0, dy, dz),
                    Blocks.AIR.defaultBlockState());
            }
        }
    }

    private static void openDoorwayZ(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos floorPlusOneCenter
    ) {
        for (int dx = -1; dx <= 1; dx++) {
            setSiteBlock(level, sites, floorPlusOneCenter.offset(dx, -1, 0),
                Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            for (int dy = 0; dy <= 2; dy++) {
                setSiteBlock(level, sites, floorPlusOneCenter.offset(dx, dy, 0),
                    Blocks.AIR.defaultBlockState());
            }
        }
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
                STRUCTURE_SEARCH_CELL_RADIUS, false);
        if (found == null) {
            return Optional.empty();
        }
        BlockPos raw = found.getFirst();
        double dx = raw.getX() - center.getX();
        double dz = raw.getZ() - center.getZ();
        if (dx * dx + dz * dz > (double) MAX_NATURAL_CAMP_DISTANCE * MAX_NATURAL_CAMP_DISTANCE) {
            LOGGER.info("[Prologue] Skipping natural camp at {} (too far from spawn: {} blocks)",
                raw.toShortString(), Math.round(Math.hypot(dx, dz)));
            return Optional.empty();
        }
        BlockPos surface = surfacePos(level, raw);
        if (!isInsideBorderWithMargin(level, surface, 64)) {
            return Optional.empty();
        }
        if (isAreaOccupiedByPlayer(level, surface, 8)) {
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
                    STRUCTURE_SEARCH_CELL_RADIUS, false);
            if (found != null) {
                return Optional.of(found.getFirst());
            }
        }
        return Optional.empty();
    }

    private static boolean isInsideBorderWithMargin(ServerLevel level, BlockPos pos, int margin) {
        WorldBorder border = level.getWorldBorder();
        return border.isWithinBounds(pos.offset(-margin, 0, -margin))
            && border.isWithinBounds(pos.offset(margin, 0, margin));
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

    private static int minUndergroundFloorY(ServerLevel level) {
        return level.getMinBuildHeight() + MIN_BEDROCK_CLEARANCE;
    }

    /**
     * Guarantees the surface camp sits high enough above bedrock for a full underground mineshaft
     * beneath it (even in low superflat GameTest worlds).
     */
    private static BlockPos ensureSafeCampElevation(ServerLevel level, BlockPos surface) {
        int minCampY = minUndergroundFloorY(level) + DEFAULT_SHAFT_DEPTH;
        int maxCampY = level.getMaxBuildHeight() - 24;
        int safeY = Math.clamp(Math.max(surface.getY(), minCampY), minCampY, maxCampY);
        return new BlockPos(surface.getX(), safeY, surface.getZ());
    }

    /**
     * Loads the target chunk before reading heightmap so unloaded chunks NEVER return
     * {@code minBuildHeight} (-64) and bury surface camps at bedrock.
     */
    private static BlockPos surfacePos(ServerLevel level, BlockPos xz) {
        level.getChunk(SectionPos.blockToSectionCoord(xz.getX()), SectionPos.blockToSectionCoord(xz.getZ()));
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, xz.getX(), xz.getZ());
        int minSafeY = minUndergroundFloorY(level) + DEFAULT_SHAFT_DEPTH;
        int maxSafeY = level.getMaxBuildHeight() - 24;
        int clamped = y <= level.getMinBuildHeight() + 2
            ? Math.min(Math.max(minSafeY, 64), maxSafeY)
            : Math.clamp(y, minSafeY, maxSafeY);
        return new BlockPos(xz.getX(), clamped, xz.getZ());
    }

    private static void setSiteBlock(
        ServerLevel level,
        PrologueWorldSites sites,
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

    private static void placeSymbolicSign(
        ServerLevel level,
        PrologueWorldSites sites,
        BlockPos pos,
        String l1,
        String l2,
        String l3,
        String l4
    ) {
        setSiteBlock(level, sites, pos, Blocks.OAK_SIGN.defaultBlockState());
        populateSign(level, pos, l1, l2, l3, l4);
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
        PrologueWorldSites sites,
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
                    setSiteBlock(
                        level,
                        sites,
                        origin.offset(x, y, z),
                        boundary ? wall : Blocks.AIR.defaultBlockState()
                    );
                }
            }
        }
    }

    private static void fillBox(
        ServerLevel level,
        PrologueWorldSites sites,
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
