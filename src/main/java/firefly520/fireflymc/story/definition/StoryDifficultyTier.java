package firefly520.fireflymc.story.definition;

import java.util.Objects;

/** Difficulty tiers recognized by adaptive story quest definitions. */
public enum StoryDifficultyTier {
    PEACEFUL("peaceful"),
    EASY("easy"),
    NORMAL("normal"),
    HARD("hard"),
    HARDCORE("hardcore");

    private final String serializedName;

    StoryDifficultyTier(String serializedName) {
        this.serializedName = serializedName;
    }

    public String serializedName() {
        return serializedName;
    }

    public String translationKey() {
        return "story.fireflymc.difficulty." + serializedName;
    }

    public static StoryDifficultyTier fromSerializedName(String value) {
        Objects.requireNonNull(value, "difficulty");
        return switch (value) {
            case "peaceful" -> PEACEFUL;
            case "easy" -> EASY;
            case "normal" -> NORMAL;
            case "hard" -> HARD;
            case "hardcore" -> HARDCORE;
            default -> throw new IllegalArgumentException("Unknown story difficulty: " + value);
        };
    }
}
