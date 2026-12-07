package firefly520.fireflymc.story.prologue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import firefly520.fireflymc.story.definition.StoryDifficultyContext;
import firefly520.fireflymc.story.definition.StoryDifficultyTier;
import firefly520.fireflymc.story.progress.StoryEncounterCheckpoint;
import firefly520.fireflymc.story.progress.StoryProgress;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PrologueEncounterTest {
    private static final UUID PLAYER_A = UUID.fromString("00000000-0000-0000-0000-000000000831");
    private static final UUID PLAYER_B = UUID.fromString("00000000-0000-0000-0000-000000000832");
    private static final UUID PLAYER_C = UUID.fromString("00000000-0000-0000-0000-000000000833");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        Bootstrap.bootStrap();
    }

    @Test
    void arenaSlotsAllocateIndependentlyForConcurrentPlayersAndRecycleAfterRelease() {
        PrologueEncounterService service =
            new PrologueEncounterService(new PrologueContraptionService(new PrologueHintTracker()));

        assertEquals(0, service.allocateSlot(PLAYER_A));
        assertEquals(0, service.allocateSlot(PLAYER_A), "re-allocating same player returns same slot");
        assertEquals(1, service.allocateSlot(PLAYER_B));

        service.releaseSlot(PLAYER_A);
        assertEquals(0, service.allocateSlot(PLAYER_C), "freed slot 0 must be recycled");
        assertEquals(1, service.allocateSlot(PLAYER_B));
    }

    @Test
    void ownershipCheckBlocksBystandersAndAllowsNaturalMobs() {
        assertTrue(PrologueEncounterService.isOwnerAllowedToDamage(null, PLAYER_A),
            "natural non-story entities remain open");
        assertTrue(PrologueEncounterService.isOwnerAllowedToDamage(PLAYER_A, PLAYER_A),
            "owner may strike their own guardian");
        assertFalse(PrologueEncounterService.isOwnerAllowedToDamage(PLAYER_A, PLAYER_B),
            "bystander must be blocked from damaging another player's guardian");
        assertTrue(PrologueEncounterService.isOwnerAllowedToDamage(PLAYER_A, null),
            "environmental/non-player damage does not trigger bystander rejection");
    }

    @Test
    void pausedCheckpointPreservesClampedHealthAndDefeatedEncounterNeverRespawns() {
        StoryEncounterCheckpoint paused =
            PrologueEncounterService.buildPausedCheckpoint(24.5D, 40.0D, 3, true);
        assertEquals(PrologueEncounterService.PHASE_PAUSED, paused.phase());
        assertEquals(24.5D, paused.health());
        assertEquals(40.0D, paused.maxHealth());
        assertEquals(3, paused.metadata().getInt("effective_hits"));
        assertTrue(paused.metadata().getBoolean("used_mod_boss"));

        // Extreme/zero inputs clamp safely to >= 1.0 when pausing a live boss.
        StoryEncounterCheckpoint clamped =
            PrologueEncounterService.buildPausedCheckpoint(0.0D, 40.0D, 0, false);
        assertEquals(1.0D, clamped.health());

        StoryProgress progress = new StoryProgress();
        assertTrue(PrologueEncounterService.shouldRespawnOnReenter(progress));
        progress.putEncounter(PrologueIds.ENCOUNTER_GATE_GUARDIAN, paused);
        assertTrue(PrologueEncounterService.shouldRespawnOnReenter(progress));

        progress.putEncounter(
            PrologueIds.ENCOUNTER_GATE_GUARDIAN,
            new StoryEncounterCheckpoint(
                PrologueEncounterService.PHASE_DEFEATED, 0.0D, 40.0D, new CompoundTag())
        );
        assertFalse(PrologueEncounterService.shouldRespawnOnReenter(progress),
            "defeated encounter must never respawn boss on re-entry or upgrade");
    }

    @Test
    void combatPrepRequirementsScaleAcrossEasyNormalAndHard() {
        PrologueContraptionService contraptions =
            new PrologueContraptionService(new PrologueHintTracker());
        StoryProgress progress = new StoryProgress();
        StoryDifficultyContext easy = StoryDifficultyContext.of(StoryDifficultyTier.EASY, true);
        StoryDifficultyContext normal = StoryDifficultyContext.of(StoryDifficultyTier.NORMAL, true);
        StoryDifficultyContext hard = StoryDifficultyContext.of(StoryDifficultyTier.HARD, true);

        assertFalse(contraptions.canStartCombatEncounter(progress, easy));

        // Observing weakness suffices for Easy, not Normal/Hard.
        CompoundTag meta = new CompoundTag();
        meta.putBoolean("s4_observe", true);
        progress.putEncounter(PrologueIds.ENCOUNTER_CONTRAPTION_STATE,
            new StoryEncounterCheckpoint("active", 0, 0, meta));
        assertTrue(contraptions.canStartCombatEncounter(progress, easy));
        assertFalse(contraptions.canStartCombatEncounter(progress, normal));
        assertFalse(contraptions.canStartCombatEncounter(progress, hard));

        // Verifying retreat lane unlocks Normal, not Hard.
        meta.putBoolean("s4_retreat", true);
        progress.putEncounter(PrologueIds.ENCOUNTER_CONTRAPTION_STATE,
            new StoryEncounterCheckpoint("active", 0, 0, meta));
        assertTrue(contraptions.canStartCombatEncounter(progress, normal));
        assertFalse(contraptions.canStartCombatEncounter(progress, hard));

        // Wiring cover circuit unlocks Hard.
        meta.putBoolean("s4_cover", true);
        progress.putEncounter(PrologueIds.ENCOUNTER_CONTRAPTION_STATE,
            new StoryEncounterCheckpoint("active", 0, 0, meta));
        assertTrue(contraptions.canStartCombatEncounter(progress, hard));
    }

    @Test
    void arenaSlotGeometryPositionsRetreatSwitchAndBoundsCleanly() {
        net.minecraft.core.BlockPos slotOrigin = new net.minecraft.core.BlockPos(100, 40, 200);
        net.minecraft.core.BlockPos leverPos = PrologueSiteBuilder.arenaRetreatLeverPos(slotOrigin);
        net.minecraft.core.BlockPos gateCenter = PrologueSiteBuilder.arenaExitGateCenter(slotOrigin);

        assertEquals(new net.minecraft.core.BlockPos(104, 41, 201), leverPos);
        assertEquals(new net.minecraft.core.BlockPos(107, 41, 200), gateCenter);
        assertTrue(PrologueSiteBuilder.isInsideArenaSlot(new net.minecraft.core.BlockPos(108, 41, 208), slotOrigin));
        assertFalse(PrologueSiteBuilder.isInsideArenaSlot(gateCenter, slotOrigin),
            "North gate block on wall z=0 is outside arena interior");
    }
}
