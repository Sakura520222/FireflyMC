package firefly520.fireflymc.story.book;

import firefly520.fireflymc.story.adapter.StorySessionGate;
import firefly520.fireflymc.story.chapter1.Chapter1Entry;
import firefly520.fireflymc.story.chapter1.Chapter1Ids;
import firefly520.fireflymc.story.progress.QuestState;
import firefly520.fireflymc.story.progress.StoryEncounterCheckpoint;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.prologue.PrologueIds;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.WrittenBookContent;

/**
 * Manages the FireflyMC story guidebook:
 * <ul>
 *   <li>Uses Patchouli ({@code patchouli:guide_book} with {@code patchouli:book="fireflymc:story_guide"})
 *       as a soft dependency whenever Patchouli is installed — with zero compile-time dependency or
 *       eager reflection.</li>
 *   <li>Gracefully degrades to a vanilla {@link Items#WRITTEN_BOOK} when Patchouli is absent.</li>
 *   <li>Grants exactly one initial copy per player upon entering the story (persisted in
 *       {@link StoryProgress} so relogging, respawning, or switching dimensions never duplicates it).</li>
 *   <li>Provides {@code /fireflymc book} reclaim for lost copies and syncs silent per-player
 *       progress advancements so Patchouli unlocks stage entries without spoiling later chapters.</li>
 * </ul>
 */
public final class StoryBookService {
    public static final ResourceLocation STORY_BOOK_ID =
        ResourceLocation.parse("fireflymc:story_guide");
    public static final ResourceLocation PATCHOULI_GUIDE_BOOK_ITEM =
        ResourceLocation.parse("patchouli:guide_book");
    public static final ResourceLocation PATCHOULI_BOOK_COMPONENT =
        ResourceLocation.parse("patchouli:book");

    public static final String CHECKPOINT_BOOK_DELIVERY = "story_book_delivery";
    public static final String FALLBACK_NBT_MARKER = "fireflymc_story_book";
    public static final long RECLAIM_COOLDOWN_TICKS = 20L * 5L;

    public static final ResourceLocation ADV_ROOT = adv("root");
    public static final ResourceLocation ADV_PROLOGUE_S2 = adv("prologue_s2");
    public static final ResourceLocation ADV_PROLOGUE_S3 = adv("prologue_s3");
    public static final ResourceLocation ADV_PROLOGUE_S4 = adv("prologue_s4");
    public static final ResourceLocation ADV_PROLOGUE_S5 = adv("prologue_s5");
    public static final ResourceLocation ADV_PROLOGUE_DONE = adv("prologue_done");
    public static final ResourceLocation ADV_CHAPTER1_S1 = adv("chapter1_s1");
    public static final ResourceLocation ADV_CHAPTER1_S2 = adv("chapter1_s2");
    public static final ResourceLocation ADV_CHAPTER1_S3 = adv("chapter1_s3");
    public static final ResourceLocation ADV_CHAPTER1_S4 = adv("chapter1_s4");
    public static final ResourceLocation ADV_CHAPTER1_S5 = adv("chapter1_s5");
    public static final ResourceLocation ADV_CHAPTER1_DONE = adv("chapter1_done");

    private static final String ADV_CRITERION = "unlock";
    private static final StoryBookService INSTANCE = new StoryBookService();

    private final Map<UUID, Long> lastReclaimTick = new HashMap<>();

    public enum ReclaimResult {
        GRANTED,
        ALREADY_IN_INVENTORY,
        ON_COOLDOWN,
        SESSION_CLOSED
    }

    public static StoryBookService instance() {
        return INSTANCE;
    }

    StoryBookService() {}

    /** Returns true when Patchouli's guide_book item and book data component are both registered. */
    public static boolean isPatchouliAvailable() {
        return BuiltInRegistries.ITEM.containsKey(PATCHOULI_GUIDE_BOOK_ITEM)
            && BuiltInRegistries.DATA_COMPONENT_TYPE.containsKey(PATCHOULI_BOOK_COMPONENT);
    }

    /** Builds the player's guidebook stack: Patchouli book when available, vanilla written book otherwise. */
    public static ItemStack createStoryBook(StoryProgress progress) {
        Objects.requireNonNull(progress, "progress");
        Optional<ItemStack> patchouli = createPatchouliBookIfAvailable();
        if (patchouli.isPresent()) {
            return patchouli.get();
        }
        return createFallbackWrittenBook(progress);
    }

    /** Creates the Patchouli guidebook stack using only vanilla registries (zero compile dep / reflection). */
    @SuppressWarnings("unchecked")
    public static Optional<ItemStack> createPatchouliBookIfAvailable() {
        Optional<Item> itemOpt = BuiltInRegistries.ITEM.getOptional(PATCHOULI_GUIDE_BOOK_ITEM);
        Optional<DataComponentType<?>> compOpt =
            BuiltInRegistries.DATA_COMPONENT_TYPE.getOptional(PATCHOULI_BOOK_COMPONENT);
        if (itemOpt.isEmpty() || compOpt.isEmpty()) {
            return Optional.empty();
        }
        try {
            ItemStack stack = new ItemStack(itemOpt.get());
            DataComponentType<ResourceLocation> bookComponent =
                (DataComponentType<ResourceLocation>) compOpt.get();
            stack.set(bookComponent, STORY_BOOK_ID);
            return Optional.of(stack);
        } catch (ClassCastException | IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    /** Creates a vanilla Written Book fallback containing translatable opening, guide, and stage summaries. */
    public static ItemStack createFallbackWrittenBook(StoryProgress progress) {
        Objects.requireNonNull(progress, "progress");
        ItemStack stack = new ItemStack(Items.WRITTEN_BOOK);
        List<Filterable<Component>> pages = new ArrayList<>();
        pages.add(Filterable.passThrough(Component.translatable("book.fireflymc.story.fallback.page1")));
        pages.add(Filterable.passThrough(Component.translatable("book.fireflymc.story.fallback.page2")));
        pages.add(Filterable.passThrough(Component.translatable("book.fireflymc.story.fallback.page3")));
        pages.add(Filterable.passThrough(Component.translatable("book.fireflymc.story.fallback.page4")));
        if (Chapter1Entry.isEligible(progress)) {
            pages.add(Filterable.passThrough(Component.translatable("book.fireflymc.story.fallback.page5_ch1")));
        }
        pages.add(Filterable.passThrough(Component.translatable("book.fireflymc.story.fallback.page6_lore")));

        stack.set(
            DataComponents.WRITTEN_BOOK_CONTENT,
            new WrittenBookContent(
                Filterable.passThrough("FireflyMC Field Notes"),
                "FireflyMC",
                0,
                pages,
                true
            )
        );
        stack.set(DataComponents.CUSTOM_NAME, Component.translatable("book.fireflymc.story.name"));
        CompoundTag custom = new CompoundTag();
        custom.putBoolean(FALLBACK_NBT_MARKER, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(custom));
        return stack;
    }

    /** Returns true if {@code stack} is either our Patchouli storybook or our vanilla fallback book. */
    public static boolean isStoryBook(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        Optional<Item> patchouliItem = BuiltInRegistries.ITEM.getOptional(PATCHOULI_GUIDE_BOOK_ITEM);
        Optional<DataComponentType<?>> compOpt =
            BuiltInRegistries.DATA_COMPONENT_TYPE.getOptional(PATCHOULI_BOOK_COMPONENT);
        if (patchouliItem.isPresent() && compOpt.isPresent() && stack.is(patchouliItem.get())) {
            Object value = stack.get(compOpt.get());
            if (STORY_BOOK_ID.equals(value)) {
                return true;
            }
        }
        if (stack.is(Items.WRITTEN_BOOK)) {
            CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
            if (custom != null && custom.copyTag().getBoolean(FALLBACK_NBT_MARKER)) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasDeliveredInitialBook(StoryProgress progress) {
        Objects.requireNonNull(progress, "progress");
        return progress.encounter(CHECKPOINT_BOOK_DELIVERY)
            .map(cp -> cp.metadata().getBoolean("granted"))
            .orElse(false);
    }

    public static void markInitialBookDelivered(StoryProgress progress) {
        Objects.requireNonNull(progress, "progress");
        CompoundTag meta = new CompoundTag();
        meta.putBoolean("granted", true);
        progress.putEncounter(
            CHECKPOINT_BOOK_DELIVERY,
            new StoryEncounterCheckpoint("delivered", 1.0D, 1.0D, meta)
        );
    }

    /** Computes which silent Patchouli unlock advancements should currently be granted for {@code progress}. */
    public static List<ResourceLocation> expectedAdvancements(StoryProgress progress) {
        Objects.requireNonNull(progress, "progress");
        List<ResourceLocation> result = new ArrayList<>();
        result.add(ADV_ROOT);
        if (isReached(progress, PrologueIds.QUEST_OPEN_VAULT)) {
            result.add(ADV_PROLOGUE_S2);
        }
        if (isReached(progress, PrologueIds.QUEST_SEPARATE_PLAYBACK)) {
            result.add(ADV_PROLOGUE_S3);
        }
        if (isReached(progress, PrologueIds.QUEST_RECOVER_CORE)) {
            result.add(ADV_PROLOGUE_S4);
        }
        if (isReached(progress, PrologueIds.QUEST_CALIBRATE_AND_RETURN)) {
            result.add(ADV_PROLOGUE_S5);
        }
        if (progress.getQuestState(PrologueIds.QUEST_EMBERS_END) == QuestState.COMPLETED) {
            result.add(ADV_PROLOGUE_DONE);
        }
        if (Chapter1Entry.isEligible(progress) && isReached(progress, Chapter1Ids.QUEST_FIND_STATION)) {
            result.add(ADV_CHAPTER1_S1);
        }
        if (isReached(progress, Chapter1Ids.QUEST_FIRST_MEETING)) {
            result.add(ADV_CHAPTER1_S2);
        }
        if (isReached(progress, Chapter1Ids.QUEST_FIND_FALSE_LOOP)) {
            result.add(ADV_CHAPTER1_S3);
        }
        if (isReached(progress, Chapter1Ids.QUEST_RESTORE_AND_SEND)) {
            result.add(ADV_CHAPTER1_S4);
        }
        if (isReached(progress, Chapter1Ids.QUEST_VERIFY_RECEIPT)) {
            result.add(ADV_CHAPTER1_S5);
        }
        if (progress.getQuestState(Chapter1Ids.QUEST_VERIFY_RECEIPT) == QuestState.COMPLETED) {
            result.add(ADV_CHAPTER1_DONE);
        }
        return List.copyOf(result);
    }

    /**
     * Called on server thread after reconcile or quest advancement. Grants the initial guidebook
     * exactly once per player and syncs silent stage advancements for Patchouli.
     */
    public boolean onPlayerStorySynced(ServerPlayer player, StoryProgress progress) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(progress, "progress");
        if (!StorySessionGate.isOpen(player)) {
            return false;
        }
        syncProgressAdvancements(player, progress);
        return ensureInitialBookGranted(player, progress);
    }

    /** Grants the initial guidebook once per player (persisted in {@link StoryProgress}). */
    public boolean ensureInitialBookGranted(ServerPlayer player, StoryProgress progress) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(progress, "progress");
        if (!StorySessionGate.isOpen(player)) {
            return false;
        }
        if (hasDeliveredInitialBook(progress)) {
            return false;
        }
        markInitialBookDelivered(progress);
        if (!hasStoryBookInInventory(player)) {
            giveBookToPlayer(player, createStoryBook(progress));
            player.sendSystemMessage(
                Component.translatable("story.fireflymc.book.received").withStyle(ChatFormatting.AQUA));
        }
        return true;
    }

    /** Handles {@code /fireflymc book} reclaim requests with cooldown and duplicate-stack protection. */
    public ReclaimResult reclaimBook(ServerPlayer player, StoryProgress progress) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(progress, "progress");
        if (!StorySessionGate.isOpen(player)) {
            return ReclaimResult.SESSION_CLOSED;
        }
        long currentTick = player.server.getTickCount();
        Long lastTick = lastReclaimTick.get(player.getUUID());
        if (lastTick != null && currentTick - lastTick < RECLAIM_COOLDOWN_TICKS) {
            return ReclaimResult.ON_COOLDOWN;
        }
        syncProgressAdvancements(player, progress);
        if (hasStoryBookInInventory(player)) {
            return ReclaimResult.ALREADY_IN_INVENTORY;
        }
        lastReclaimTick.put(player.getUUID(), currentTick);
        markInitialBookDelivered(progress);
        giveBookToPlayer(player, createStoryBook(progress));
        return ReclaimResult.GRANTED;
    }

    /** Grants all earned silent story advancements so Patchouli unlocks the player's current pages. */
    public void syncProgressAdvancements(ServerPlayer player, StoryProgress progress) {
        MinecraftServer server = player.server;
        if (server == null) {
            return;
        }
        for (ResourceLocation advId : expectedAdvancements(progress)) {
            AdvancementHolder holder = server.getAdvancements().get(advId);
            if (holder != null && !player.getAdvancements().getOrStartProgress(holder).isDone()) {
                player.getAdvancements().award(holder, ADV_CRITERION);
            }
        }
    }

    public static boolean hasStoryBookInInventory(ServerPlayer player) {
        Inventory inv = player.getInventory();
        for (int slot = 0; slot < inv.getContainerSize(); slot++) {
            if (isStoryBook(inv.getItem(slot))) {
                return true;
            }
        }
        return false;
    }

    public void cleanupPlayer(UUID playerId) {
        lastReclaimTick.remove(playerId);
    }

    public void clearAll() {
        lastReclaimTick.clear();
    }

    private static void giveBookToPlayer(ServerPlayer player, ItemStack stack) {
        if (!player.getInventory().add(stack) && !stack.isEmpty()) {
            player.drop(stack, false);
        }
    }

    private static boolean isReached(StoryProgress progress, ResourceLocation questId) {
        QuestState state = progress.getQuestState(questId);
        return state == QuestState.ACTIVE || state == QuestState.COMPLETED;
    }

    private static ResourceLocation adv(String name) {
        return ResourceLocation.fromNamespaceAndPath("fireflymc", "story/" + name);
    }
}
