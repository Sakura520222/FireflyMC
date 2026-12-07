package firefly520.fireflymc.story.chapter1;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

/**
 * Overworld-persisted coordinates, fixture bindings, and Firefly station NPC reference for
 * Chapter 1 ("An Echo Answered").
 */
public final class Chapter1WorldSites extends SavedData {
    public static final String DATA_NAME = "fireflymc_chapter1_sites";
    public static final String DEFAULT_STATION_CODE = "RLY-04";

    private static final SavedData.Factory<Chapter1WorldSites> FACTORY = new SavedData.Factory<>(
        Chapter1WorldSites::new,
        Chapter1WorldSites::load,
        null
    );

    private boolean initialized;
    private boolean usedNaturalWatchtower;
    private String stationCode = DEFAULT_STATION_CODE;
    private ResourceLocation dimension = Level.OVERWORLD.location();
    @Nullable
    private BlockPos stationOrigin;
    @Nullable
    private BlockPos lowTerminalOrigin;
    @Nullable
    private BlockPos highTerminalOrigin;
    @Nullable
    private BlockPos fireflyAnchor;
    @Nullable
    private BlockPos maintenancePodPos;
    @Nullable
    private BlockPos returnAnchor;
    @Nullable
    private UUID fireflyEntityUuid;

    private final Map<Chapter1FixtureRole, BlockPos> roleToPos =
        new EnumMap<>(Chapter1FixtureRole.class);
    private final Map<BlockPos, Chapter1FixtureRole> posToRole = new LinkedHashMap<>();
    private final Set<BlockPos> protectedBlocks = new HashSet<>();

    public Chapter1WorldSites() {}

    public static Chapter1WorldSites get(MinecraftServer server) {
        Objects.requireNonNull(server, "server");
        if (!server.isSameThread()) {
            throw new IllegalThreadStateException(
                "Chapter1WorldSites must be resolved on the server thread");
        }
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    private static Chapter1WorldSites load(CompoundTag tag, HolderLookup.Provider provider) {
        Chapter1WorldSites sites = new Chapter1WorldSites();
        sites.initialized = tag.getBoolean("initialized");
        sites.usedNaturalWatchtower = tag.getBoolean("used_natural_watchtower");
        if (tag.contains("station_code")) {
            String code = tag.getString("station_code");
            if (!code.isBlank()) {
                sites.stationCode = code;
            }
        }
        if (tag.contains("dimension")) {
            ResourceLocation parsed = ResourceLocation.tryParse(tag.getString("dimension"));
            if (parsed != null) {
                sites.dimension = parsed;
            }
        }
        sites.stationOrigin = NbtUtils.readBlockPos(tag, "station_origin").orElse(null);
        sites.lowTerminalOrigin = NbtUtils.readBlockPos(tag, "low_terminal_origin").orElse(null);
        sites.highTerminalOrigin = NbtUtils.readBlockPos(tag, "high_terminal_origin").orElse(null);
        sites.fireflyAnchor = NbtUtils.readBlockPos(tag, "firefly_anchor").orElse(null);
        sites.maintenancePodPos = NbtUtils.readBlockPos(tag, "maintenance_pod_pos").orElse(null);
        sites.returnAnchor = NbtUtils.readBlockPos(tag, "return_anchor").orElse(null);
        if (tag.hasUUID("firefly_entity_uuid")) {
            sites.fireflyEntityUuid = tag.getUUID("firefly_entity_uuid");
        }

        CompoundTag fixturesTag = tag.getCompound("fixtures");
        for (String key : fixturesTag.getAllKeys()) {
            try {
                Chapter1FixtureRole role = Chapter1FixtureRole.valueOf(key);
                NbtUtils.readBlockPos(fixturesTag, key).ifPresent(pos -> {
                    BlockPos immutable = pos.immutable();
                    sites.roleToPos.put(role, immutable);
                    sites.posToRole.put(immutable, role);
                });
            } catch (IllegalArgumentException ignored) {
                // Ignore unknown future/legacy role names gracefully.
            }
        }
        if (tag.contains("protected_blocks")) {
            for (long packed : tag.getLongArray("protected_blocks")) {
                sites.protectedBlocks.add(BlockPos.of(packed));
            }
        }
        return sites;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putBoolean("initialized", initialized);
        tag.putBoolean("used_natural_watchtower", usedNaturalWatchtower);
        tag.putString("station_code", stationCode);
        tag.putString("dimension", dimension.toString());
        putOptionalPos(tag, "station_origin", stationOrigin);
        putOptionalPos(tag, "low_terminal_origin", lowTerminalOrigin);
        putOptionalPos(tag, "high_terminal_origin", highTerminalOrigin);
        putOptionalPos(tag, "firefly_anchor", fireflyAnchor);
        putOptionalPos(tag, "maintenance_pod_pos", maintenancePodPos);
        putOptionalPos(tag, "return_anchor", returnAnchor);
        if (fireflyEntityUuid != null) {
            tag.putUUID("firefly_entity_uuid", fireflyEntityUuid);
        }

        CompoundTag fixturesTag = new CompoundTag();
        for (Map.Entry<Chapter1FixtureRole, BlockPos> entry : roleToPos.entrySet()) {
            fixturesTag.put(entry.getKey().name(), NbtUtils.writeBlockPos(entry.getValue()));
        }
        tag.put("fixtures", fixturesTag);
        if (!protectedBlocks.isEmpty()) {
            long[] packed = new long[protectedBlocks.size()];
            int i = 0;
            for (BlockPos pos : protectedBlocks) {
                packed[i++] = pos.asLong();
            }
            tag.putLongArray("protected_blocks", packed);
        }
        return tag;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public boolean usedNaturalWatchtower() {
        return usedNaturalWatchtower;
    }

    public String stationCode() {
        return stationCode;
    }

    public ResourceLocation dimension() {
        return dimension;
    }

    public Optional<BlockPos> stationOrigin() {
        return Optional.ofNullable(stationOrigin);
    }

    public Optional<BlockPos> lowTerminalOrigin() {
        return Optional.ofNullable(lowTerminalOrigin);
    }

    public Optional<BlockPos> highTerminalOrigin() {
        return Optional.ofNullable(highTerminalOrigin);
    }

    public Optional<BlockPos> fireflyAnchor() {
        return Optional.ofNullable(fireflyAnchor);
    }

    public Optional<BlockPos> maintenancePodPos() {
        return Optional.ofNullable(maintenancePodPos);
    }

    public Optional<BlockPos> returnAnchor() {
        return Optional.ofNullable(returnAnchor);
    }

    public Optional<UUID> fireflyEntityUuid() {
        return Optional.ofNullable(fireflyEntityUuid);
    }

    public void setFireflyEntityUuid(@Nullable UUID uuid) {
        if (!Objects.equals(this.fireflyEntityUuid, uuid)) {
            this.fireflyEntityUuid = uuid;
            setDirty();
        }
    }

    public void markInitialized(
        boolean naturalWatchtower,
        String stationCode,
        ResourceLocation dimension,
        BlockPos stationOrigin,
        BlockPos lowTerminalOrigin,
        BlockPos highTerminalOrigin,
        BlockPos fireflyAnchor,
        BlockPos maintenancePodPos,
        BlockPos returnAnchor
    ) {
        this.initialized = true;
        this.usedNaturalWatchtower = naturalWatchtower;
        this.stationCode = Objects.requireNonNull(stationCode, "stationCode");
        this.dimension = Objects.requireNonNull(dimension, "dimension");
        this.stationOrigin = stationOrigin.immutable();
        this.lowTerminalOrigin = lowTerminalOrigin.immutable();
        this.highTerminalOrigin = highTerminalOrigin.immutable();
        this.fireflyAnchor = fireflyAnchor.immutable();
        this.maintenancePodPos = maintenancePodPos.immutable();
        this.returnAnchor = returnAnchor.immutable();
        setDirty();
    }

    public void bindFixture(Chapter1FixtureRole role, BlockPos pos) {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(pos, "pos");
        BlockPos immutable = pos.immutable();
        BlockPos previous = roleToPos.put(role, immutable);
        if (previous != null) {
            posToRole.remove(previous);
        }
        posToRole.put(immutable, role);
        protectedBlocks.add(immutable);
        setDirty();
    }

    public void protectBlock(BlockPos pos) {
        if (pos != null && protectedBlocks.add(pos.immutable())) {
            setDirty();
        }
    }

    public void unprotectBlock(BlockPos pos) {
        if (pos != null && protectedBlocks.remove(pos)) {
            setDirty();
        }
    }

    /** Clears fixture bindings and protected blocks before an in-place integrity rebuild. */
    public void resetBindingsForRebuild() {
        roleToPos.clear();
        posToRole.clear();
        protectedBlocks.clear();
        setDirty();
    }

    public boolean isProtectedBlock(BlockPos pos) {
        if (pos == null || !initialized) {
            return false;
        }
        return posToRole.containsKey(pos) || protectedBlocks.contains(pos);
    }

    public boolean hasProtectedBlockNear(BlockPos center, int radius) {
        if (!initialized || center == null) {
            return false;
        }
        int r = Math.max(0, radius);
        for (BlockPos pos : protectedBlocks) {
            if (Math.abs(pos.getX() - center.getX()) <= r
                && Math.abs(pos.getY() - center.getY()) <= r
                && Math.abs(pos.getZ() - center.getZ()) <= r) {
                return true;
            }
        }
        return false;
    }

    public Set<BlockPos> protectedBlocks() {
        return Collections.unmodifiableSet(protectedBlocks);
    }

    public Optional<Chapter1FixtureRole> roleAt(BlockPos pos) {
        return Optional.ofNullable(posToRole.get(pos));
    }

    public Optional<BlockPos> posOf(Chapter1FixtureRole role) {
        return Optional.ofNullable(roleToPos.get(role));
    }

    public Map<Chapter1FixtureRole, BlockPos> allFixtures() {
        return Collections.unmodifiableMap(roleToPos);
    }

    public void clear() {
        initialized = false;
        usedNaturalWatchtower = false;
        stationCode = DEFAULT_STATION_CODE;
        dimension = Level.OVERWORLD.location();
        stationOrigin = null;
        lowTerminalOrigin = null;
        highTerminalOrigin = null;
        fireflyAnchor = null;
        maintenancePodPos = null;
        returnAnchor = null;
        fireflyEntityUuid = null;
        roleToPos.clear();
        posToRole.clear();
        protectedBlocks.clear();
        setDirty();
    }

    private static void putOptionalPos(CompoundTag tag, String key, @Nullable BlockPos pos) {
        if (pos != null) {
            tag.put(key, NbtUtils.writeBlockPos(pos));
        }
    }
}
