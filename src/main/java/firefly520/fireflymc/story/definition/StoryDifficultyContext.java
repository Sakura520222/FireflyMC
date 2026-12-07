package firefly520.fireflymc.story.definition;

import java.util.Objects;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.storage.WorldData;

/**
 * Server-authoritative difficulty snapshot used for story evaluation.
 *
 * <p>Hardcore worlds resolve to {@link StoryDifficultyTier#HARDCORE} (inheriting {@code hard}
 * unless explicitly overridden). Hostile mob spawning is enabled only when the world is not
 * peaceful and both server monster spawning and {@code doMobSpawning} are enabled.</p>
 */
public record StoryDifficultyContext(
    Difficulty difficulty,
    boolean hardcore,
    boolean mobSpawningEnabled
) {
    public static final StoryDifficultyContext DEFAULT =
        new StoryDifficultyContext(Difficulty.NORMAL, false, true);

    public StoryDifficultyContext {
        Objects.requireNonNull(difficulty, "difficulty");
    }

    public static StoryDifficultyContext fromServer(MinecraftServer server) {
        Objects.requireNonNull(server, "server");
        WorldData worldData = server.getWorldData();
        Difficulty difficulty = worldData.getDifficulty();
        boolean hardcore = worldData.isHardcore();
        boolean mobSpawning = server.isSpawningMonsters()
            && server.getGameRules().getBoolean(GameRules.RULE_DOMOBSPAWNING);
        return new StoryDifficultyContext(difficulty, hardcore, mobSpawning);
    }

    public static StoryDifficultyContext of(StoryDifficultyTier tier, boolean mobSpawningEnabled) {
        Objects.requireNonNull(tier, "tier");
        return switch (tier) {
            case PEACEFUL -> new StoryDifficultyContext(Difficulty.PEACEFUL, false, false);
            case EASY -> new StoryDifficultyContext(Difficulty.EASY, false, mobSpawningEnabled);
            case NORMAL -> new StoryDifficultyContext(Difficulty.NORMAL, false, mobSpawningEnabled);
            case HARD -> new StoryDifficultyContext(Difficulty.HARD, false, mobSpawningEnabled);
            case HARDCORE -> new StoryDifficultyContext(Difficulty.HARD, true, mobSpawningEnabled);
        };
    }

    public StoryDifficultyTier tier() {
        if (hardcore) {
            return StoryDifficultyTier.HARDCORE;
        }
        return switch (difficulty) {
            case PEACEFUL -> StoryDifficultyTier.PEACEFUL;
            case EASY -> StoryDifficultyTier.EASY;
            case NORMAL -> StoryDifficultyTier.NORMAL;
            case HARD -> StoryDifficultyTier.HARD;
        };
    }

    public boolean isCombatAllowed() {
        return tier() != StoryDifficultyTier.PEACEFUL && mobSpawningEnabled;
    }

    /** Normalized mode key ignoring mob-spawning changes that cannot affect peaceful mode. */
    public String storageKey() {
        StoryDifficultyTier effectiveTier = tier();
        boolean spawning = effectiveTier != StoryDifficultyTier.PEACEFUL && mobSpawningEnabled;
        return effectiveTier.serializedName() + ":spawning=" + spawning;
    }
}
