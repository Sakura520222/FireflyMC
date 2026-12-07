package firefly520.fireflymc.story.chapter1;

import java.util.List;
import net.minecraft.resources.ResourceLocation;

/** Canonical identifiers for Chapter 1 ("An Echo Answered" / 《微光有回应》). */
public final class Chapter1Ids {
    private Chapter1Ids() {}

    public static final ResourceLocation CHAPTER = id("chapter1");

    // Five-node Chapter 1 quest graph
    public static final ResourceLocation QUEST_FIND_STATION = id("chapter1/find_station");
    public static final ResourceLocation QUEST_FIRST_MEETING = id("chapter1/first_meeting");
    public static final ResourceLocation QUEST_FIND_FALSE_LOOP = id("chapter1/find_false_loop");
    public static final ResourceLocation QUEST_RESTORE_AND_SEND = id("chapter1/restore_and_send");
    public static final ResourceLocation QUEST_VERIFY_RECEIPT = id("chapter1/verify_receipt");

    public static final List<ResourceLocation> ALL_QUESTS = List.of(
        QUEST_FIND_STATION,
        QUEST_FIRST_MEETING,
        QUEST_FIND_FALSE_LOOP,
        QUEST_RESTORE_AND_SEND,
        QUEST_VERIFY_RECEIPT
    );

    // Stage 1: Find Lowland Relay Station (找到低地站)
    public static final ResourceLocation EVT_S1_REACH_STATION = id("chapter1/s1_reach_station");

    // Stage 2: First Meeting & Cache Board (初见与查缓存)
    public static final ResourceLocation EVT_S2_TALK_FIREFLY = id("chapter1/s2_talk_firefly");
    public static final ResourceLocation EVT_S2_READ_CACHE_BOARD = id("chapter1/s2_read_cache_board");

    // Stage 3: Identify False Loopback (找出假回环)
    public static final ResourceLocation EVT_S3_LOW_LOOPBACK_PROOF = id("chapter1/s3_low_loopback_proof");
    public static final ResourceLocation EVT_S3_HIGH_EXTERNAL_PROOF = id("chapter1/s3_high_external_proof");
    public static final ResourceLocation EVT_S3_REVERSE_RELAY_PROOF = id("chapter1/s3_reverse_relay_proof");
    public static final ResourceLocation EVT_S3_SUBMIT_VERDICT = id("chapter1/s3_submit_verdict");

    // Stage 4: Isolate, Calibrate & Send (隔离、校准、发送)
    public static final ResourceLocation EVT_S4_ISOLATE_AND_BUS = id("chapter1/s4_isolate_and_bus");
    public static final ResourceLocation EVT_S4_PRIMARY_CALIBRATE = id("chapter1/s4_primary_calibrate");
    public static final ResourceLocation EVT_S4_SECOND_NOTCH_VERIFY = id("chapter1/s4_second_notch_verify");
    public static final ResourceLocation EVT_S4_OUTAGE_RECOVERY_VERIFY = id("chapter1/s4_outage_recovery_verify");
    public static final ResourceLocation EVT_S4_FORMAL_SEND = id("chapter1/s4_formal_send");

    // Stage 5: Verify Receipt & Farewell (验回执、约下次会合)
    public static final ResourceLocation EVT_S5_READONLY_RECHECK = id("chapter1/s5_readonly_recheck");
    public static final ResourceLocation EVT_S5_CLAIM_RECEIPT = id("chapter1/s5_claim_receipt");
    public static final ResourceLocation EVT_S5_FAREWELL_TALK = id("chapter1/s5_farewell_talk");

    // Story flags
    public static final String FLAG_STATION_FOUND = "chapter1.station_found";
    public static final String FLAG_MET_FIREFLY = "chapter1.met_firefly";
    public static final String FLAG_FALSE_LOOP_PROVEN = "chapter1.false_loop_proven";
    public static final String FLAG_SIGNAL_SENT = "chapter1.signal_sent";
    public static final String FLAG_CHAPTER1_COMPLETED = "chapter1.completed";
    public static final String FLAG_WORLD_STATION_RESTORED = "chapter1.station_restored";

    // Per-player checkpoint keys stored inside StoryProgress encounters
    public static final String CHECKPOINT_RELAY_STATE = "chapter1.relay_state";
    public static final String CHECKPOINT_DIALOGUE_STATE = "chapter1.dialogue_state";

    // Persistent entity tag on Firefly station NPC
    public static final String ENTITY_TAG_FIREFLY_NPC = "fireflymc_ch1_firefly";

    // Modpack integration targets (resolved dynamically without compile-time mod dependencies)
    public static final ResourceLocation MOD_EXPLORIFY_WATCHTOWER_PLAINS =
        ResourceLocation.parse("explorify:watchtower/plains");
    public static final ResourceLocation MOD_EXPLORIFY_WATCHTOWER_TAIGA =
        ResourceLocation.parse("explorify:watchtower/taiga");
    public static final ResourceLocation MOD_EXPLORIFY_WATCHTOWER_SAVANNA =
        ResourceLocation.parse("explorify:watchtower/savanna");
    public static final ResourceLocation MOD_EXPLORIFY_GUIDE_COLD =
        ResourceLocation.parse("explorify:guide_post_cold");
    public static final ResourceLocation MOD_EXPLORIFY_GUIDE_WARM =
        ResourceLocation.parse("explorify:guide_post_warm");

    public static final ResourceLocation MOD_SUPP_NOTICE_BOARD =
        ResourceLocation.parse("supplementaries:notice_board");
    public static final ResourceLocation MOD_SUPP_ROPE =
        ResourceLocation.parse("supplementaries:rope");
    public static final ResourceLocation MOD_SUPP_CRANK =
        ResourceLocation.parse("supplementaries:crank");
    public static final ResourceLocation MOD_SUPP_RELAYER =
        ResourceLocation.parse("supplementaries:relayer");
    public static final ResourceLocation MOD_SUPP_COG_BLOCK =
        ResourceLocation.parse("supplementaries:cog_block");
    public static final ResourceLocation MOD_SUPP_REDSTONE_ILLUMINATOR =
        ResourceLocation.parse("supplementaries:redstone_illuminator");
    public static final ResourceLocation MOD_SUPP_CRYSTAL_DISPLAY =
        ResourceLocation.parse("supplementaries:crystal_display");
    public static final ResourceLocation MOD_SUPP_SPEAKER_BLOCK =
        ResourceLocation.parse("supplementaries:speaker_block");

    public static final ResourceLocation MOD_TLM_MAID =
        ResourceLocation.parse("touhou_little_maid:maid");

    // Yes Steve Model (soft dependency; mod ID and Spring Missive bundled model defaults)
    public static final String MOD_ID_YSM = "yes_steve_model";
    public static final String YSM_FIREFLY_MODEL_STEM = "流萤-春日手信v1.0";
    public static final String YSM_FIREFLY_MODEL_FILE = YSM_FIREFLY_MODEL_STEM + ".ysm";
    // YSM 2.6.5 registers packed .ysm archives in custom/ with the .ysm extension intact.
    public static final String YSM_FIREFLY_MODEL_ID = YSM_FIREFLY_MODEL_FILE;
    public static final String YSM_FIREFLY_RESOURCE_PATH =
        "/assets/fireflymc/ysm/" + YSM_FIREFLY_MODEL_FILE;
    public static final String YSM_FIREFLY_MANIFEST_RESOURCE_PATH =
        "/assets/fireflymc/ysm/manifest.json";
    public static final String YSM_FIREFLY_MODEL_VERSION = "1.0.0";
    public static final int YSM_FIREFLY_MODEL_REVISION = 1;
    public static final String YSM_FIREFLY_MODEL_SHA256 =
        "d3a3b02af38b2484f9ebb55edd01f38e97835a44b3865f69940d78f60d2cbe1a";
    public static final long YSM_FIREFLY_MODEL_BYTES = 410_089L;
    public static final String YSM_FIREFLY_TEXTURE = "default";

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("fireflymc", path);
    }
}
