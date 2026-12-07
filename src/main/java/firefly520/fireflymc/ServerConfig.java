package firefly520.fireflymc;

import net.neoforged.neoforge.common.ModConfigSpec;
import org.apache.commons.lang3.tuple.Pair;

/**
 * 服务端配置
 */
public class ServerConfig {
    public static final ServerConfigImpl SERVER;
    public static final ModConfigSpec SERVER_SPEC;

    static {
        Pair<ServerConfigImpl, ModConfigSpec> serverPair = new ModConfigSpec.Builder()
                .configure(ServerConfigImpl::new);
        SERVER = serverPair.getLeft();
        SERVER_SPEC = serverPair.getRight();
    }

    public static class ServerConfigImpl {
        // 服务器配置
        public final ModConfigSpec.BooleanValue enableItemCleanup;
        public final ModConfigSpec.IntValue itemCleanupIntervalMinutes;
        public final ModConfigSpec.IntValue itemCleanupWarningSeconds;
        public final ModConfigSpec.IntValue itemCleanupCountdownSeconds;
        public final ModConfigSpec.BooleanValue storyEnabled;
        public final ModConfigSpec.BooleanValue chapter1AutoExtractYsmModel;
        public final ModConfigSpec.ConfigValue<String> chapter1FireflyYsmModelId;
        public final ModConfigSpec.ConfigValue<String> chapter1FireflyYsmTexture;

        // 玩家密码验证配置
        public final ModConfigSpec.BooleanValue playerAuthEnabled;
        public final ModConfigSpec.ConfigValue<Integer> playerAuthTimeoutSeconds;
        public final ModConfigSpec.ConfigValue<Integer> playerAuthMaxAttempts;
        public final ModConfigSpec.ConfigValue<String> playerAuthKickMessageTimeout;
        public final ModConfigSpec.ConfigValue<String> playerAuthKickMessageFailed;
        public final ModConfigSpec.IntValue playerAuthLockoutMinutes;
        // 新手福利包配置
        public final ModConfigSpec.BooleanValue enableStarterKit;

        // 在线时长限制配置
        public final ModConfigSpec.BooleanValue enablePlaytimeLimiter;
        public final ModConfigSpec.IntValue playtimeDailyLimitMinutes;
        public final ModConfigSpec.IntValue playtimeContinuousLimitMinutes;
        public final ModConfigSpec.IntValue playtimeBypassOpLevel;
        public final ModConfigSpec.IntValue playtimeCheckIntervalSeconds;
        public final ModConfigSpec.ConfigValue<String> playtimeKickMessageDaily;
        public final ModConfigSpec.ConfigValue<String> playtimeKickMessageContinuous;

        public ServerConfigImpl(ModConfigSpec.Builder builder) {
            builder.push("server")
                    .comment("服务器配置")
                    .translation("fireflymc.config.server");

            enableItemCleanup = builder
                    .comment("是否启用掉落物自动清理（定期移除地面掉落物）")
                    .translation("fireflymc.config.server.enable_item_cleanup")
                    .define("enableItemCleanup", true);

            itemCleanupIntervalMinutes = builder
                    .comment("掉落物清理间隔（分钟）")
                    .translation("fireflymc.config.server.item_cleanup_interval_minutes")
                    .defineInRange("itemCleanupIntervalMinutes", 5, 1, 60);

            itemCleanupWarningSeconds = builder
                    .comment("清理前警告时间（秒），0表示不警告")
                    .translation("fireflymc.config.server.item_cleanup_warning_seconds")
                    .defineInRange("itemCleanupWarningSeconds", 60, 0, 300);

            itemCleanupCountdownSeconds = builder
                    .comment("倒计时提醒时长（秒），在清理前最后N秒通过ActionBar逐秒倒计时，0表示不倒计时")
                    .translation("fireflymc.config.server.item_cleanup_countdown_seconds")
                    .defineInRange("itemCleanupCountdownSeconds", 10, 0, 60);

            storyEnabled = builder
                    .comment("是否启用剧情引擎（关闭时不阻止定义加载，重新启用后自动调和进度）")
                    .translation("fireflymc.config.server.story_enabled")
                    .define("storyEnabled", true);

            chapter1AutoExtractYsmModel = builder
                    .comment("是否在服务端启动时自动将内置的流萤春日手信 YSM 模型释放到 config/yes_steve_model/custom/ 目录")
                    .translation("fireflymc.config.server.chapter1_auto_extract_ysm_model")
                    .define("chapter1AutoExtractYsmModel", true);

            chapter1FireflyYsmModelId = builder
                    .comment("第一章流萤 NPC 使用的 YSM 模型 ID（YSM 2.6.5 对 custom/ 下的 .ysm 包保留扩展名，默认 流萤-春日手信v1.0.ysm；运行时也会自动对照 YSM 实时注册表解析）")
                    .translation("fireflymc.config.server.chapter1_firefly_ysm_model_id")
                    .define("chapter1FireflyYsmModelId", "流萤-春日手信v1.0.ysm");

            chapter1FireflyYsmTexture = builder
                    .comment("第一章流萤 NPC 使用的 YSM 材质名（默认 default）")
                    .translation("fireflymc.config.server.chapter1_firefly_ysm_texture")
                    .define("chapter1FireflyYsmTexture", "default");

            builder.pop();

            // 玩家密码验证配置
            builder.push("playerAuth")
                    .comment("玩家密码验证配置（离线模式防顶号）")
                    .translation("fireflymc.config.player_auth");

            playerAuthEnabled = builder
                    .comment("是否启用玩家密码验证（首次加入设置密码，后续每次验证）")
                    .translation("fireflymc.config.player_auth.enabled")
                    .define("enabled", true);

            playerAuthTimeoutSeconds = builder
                    .comment("密码验证超时时间（秒）")
                    .translation("fireflymc.config.player_auth.timeout_seconds")
                    .define("timeoutSeconds", 60);

            playerAuthMaxAttempts = builder
                    .comment("密码最大尝试次数")
                    .translation("fireflymc.config.player_auth.max_attempts")
                    .define("maxAttempts", 3);

            playerAuthKickMessageTimeout = builder
                    .comment("验证超时踢出提示")
                    .translation("fireflymc.config.player_auth.kick_message_timeout")
                    .define("kickMessageTimeout", "§c[FireflyMC] 密码验证超时，请重新加入服务器");

            playerAuthKickMessageFailed = builder
                    .comment("密码错误次数耗尽踢出提示")
                    .translation("fireflymc.config.player_auth.kick_message_failed")
                    .define("kickMessageFailed", "§c[FireflyMC] 密码错误次数过多，请稍后再试");

            playerAuthLockoutMinutes = builder
                    .comment("密码错误次数耗尽后的限流时长（分钟），0 表示不限流")
                    .translation("fireflymc.config.player_auth.lockout_minutes")
                    .defineInRange("lockoutMinutes", 30, 0, 1440);

            builder.pop();


            // 新手福利包配置
            builder.push("starterKit")
                    .comment("新手福利包配置")
                    .translation("fireflymc.config.starter_kit");

            enableStarterKit = builder
                    .comment("是否启用新手福利包（首次加入服务器时给予）")
                    .translation("fireflymc.config.starter_kit.enabled")
                    .define("enabled", true);

            builder.pop();

            // 在线时长限制配置
            builder.push("playtime")
                    .comment("玩家在线时长限制配置")
                    .translation("fireflymc.config.playtime");

            enablePlaytimeLimiter = builder
                    .comment("是否启用玩家在线时长限制")
                    .translation("fireflymc.config.playtime.enabled")
                    .define("enablePlaytimeLimiter", false);

            playtimeDailyLimitMinutes = builder
                    .comment("每日最大在线时长（分钟）")
                    .translation("fireflymc.config.playtime.daily_limit_minutes")
                    .defineInRange("dailyLimitMinutes", 480, 30, 1440);

            playtimeContinuousLimitMinutes = builder
                    .comment("连续在线最大时长（分钟）")
                    .translation("fireflymc.config.playtime.continuous_limit_minutes")
                    .defineInRange("continuousLimitMinutes", 120, 15, 720);

            playtimeBypassOpLevel = builder
                    .comment("跳过时长限制的最低OP等级（0=无人跳过，2=OP，4=最高OP）")
                    .translation("fireflymc.config.playtime.bypass_op_level")
                    .defineInRange("bypassOpLevel", 2, 0, 4);

            playtimeCheckIntervalSeconds = builder
                    .comment("时长检查间隔（秒）")
                    .translation("fireflymc.config.playtime.check_interval_seconds")
                    .defineInRange("checkIntervalSeconds", 30, 10, 300);

            playtimeKickMessageDaily = builder
                    .comment("达到每日时长限制时的踢出提示")
                    .translation("fireflymc.config.playtime.kick_message_daily")
                    .define("kickMessageDaily", "§c[FireflyMC] 你今日的在线时长已达上限，明天再来吧！");

            playtimeKickMessageContinuous = builder
                    .comment("达到连续在线时长限制时的踢出提示")
                    .translation("fireflymc.config.playtime.kick_message_continuous")
                    .define("kickMessageContinuous", "§c[FireflyMC] 你已连续在线过久，请休息一下再回来！");

            builder.pop();
        }
    }
}
