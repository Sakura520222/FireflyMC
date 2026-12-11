# FireflyMC Paper

FireflyMC Paper 是由 NeoForge 3.1.0 的服务端功能移植而来的独立 Paper 插件。玩家使用与服务端匹配的 Java 版原版客户端即可连接。本分支的 Minecraft、Paper API 和插件版本见 [gradle.properties](../gradle.properties)。

| 分支 | Minecraft | Paper 服务端与编译 API | Java | 发布工件 |
| --- | --- | --- | --- | --- |
| `26.3-paper` | 26.3 | #273 STABLE · `26.3.build.273-stable` | 25 | `fireflymc-26.3-paper-{mod_version}.jar` |
| `26.4-paper` | 26.4 | #61 ALPHA · `26.4.build.61-alpha` | 25 | `fireflymc-26.4-paper-{mod_version}.jar` |

表中的文件名用于 GitHub Releases。两个 Paper 分支使用 `{branch}-v{mod_version}` tag，均作为预览版发布。

26.4 是预览线，请使用独立测试世界。该线的插件描述、启动日志及 JAR Manifest 均带有 ALPHA 标识。平台构建数据见 Fill API。[26.3 #273](https://fill.papermc.io/v3/projects/paper/versions/26.3/builds/273) · [26.4 #61](https://fill.papermc.io/v3/projects/paper/versions/26.4/builds/61)

## 安装和构建

1. 安装表中匹配的 Paper 服务端和 Java 25，将插件 JAR 放入服务器的 `plugins/`。
2. 启动后检查 `plugins/FireflyMC/config.yml`。编辑该文件后用 `/fireflymc reload` 应用。
3. 使用与服务端 Minecraft 版本匹配的客户端连接。首次验收使用新世界，保留现有 NeoForge 世界里的模组内容及玩家数据。[Paper 世界迁移文档](https://docs.papermc.io/paper/migration/)

根 Gradle Wrapper 编译 `paper/src/`。在 Java 25 环境运行以下命令，本地 JAR 位于 `build/libs/FireflyMC-{branch}-{mod_version}.jar`。

```powershell
.\gradlew.bat clean build
.\gradlew.bat test
```

在 Linux 或 Git Bash 使用 `bash ./gradlew clean build` 和 `bash ./gradlew test`。生命周期测试用 MockBukkit 加载生成的 JAR。两分支的生产源码分别按各自固定的 Paper API 编译，测试中的 MockBukkit 和模拟注册表统一使用 26.3。

## 命令与权限

控制台和 OP 可使用管理命令，也可通过服务器权限插件分配独立权限。控制台输入命令时省略开头的 `/`。

| 命令 | 权限 | 默认 | 行为 |
| --- | --- | --- | --- |
| `/fireflymc help` | 公开 | 所有人 | 查看可用子命令 |
| `/fireflymc status` | `fireflymc.status` | OP | 查看平台版本、在线人数、容量、已记录玩家数及功能开关 |
| `/fireflymc reload` | `fireflymc.reload` | OP | 应用有效配置并重新计时。校验失败时继续使用当前配置 |
| `/fireflymc kit` | `fireflymc.kit` | 所有玩家 | 领取一次新手包。空间不足时保留背包，腾出空间后可重试 |
| `/fireflymc playtime` | `fireflymc.playtime` | 所有玩家 | 查看自己的累计和本次在线时长 |
| `/fireflymc playtime <玩家/UUID>` | `fireflymc.playtime.others` | OP | 查询已记录的在线或离线玩家 |
| `/fireflymc bosses` | `fireflymc.bosses` | 所有玩家 | 查看自己的首领击杀次数 |
| `/fireflymc bosses <玩家/UUID>` | `fireflymc.bosses.others` | OP | 查询已记录的在线或离线玩家 |
| `/fireflymc cleanup` | `fireflymc.cleanup` | OP | 立即清理符合条件的掉落物，定时清理关闭时也可使用 |
| `/fireflymc rules` | `fireflymc.rules` | 所有玩家 | 在聊天栏查阅规则 |
| `/fireflymc story` | `fireflymc.story` | 所有玩家 | 打开原版书本，阅读序章和第一章导览 |

### 配置和记录

- `starter-kit.enabled` 控制福利包，`give-on-join` 控制入服时自动尝试发放，`items` 使用原版物品 ID 和整数数量。领取标记与背包随 Paper 的玩家数据保存，重载物品列表后仍保留已领取状态。
- `cleanup.enabled` 控制定时清理。默认间隔 300 秒，提前 60 秒在聊天提示，最后 10 秒用动作栏倒计时。清理已加载的普通掉落物实体，默认要求存在至少 60 秒。自定义命名、无敌和停止老化的掉落物保留。定时按服务器 tick 推进。
- `bosses.tracked` 默认为末影龙、凋灵和监守者。记录 Bukkit 能归因给玩家的击杀，每位玩家按生物 ID 计数。改动名单后保留历史计数。
- `rules` 接受字符串列表，以原版聊天消息显示。
- 在线时长从此插件启动后开始统计。累计时长和击杀记录按 UUID 写入 `plugins/FireflyMC/players.yml`。每 60 秒、玩家退出、首领击杀和正常停服时保存。会话时长重连时从零开始。插件使用独立记录，原 NeoForge 的认证、领取、剧情和在线数据需要各自的迁移工具。

## 原功能对应关系

| NeoForge 功能 | Paper 行为与原版可用方式 |
| --- | --- |
| 新手福利包 | 配置原版物品，以 Paper 玩家数据保存领取状态 |
| 掉落物清理 | 定时、预告、动作栏倒计时、实体筛选及手动清理 |
| 在线时长限制与管理 | 显示在线人数、累计及会话时长，按权限查询。每日及连续时长踢出规则仍属于原模组 |
| 游戏内规则确认 | `/fireflymc rules` 显示规则。确认弹窗和临时保护需要另行实现 |
| 剧情任务、首领和称号 | 书本提供序章和第一章导览，配置的原版首领可统计。任务触发器、旗标、世界结构、剧情 NPC、称号及存档进度仍属于原整合包 |
| 流萤模型、YSM 动画和车万女仆 | `.ysm` 模型及动画需要 YSM，女仆实体和行为需要 Touhou Little Maid。原版资源包可另行制作模型和材质，自定义行为与演出则需要代码 |
| Patchouli、Supplementaries、Cataclysm 等 | Paper 导览使用原版书。Patchouli 交互书、Supplementaries 告示牌、Cataclysm 首领和物品依赖对应模组。新世界可另外制作原版书、自定义进度、结构与数据包 |
| 客户端 HUD、服务端列表、客户端安装校验及更新检查 | 原版多人列表提供在线状态，插件命令提供状态查询。原 HUD、列表注入、客户端握手和更新界面属于模组客户端 |
| 点歌、网易云检索、队列、同步和歌词 | 原版客户端可通过资源包和 `playsound` 播放预制音效。动态流媒体、MP3 缓存、歌词 HUD、网易云搜索和同步队列需要原实现或独立替代方案 |
| 密码认证和防顶号 | Paper 可用 `online-mode=true` 的官方账户认证及白名单。原密码 UI、校验协议、尝试锁定和密码数据需要对应模组 |
| 客户端 WebSocket、跨服聊天及 QQ | 原协议依赖客户端和独立后端。专服可选择另一套聊天桥插件及其配套服务 |
| 单人世界公开联机、P2P、中继大厅 | Paper 提供常规专服连接。原客户端的 LAN 桥接、信令 WebSocket、UDP 打洞和回退依赖模组与中继端 |
| AI 4.0 私人工作台 | 原功能需要 NeoForge 客户端工作台、服务端权限和协议、持久工作区及单独配置的模型 API。Paper 插件未接入 AI |

原版资源包可在 `server.properties` 设置 `resource-pack` URL 和 `resource-pack-sha1`，再按服规选择是否启用 `require-resource-pack`。本插件运行时无第三方插件依赖，资源包另行部署。[Paper server.properties 文档](https://docs.papermc.io/paper/reference/server-properties/)

FireflyMC 保留所有权利。Paper JAR 仅包含插件及其配置。原 NeoForge JAR 中的 JLayer、jsoup 和第三方剧情资源按各自的声明与许可证分发。
