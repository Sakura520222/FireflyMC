package firefly520.fireflymc.story.chapter1;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import firefly520.fireflymc.FireflyMCMod;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.synchronization.SuggestionProviders;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;

/**
 * Runtime probe for Yes Steve Model's live server model registry.
 *
 * <p>YSM 2.6.5 loads custom {@code .ysm} packages asynchronously on a native worker thread and
 * registers packed archives in {@code config/yes_steve_model/custom/} with their {@code .ysm}
 * extension intact (e.g. {@code 流萤-春日手信v1.0.ysm}), whereas folder models omit extensions (e.g.
 * {@code default}, {@code wine_fox/18_wedding}). Querying the live registry lets Chapter 1 wait
 * for async reloads to settle and match the exact registered key regardless of whether a server
 * config specifies the stem or full filename.</p>
 */
public final class Chapter1YsmRegistry {
    private static final String YSM_MAIN_CLASS = "com.elfmcys.yesstevemodel.YesSteveModel";
    // Obfuscated ServerModelManager in YSM 2.6.5-neoforge+mc1.21.1; only used as a best-effort
    // server-side probe alongside the public Brigadier SuggestionProvider below.
    private static final String YSM_265_SERVER_MANAGER_CLASS =
        "com.elfmcys.yesstevemodel.O0Ooo000O0ooO00Oooo00oOO";
    private static final String YSM_265_SERVER_MODELS_METHOD = "oOo0OO0O0o000OO0O000oo0o";
    private static final ResourceLocation YSM_MODELS_SUGGESTION_ID =
        ResourceLocation.fromNamespaceAndPath(Chapter1Ids.MOD_ID_YSM, "models");
    private static final long SUGGESTION_TIMEOUT_MS = 250L;

    private Chapter1YsmRegistry() {}

    /** Point-in-time view of YSM's server-side availability and registered model IDs. */
    public record RegistrySnapshot(
        boolean ysmLoaded,
        boolean ysmAvailable,
        boolean registryReadable,
        Set<String> registeredModelIds,
        String source
    ) {
        public RegistrySnapshot {
            registeredModelIds = Collections.unmodifiableSet(new LinkedHashSet<>(registeredModelIds));
            source = source == null ? "unknown" : source;
        }

        public static RegistrySnapshot notLoaded() {
            return new RegistrySnapshot(false, false, false, Set.of(), "not_loaded");
        }

        public static RegistrySnapshot unavailable(String source) {
            return new RegistrySnapshot(true, false, false, Set.of(), source);
        }
    }

    /** Probes YSM's live server model registry without throwing or depending on client classes. */
    public static RegistrySnapshot probe(@Nullable MinecraftServer server) {
        if (!isYsmModLoaded()) {
            return RegistrySnapshot.notLoaded();
        }
        Optional<Boolean> availableOpt = invokeYsmIsAvailable();
        boolean ysmAvailable = availableOpt.orElse(true);
        if (!ysmAvailable) {
            return RegistrySnapshot.unavailable("native_unavailable");
        }

        Optional<Set<String>> serverMapModels = readYsm265ServerModelMap();
        if (serverMapModels.isPresent()) {
            return new RegistrySnapshot(true, true, true, serverMapModels.get(), "ysm_server_map");
        }

        if (server != null) {
            Optional<Set<String>> suggestionModels = readBrigadierModelSuggestions(server);
            if (suggestionModels.isPresent()) {
                return new RegistrySnapshot(true, true, true, suggestionModels.get(), "brigadier_suggestions");
            }
        }

        return new RegistrySnapshot(true, true, false, Set.of(), "unreadable");
    }

    /**
     * Resolves {@code configuredId} against the live set of model IDs registered in YSM.
     *
     * <p>Matching priority:
     * <ol>
     *   <li>Exact match against {@code configuredId}.</li>
     *   <li>{@code configuredId + ".ysm"} when {@code configuredId} omits the suffix.</li>
     *   <li>{@code configuredId} without trailing {@code .ysm}.</li>
     *   <li>Folder-prefixed match whose basename (after {@code /}) matches any of the above.</li>
     *   <li>Case-insensitive match on the same candidates.</li>
     * </ol></p>
     */
    public static Optional<String> resolveRegisteredModelId(
        @Nullable String configuredId,
        Collection<String> registeredModelIds
    ) {
        if (configuredId == null || configuredId.isBlank()
            || registeredModelIds == null || registeredModelIds.isEmpty()) {
            return Optional.empty();
        }
        String trimmed = configuredId.trim();
        String withExt = endsWithYsm(trimmed) ? trimmed : trimmed + ".ysm";
        String withoutExt = endsWithYsm(trimmed)
            ? trimmed.substring(0, trimmed.length() - 4)
            : trimmed;

        // 1-3. Direct exact candidates
        if (registeredModelIds.contains(trimmed)) {
            return Optional.of(trimmed);
        }
        if (registeredModelIds.contains(withExt)) {
            return Optional.of(withExt);
        }
        if (registeredModelIds.contains(withoutExt)) {
            return Optional.of(withoutExt);
        }

        // 4. Folder-prefixed exact basename match (e.g. custom/流萤-春日手信v1.0.ysm)
        for (String candidate : List.of(trimmed, withExt, withoutExt)) {
            String candidateBase = basename(candidate);
            for (String registered : registeredModelIds) {
                if (registered != null && basename(registered).equals(candidateBase)) {
                    return Optional.of(registered);
                }
            }
        }

        // 5. Case-insensitive fallback
        String lowerTrimmed = trimmed.toLowerCase(Locale.ROOT);
        String lowerWithExt = withExt.toLowerCase(Locale.ROOT);
        String lowerWithoutExt = withoutExt.toLowerCase(Locale.ROOT);
        for (String registered : registeredModelIds) {
            if (registered == null) {
                continue;
            }
            String lowerReg = registered.toLowerCase(Locale.ROOT);
            String lowerBase = basename(registered).toLowerCase(Locale.ROOT);
            if (lowerReg.equals(lowerTrimmed)
                || lowerReg.equals(lowerWithExt)
                || lowerReg.equals(lowerWithoutExt)
                || lowerBase.equals(lowerTrimmed)
                || lowerBase.equals(lowerWithExt)
                || lowerBase.equals(lowerWithoutExt)) {
                return Optional.of(registered);
            }
        }
        return Optional.empty();
    }

    /**
     * Normalizes a configured model ID when YSM's live registry cannot be read (e.g. offline/unit
     * environments): upgrades the legacy stem {@code 流萤-春日手信v1.0} to the canonical YSM 2.6.5
     * archive ID {@code 流萤-春日手信v1.0.ysm}, leaving custom administrator IDs untouched.
     */
    public static String normalizeFallbackModelId(String configuredId) {
        Objects.requireNonNull(configuredId, "configuredId");
        String trimmed = configuredId.trim();
        if (Chapter1Ids.YSM_FIREFLY_MODEL_STEM.equals(trimmed)) {
            return Chapter1Ids.YSM_FIREFLY_MODEL_ID;
        }
        return trimmed;
    }

    /** Strips Brigadier double-quote wrapping and unescapes {@code \"} / {@code \'} from YSM suggestions. */
    public static String unquoteSuggestion(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            String inner = trimmed.substring(1, trimmed.length() - 1);
            return inner.replace("\\\"", "\"").replace("\\'", "'");
        }
        return trimmed;
    }

    /** Formats a short diagnostic preview of registered model IDs for server logs. */
    public static String summarizeIds(Collection<String> ids, int maxItems) {
        if (ids == null || ids.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        int count = 0;
        for (String id : ids) {
            if (count > 0) {
                sb.append(", ");
            }
            if (count >= maxItems) {
                sb.append("... (+").append(ids.size() - maxItems).append(" more)");
                break;
            }
            sb.append(id);
            count++;
        }
        sb.append(']');
        return sb.toString();
    }

    private static boolean isYsmModLoaded() {
        try {
            ModList modList = ModList.get();
            return modList != null && modList.isLoaded(Chapter1Ids.MOD_ID_YSM);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static Optional<Boolean> invokeYsmIsAvailable() {
        try {
            Class<?> mainClass = Class.forName(YSM_MAIN_CLASS);
            Method isAvailable = mainClass.getMethod("isAvailable");
            Object result = isAvailable.invoke(null);
            if (result instanceof Boolean bool) {
                return Optional.of(bool);
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            FireflyMCMod.LOGGER.debug(
                "[Chapter1] Unable to query {}.isAvailable(): {}",
                YSM_MAIN_CLASS, exception.getMessage());
        }
        return Optional.empty();
    }

    private static Optional<Set<String>> readYsm265ServerModelMap() {
        try {
            Class<?> managerClass = Class.forName(YSM_265_SERVER_MANAGER_CLASS);
            Method getModels = managerClass.getMethod(YSM_265_SERVER_MODELS_METHOD);
            Object rawMap = getModels.invoke(null);
            if (rawMap instanceof Map<?, ?> map) {
                Set<String> keys = new LinkedHashSet<>();
                for (Object key : map.keySet()) {
                    if (key instanceof String str && !str.isBlank()) {
                        keys.add(str);
                    }
                }
                return Optional.of(keys);
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            FireflyMCMod.LOGGER.debug(
                "[Chapter1] YSM 2.6.5 direct server model map unavailable ({}); will try Brigadier suggestions",
                exception.getMessage());
        }
        return Optional.empty();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Optional<Set<String>> readBrigadierModelSuggestions(MinecraftServer server) {
        try {
            SuggestionProvider provider = SuggestionProviders.getProvider(YSM_MODELS_SUGGESTION_ID);
            if (provider == null || provider == SuggestionProviders.ASK_SERVER) {
                return Optional.empty();
            }
            CommandSourceStack source = server.createCommandSourceStack();
            CommandContext<CommandSourceStack> ctx = new CommandContext<>(
                source, "", Map.of(), null, server.getCommands().getDispatcher().getRoot(),
                List.of(), com.mojang.brigadier.context.StringRange.at(0), null, null, false
            );
            CompletableFuture<Suggestions> future =
                provider.getSuggestions(ctx, new SuggestionsBuilder("", 0));
            Suggestions suggestions = future.get(SUGGESTION_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            Set<String> keys = new LinkedHashSet<>();
            for (Suggestion suggestion : suggestions.getList()) {
                String unquoted = unquoteSuggestion(suggestion.getText());
                if (!unquoted.isBlank()) {
                    keys.add(unquoted);
                }
            }
            return Optional.of(keys);
        } catch (Exception exception) {
            FireflyMCMod.LOGGER.debug(
                "[Chapter1] Failed reading YSM Brigadier model suggestions: {}",
                exception.getMessage());
            return Optional.empty();
        }
    }

    private static boolean endsWithYsm(String value) {
        return value.toLowerCase(Locale.ROOT).endsWith(".ysm");
    }

    private static String basename(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }
}
