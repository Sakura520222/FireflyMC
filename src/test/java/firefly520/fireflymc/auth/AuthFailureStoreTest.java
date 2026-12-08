package firefly520.fireflymc.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class AuthFailureStoreTest {
    @TempDir Path directory;
    private final MutableClock clock = new MutableClock();

    private AuthFailureStore reconnect() throws Exception {
        return new AuthFailureStore(directory.resolve("failures.json"), clock);
    }

    @Test void partialFailuresSurviveReconnectRestartAndIdentityCaseChanges() throws Exception {
        assertEquals(2, reconnect().recordFailure("Alice", 3, 30));
        clock.now += 60 * 60_000; // Partial budgets do not expire merely by disconnecting or waiting.
        assertEquals(2, reconnect().remainingAttempts("ALICE", 3));
        assertEquals(1, reconnect().recordFailure("aLiCe", 3, 30));
        assertEquals(0, reconnect().recordFailure("Alice", 3, 30));
        assertEquals(30 * 60_000, reconnect().remainingLockoutMillis("alice"));
        assertEquals(3, reconnect().remainingAttempts("Bob", 3));
    }

    @Test void lockedSubmissionsDoNotExtendWindowAndExpiryRestoresBudget() throws Exception {
        AuthFailureStore store = reconnect();
        for (int i = 0; i < 3; i++) store.recordFailure("Alice", 3, 1);
        clock.now += 59_999;
        assertEquals(0, reconnect().recordFailure("ALICE", 3, 1));
        assertEquals(1, reconnect().remainingLockoutMillis("Alice"));
        clock.now++;
        assertEquals(0, reconnect().remainingLockoutMillis("Alice"));
        assertEquals(3, reconnect().remainingAttempts("Alice", 3));
        assertEquals(2, reconnect().recordFailure("Alice", 3, 1));
    }

    @Test void onlySuccessfulAuthenticationResetsPartialBudget() throws Exception {
        reconnect().recordFailure("Alice", 3, 30);
        reconnect().recordFailure("Bob", 3, 30);
        reconnect().clearAfterSuccess("ALICE");
        assertEquals(3, reconnect().remainingAttempts("alice", 3));
        assertEquals(2, reconnect().remainingAttempts("bob", 3));
    }

    @Test void zeroMinuteConfigurationStillDisconnectsAtExhaustionButAllowsNextBudget() throws Exception {
        assertEquals(0, reconnect().recordFailure("Alice", 1, 0));
        assertEquals(0, reconnect().remainingLockoutMillis("Alice"));
        assertEquals(1, reconnect().remainingAttempts("Alice", 1));
    }

    @Test void corruptRecordsFailClosedRatherThanRestoreFreshBudget() throws Exception {
        Files.writeString(directory.resolve("failures.json"), "{\"alice\":null}");
        assertThrows(IOException.class, this::reconnect);
        Files.writeString(directory.resolve("failures.json"), "not json");
        assertThrows(IOException.class, this::reconnect);
    }

    private static final class MutableClock extends Clock {
        long now = 1_000_000;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now); }
        @Override public long millis() { return now; }
    }
}
