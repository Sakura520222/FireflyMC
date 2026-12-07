package firefly520.fireflymc.story.progress;

import java.util.Objects;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/**
 * Server-authoritative checkpoint for an in-progress encounter or contraption session.
 *
 * <p>Retained inside per-player {@link StoryProgress} so boss health, verified phases, or
 * contraption evidence survive mid-fight peaceful switches, disconnects, and restarts.</p>
 */
public record StoryEncounterCheckpoint(
    String phase,
    double health,
    double maxHealth,
    CompoundTag metadata
) {
    public StoryEncounterCheckpoint {
        Objects.requireNonNull(phase, "phase");
        if (phase.isBlank()) {
            throw new IllegalArgumentException("phase must not be blank");
        }
        if (!Double.isFinite(health) || health < 0.0D) {
            throw new IllegalArgumentException("health must be finite and non-negative");
        }
        if (!Double.isFinite(maxHealth) || maxHealth < 0.0D) {
            throw new IllegalArgumentException("maxHealth must be finite and non-negative");
        }
        metadata = metadata == null ? new CompoundTag() : metadata.copy();
    }

    @Override
    public CompoundTag metadata() {
        return metadata.copy();
    }

    public CompoundTag toNbt() {
        CompoundTag tag = new CompoundTag();
        tag.putString("phase", phase);
        tag.putDouble("health", health);
        tag.putDouble("max_health", maxHealth);
        if (!metadata.isEmpty()) {
            tag.put("metadata", metadata.copy());
        }
        return tag;
    }

    public static StoryEncounterCheckpoint fromNbt(CompoundTag tag, String path) {
        Objects.requireNonNull(tag, "tag");
        if (!tag.contains("phase", Tag.TAG_STRING)) {
            throw new IllegalArgumentException(path + ".phase must be a string");
        }
        String phase = tag.getString("phase");
        if (!tag.contains("health", Tag.TAG_DOUBLE)) {
            throw new IllegalArgumentException(path + ".health must be a double");
        }
        if (!tag.contains("max_health", Tag.TAG_DOUBLE)) {
            throw new IllegalArgumentException(path + ".max_health must be a double");
        }
        CompoundTag meta;
        if (tag.contains("metadata")) {
            Tag raw = tag.get("metadata");
            if (!(raw instanceof CompoundTag compound)) {
                throw new IllegalArgumentException(path + ".metadata must be a compound tag");
            }
            meta = compound.copy();
        } else {
            meta = new CompoundTag();
        }
        return new StoryEncounterCheckpoint(
            phase,
            tag.getDouble("health"),
            tag.getDouble("max_health"),
            meta
        );
    }
}
