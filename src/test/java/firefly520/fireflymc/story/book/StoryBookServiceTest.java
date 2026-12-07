package firefly520.fireflymc.story.book;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import firefly520.fireflymc.story.chapter1.Chapter1Ids;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.prologue.PrologueIds;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StoryBookServiceTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void vanillaFallbackBookContainsTranslatablePagesAndHidesChapter1UntilEligible() {
        StoryProgress prologueProgress = new StoryProgress();
        ItemStack prologueBook = StoryBookService.createFallbackWrittenBook(prologueProgress);
        assertTrue(prologueBook.is(Items.WRITTEN_BOOK));
        assertTrue(StoryBookService.isStoryBook(prologueBook));
        WrittenBookContent prologueContent = prologueBook.get(DataComponents.WRITTEN_BOOK_CONTENT);
        assertNotNull(prologueContent);
        assertEquals(5, prologueContent.pages().size(),
            "Prologue player fallback book must omit Chapter 1 page");

        StoryProgress ch1Progress = new StoryProgress();
        ch1Progress.activate(PrologueIds.QUEST_EMBERS_END);
        ch1Progress.complete(PrologueIds.QUEST_EMBERS_END);
        ItemStack ch1Book = StoryBookService.createFallbackWrittenBook(ch1Progress);
        WrittenBookContent ch1Content = ch1Book.get(DataComponents.WRITTEN_BOOK_CONTENT);
        assertNotNull(ch1Content);
        assertEquals(6, ch1Content.pages().size(),
            "Chapter 1 eligible player fallback book includes Chapter 1 overview page");
    }

    @Test
    void initialDeliveryFlagPersistsAcrossStoryProgressNbtRoundTrip() {
        StoryProgress original = new StoryProgress();
        assertFalse(StoryBookService.hasDeliveredInitialBook(original));

        StoryBookService.markInitialBookDelivered(original);
        assertTrue(StoryBookService.hasDeliveredInitialBook(original));

        CompoundTag saved = original.serializeNBT(RegistryAccess.EMPTY);
        StoryProgress restored = new StoryProgress();
        restored.deserializeNBT(RegistryAccess.EMPTY, saved);
        assertTrue(StoryBookService.hasDeliveredInitialBook(restored),
            "Book delivery state must survive save/reload so relogging never duplicates the book");
    }

    @Test
    void expectedAdvancementsTrackPlayerStageProgressionWithoutPrematureChapter1Unlock() {
        StoryProgress progress = new StoryProgress();
        progress.activate(PrologueIds.QUEST_VERIFY_ROUTE);
        assertEquals(List.of(StoryBookService.ADV_ROOT), StoryBookService.expectedAdvancements(progress));

        progress.activate(PrologueIds.QUEST_OPEN_VAULT);
        progress.activate(PrologueIds.QUEST_SEPARATE_PLAYBACK);
        List<ResourceLocation> midPrologue = StoryBookService.expectedAdvancements(progress);
        assertTrue(midPrologue.contains(StoryBookService.ADV_PROLOGUE_S2));
        assertTrue(midPrologue.contains(StoryBookService.ADV_PROLOGUE_S3));
        assertFalse(midPrologue.contains(StoryBookService.ADV_CHAPTER1_S1));

        progress.activate(PrologueIds.QUEST_EMBERS_END);
        progress.complete(PrologueIds.QUEST_EMBERS_END);
        progress.activate(Chapter1Ids.QUEST_FIND_STATION);
        List<ResourceLocation> enteredCh1 = StoryBookService.expectedAdvancements(progress);
        assertTrue(enteredCh1.contains(StoryBookService.ADV_PROLOGUE_DONE));
        assertTrue(enteredCh1.contains(StoryBookService.ADV_CHAPTER1_S1));
        assertFalse(enteredCh1.contains(StoryBookService.ADV_CHAPTER1_S2));
    }

    @Test
    void patchouliBookResourcesAreValidBilingualReferencedAndSpoilerFree() throws IOException {
        Path bookJsonPath = Path.of("src/main/resources/data/fireflymc/patchouli_books/story_guide/book.json");
        JsonObject bookJson = JsonParser.parseString(Files.readString(bookJsonPath, StandardCharsets.UTF_8))
            .getAsJsonObject();
        assertTrue(bookJson.get("use_resource_pack").getAsBoolean(),
            "Patchouli 1.21.1 requires use_resource_pack: true");

        Path zhDir = Path.of("src/main/resources/assets/fireflymc/patchouli_books/story_guide/zh_cn");
        Path enDir = Path.of("src/main/resources/assets/fireflymc/patchouli_books/story_guide/en_us");
        Path advDir = Path.of("src/main/resources/data/fireflymc/advancement/story");

        Set<String> zhFiles = relativeJsonPaths(zhDir);
        Set<String> enFiles = relativeJsonPaths(enDir);
        assertEquals(zhFiles, enFiles, "zh_cn and en_us Patchouli book trees must have identical structure");
        assertTrue(zhFiles.size() >= 19, "Expected 4 categories + 15 entries per language");

        JsonObject zhLang = JsonParser.parseString(
            Files.readString(Path.of("src/main/resources/assets/fireflymc/lang/zh_cn.json"), StandardCharsets.UTF_8))
            .getAsJsonObject();
        JsonObject enLang = JsonParser.parseString(
            Files.readString(Path.of("src/main/resources/assets/fireflymc/lang/en_us.json"), StandardCharsets.UTF_8))
            .getAsJsonObject();

        for (String field : List.of("name", "subtitle", "landing_text")) {
            String key = bookJson.get(field).getAsString();
            assertTrue(zhLang.has(key), "Missing zh_cn key for book.json " + field + ": " + key);
            assertTrue(enLang.has(key), "Missing en_us key for book.json " + field + ": " + key);
        }

        for (String rel : zhFiles) {
            for (Path dir : List.of(zhDir, enDir)) {
                String raw = Files.readString(dir.resolve(rel), StandardCharsets.UTF_8);
                JsonObject parsed = JsonParser.parseString(raw).getAsJsonObject();
                for (String advField : List.of("advancement", "turnin")) {
                    if (parsed.has(advField)) {
                        String advId = parsed.get(advField).getAsString();
                        assertTrue(advId.startsWith("fireflymc:story/"), "Unexpected advancement namespace: " + advId);
                        String fileName = advId.substring("fireflymc:story/".length()) + ".json";
                        assertTrue(Files.isRegularFile(advDir.resolve(fileName)),
                            "Referenced advancement file missing: " + fileName + " from " + rel);
                    }
                }
                if (rel.startsWith("entries/prologue/")) {
                    assertFalse(raw.contains("流萤"), "Prologue book entry must not spoil Firefly: " + rel);
                    assertFalse(raw.toLowerCase().replace("fireflymc", "").contains("firefly"),
                        "Prologue book entry must not spoil Firefly in English: " + rel);
                }
            }
        }
    }

    private static Set<String> relativeJsonPaths(Path root) throws IOException {
        try (var stream = Files.walk(root)) {
            return stream
                .filter(Files::isRegularFile)
                .filter(p -> p.getFileName().toString().endsWith(".json"))
                .map(p -> root.relativize(p).toString().replace('\\', '/'))
                .collect(Collectors.toSet());
        }
    }
}
