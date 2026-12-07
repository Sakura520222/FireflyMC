package firefly520.fireflymc.story.chapter1;

/** Interactive physical fixture roles bound to Chapter 1's Lowland Relay Station. */
public enum Chapter1FixtureRole {
    // Stage 1 & 2: Arrival, Old Cache Board & Sealed SAM Maintenance Pod
    S1_ARRIVAL_LANTERN,
    S2_CACHE_BOARD,
    S2_MAINTENANCE_POD,

    // Stage 3: Lowland Bypass Terminal (false local loopback)
    S3_LOW_CRANK,
    S3_LOW_REMOTE_SWITCH,
    S3_LOW_DISPLAY,
    S3_LOW_ILLUMINATOR,
    S3_LOW_BULB,

    // Stage 3: Highland External Terminal (true external line)
    S3_HIGH_CRANK,
    S3_HIGH_REMOTE_SWITCH,
    S3_HIGH_DISPLAY,
    S3_HIGH_ILLUMINATOR,
    S3_HIGH_BULB,

    // Stage 3: Opposite-end Reverse One-Way Relayer (Hard) & Host Verdict Console
    S3_REVERSE_RELAYER,
    S3_HOST_VERDICT,

    // Stage 4: Sole Power Bus, Bypass Isolation, Cog Shaft, Calibration & Formal Send
    S4_BYPASS_ISOLATOR,
    S4_POWER_BUS_SWITCH,
    S4_COG_COUPLER,
    S4_CALIBRATION_CRANK,
    S4_PROTECTION_RESET,
    S4_OUTAGE_BREAKER,
    S4_FORMAL_SEND_BUTTON,
    S4_BUS_ILLUMINATOR,
    S4_MAINLINE_DISPLAY,
    S4_BYPASS_DISPLAY,

    // Stage 5: Anonymous Speaker, Stale Cache Trap, Read-Only Recheck & Formal Receipt Console
    S5_SPEAKER,
    S5_STALE_CACHE_BUTTON,
    S5_READONLY_RECHECK,
    S5_RECEIPT_LAMP,
    S5_RECEIPT_DISPLAY,
    S5_RECEIPT_CONSOLE
}
