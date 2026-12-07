package firefly520.fireflymc.story.engine;

import firefly520.fireflymc.story.condition.ConditionPersistence;
import firefly520.fireflymc.story.condition.ConditionTypes;
import firefly520.fireflymc.story.condition.StoryCondition;
import firefly520.fireflymc.story.definition.QuestDefinition;
import firefly520.fireflymc.story.definition.RequirementDefinition;
import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.progress.RequirementProgressKey;
import firefly520.fireflymc.story.progress.StoryProgress;
import firefly520.fireflymc.story.progress.WorldStoryState;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * Formats and emits localized player chat prompts summarizing the active server difficulty,
 * effective requirements, and personal progress.
 */
public final class StoryDifficultyMessenger {
    public enum PromptReason {
        ONLINE_CHANGE("story.fireflymc.difficulty.changed"),
        OFFLINE_CHANGE("story.fireflymc.difficulty.offline_changed"),
        STATUS("story.fireflymc.difficulty.current");

        private final String translationKey;

        PromptReason(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return translationKey;
        }
    }

    private StoryDifficultyMessenger() {}

    public static Component formatDifficultyLabel(StoryDifficultyContext context) {
        Objects.requireNonNull(context, "context");
        StoryDifficultyTier tier = context.tier();
        Component base = Component.translatable(tier.translationKey());
        if (tier != StoryDifficultyTier.PEACEFUL && !context.mobSpawningEnabled()) {
            return Component.translatable(
                "story.fireflymc.difficulty.with_no_mob_spawning", base);
        }
        return base;
    }

    public static void sendActiveSummary(
        PromptReason reason,
        StoryProgress progress,
        WorldStoryState world,
        StoryRuntimeSnapshot snapshot,
        QuestEvaluator.CurrentState currentState,
        StoryDifficultyContext context,
        Consumer<Component> sink
    ) {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(currentState, "currentState");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(sink, "sink");

        List<QuestDefinition> active = activeDefinitions(progress, snapshot);
        if (active.isEmpty()) {
            return;
        }
        sink.accept(Component.translatable(
            reason.translationKey(),
            formatDifficultyLabel(context)
        ).withStyle(ChatFormatting.AQUA));
        for (QuestDefinition quest : active) {
            sendQuestDetails(quest, progress, world, currentState, context, sink);
        }
    }

    public static void sendQuestActivatedPrompt(
        QuestDefinition quest,
        StoryProgress progress,
        WorldStoryState world,
        QuestEvaluator.CurrentState currentState,
        StoryDifficultyContext context,
        Consumer<Component> sink
    ) {
        Objects.requireNonNull(quest, "quest");
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(currentState, "currentState");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(sink, "sink");

        // Keep activation chat minimal: one short quest header plus one concise difficulty hint.
        // Detailed requirement checklists remain in sendActiveSummary (difficulty change / status)
        // and the player's Field Notes storybook.
        sink.accept(Component.translatable(
            "story.fireflymc.difficulty.active_quest",
            quest.title(),
            formatDifficultyLabel(context)
        ).withStyle(ChatFormatting.GOLD));

        Component hint = quest.activeDifficultyHint(context);
        if (hint != null) {
            sink.accept(Component.translatable(
                "story.fireflymc.difficulty.hint",
                hint
            ).withStyle(ChatFormatting.GRAY));
        }
    }

    public static void sendQuestDetails(
        QuestDefinition quest,
        StoryProgress progress,
        WorldStoryState world,
        QuestEvaluator.CurrentState currentState,
        StoryDifficultyContext context,
        Consumer<Component> sink
    ) {
        sink.accept(Component.translatable(
            "story.fireflymc.difficulty.active_quest",
            quest.title(),
            formatDifficultyLabel(context)
        ).withStyle(ChatFormatting.GOLD));

        Component hint = quest.activeDifficultyHint(context);
        if (hint != null) {
            sink.accept(Component.translatable(
                "story.fireflymc.difficulty.hint",
                hint
            ).withStyle(ChatFormatting.GRAY));
        }

        for (RequirementDefinition requirement : quest.effectiveRequirements(context)) {
            sink.accept(formatRequirementProgress(
                quest.id(), requirement, progress, world, currentState));
        }
    }

    public static Component formatRequirementProgress(
        ResourceLocation questId,
        RequirementDefinition requirement,
        StoryProgress progress,
        WorldStoryState world,
        QuestEvaluator.CurrentState currentState
    ) {
        Component label = requirement.label() != null
            ? requirement.label()
            : describeCondition(requirement.condition());
        RequirementProgressKey key = new RequirementProgressKey(
            questId, requirement.id(), requirement.stateVersion());
        StoryCondition condition = requirement.condition();

        if (condition.persistence() == ConditionPersistence.COUNTER) {
            int current = progress.counter(key);
            int target = QuestEvaluator.counterThreshold(condition);
            boolean done = current >= target;
            return Component.translatable(
                "story.fireflymc.difficulty.requirement.counter",
                label,
                Math.min(current, target),
                target
            ).withStyle(done ? ChatFormatting.GREEN : ChatFormatting.WHITE);
        }
        if (condition instanceof ConditionTypes.InventoryCondition inventory) {
            int current = currentState.inventoryCount(inventory.item());
            int target = inventory.count();
            boolean done = current >= target;
            return Component.translatable(
                "story.fireflymc.difficulty.requirement.counter",
                label,
                Math.min(current, target),
                target
            ).withStyle(done ? ChatFormatting.GREEN : ChatFormatting.WHITE);
        }
        boolean done;
        if (condition.persistence() == ConditionPersistence.STICKY) {
            done = progress.isSatisfied(key);
        } else if (condition instanceof ConditionTypes.FlagCondition flag) {
            done = (flag.scope() == StoryCondition.Scope.PLAYER
                ? progress.getFlag(flag.flag())
                : world.getFlag(flag.flag())) == flag.value();
        } else {
            done = false;
        }
        return Component.translatable(
            done
                ? "story.fireflymc.difficulty.requirement.satisfied"
                : "story.fireflymc.difficulty.requirement.pending",
            label
        ).withStyle(done ? ChatFormatting.GREEN : ChatFormatting.WHITE);
    }

    public static Component describeCondition(StoryCondition condition) {
        Objects.requireNonNull(condition, "condition");
        if (condition instanceof ConditionTypes.PickupCondition pickup) {
            return Component.translatable(
                "story.fireflymc.condition.pickup", pickup.item().toString());
        }
        if (condition instanceof ConditionTypes.KillCondition kill) {
            String target = kill.entity() != null
                ? kill.entity().toString()
                : "#" + kill.entityTag();
            return Component.translatable("story.fireflymc.condition.kill", target);
        }
        if (condition instanceof ConditionTypes.CustomEventCondition custom) {
            return Component.translatable(
                "story.fireflymc.condition.custom_event", custom.event().toString());
        }
        if (condition instanceof ConditionTypes.EnterDimensionCondition dimension) {
            return Component.translatable(
                "story.fireflymc.condition.enter_dimension", dimension.dimension().toString());
        }
        if (condition instanceof ConditionTypes.EnterBiomeCondition biome) {
            String target = biome.biome() != null
                ? biome.biome().toString()
                : "#" + biome.biomeTag();
            return Component.translatable("story.fireflymc.condition.enter_biome", target);
        }
        if (condition instanceof ConditionTypes.EnterStructureCondition structure) {
            String target = structure.structure() != null
                ? structure.structure().toString()
                : "#" + structure.structureTag();
            return Component.translatable("story.fireflymc.condition.enter_structure", target);
        }
        if (condition instanceof ConditionTypes.AdvancementCondition advancement) {
            return Component.translatable(
                "story.fireflymc.condition.advancement", advancement.advancement().toString());
        }
        if (condition instanceof ConditionTypes.LocationCondition location) {
            return Component.translatable(
                "story.fireflymc.condition.location",
                Math.round(location.x()),
                Math.round(location.y()),
                Math.round(location.z()),
                location.dimension().toString()
            );
        }
        if (condition instanceof ConditionTypes.InventoryCondition inventory) {
            return Component.translatable(
                "story.fireflymc.condition.inventory", inventory.item().toString());
        }
        if (condition instanceof ConditionTypes.FlagCondition flag) {
            return Component.translatable("story.fireflymc.condition.flag", flag.flag());
        }
        return Component.literal(condition.getClass().getSimpleName());
    }

    private static List<QuestDefinition> activeDefinitions(
        StoryProgress progress,
        StoryRuntimeSnapshot snapshot
    ) {
        return progress.activeQuests().stream()
            .sorted(Comparator.comparing(ResourceLocation::toString))
            .map(snapshot.quests()::get)
            .filter(Objects::nonNull)
            .toList();
    }
}
