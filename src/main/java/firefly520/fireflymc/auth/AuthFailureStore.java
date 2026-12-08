package firefly520.fireflymc.auth;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.time.Clock;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Server-owned attempt budget, keyed exactly like password records, never by connection or UUID. */
final class AuthFailureStore {
    private static final Gson GSON = new Gson();
    private final Path file;
    private final Clock clock;
    private final Map<String, Failure> failures;

    AuthFailureStore(Path file, Clock clock) throws IOException {
        this.file = file;
        this.clock = clock;
        try {
            Map<String, Failure> loaded = Files.exists(file)
                    ? GSON.fromJson(Files.readString(file), new TypeToken<Map<String, Failure>>() {}.getType()) : null;
            failures = loaded == null ? new HashMap<>() : new HashMap<>(loaded);
            for (Map.Entry<String, Failure> entry : failures.entrySet()) {
                Failure failure = entry.getValue();
                if (!entry.getKey().equals(key(entry.getKey())) || failure == null
                        || failure.attempts <= 0 || failure.lockedUntil < 0) {
                    throw new IOException("Invalid server authentication failure record");
                }
            }
        } catch (RuntimeException e) {
            throw new IOException("Invalid server authentication failure records", e);
        }
    }

    synchronized long remainingLockoutMillis(String name) throws IOException {
        Failure failure = current(name);
        return failure == null || failure.lockedUntil == 0 ? 0 : Math.max(0, failure.lockedUntil - clock.millis());
    }

    synchronized int remainingAttempts(String name, int maxAttempts) throws IOException {
        Failure failure = current(name);
        return failure == null ? maxAttempts : Math.max(0, maxAttempts - failure.attempts);
    }

    synchronized int recordFailure(String name, int maxAttempts, int lockoutMinutes) throws IOException {
        String key = key(name);
        Failure previous = current(name);
        if (previous != null && previous.lockedUntil > clock.millis()) return 0;
        int attempts = previous == null ? 1 : (int) Math.min(maxAttempts, (long) previous.attempts + 1);
        long lockedUntil = attempts >= maxAttempts ? clock.millis() + lockoutMinutes * 60_000L : 0;
        failures.put(key, new Failure(attempts, lockedUntil));
        save(); // Persist partial failures too: disconnect/restart must not replenish the budget.
        return Math.max(0, maxAttempts - attempts);
    }

    synchronized void clearAfterSuccess(String name) throws IOException {
        if (failures.remove(key(name)) != null) save();
    }

    private Failure current(String name) throws IOException {
        Failure failure = failures.get(key(name));
        if (failure != null && failure.lockedUntil != 0 && failure.lockedUntil <= clock.millis()) {
            failures.remove(key(name));
            save();
            return null;
        }
        return failure;
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private void save() throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temporary, GSON.toJson(failures));
        try {
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private record Failure(int attempts, long lockedUntil) {}
}
