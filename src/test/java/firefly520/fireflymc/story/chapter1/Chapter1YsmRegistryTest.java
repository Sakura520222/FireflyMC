package firefly520.fireflymc.story.chapter1;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class Chapter1YsmRegistryTest {

    @Test
    void resolvesExactAndYsmExtensionVariantsAgainstLiveRegistry() {
        Set<String> registered = Set.of(
            "default",
            "wine_fox/18_wedding",
            "流萤-春日手信v1.0.ysm"
        );

        // Exact match with .ysm
        assertEquals(
            Optional.of("流萤-春日手信v1.0.ysm"),
            Chapter1YsmRegistry.resolveRegisteredModelId("流萤-春日手信v1.0.ysm", registered)
        );
        // Legacy server config omitting .ysm auto-resolves to registered .ysm archive ID
        assertEquals(
            Optional.of("流萤-春日手信v1.0.ysm"),
            Chapter1YsmRegistry.resolveRegisteredModelId("流萤-春日手信v1.0", registered)
        );
        // Builtin folder model resolves without adding .ysm
        assertEquals(
            Optional.of("wine_fox/18_wedding"),
            Chapter1YsmRegistry.resolveRegisteredModelId("wine_fox/18_wedding", registered)
        );
        // Missing model returns empty so caller waits/retries for async YSM reload
        assertEquals(
            Optional.empty(),
            Chapter1YsmRegistry.resolveRegisteredModelId("nonexistent-model", registered)
        );
    }

    @Test
    void resolvesUnpackedFolderModelWhenConfigIncludesYsmExtensionAndSubfolderPaths() {
        Set<String> unpacked = Set.of("default", "流萤-春日手信v1.0");
        assertEquals(
            Optional.of("流萤-春日手信v1.0"),
            Chapter1YsmRegistry.resolveRegisteredModelId("流萤-春日手信v1.0.ysm", unpacked)
        );

        Set<String> nested = Set.of("default", "custom_pack/流萤-春日手信v1.0.ysm");
        assertEquals(
            Optional.of("custom_pack/流萤-春日手信v1.0.ysm"),
            Chapter1YsmRegistry.resolveRegisteredModelId("流萤-春日手信v1.0", nested)
        );
    }

    @Test
    void normalizesLegacyStemFallbackToCanonicalYsmArchiveId() {
        assertEquals(
            Chapter1Ids.YSM_FIREFLY_MODEL_ID,
            Chapter1YsmRegistry.normalizeFallbackModelId(Chapter1Ids.YSM_FIREFLY_MODEL_STEM)
        );
        assertEquals(
            "流萤-春日手信v1.0.ysm",
            Chapter1YsmRegistry.normalizeFallbackModelId("流萤-春日手信v1.0.ysm")
        );
        assertEquals(
            "wine_fox/18_wedding",
            Chapter1YsmRegistry.normalizeFallbackModelId("wine_fox/18_wedding")
        );
    }

    @Test
    void unquotesBrigadierModelSuggestions() {
        assertEquals(
            "流萤-春日手信v1.0.ysm",
            Chapter1YsmRegistry.unquoteSuggestion("\"流萤-春日手信v1.0.ysm\"")
        );
        assertEquals("default", Chapter1YsmRegistry.unquoteSuggestion("default"));
        assertEquals(
            "pack/a\"b'c.ysm",
            Chapter1YsmRegistry.unquoteSuggestion("\"pack/a\\\"b\\'c.ysm\"")
        );
    }

    @Test
    void summarizesRegisteredIdsWithCap() {
        assertEquals("[]", Chapter1YsmRegistry.summarizeIds(List.of(), 5));
        assertEquals("[a, b, ... (+2 more)]",
            Chapter1YsmRegistry.summarizeIds(List.of("a", "b", "c", "d"), 2));
    }
}
