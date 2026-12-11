package firefly520.fireflymc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ServerConfigTest {
    @Test
    void partialConfigRetainsNeoForgeDefaultsAndSingleplayerOptIn() {
        var config = ServerConfig.parse("""
                {"rulesText": "Keep the spawn clear.", "starterKitEnabled": false}
                """);
        assertFalse(config.enableInSingleplayer());
        assertFalse(config.starterKitEnabled());
        assertTrue(config.requireRulesConfirmation());
        assertEquals("Keep the spawn clear.", config.rulesText());
        assertTrue(config.enableItemCleanup());
        assertEquals(5, config.itemCleanupIntervalMinutes());
        assertEquals(60, config.itemCleanupWarningSeconds());
        assertEquals(10, config.itemCleanupCountdownSeconds());
    }

    @Test
    void invalidTypesAndIntervalsAreRejected() {
        assertThrows(RuntimeException.class, () -> ServerConfig.parse("""
                {"starterKitEnabled": "false"}
                """));
        assertThrows(RuntimeException.class, () -> ServerConfig.parse("""
                {"itemCleanupIntervalMinutes": 0}
                """));
        assertThrows(RuntimeException.class, () -> ServerConfig.parse("""
                {"itemCleanupIntervalMinutes": 1.5}
                """));
    }
}
