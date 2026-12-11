# FireflyMC 开发指南

## Paper 分支

根 Gradle Wrapper `clean build` 和 `test` 使用 Java 25，仅编译 `paper/src/`。入口为 `FireflyPaperPlugin`，以 `gradle.properties` 固定各分支的 Minecraft 和 Paper API 版本。下文的 Java 21、运行及打包说明适用于原 NeoForge 模组，源码保留在 `src/` 以供移植参考。Paper 用户手册见 [docs/paper.md](docs/paper.md)。

本文件是本仓库 AI 代理（Claude Code / Codex 等）共享的唯一指南正文：CLAUDE.md 仅通过 `@AGENTS.md` 导入本文件。所有改动直接改这里，不要在 CLAUDE.md 里重复内容。

## 项目概览

- Minecraft 1.21.1 模组，NeoForge 21.1.x，Gradle Wrapper（无需全局安装 Gradle）+ Java 21 + Parchment。全部版本元数据（`mod_version`、`minecraft_version`、`neo_version`、`parchment_*` 等）以 [gradle.properties](gradle.properties) 为唯一来源，文档不要硬编码以免失同步。
- Mod ID `fireflymc`，Group `top.firefly520.fireflymc`，主入口 [FireflyMCMod.java](src/main/java/firefly520/fireflymc/FireflyMCMod.java)。
- 核心功能：游戏内点歌（网易云检索、全服同步播放）、剧情任务系统（数据驱动任务引擎，含序章）、单人世界公开联机（WebSocket 中继大厅 + UDP P2P 打洞）、玩家密码认证（防顶号）、入服规则确认、专服私人 AI 工作台（4.0 持续实施中，进度见完整实施记录）、新手福利包、掉落物自动清理、在线时长限制、客户端事件 WebSocket 通知（含跨服聊天代发到云端/QQ 群）、更新检查。
- 开发环境 Windows 11：Git Bash 执行 `./gradlew ...`，PowerShell 执行 `.\gradlew.bat ...`。

### 相关仓库与实机路径

- 云端服务器源码（Python，含中继与官网）：`C:\Users\Firefly\Documents\Projects\FireflyMC\firefly_mc`（Windows）。
- 移动端论坛 App（Android，Kotlin/Compose，开发机）：`C:\Users\Firefly\Documents\Projects\FireflyMC\FireflyMC-APP`（Windows）。
- 整合包实机安装（版本隔离实例，game dir 即该目录）：`D:\Game\MC\.minecraft\versions\FireflyMC`，含 `mods/`（实装 fireflymc-*.jar）、`logs/latest.log`、`crash-reports/`、`saves/`、`config/`、`music-cache/`。排查整合包崩溃/日志时直接读取该目录；其中 mod 随时增删禁用，以 `mods/` 当前实际内容为准，勿依赖历史结论。

## 常用命令（Gradle，仓库根目录执行）

```bash
./gradlew build                                   # 编译+测试+打包 Mod JAR（输出 build/libs/）
./gradlew compileJava                             # 仅编译 Java
./gradlew test                                    # 全部 JUnit 5 单测（src/test/java）
./gradlew test --tests "*.MusicQueueManagerTest"  # 指定测试类（可用完整类名或类名通配）
./gradlew runClient                               # 启动开发客户端（UI/网络调试）
./gradlew runServer                               # 启动服务端（默认 --nogui）
./gradlew runGameTestServer                       # GameTest 自动化测试服务器
./gradlew runData                                 # 数据生成器（DataGen）
./gradlew tasks                                   # 查看全部任务
```

- test 源集已并入主源集的完整编译 classpath，单测可直接使用 MC / netty 类（如网络包 codec 测试）；项目无独立 lint 任务。
- `runGameTestServer` 依赖 build.gradle 的 `prepareGameTestStructures`，自动把 `src/main/resources/data/fireflymc/structure/*.snbt` 拷入其工作目录；新增 GameTest 结构放该目录。
- 开发运行时数据在 `run/`：配置 `run/config/fireflymc-{client,server}.toml`，持久化 `fireflymc_{passwords,auth_lockout,starter_kit,titles}.json`，音频缓存 `run/music-cache/`。

### CI 与发布（GitHub Actions）

- [build.yml](.github/workflows/build.yml)：push / PR 自动 `./gradlew build`。
- [release-on-pr-merge.yml](.github/workflows/release-on-pr-merge.yml) 从正式线的 PR 合并提交或手动触发时选定的提交构建。手动触发默认执行只读计划，显式选择 `publish=true` 才发布。`1.21.1-neoforge` 使用 `v{mod_version}`，Fabric 和 Paper 使用 `{branch}-v{mod_version}` 并发布为预览版。工作流校验 `build/libs/` 中的 Gradle 成品，再按 `fireflymc-{branch}-{mod_version}.jar` 暂存和上传，版本保留原有大小写。历史稳定版附件保留原名。
- 由此约束：提交信息与 PR 标题遵循 Conventional Commits（如 `feat(music): ...`），否则归入"其他变更"；发新版本前先提升 `mod_version`（版本不变时，后续 PR 并入同一 Release 的既有描述并重建附件）。PR 保持聚焦：说明行为变化、关联 issue、列出验证命令与结果，UI 改动附截图。

## 代码结构与架构

源码根：[src/main/java/firefly520/fireflymc/](src/main/java/firefly520/fireflymc/)。

- 顶层：`FireflyMCMod`（@Mod 注册、配置加载、生命周期与事件总线）、`Config` / `ServerConfig`（客户端/服务端 TOML 配置）、`ModEventHandler`（服务端事件）、`ItemCleanupManager`（掉落物清理）；功能包 `ai/`（专服私人工作区、永久主会话、Agent、协议适配、工具与知识）、`auth/`（密码认证、防顶号、尝试锁定）、`command/`、`kit/`、`music/`（服务端搜索、权威队列、同步切歌、失败上报）、`story/`（剧情任务引擎）、`title/`、`playtime/`、`util/`（如 ServerLanguageLoader 服务端语言加载）。
- `client/`：仅客户端逻辑——事件与包分发（ClientHandler / ClientPayloadHandler）、HUDRenderer / UpdateChecker、`auth/`（认证锁定 JSON 持久化）、`eventws/`（事件通知 WebSocket，含跨服聊天代发 crossChatRelay）、`music/`（音频下载与 LRU 缓存、MP3 解码、歌词 HUD）、`relay/`（中继与房间大厅；`p2p/` UDP 打洞、候选地址探测、ReorderBuffer、编解码；`ipv6/` 连通性检测）、`screen/`（RelayLobbyScreen、认证界面等）、`story/`（ClientStoryState）。
- `network/`：自定义网络包——ModNetwork 通道注册、ModPayloadHandler 编解码与分发、`*Payload` 载荷。
- `mixin/`：聊天事件、多人游戏选服列表注入（后台下发官方服务器）、StoryItemPickupMixin 等注入。
- 资源：`assets/fireflymc/`；剧情定义 `data/fireflymc/story/`（chapters/quests JSON）；GameTest 结构 `data/fireflymc/structure/`；模组元数据模板 `src/main/templates/`。
- 测试：`src/test/java/` 镜像源码包（story fixtures 在 `src/test/resources/`）。

### 核心设计规范

1. **线程模型与主线程委托**：异步通信（WebSocket、UDP P2P、HTTP 更新检查）运行在虚拟线程或 `ScheduledExecutorService`；**严禁**在异步回调中直接操作 Minecraft 世界/玩家状态，必须 `server.execute(...)` 或 `Minecraft.getInstance().execute(...)` 委托游戏主线程。共享/服务端类不得依赖 client-only 类。
2. **网络包协议**：NeoForge `CustomPacketPayload`；通道注册在 ModNetwork，编解码与分发集中在 ModPayloadHandler，客户端侧处理在 client/ClientPayloadHandler。
3. **P2P 与中继**：WebSocket 连中继服务器建房与信令交换 → UDP 打洞直连；直连失败自动降级走中继代理。数据包用 `ReorderBuffer` 乱序重组 + 确认重传。
4. **点歌系统**：服务端权威计时切歌，全员（含中途加入者）自动同步；各客户端独立下载音频并本地 LRU 缓存（`music-cache/`，256MB）。服务端无法访问外网时降级：点歌者客户端代为搜索并回传（回包经 token 防伪造校验）。MP3 解码用 jarJar 内嵌 JLayer 1.0.1（LGPL）；另 jarJar 内嵌 jsoup（版本见 `jsoup_version`）。
5. **剧情任务系统**：数据驱动，`StoryDefinitionLoader` 加载 + `StoryValidator` 校验，支持 `/reload` 热重载（`StoryReloadListener`）；游戏事件经 `StoryGameEvents` 适配为 `StoryEvent`/`StorySignal`，驱动 `QuestEvaluator` 求值与 `TransitionQueue` 状态迁移；进度以 Attachment 持久化（`StoryAttachments`、`WorldStoryState`，区分玩家/世界两级 flag 与变量）；客户端经 `StorySyncService` 同步到 `ClientStoryState`；管理命令 `/fireflymc story status|setflag|setvar|unlock|complete|...`（`StoryCommands`）；测试为 `src/test/java/.../story/` 单测 + `StoryGameTests` 等 GameTest。
6. **日志脱敏**：涉及 IP、Token、P2P Candidate 等敏感信息时，必须统一调用脱敏函数，不得在日志中明文打印。

## 编码与测试风格

- UTF-8、四空格缩进、左括号不换行；`PascalCase` 类 / `lowerCamelCase` 方法与字段 / `UPPER_SNAKE_CASE` 常量；无格式化与 lint 任务，与文件现有风格保持一致。
- JUnit 5，测试类 `*Test.java`、方法按行为命名；改动行为需补回归单测（无覆盖率阈值）；请求 review 前先 `./gradlew build`。玩法改动跑 GameTest 验证；UI / 网络改动记录手工客户端/服务端验证方式。

## 开发规范（必须遵守）

1. **严禁自主提交**：绝不自行 `git commit` / `git push`，子代理（Subagent、Workflow 等）同样绝对不允许；仅在用户明确发出提交指令时方可提交或推送。凭据、`run/`、`logs/`、构建产物一律不入库。
2. **许可证与分发义务**：项目本体 All Rights Reserved（见 [README.md](README.md)）；jarJar 内嵌 JLayer 1.0.1 为 LGPL——`NOTICE.md` 与 `licenses/` 必须随发布 JAR 一同分发（build.gradle 已配置），改动打包方式时不可丢失。
3. **查阅最新官方规范**：缺乏 1.21.1 / NeoForge 最新实现细节时，不要仅依赖过时旧知识，明确提出需求、由用户协助查询官方最新文档与规范。
4. **先查已知问题**：修改模块前查阅 [docs/known-issues.md](docs/known-issues.md)（已知问题与技术债登记，按模块前缀编号，如 `WS-001`），避免"修复"有意暂缓的问题。
5. **本地参考文档**：[docs/mc-neoforge-lan-bridge-guide.md](docs/mc-neoforge-lan-bridge-guide.md)（LAN 桥接/中继联机设计指南）；[docs/superpowers/specs/](docs/superpowers/specs/) 与 [docs/superpowers/plans/](docs/superpowers/plans/)（大功能设计文档、实施计划与阶段性交付/完成记录）；修改 AI 前必读 [docs/FireflyMC-AI-4.0-重构设计.md](docs/FireflyMC-AI-4.0-重构设计.md)，实际实现及验证进度另见 [docs/FireflyMC-AI-4.0-完整实施记录.md](docs/FireflyMC-AI-4.0-完整实施记录.md)，不能将设计承诺直接视为已完成。
6. **行尾注意**：仓库历经 Windows ↔ Ubuntu 迁移，`core.autocrlf=input`；若 `./gradlew` 报 `/bin/sh^M: bad interpreter`，说明脚本被改回 CRLF，执行 `sed -i 's/\r$//' gradlew` 修复（git 索引内为 LF）。
7. **CodeGraph**：存在 `.codegraph/` 索引时，代码搜索/阅读优先用 CodeGraph（如 `codegraph explore "ModNetwork"`），再考虑原始 Read/Grep。
