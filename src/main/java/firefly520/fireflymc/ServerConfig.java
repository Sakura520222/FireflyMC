package firefly520.fireflymc;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

record ServerConfig(boolean enableInSingleplayer, boolean starterKitEnabled, boolean requireRulesConfirmation,
                    String rulesText, boolean enableItemCleanup, int itemCleanupIntervalMinutes,
                    int itemCleanupWarningSeconds, int itemCleanupCountdownSeconds) {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final ServerConfig DEFAULTS = new ServerConfig(
            false, true, true, "", true, 5, 60, 10);
    static final String FILE_NAME = "fireflymc-fabric-server.json";

    static ServerConfig load(Path worldRoot) {
        Path file = worldRoot.resolve(FILE_NAME);
        try {
            if (Files.notExists(file)) {
                Files.writeString(file, GSON.toJson(DEFAULTS) + "\n",
                        java.nio.file.StandardOpenOption.CREATE_NEW);
                return DEFAULTS;
            }
            return parse(Files.readString(file));
        } catch (IOException | RuntimeException exception) {
            FireflyMCMod.LOGGER.error("Cannot read {}; Fabric gameplay features are disabled for this world",
                    FILE_NAME, exception);
            return null;
        }
    }

    static ServerConfig parse(String text) {
        JsonObject config = JsonParser.parseString(text).getAsJsonObject();
        return new ServerConfig(
                bool(config, "enableInSingleplayer", DEFAULTS.enableInSingleplayer),
                bool(config, "starterKitEnabled", DEFAULTS.starterKitEnabled),
                bool(config, "requireRulesConfirmation", DEFAULTS.requireRulesConfirmation),
                rulesText(config),
                bool(config, "enableItemCleanup", DEFAULTS.enableItemCleanup),
                integer(config, "itemCleanupIntervalMinutes", DEFAULTS.itemCleanupIntervalMinutes, 1, 60),
                integer(config, "itemCleanupWarningSeconds", DEFAULTS.itemCleanupWarningSeconds, 0, 300),
                integer(config, "itemCleanupCountdownSeconds", DEFAULTS.itemCleanupCountdownSeconds, 0, 60));
    }

    private static boolean bool(JsonObject config, String key, boolean defaultValue) {
        if (!config.has(key)) {
            return defaultValue;
        }
        var value = config.get(key).getAsJsonPrimitive();
        if (!value.isBoolean()) {
            throw new IllegalArgumentException(key + " must be a boolean");
        }
        return value.getAsBoolean();
    }

    private static int integer(JsonObject config, String key, int defaultValue, int minimum, int maximum) {
        if (!config.has(key)) {
            return defaultValue;
        }
        var value = config.get(key).getAsJsonPrimitive();
        if (!value.isNumber()) {
            throw new IllegalArgumentException(key + " must be an integer");
        }
        int number = value.getAsBigDecimal().intValueExact();
        if (number < minimum || number > maximum) {
            throw new IllegalArgumentException(key + " must be between " + minimum + " and " + maximum);
        }
        return number;
    }

    private static String rulesText(JsonObject config) {
        if (!config.has("rulesText")) {
            return DEFAULTS.rulesText;
        }
        var value = config.get("rulesText").getAsJsonPrimitive();
        if (!value.isString() || value.getAsString().length() > 1000) {
            throw new IllegalArgumentException("rulesText must be a string of at most 1000 characters");
        }
        return value.getAsString();
    }
}
