package firefly520.fireflymc.story.prologue;

/** Interactive physical fixture roles placed across the five Prologue sites. */
public enum PrologueFixtureRole {
    // Stage 1: Windbreak Camp
    S1_CAMP_BOARD,
    S1_INVERTED_SIGN,
    S1_PIER_LANDMARK,
    S1_SLOPE_LANDMARK,
    S1_FORK_STAKE,
    S1_SHAFT_ENTRY,

    // Stage 2: Forked Mineshaft & Echo Vault
    S2_WORKBENCH_BOARD,
    S2_BRAKE_EAST,
    S2_BRAKE_WEST,
    S2_BROKEN_SPUR,
    S2_PULLEY_CRANK,
    S2_ECHO_VAULT,

    // Stage 3: Acoustic Isolation Gallery
    S3_WOOL_GAP_1,
    S3_WOOL_GAP_2,
    S3_TIMING_ARCHIVE,
    S3_SCULK_TUNER,
    S3_FORWARD_CRANK,
    S3_REVERSE_RELAYER,

    // Stage 4A: Controlled Gatehouse (Combat Route)
    S4_COMBAT_OBSERVE,
    S4_COMBAT_RETREAT,
    S4_COMBAT_COVER_CIRCUIT,
    S4_COMBAT_START_BELL,
    S4_COMBAT_CORE_SAFETY,
    S4_CORE_PEDESTAL_COMBAT,

    // Stage 4B: Two-Tier Sluice Gate (Peaceful / No-Mob-Spawning Route)
    S4_SLUICE_PROTOTYPE,
    S4_SLUICE_BACKFLOW_VALVE,
    S4_SLUICE_PULLEY_LOCK,
    S4_SLUICE_WATER_GAUGE,
    S4_SLUICE_BYPASS_VALVE,
    S4_SLUICE_BACKFLOW_CHECK,
    S4_CORE_PEDESTAL_SLUICE,

    // Stage 5: Minehead Old Radio
    S5_RADIO_CORE_SLOT,
    S5_RADIO_PROBE_CRANK,
    S5_RADIO_DUAL_DISPLAY,
    S5_RADIO_BACKUP_POWER,
    S5_SURFACE_EXIT_LAMP;

    public int stageNumber() {
        String name = name();
        if (name.startsWith("S1_")) {
            return 1;
        }
        if (name.startsWith("S2_")) {
            return 2;
        }
        if (name.startsWith("S3_")) {
            return 3;
        }
        if (name.startsWith("S4_")) {
            return 4;
        }
        return 5;
    }
}
