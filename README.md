# FireflyMC

FireflyMC 是 Minecraft Java 版模组和 Paper 插件。下载时按 Minecraft 版本和运行平台选择 JAR。官网提供 FireflyMC 服务器和整合包信息。

[GitHub Releases](https://github.com/Sakura520222/FireflyMC/releases) · [FireflyMC 官网](https://mc.firefly520.top/) · [项目文档](docs/)

## 下载与安装

同一版本的五个 JAR 集中在一个 Release。3.1.0 的首个 Beta 属于预发行版本，之前的稳定版仍可从发布页下载。[3.1.0-Beta.1](https://github.com/Sakura520222/FireflyMC/releases/tag/v3.1.0-Beta.1) · [历史稳定版 v3.0.2](https://github.com/Sakura520222/FireflyMC/releases/tag/v3.0.2)

| Minecraft | 平台及源码分支 | Java | 安装位置 |
| --- | --- | --- | --- |
| 1.21.1 | [NeoForge `1.21.1-neoforge`](https://github.com/Sakura520222/FireflyMC/tree/1.21.1-neoforge) | 21 | NeoForge 客户端及服务端的 `mods/` |
| 26.3 | [Fabric `26.3-fabric`](https://github.com/Sakura520222/FireflyMC/tree/26.3-fabric) | 25 | 26.3 Fabric 客户端整合包的 `mods/` |
| 26.3 | [Paper `26.3-paper`](https://github.com/Sakura520222/FireflyMC/tree/26.3-paper) | 25 | 26.3 Paper 服务端的 `plugins/` |
| 26.4 | [Fabric `26.4-fabric`](https://github.com/Sakura520222/FireflyMC/tree/26.4-fabric) | 25 | 26.4 Fabric 客户端整合包的 `mods/` |
| 26.4 | [Paper `26.4-paper`](https://github.com/Sakura520222/FireflyMC/tree/26.4-paper) | 25 | 26.4 Paper 服务端的 `plugins/` |

- **1.21.1** 沿用 NeoForge。连接安装了 FireflyMC 的 NeoForge 专服时，客户端也要装同版本的模组。NeoForge 版本见[分支配置](https://github.com/Sakura520222/FireflyMC/blob/1.21.1-neoforge/gradle.properties)。
- **26.3 和 26.4** 的专服安装对应的 Paper 插件。使用 Fabric 整合包的玩家在客户端安装同一 Minecraft 版本的 FireflyMC 和适用的 Fabric Loader、Fabric API。两端 Minecraft 版本须一致。Paper 也允许同版本的原版 Java 客户端加入。[26.3 Fabric 依赖](https://github.com/Sakura520222/FireflyMC/blob/26.3-fabric/gradle.properties) · [26.4 Fabric 依赖](https://github.com/Sakura520222/FireflyMC/blob/26.4-fabric/gradle.properties)
- **Paper 26.4** 处于预览阶段。3.1.0-Beta.1 对应 Paper 26.4 #61 Alpha，请用独立测试世界试用。[PaperMC 构建记录](https://fill.papermc.io/v3/projects/paper/versions/26.4/builds/61)

## 平台功能

**NeoForge** 有剧情任务、游戏内点歌和同步播放、单人世界公开联机、密码认证、入服规则、新手福利包和服主管理功能。专服 AI 工作台仍在实施，已完成的功能和验证结果见[实施记录](https://github.com/Sakura520222/FireflyMC/blob/1.21.1-neoforge/docs/FireflyMC-AI-4.0-完整实施记录.md)。

**Fabric** 已移植新手福利包、客户端版本校验、规则弹窗和确认前保护、定时及手动清理掉落物。这些功能由 Fabric 服务端提供，在单人或 LAN 世界中需要通过存档配置启用。剧情、点歌、密码认证、中继联机、HUD、称号、时长限制、事件 WebSocket 和 AI 工作台仍待移植。[Fabric 迁移记录](https://github.com/Sakura520222/FireflyMC/blob/26.4-fabric/docs/fabric-migration.md)

**Paper** 提供新手福利包、掉落物清理、在线时长和原版首领击杀统计。玩家用 `/fireflymc rules` 看聊天栏规则，用 `/fireflymc story` 打开序章和第一章的原版书本导览。Paper 版尚未移植规则弹窗、确认前保护、客户端握手、剧情任务及进度、时长上限、点歌、密码认证、中继联机和 AI 工作台。[Paper 26.3 使用说明](https://github.com/Sakura520222/FireflyMC/blob/26.3-paper/docs/paper.md) · [Paper 26.4 使用说明](https://github.com/Sakura520222/FireflyMC/blob/26.4-paper/docs/paper.md)

## 开发

`main` 存放项目文档和统一发布工作流。改动或构建模组、插件时，检出上表对应的平台分支，在分支根目录使用表中的 Java 版本。用 Gradle Wrapper 构建，JAR 位于 `build/libs/`。

```powershell
.\gradlew.bat clean build
```

Linux 或 Git Bash 使用 `bash ./gradlew clean build`。调试 NeoForge 可运行 `runClient`、`runServer` 或 `runGameTestServer`，Fabric 的客户端测试任务为 `runClientGameTest`。Paper 的 `clean build` 会运行插件生命周期测试。

- [已知问题与技术债务](docs/known-issues.md)
- [NeoForge LAN 桥接开发指南](docs/mc-neoforge-lan-bridge-guide.md)
- [点歌系统设计](docs/superpowers/specs/2026-08-25-music-request-design.md)
- [剧情引擎完成记录](https://github.com/Sakura520222/FireflyMC/blob/1.21.1-neoforge/docs/superpowers/2026-10-19-story-engine-v1-completion.md)

## 许可证

FireflyMC 保留所有权利（All Rights Reserved）。NeoForge 点歌功能使用 JLayer 1.0.1 解码 MP3，按 LGPL-2.1 以未修改的嵌套 JAR 随模组分发。[第三方组件声明](NOTICE.md) · [LGPL-2.1 全文](licenses/jlayer-LGPL-2.1.txt) · [NeoForge 随包声明](https://github.com/Sakura520222/FireflyMC/blob/1.21.1-neoforge/NOTICE.md)
