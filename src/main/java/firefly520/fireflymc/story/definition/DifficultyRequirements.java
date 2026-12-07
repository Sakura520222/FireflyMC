package firefly520.fireflymc.story.definition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Optional per-difficulty and no-mob-spawning requirement branches on a {@link QuestDefinition}.
 *
 * <p>When {@link #present()} is true, all four base difficulties ({@code peaceful}, {@code easy},
 * {@code normal}, {@code hard}) are defined; {@code hardcore} inherits {@code hard} unless
 * explicitly provided. When hostile mob spawning is disabled on a non-peaceful world, the
 * {@code no_mob_spawning} branch (per-tier or shared) replaces the normal combat tier branch.</p>
 */
public record DifficultyRequirements(
    boolean present,
    Map<StoryDifficultyTier, List<RequirementDefinition>> byTier,
    Optional<List<RequirementDefinition>> sharedNoMobSpawning,
    Map<StoryDifficultyTier, List<RequirementDefinition>> noMobSpawningByTier
) {
    public static final DifficultyRequirements EMPTY =
        new DifficultyRequirements(false, Map.of(), Optional.empty(), Map.of());

    private static final List<StoryDifficultyTier> BRANCH_ORDER = List.of(
        StoryDifficultyTier.PEACEFUL,
        StoryDifficultyTier.EASY,
        StoryDifficultyTier.NORMAL,
        StoryDifficultyTier.HARD,
        StoryDifficultyTier.HARDCORE
    );

    public DifficultyRequirements {
        Objects.requireNonNull(byTier, "byTier");
        Objects.requireNonNull(sharedNoMobSpawning, "sharedNoMobSpawning");
        Objects.requireNonNull(noMobSpawningByTier, "noMobSpawningByTier");
        byTier = immutableTierMap(byTier);
        sharedNoMobSpawning = sharedNoMobSpawning.map(List::copyOf);
        noMobSpawningByTier = immutableTierMap(noMobSpawningByTier);
        if (!present && (!byTier.isEmpty() || sharedNoMobSpawning.isPresent()
            || !noMobSpawningByTier.isEmpty())) {
            throw new IllegalArgumentException(
                "absent difficulty_requirements must not carry branches");
        }
        if (present) {
            for (StoryDifficultyTier required : List.of(
                StoryDifficultyTier.PEACEFUL,
                StoryDifficultyTier.EASY,
                StoryDifficultyTier.NORMAL,
                StoryDifficultyTier.HARD
            )) {
                if (!byTier.containsKey(required)) {
                    throw new IllegalArgumentException(
                        "difficulty_requirements requires " + required.serializedName());
                }
            }
            if (sharedNoMobSpawning.isPresent() && !noMobSpawningByTier.isEmpty()) {
                throw new IllegalArgumentException(
                    "no_mob_spawning cannot define both shared and per-tier branches");
            }
            if (!noMobSpawningByTier.isEmpty()) {
                if (noMobSpawningByTier.containsKey(StoryDifficultyTier.PEACEFUL)) {
                    throw new IllegalArgumentException(
                        "no_mob_spawning does not accept peaceful");
                }
                for (StoryDifficultyTier required : List.of(
                    StoryDifficultyTier.EASY,
                    StoryDifficultyTier.NORMAL,
                    StoryDifficultyTier.HARD
                )) {
                    if (!noMobSpawningByTier.containsKey(required)) {
                        throw new IllegalArgumentException(
                            "difficulty_requirements.no_mob_spawning requires "
                                + required.serializedName());
                    }
                }
            }
        }
    }

    public boolean isEmpty() {
        return !present;
    }

    public ResolvedBranch resolve(StoryDifficultyContext context) {
        Objects.requireNonNull(context, "context");
        if (!present) {
            return new ResolvedBranch("", List.of());
        }
        StoryDifficultyTier tier = context.tier();
        if (tier == StoryDifficultyTier.PEACEFUL) {
            return new ResolvedBranch(
                "difficulty_requirements.peaceful",
                byTier.get(StoryDifficultyTier.PEACEFUL)
            );
        }
        if (!context.mobSpawningEnabled()) {
            if (!noMobSpawningByTier.isEmpty()) {
                StoryDifficultyTier resolvedTier = resolveTierKey(noMobSpawningByTier, tier);
                return new ResolvedBranch(
                    "difficulty_requirements.no_mob_spawning." + resolvedTier.serializedName(),
                    noMobSpawningByTier.get(resolvedTier)
                );
            }
            if (sharedNoMobSpawning.isPresent()) {
                return new ResolvedBranch(
                    "difficulty_requirements.no_mob_spawning",
                    sharedNoMobSpawning.get()
                );
            }
        }
        StoryDifficultyTier resolvedTier = resolveTierKey(byTier, tier);
        return new ResolvedBranch(
            "difficulty_requirements." + resolvedTier.serializedName(),
            byTier.get(resolvedTier)
        );
    }

    public List<ResolvedBranch> declaredBranches() {
        if (!present) {
            return List.of();
        }
        List<ResolvedBranch> branches = new ArrayList<>();
        for (StoryDifficultyTier tier : BRANCH_ORDER) {
            List<RequirementDefinition> list = byTier.get(tier);
            if (list != null) {
                branches.add(new ResolvedBranch(
                    "difficulty_requirements." + tier.serializedName(),
                    list
                ));
            }
        }
        sharedNoMobSpawning.ifPresent(list -> branches.add(
            new ResolvedBranch("difficulty_requirements.no_mob_spawning", list)));
        for (StoryDifficultyTier tier : BRANCH_ORDER) {
            List<RequirementDefinition> list = noMobSpawningByTier.get(tier);
            if (list != null) {
                branches.add(new ResolvedBranch(
                    "difficulty_requirements.no_mob_spawning." + tier.serializedName(),
                    list
                ));
            }
        }
        return List.copyOf(branches);
    }

    private static StoryDifficultyTier resolveTierKey(
        Map<StoryDifficultyTier, List<RequirementDefinition>> map,
        StoryDifficultyTier requested
    ) {
        if (requested == StoryDifficultyTier.HARDCORE
            && !map.containsKey(StoryDifficultyTier.HARDCORE)) {
            return StoryDifficultyTier.HARD;
        }
        return requested;
    }

    private static Map<StoryDifficultyTier, List<RequirementDefinition>> immutableTierMap(
        Map<StoryDifficultyTier, List<RequirementDefinition>> source
    ) {
        if (source.isEmpty()) {
            return Map.of();
        }
        EnumMap<StoryDifficultyTier, List<RequirementDefinition>> copied =
            new EnumMap<>(StoryDifficultyTier.class);
        source.forEach((tier, list) -> {
            Objects.requireNonNull(tier, "tier");
            Objects.requireNonNull(list, "requirements");
            copied.put(tier, List.copyOf(list));
        });
        return Collections.unmodifiableMap(copied);
    }

    public record ResolvedBranch(
        String branchPath,
        List<RequirementDefinition> requirements
    ) {
        public ResolvedBranch {
            Objects.requireNonNull(branchPath, "branchPath");
            requirements = List.copyOf(requirements);
        }
    }
}
