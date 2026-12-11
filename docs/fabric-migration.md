# FireflyMC Fabric 迁移

Fabric 迁移以 NeoForge 3.1.0 的 `ab31c9d` 为基线。`26.3-fabric` 承载共用实现，`26.4-fabric` 在其后提交目标版本和所需兼容调整。两个分支各自产出仅匹配自身 Minecraft 版本的 JAR。源码分别位于 `src/main/` 和 `src/client/`，独立测试模组位于 `src/gametest/`。

## 第一批功能

| 功能 | Fabric 当前实现 |
| --- | --- |
| 新手福利包 | 原有九种物品及数量。客户端版本握手与可配置的规则确认通过后发放，满背包放到玩家附近。领取标记和背包同存 UUID 对应的玩家数据，死亡时复制领取标记。 |
| 入服规则 | `/fireflymc rules` 恢复弹窗或查看准则。服务端提供规则正文，客户端发送确认，确认前最多保护玩家 60 秒。每次进入启用功能的世界都要确认。历史版本从网站获取公告的加载器留在 NeoForge 线上。 |
| 客户端检测 | Fabric 自定义载荷保留 `fireflymc` 命名空间和 `handshake`、`handshake_reply`、`show_rules`、`confirm_rules` 标识。服务端核对 FireflyMC 版本，并拒绝缺少接收能力、版本不符或未及时回复的客户端。 |
| 掉落物清理 | 在服务端线程清理各维度已加载的掉落物，支持周期、聊天提醒与 ActionBar 倒计时。管理权限可执行 `/fireflymc cleanup now`。 |
| UI | 已接入规则弹窗及中文、英文提示。HUD、音量滑块、联机大厅和官方服务器列表待迁移。 |
| 密码认证 | 待迁移。规则确认和模组握手不提供密码隔离。启用过认证的专服应先在隔离环境验证部署与认证方案。 |
| 剧情 | 章节、注册项、任务、进度、资源与指南书待迁移。 |
| 音乐 | 点歌命令、播放队列、网易云、下载和播放同步待迁移。 |
| 标题 / 称号 | 命令、数据和同步待迁移。 |
| 在线时长 | 限制策略、管理命令与日志待迁移。 |
| Relay / P2P | 中继大厅、信令、UDP 通道及回退待迁移。 |
| 事件 | 已接入游戏内的服务端生命周期、加入与离开、tick 和保护期受伤事件。客户端事件 WebSocket 与跨服聊天待迁移。 |
| AI 4.0 | 私人工作台、协议、工具及外部模组适配待迁移。 |
| YSM / 车万女仆 | 此交付无适配。YSM、Touhou Little Maid 主项目与 Orihime 的 Modrinth API 均未列出两个目标版本的 Fabric 文件。NeoForge 的 26.3 非官方 Relay 移植和 Orihime 的 26.3 Fabric 源码分支分别存在，均未作为此交付的运行依赖。 |
| Patchouli / Supplementaries | Modrinth API 未列出两个目标版本的 Fabric 文件。本批功能无相关依赖。 |

依赖状态查于 2026-12-11。各版本使用 Fabric Loader 0.20.1，Fabric API 与安装版本见 `gradle.properties`。[YSM 官方支持矩阵](https://ysm.cfpa.team/en/wiki/intro/) · [Touhou Little Maid 非官方 Relay 项目](https://www.curseforge.com/minecraft/mc-mods/touhou-little-maid-relay-unofficial-port) · [Orihime 26.3 源码](https://github.com/Huangjiang-a11y/TouhouLittleMaid-Orihime-26.3) · [Patchouli Fabric](https://www.curseforge.com/minecraft/mc-mods/patchouli-fabric/files/all)

## 世界配置和存档

JSON 配置 `fireflymc-fabric-server.json` 位于存档根目录，首次打开时生成，修改后重开存档或重启服务器。专服默认启用；单人及 LAN 的集成服务端由 `enableInSingleplayer` 开启。

| 字段 | 默认值 | 用途 |
| --- | --- | --- |
| `enableInSingleplayer` | `false` | 在当前集成服务端启用迁移功能 |
| `starterKitEnabled` | `true` | 发放一次性福利包 |
| `requireRulesConfirmation` | `true` | 启用规则确认步骤 |
| `rulesText` | 空字符串 | 自定义规则正文，最多 1000 个 UTF-16 代码单元。留空时显示查看规则的提示及官网按钮 |
| `enableItemCleanup` | `true` | 启用定时清理与手动清理命令 |
| `itemCleanupIntervalMinutes` | `5` | 清理间隔，1 至 60 分钟 |
| `itemCleanupWarningSeconds` | `60` | 清理前聊天提醒，0 至 300 秒，须小于清理间隔 |
| `itemCleanupCountdownSeconds` | `10` | 清理前 ActionBar 倒计时，0 至 60 秒，须不超过提醒时间 |

本批未提供旧存档转换。在服务端运行目录或当前存档根目录检测到旧版 `fireflymc_starter_kit.json` 时，会停用该世界的福利发放，防止重复发放。旧文件只检查是否存在。请使用独立测试世界验证 Fabric，不要直接打开生产 NeoForge 存档。

## 验证方法

- `./gradlew clean build` 编译、打包并运行配置单测和 Fabric 的无界面服务端 GameTest。GameTest 使用临时世界，检查定时清理的截止前、截止时和下一周期行为。可用 `./gradlew test` 仅运行 JUnit。
- `./gradlew runClientGameTest` 通过开发客户端与集成服务端校验真实规则弹窗、确认包、九种物品、`/fireflymc rules`、手动清理、重开世界后同 UUID 不会重复领取，以及关闭新手包时零发放。
- 常规联网专服使用 `./gradlew runServer`，需机主为该独立测试环境处理 Minecraft EULA。游戏联机与生产环境验证另行进行。
