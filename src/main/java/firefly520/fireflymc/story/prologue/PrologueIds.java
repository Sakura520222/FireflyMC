package firefly520.fireflymc.story.prologue;

import net.minecraft.resources.ResourceLocation;

/** Canonical identifiers for the redesigned five-stage Prologue ("A Light Still Burning"). */
public final class PrologueIds {
    private PrologueIds() {}

    public static final ResourceLocation CHAPTER = id("prologue");

    // Nine-node prologue quest graph (4 preserved historical IDs + 5 new challenge nodes)
    public static final ResourceLocation QUEST_FIRST_LIGHT = id("prologue/first_light");
    public static final ResourceLocation QUEST_VERIFY_ROUTE = id("prologue/verify_route");
    public static final ResourceLocation QUEST_OPEN_VAULT = id("prologue/open_vault");
    public static final ResourceLocation QUEST_FIND_MEMORY = id("prologue/find_memory");
    public static final ResourceLocation QUEST_HEARD_VOICE = id("prologue/heard_voice");
    public static final ResourceLocation QUEST_SEPARATE_PLAYBACK = id("prologue/separate_playback");
    public static final ResourceLocation QUEST_RECOVER_CORE = id("prologue/recover_core");
    public static final ResourceLocation QUEST_CALIBRATE_AND_RETURN = id("prologue/calibrate_and_return");
    public static final ResourceLocation QUEST_EMBERS_END = id("prologue/embers_end");

    // Retired legacy prologue quests (archived on migration)
    public static final ResourceLocation LEGACY_QUIET_NIGHT = id("prologue/quiet_night");
    public static final ResourceLocation LEGACY_OLD_TRAIL = id("prologue/old_trail");

    // Stage 1: Windbreak Camp (辨路)
    public static final ResourceLocation EVT_S1_READ_CAMP_MAP = id("prologue/s1_read_camp_map");
    public static final ResourceLocation EVT_S1_INVERTED_SIGN = id("prologue/s1_inverted_sign");
    public static final ResourceLocation EVT_S1_LANDMARK_PRIMARY = id("prologue/s1_landmark_primary");
    public static final ResourceLocation EVT_S1_LANDMARK_SLOPE = id("prologue/s1_landmark_slope");
    public static final ResourceLocation EVT_S1_CROSS_CHECK_FORK = id("prologue/s1_cross_check_fork");
    public static final ResourceLocation EVT_S1_CONFIRM_ENTRY = id("prologue/s1_confirm_entry");

    // Stage 2: Forked Mineshaft & Echo Vault (下矿开库)
    public static final ResourceLocation EVT_S2_READ_WORKBENCH = id("prologue/s2_read_workbench");
    public static final ResourceLocation EVT_S2_BRAKE_EAST = id("prologue/s2_brake_east");
    public static final ResourceLocation EVT_S2_BRAKE_WEST = id("prologue/s2_brake_west");
    public static final ResourceLocation EVT_S2_CONFIRM_BROKEN_SPUR = id("prologue/s2_confirm_broken_spur");
    public static final ResourceLocation EVT_S2_RETURN_PULLEY = id("prologue/s2_return_pulley");
    public static final ResourceLocation EVT_S2_OPEN_VAULT = id("prologue/s2_open_vault");

    // Stage 3: Acoustic Isolation Gallery (分离回放)
    public static final ResourceLocation EVT_S3_ISOLATE_WOOL = id("prologue/s3_isolate_wool");
    public static final ResourceLocation EVT_S3_READ_ARCHIVE = id("prologue/s3_read_archive");
    public static final ResourceLocation EVT_S3_CALIBRATE_CHANNEL = id("prologue/s3_calibrate_channel");
    public static final ResourceLocation EVT_S3_VERIFY_ORDER = id("prologue/s3_verify_order");
    public static final ResourceLocation EVT_S3_REVERSE_TEST = id("prologue/s3_reverse_test");

    // Stage 4: Gatehouse Boss Encounter OR Two-Tier Sluice Gate (取回校验芯)
    public static final ResourceLocation EVT_S4_OBSERVE_WEAKNESS = id("prologue/s4_observe_weakness");
    public static final ResourceLocation EVT_S4_VERIFY_RETREAT = id("prologue/s4_verify_retreat");
    public static final ResourceLocation EVT_S4_WIRE_COVER_CIRCUIT = id("prologue/s4_wire_cover_circuit");
    public static final ResourceLocation EVT_S4_DEFEAT_GUARDIAN = id("prologue/s4_defeat_guardian");
    public static final ResourceLocation EVT_S4_CORE_SAFETY = id("prologue/s4_core_safety");

    public static final ResourceLocation EVT_S4_SLUICE_PROTOTYPE = id("prologue/s4_sluice_prototype");
    public static final ResourceLocation EVT_S4_SLUICE_ISOLATE = id("prologue/s4_sluice_isolate");
    public static final ResourceLocation EVT_S4_SLUICE_PULLEY_LOCK = id("prologue/s4_sluice_pulley_lock");
    public static final ResourceLocation EVT_S4_SLUICE_LOW_LEVEL = id("prologue/s4_sluice_low_level");
    public static final ResourceLocation EVT_S4_SLUICE_RESTORE_BYPASS = id("prologue/s4_sluice_restore_bypass");
    public static final ResourceLocation EVT_S4_SLUICE_NO_BACKFLOW = id("prologue/s4_sluice_no_backflow");

    public static final ResourceLocation EVT_S4_CLAIM_CORE = id("prologue/s4_claim_core");

    // Stage 5: Minehead Old Radio (校线和返回)
    public static final ResourceLocation EVT_S5_INSTALL_CORE = id("prologue/s5_install_core");
    public static final ResourceLocation EVT_S5_PROBE_READBACK = id("prologue/s5_probe_readback");
    public static final ResourceLocation EVT_S5_DUAL_INDICATORS = id("prologue/s5_dual_indicators");
    public static final ResourceLocation EVT_S5_BACKUP_POWER = id("prologue/s5_backup_power");
    public static final ResourceLocation EVT_S5_SURFACE_EXIT = id("prologue/s5_surface_exit");

    // Story flags & variables
    public static final String FLAG_HEARD_VOICE = "prologue.heard_voice";
    public static final String FLAG_AWAITING_FIREFLY = "prologue.awaiting_firefly";
    public static final String FLAG_LEGACY_SHARD_RETAINED = "prologue.legacy_shard_retained";
    public static final String FLAG_ROUTE_VERIFIED = "prologue.route_verified";
    public static final String FLAG_VAULT_OPENED = "prologue.vault_opened";
    public static final String FLAG_PLAYBACK_SEPARATED = "prologue.playback_separated";
    public static final String FLAG_CORE_RECOVERED = "prologue.core_recovered";
    public static final String FLAG_RELAY_RECORD_SECURED = "prologue.relay_record_secured";
    public static final String FLAG_PROLOGUE_COMPLETED = "prologue.completed";
    public static final String VAR_MEMORY_RESONANCE = "prologue.memory_resonance";

    // Encounter checkpoint keys (valid story state names)
    public static final String ENCOUNTER_GATE_GUARDIAN = "prologue.gate_guardian";
    public static final String ENCOUNTER_SLUICE_GATE = "prologue.sluice_gate";
    public static final String ENCOUNTER_CONTRAPTION_STATE = "prologue.contraption_state";
    public static final String ENCOUNTER_HINT_STATE = "prologue.hint_state";

    // Modpack integration targets (resolved dynamically without compile-time mod dependencies)
    public static final ResourceLocation MOD_EXPLORIFY_CAMPSITE =
        ResourceLocation.parse("explorify:campsite");
    public static final ResourceLocation MOD_EXPLORIFY_GUIDE_COLD =
        ResourceLocation.parse("explorify:guide_post_cold");
    public static final ResourceLocation MOD_EXPLORIFY_GUIDE_WARM =
        ResourceLocation.parse("explorify:guide_post_warm");
    public static final ResourceLocation MOD_YUNG_MINESHAFTS_TAG =
        ResourceLocation.parse("bettermineshafts:better_mineshafts");
    public static final ResourceLocation VANILLA_MINESHAFT_TAG =
        ResourceLocation.parse("minecraft:mineshaft");
    public static final ResourceLocation MOD_MOWZIE_WROUGHTNAUT =
        ResourceLocation.parse("mowziesmobs:ferrous_wroughtnaut");
    public static final ResourceLocation MOD_MOWZIE_WROUGHT_CHAMBER =
        ResourceLocation.parse("mowziesmobs:wrought_chamber");
    public static final ResourceLocation FALLBACK_BREEZE =
        ResourceLocation.parse("minecraft:breeze");

    public static final ResourceLocation MOD_SUPP_NOTICE_BOARD =
        ResourceLocation.parse("supplementaries:notice_board");
    public static final ResourceLocation MOD_SUPP_CRANK =
        ResourceLocation.parse("supplementaries:crank");
    public static final ResourceLocation MOD_SUPP_PULLEY =
        ResourceLocation.parse("supplementaries:pulley_block");
    public static final ResourceLocation MOD_SUPP_ROPE =
        ResourceLocation.parse("supplementaries:rope");
    public static final ResourceLocation MOD_SUPP_RELAYER =
        ResourceLocation.parse("supplementaries:relayer");
    public static final ResourceLocation MOD_SUPP_CRYSTAL_DISPLAY =
        ResourceLocation.parse("supplementaries:crystal_display");

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("fireflymc", path);
    }
}
