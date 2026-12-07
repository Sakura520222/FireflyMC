package firefly520.fireflymc.story.definition;

import firefly520.fireflymc.story.condition.StoryCondition;
import java.util.Objects;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/** A named AND-requirement with a persisted schema version and optional display label. */
public record RequirementDefinition(
    String id,
    int stateVersion,
    StoryCondition condition,
    @Nullable Component label
) {
    public RequirementDefinition(
        String id,
        int stateVersion,
        StoryCondition condition
    ) {
        this(id, stateVersion, condition, null);
    }

    public RequirementDefinition {
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        if (stateVersion < 1) {
            throw new IllegalArgumentException("state_version must be at least 1");
        }
        Objects.requireNonNull(condition, "condition");
    }
}
