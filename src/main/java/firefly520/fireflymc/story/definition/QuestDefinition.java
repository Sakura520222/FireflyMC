package firefly520.fireflymc.story.definition;

import firefly520.fireflymc.story.action.StoryAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/** Immutable quest content; runtime progress never mutates this definition. */
public record QuestDefinition(
    ResourceLocation id,
    ResourceLocation chapter,
    Component title,
    Component subtitle,
    List<Component> description,
    @Nullable String icon,
    boolean initial,
    List<RequirementDefinition> requirements,
    DifficultyRequirements difficultyRequirements,
    Map<StoryDifficultyTier, Component> difficultyHints,
    @Nullable Component noMobSpawningHint,
    List<StoryAction> onComplete
) {
    public QuestDefinition(
        ResourceLocation id,
        ResourceLocation chapter,
        Component title,
        Component subtitle,
        List<Component> description,
        @Nullable String icon,
        boolean initial,
        List<RequirementDefinition> requirements,
        List<StoryAction> onComplete
    ) {
        this(
            id,
            chapter,
            title,
            subtitle,
            description,
            icon,
            initial,
            requirements,
            DifficultyRequirements.EMPTY,
            Map.of(),
            null,
            onComplete
        );
    }

    public QuestDefinition {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(chapter, "chapter");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(subtitle, "subtitle");
        description = List.copyOf(description);
        requirements = List.copyOf(requirements);
        difficultyRequirements = Objects.requireNonNull(
            difficultyRequirements, "difficultyRequirements");
        difficultyHints = immutableHints(difficultyHints);
        onComplete = List.copyOf(onComplete);
    }

    public boolean hasDifficultyVariants() {
        return !difficultyRequirements.isEmpty()
            || !difficultyHints.isEmpty()
            || noMobSpawningHint != null;
    }

    public boolean hasAnyRequirements() {
        if (!requirements.isEmpty()) {
            return true;
        }
        return difficultyRequirements.declaredBranches().stream()
            .anyMatch(branch -> !branch.requirements().isEmpty());
    }

    public List<EffectiveRequirement> effectiveRequirementEntries(
        StoryDifficultyContext context
    ) {
        Objects.requireNonNull(context, "context");
        List<EffectiveRequirement> result = new ArrayList<>();
        for (int index = 0; index < requirements.size(); index++) {
            result.add(new EffectiveRequirement(
                "requirements[" + index + "]",
                requirements.get(index)
            ));
        }
        DifficultyRequirements.ResolvedBranch branch = difficultyRequirements.resolve(context);
        List<RequirementDefinition> branchRequirements = branch.requirements();
        for (int index = 0; index < branchRequirements.size(); index++) {
            result.add(new EffectiveRequirement(
                branch.branchPath() + "[" + index + "]",
                branchRequirements.get(index)
            ));
        }
        return List.copyOf(result);
    }

    public List<RequirementDefinition> effectiveRequirements(StoryDifficultyContext context) {
        return effectiveRequirementEntries(context).stream()
            .map(EffectiveRequirement::requirement)
            .toList();
    }

    /**
     * Resolves a requirement by ID across both common requirements and all difficulty branches.
     * Cross-branch ID compatibility is enforced at parse time so any match shares schema version
     * and persistence category.
     */
    public Optional<RequirementDefinition> findRequirement(String requirementId) {
        Objects.requireNonNull(requirementId, "requirementId");
        for (RequirementDefinition requirement : requirements) {
            if (requirement.id().equals(requirementId)) {
                return Optional.of(requirement);
            }
        }
        for (DifficultyRequirements.ResolvedBranch branch :
            difficultyRequirements.declaredBranches()) {
            for (RequirementDefinition requirement : branch.requirements()) {
                if (requirement.id().equals(requirementId)) {
                    return Optional.of(requirement);
                }
            }
        }
        return Optional.empty();
    }

    @Nullable
    public Component activeDifficultyHint(StoryDifficultyContext context) {
        Objects.requireNonNull(context, "context");
        StoryDifficultyTier tier = context.tier();
        if (tier == StoryDifficultyTier.PEACEFUL) {
            return difficultyHints.get(StoryDifficultyTier.PEACEFUL);
        }
        if (!context.mobSpawningEnabled() && noMobSpawningHint != null) {
            return noMobSpawningHint;
        }
        if (tier == StoryDifficultyTier.HARDCORE) {
            Component hardcoreHint = difficultyHints.get(StoryDifficultyTier.HARDCORE);
            return hardcoreHint != null
                ? hardcoreHint
                : difficultyHints.get(StoryDifficultyTier.HARD);
        }
        return difficultyHints.get(tier);
    }

    private static Map<StoryDifficultyTier, Component> immutableHints(
        Map<StoryDifficultyTier, Component> values
    ) {
        Objects.requireNonNull(values, "difficultyHints");
        if (values.isEmpty()) {
            return Map.of();
        }
        EnumMap<StoryDifficultyTier, Component> copied =
            new EnumMap<>(StoryDifficultyTier.class);
        values.forEach((tier, hint) -> {
            Objects.requireNonNull(tier, "tier");
            Objects.requireNonNull(hint, "hint");
            copied.put(tier, hint);
        });
        return Collections.unmodifiableMap(copied);
    }

    public record EffectiveRequirement(
        String fieldPath,
        RequirementDefinition requirement
    ) {
        public EffectiveRequirement {
            Objects.requireNonNull(fieldPath, "fieldPath");
            Objects.requireNonNull(requirement, "requirement");
        }
    }
}
