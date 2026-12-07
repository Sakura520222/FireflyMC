package firefly520.fireflymc.story.prologue;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

/**
 * Overworld-persisted coordinates and fixture bindings for the five Prologue sites plus reusable
 * controlled arena slots for Stage 4.
 */
public final class PrologueWorldSites extends SavedData {
    public static final String DATA_NAME = "fireflymc_prologue_sites";

    private static final SavedData.Factory<PrologueWorldSites> FACTORY = new SavedData.Factory<>(
        PrologueWorldSites::new,
        PrologueWorldSites::load,
        null
    );

    private boolean initialized;
    private boolean usedNaturalCamp;
    private boolean usedNaturalMineshaft;
    @Nullable
    private BlockPos campOrigin;
    @Nullable
    private BlockPos mineOrigin;
    @Nullable
    private BlockPos galleryOrigin;
    @Nullable
    private BlockPos stage4Origin;
    @Nullable
    private BlockPos radioOrigin;

    private final Map<PrologueFixtureRole, BlockPos> roleToPos =
        new EnumMap<>(PrologueFixtureRole.class);
    private final Map<BlockPos, PrologueFixtureRole> posToRole = new LinkedHashMap<>();
    private final Map<Integer, BlockPos> arenaSlots = new TreeMap<>();
    private final Set<BlockPos> protectedBlocks = new HashSet<>();

    public PrologueWorldSites() {}

    public static PrologueWorldSites get(MinecraftServer server) {
        Objects.requireNonNull(server, "server");
        if (!server.isSameThread()) {
            throw new IllegalThreadStateException(
                "PrologueWorldSites must be resolved on the server thread");
        }
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_NAME);
    }

    private static PrologueWorldSites load(CompoundTag tag, HolderLookup.Provider provider) {
        PrologueWorldSites sites = new PrologueWorldSites();
        sites.initialized = tag.getBoolean("initialized");
        sites.usedNaturalCamp = tag.getBoolean("used_natural_camp");
        sites.usedNaturalMineshaft = tag.getBoolean("used_natural_mineshaft");
        sites.campOrigin = NbtUtils.readBlockPos(tag, "camp_origin").orElse(null);
        sites.mineOrigin = NbtUtils.readBlockPos(tag, "mine_origin").orElse(null);
        sites.galleryOrigin = NbtUtils.readBlockPos(tag, "gallery_origin").orElse(null);
        sites.stage4Origin = NbtUtils.readBlockPos(tag, "stage4_origin").orElse(null);
        sites.radioOrigin = NbtUtils.readBlockPos(tag, "radio_origin").orElse(null);

        CompoundTag fixturesTag = tag.getCompound("fixtures");
        for (String key : fixturesTag.getAllKeys()) {
            try {
                PrologueFixtureRole role = PrologueFixtureRole.valueOf(key);
                NbtUtils.readBlockPos(fixturesTag, key).ifPresent(pos -> {
                    BlockPos immutable = pos.immutable();
                    sites.roleToPos.put(role, immutable);
                    sites.posToRole.put(immutable, role);
                });
            } catch (IllegalArgumentException ignored) {
                // Ignore unknown legacy/future role names gracefully.
            }
        }

        CompoundTag slotsTag = tag.getCompound("arena_slots");
        for (String key : slotsTag.getAllKeys()) {
            try {
                int index = Integer.parseInt(key);
                NbtUtils.readBlockPos(slotsTag, key)
                    .ifPresent(pos -> sites.arenaSlots.put(index, pos.immutable()));
            } catch (NumberFormatException ignored) {
                // Ignore malformed slot key.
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
        tag.putBoolean("used_natural_camp", usedNaturalCamp);
        tag.putBoolean("used_natural_mineshaft", usedNaturalMineshaft);
        putOptionalPos(tag, "camp_origin", campOrigin);
        putOptionalPos(tag, "mine_origin", mineOrigin);
        putOptionalPos(tag, "gallery_origin", galleryOrigin);
        putOptionalPos(tag, "stage4_origin", stage4Origin);
        putOptionalPos(tag, "radio_origin", radioOrigin);

        CompoundTag fixturesTag = new CompoundTag();
        for (Map.Entry<PrologueFixtureRole, BlockPos> entry : roleToPos.entrySet()) {
            fixturesTag.put(entry.getKey().name(), NbtUtils.writeBlockPos(entry.getValue()));
        }
        tag.put("fixtures", fixturesTag);

        CompoundTag slotsTag = new CompoundTag();
        for (Map.Entry<Integer, BlockPos> entry : arenaSlots.entrySet()) {
            slotsTag.put(Integer.toString(entry.getKey()), NbtUtils.writeBlockPos(entry.getValue()));
        }
        tag.put("arena_slots", slotsTag);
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

    public boolean usedNaturalCamp() {
        return usedNaturalCamp;
    }

    public boolean usedNaturalMineshaft() {
        return usedNaturalMineshaft;
    }

    public Optional<BlockPos> campOrigin() {
        return Optional.ofNullable(campOrigin);
    }

    public Optional<BlockPos> mineOrigin() {
        return Optional.ofNullable(mineOrigin);
    }

    public Optional<BlockPos> galleryOrigin() {
        return Optional.ofNullable(galleryOrigin);
    }

    public Optional<BlockPos> stage4Origin() {
        return Optional.ofNullable(stage4Origin);
    }

    public Optional<BlockPos> radioOrigin() {
        return Optional.ofNullable(radioOrigin);
    }

    public void markInitialized(
        boolean naturalCamp,
        boolean naturalMineshaft,
        BlockPos camp,
        BlockPos mine,
        BlockPos gallery,
        BlockPos stage4,
        BlockPos radio
    ) {
        this.initialized = true;
        this.usedNaturalCamp = naturalCamp;
        this.usedNaturalMineshaft = naturalMineshaft;
        this.campOrigin = camp.immutable();
        this.mineOrigin = mine.immutable();
        this.galleryOrigin = gallery.immutable();
        this.stage4Origin = stage4.immutable();
        this.radioOrigin = radio.immutable();
        setDirty();
    }

    public void bindFixture(PrologueFixtureRole role, BlockPos pos) {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(pos, "pos");
        BlockPos immutable = pos.immutable();
        BlockPos previous = roleToPos.put(role, immutable);
        if (previous != null) {
            posToRole.remove(previous);
        }
        posToRole.put(immutable, role);
        if (role != PrologueFixtureRole.S3_WOOL_GAP_1 && role != PrologueFixtureRole.S3_WOOL_GAP_2) {
            protectedBlocks.add(immutable);
        }
        setDirty();
    }

    public void protectBlock(BlockPos pos) {
        if (pos != null && protectedBlocks.add(pos.immutable())) {
            setDirty();
        }
    }

    public void unprotectBlock(BlockPos pos) {
        if (pos != null && protectedBlocks.remove(pos.immutable())) {
            setDirty();
        }
    }

    public boolean isProtectedBlock(BlockPos pos) {
        if (pos == null || !initialized) {
            return false;
        }
        PrologueFixtureRole role = posToRole.get(pos);
        if (role == PrologueFixtureRole.S3_WOOL_GAP_1 || role == PrologueFixtureRole.S3_WOOL_GAP_2) {
            return false;
        }
        return role != null || protectedBlocks.contains(pos);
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

    public Optional<PrologueFixtureRole> roleAt(BlockPos pos) {
        return Optional.ofNullable(posToRole.get(pos));
    }

    public Optional<BlockPos> posOf(PrologueFixtureRole role) {
        return Optional.ofNullable(roleToPos.get(role));
    }

    public Map<PrologueFixtureRole, BlockPos> allFixtures() {
        return Collections.unmodifiableMap(roleToPos);
    }

    public void registerArenaSlot(int slotIndex, BlockPos origin) {
        arenaSlots.put(slotIndex, origin.immutable());
        setDirty();
    }

    public Optional<BlockPos> arenaSlot(int slotIndex) {
        return Optional.ofNullable(arenaSlots.get(slotIndex));
    }

    public Map<Integer, BlockPos> arenaSlots() {
        return Collections.unmodifiableMap(arenaSlots);
    }

    public void clear() {
        initialized = false;
        usedNaturalCamp = false;
        usedNaturalMineshaft = false;
        campOrigin = null;
        mineOrigin = null;
        galleryOrigin = null;
        stage4Origin = null;
        radioOrigin = null;
        roleToPos.clear();
        posToRole.clear();
        arenaSlots.clear();
        protectedBlocks.clear();
        setDirty();
    }

    private static void putOptionalPos(CompoundTag tag, String key, @Nullable BlockPos pos) {
        if (pos != null) {
            tag.put(key, NbtUtils.writeBlockPos(pos));
        }
    }
}
