package firefly520.fireflymc.story;

import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import java.util.Objects;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.Event;

/**
 * Posted on {@link net.neoforged.neoforge.common.NeoForge#EVENT_BUS} on the server thread after
 * the authoritative server difficulty or hostile-mob-spawning state changes.
 *
 * <p>Unlike NeoForge's raw {@code DifficultyChangeEvent}, this event fires only after
 * {@code WorldData} holds the effective value, giving encounter and contraption managers a safe
 * boundary to save checkpoints, switch arenas, or update player prompts.</p>
 */
public final class StoryDifficultyChangeEvent extends Event {
    private final MinecraftServer server;
    private final StoryDifficultyContext previous;
    private final StoryDifficultyContext current;

    public StoryDifficultyChangeEvent(
        MinecraftServer server,
        StoryDifficultyContext previous,
        StoryDifficultyContext current
    ) {
        this.server = Objects.requireNonNull(server, "server");
        this.previous = Objects.requireNonNull(previous, "previous");
        this.current = Objects.requireNonNull(current, "current");
    }

    public MinecraftServer getServer() {
        return server;
    }

    public StoryDifficultyContext getPrevious() {
        return previous;
    }

    public StoryDifficultyContext getCurrent() {
        return current;
    }
}
