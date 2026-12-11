package firefly520.fireflymc;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import firefly520.fireflymc.client.ClientHandler;
import firefly520.fireflymc.client.TitleWorldRenderer;
import firefly520.fireflymc.client.UpdateChecker;
import firefly520.fireflymc.client.TitleScreenDetector;
import firefly520.fireflymc.client.eventws.ClientEventNotificationEvents;
import firefly520.fireflymc.client.relay.SingleplayerRelayClientEvents;
import firefly520.fireflymc.auth.PlayerPasswordManager;
import firefly520.fireflymc.network.ModNetwork;
import firefly520.fireflymc.playtime.PlaytimeManager;
import firefly520.fireflymc.story.StoryEngine;
import firefly520.fireflymc.story.sync.StorySyncService;
import firefly520.fireflymc.title.TitleManager;
import firefly520.fireflymc.util.ServerLanguageLoader;

@Mod(FireflyMCMod.MODID)
public class FireflyMCMod {
  public static final String MODID = "fireflymc";
  public static final String VERSION = BuildVersion.VERSION;
  public static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

  public FireflyMCMod(IEventBus modEventBus, ModContainer modContainer) {
    // 1. 注册客户端配置（官方标准写法）
    modContainer.registerConfig(ModConfig.Type.CLIENT, Config.CLIENT_SPEC);

    // 1.5. 注册服务端配置
    modContainer.registerConfig(ModConfig.Type.SERVER, ServerConfig.SERVER_SPEC);

    // 1.6. 注册剧情系统附件、资源重载与服务器生命周期
    StoryEngine.register(modEventBus);
    StorySyncService.install();
    firefly520.fireflymc.ai.material.MaterialSourceIdentity.register(modEventBus);

    // 2. 注册配置热重载事件（MOD 总线）
    modEventBus.addListener(this::onConfigReload);

    // 3. 注册网络包处理（MOD 总线）
    modEventBus.addListener(ModNetwork::registerPayloads);

    // 3. 客户端专用注册
    if (FMLEnvironment.dist == Dist.CLIENT) {
      firefly520.fireflymc.client.ai.AiClientBootstrap.register(modEventBus);
      modContainer.registerExtensionPoint(
              IConfigScreenFactory.class,
              ConfigurationScreen::new
      );
      // 直接注册渲染事件到 NeoForge 总线
      NeoForge.EVENT_BUS.addListener(ClientHandler::onRenderGui);
      // 称号头顶渲染（世界空间，独立于实体渲染，兼容其他 mod 的隐身效果）
      NeoForge.EVENT_BUS.addListener(TitleWorldRenderer::onRenderLevelStage);
      // 注册主菜单更新通知检测器
      NeoForge.EVENT_BUS.addListener(TitleScreenDetector::onScreenRender);
      // 注册单人世界公开联机事件
      NeoForge.EVENT_BUS.addListener(SingleplayerRelayClientEvents::onClientLoggedIn);
      NeoForge.EVENT_BUS.addListener(SingleplayerRelayClientEvents::onClientLoggedOut);
      NeoForge.EVENT_BUS.addListener(SingleplayerRelayClientEvents::onClientTick);
      NeoForge.EVENT_BUS.addListener(SingleplayerRelayClientEvents::onScreenInit);
      // 注册客户端事件通知通道
      NeoForge.EVENT_BUS.addListener(ClientEventNotificationEvents::onClientLoggedIn);
      NeoForge.EVENT_BUS.addListener(ClientEventNotificationEvents::onClientLoggedOut);
      NeoForge.EVENT_BUS.addListener(ClientEventNotificationEvents::onClientTick);
      NeoForge.EVENT_BUS.addListener(ClientEventNotificationEvents::onClientChat);

      // 点歌系统：音量桥（每 tick 读 MASTER×点歌音乐独立音量写入 AtomicReference）+ 断开清理
      NeoForge.EVENT_BUS.addListener(firefly520.fireflymc.client.music.MusicClientEvents::onClientTick);
      NeoForge.EVENT_BUS.addListener(firefly520.fireflymc.client.music.MusicClientEvents::onLoggingOut);
      // 点歌独立音量滑块：注入原版声音设置页（拖动即时生效，关屏统一落盘）
      NeoForge.EVENT_BUS.addListener(firefly520.fireflymc.client.music.MusicSoundOptionsEvents::onScreenInit);
      NeoForge.EVENT_BUS.addListener(firefly520.fireflymc.client.music.MusicSoundOptionsEvents::onScreenClosing);
    }

    // 4. 注册游戏事件处理（GAME 总线）
    NeoForge.EVENT_BUS.addListener(ModEventHandler::onPlayerLoggedIn);
    NeoForge.EVENT_BUS.addListener(ModEventHandler::onPlayerLoggedOut);

    // 4.6 点歌系统：服务端生命周期与 tick
    NeoForge.EVENT_BUS.addListener(firefly520.fireflymc.music.MusicServerEvents::onServerStarted);
    NeoForge.EVENT_BUS.addListener(firefly520.fireflymc.music.MusicServerEvents::onServerStopping);
    NeoForge.EVENT_BUS.addListener(firefly520.fireflymc.music.MusicServerEvents::onPlayerLoggedIn);
    NeoForge.EVENT_BUS.addListener(firefly520.fireflymc.music.MusicServerEvents::onPlayerLoggedOut);
    NeoForge.EVENT_BUS.addListener(firefly520.fireflymc.music.MusicServerEvents::onServerTick);

    // 4.5. 注册服务器生命周期事件（加载中文语言文件）
    NeoForge.EVENT_BUS.addListener(this::onServerStarted);
    NeoForge.EVENT_BUS.addListener(this::onServerStopping);

    // 5. 检查Mod更新
    UpdateChecker.checkForUpdate();

    System.out.println("Loading FireflyMC " + VERSION);
  }

  // 配置热重载时更新缓存
  private void onConfigReload(ModConfigEvent event) {
    PlaytimeManager.getInstance().onConfigReload();
    Boolean storyEnabled = resolveStoryEnabled(
        event,
        () -> event.getConfig().getType(),
        () -> ServerConfig.SERVER.storyEnabled.get());
    if (storyEnabled != null) {
      StoryEngine.onConfigReload(storyEnabled);
    }
  }

  static Boolean resolveStoryEnabled(
      ModConfigEvent event,
      Supplier<ModConfig.Type> configType,
      BooleanSupplier storyEnabled
  ) {
    if (!(event instanceof ModConfigEvent.Loading || event instanceof ModConfigEvent.Reloading)) {
      return null;
    }
    if (configType.get() != ModConfig.Type.SERVER) {
      return null;
    }
    return storyEnabled.getAsBoolean();
  }

  // 服务端启动完成后加载中文语言文件
  private void onServerStarted(ServerStartedEvent event) {
    ServerLanguageLoader.loadZhCnLanguage();
    // 加载本地密码记录
    if (event.getServer().isDedicatedServer()) {
      PlayerPasswordManager.getInstance().load(event.getServer());
    }
    // 称号数据在所有服务器类型上加载
    TitleManager.getInstance().load(event.getServer());
    if (event.getServer().isDedicatedServer()) {
      ItemCleanupManager.getInstance().start(event.getServer());
      PlaytimeManager.getInstance().start(event.getServer());
    }
  }

  // 服务端关闭时清理资源
  private void onServerStopping(ServerStoppingEvent event) {
    if (event.getServer().isSingleplayer()) {
      return;
    }

    ServerLanguageLoader.clear();
    // 关闭密码验证管理器
    PlayerPasswordManager.getInstance().shutdown();
    // 关闭称号管理器
    TitleManager.getInstance().shutdown();
    if (event.getServer().isDedicatedServer()) {
      // 停止在线时长限制
      PlaytimeManager.getInstance().stop();
      // 停止掉落物自动清理
      ItemCleanupManager.getInstance().stop();
    }
  }
}
