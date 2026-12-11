# FireflyMC 发布分支迁移

本文保留发布分支首次迁移时的操作记录。当前发布流程集中在默认分支 `main`，见 [统一发布指南](https://github.com/Sakura520222/FireflyMC/blob/main/docs/unified-release.md)。

五条线各自在独立工作树构建与验证。`1.21.1-neoforge` 从本地 `3.1.0` 的 `ab31c9d` 起步。版本和平台依赖以各线 Gradle 配置为准，构建任务会另行检查编译器和成品 JAR。

| 正式分支 | Java | 平台 | Release tag | 发布资产 | GitHub Latest |
| --- | --- | --- | --- | --- | --- |
| `1.21.1-neoforge` | 21 | Minecraft 1.21.1 / NeoForge | `v{版本}` | `fireflymc-1.21.1-neoforge-{版本}.jar` | 新建稳定版时设为 Latest。SemVer 预发布版本使用 `--prerelease --latest=false` |
| `26.3-fabric` | 25 | Minecraft 26.3 / Fabric | `26.3-fabric-v{版本}` | `fireflymc-26.3-fabric-{版本}.jar` | `--prerelease --latest=false` |
| `26.4-fabric` | 25 | Minecraft 26.4 / Fabric | `26.4-fabric-v{版本}` | `fireflymc-26.4-fabric-{版本}.jar` | `--prerelease --latest=false` |
| `26.3-paper` | 25 | Minecraft 26.3 / Paper Stable API | `26.3-paper-v{版本}` | `fireflymc-26.3-paper-{版本}.jar` | `--prerelease --latest=false` |
| `26.4-paper` | 25 | Minecraft 26.4 / Paper Alpha API | `26.4-paper-v{版本}` | `fireflymc-26.4-paper-{版本}.jar` | `--prerelease --latest=false` |

官网 `/api/version` 优先提供已启用的本站上传，模组的 GitHub 回退调用 `/releases/latest`，从 tag 推导整合包版本并挑选 JAR。Android 下载页也消费 `/api/version`。NeoForge 客户端直接调用 GitHub Latest，使用数字版本比较稳定更新，预发布客户端也能识别同版本号的稳定版。NeoForge 的稳定版和预发布版都用 `v` 前缀，筛选稳定版时需用 Latest 或检查发布状态。历史稳定版的 tag 和附件 URL 继续使用原名。

## 旧引用的用途

表中的哈希是迁移前本地所见的快照。`origin/*` 和 `origin/HEAD` 为当时的本地远程跟踪引用。

| 引用 | 快照 | 用途 |
| --- | --- | --- |
| `3.1.0` | `ab31c9d` | 原开发 checkout、发布迁移基线，保留 `docs/report.md` 未跟踪文件 |
| `origin/3.1.0`、`fix/security-high` | `52733da` | 远端开发线和安全修复分支快照，比迁移基线少 1 个提交 |
| `main` | `3d995c8` | 本地旧主线，比迁移基线少 4 个提交 |
| `origin/main`、`origin/HEAD`、`Sakura520222/security-high` | `6863f06` | 旧远端主线和同头指针，比迁移基线少 58 个提交 |
| `rescue-code` | `267d5e6` | 救援历史，相对迁移基线有 4 个独有提交，基线有 60 个独有提交，保留以便分别检视 |
| `feat/story-prologue-ch1` | `6ef7db6` | 剧情 GameTest 工作线 |
| `v*` | 各自原指向 | NeoForge 已发布历史和既有下载地址 |
| `Sakura520222/fireflymc-*` | 各 Orca 工作树的提交 | 工作树对照引用，正式分支从相应验证通过的提交创建 |

## 本地切换和恢复

1. 在原 checkout 用 `git status --short` 和 `git worktree list` 确认现有工作目录。可用 `git log --oneline 3.1.0..1.21.1-neoforge` 查看迁移提交。
2. 用 `git worktree add ../FireflyMC-neoforge 1.21.1-neoforge` 把正式线签出到单独目录。原 `3.1.0` 工作目录仍可直接使用。Fabric 和 Paper 可按同样方式使用各自分支或进入已存在的 Orca 工作树。
3. 回到原工作时，直接打开原 checkout。完成验证且独立 checkout 处于干净状态后，可以用 `git worktree remove ../FireflyMC-neoforge` 移除这次新建的 checkout，正式分支和旧引用仍可检出。

切换默认分支前，确认已验证的 `1.21.1-neoforge` 包含新版工作流，核对现有规则和必需检查在新默认分支上的适用情况。旧 `main` 的工作流会在 PR 合并或手动触发后检出 `main`，创建 Release 时显式设为 Latest。迁移期保留旧分支并暂停向其合并 PR，也暂停运行它的发布工作流。默认分支设置与现有 Release 分开核验。

先在五条线上演练构建与资产校验，确认发布作业跳过，再安排 NeoForge Beta 发布。Beta 从 `1.21.1-neoforge` 上已验证的提交构建。发布完成后，对照发布前记录，核验 Beta tag、附件名、附件 SHA-256 和预发布状态，并核对 GitHub Latest、官网 `/api/version` 与稳定资产地址。Beta 通过独立 Release 提供下载。现有专服按完整版本字符串握手，Beta 客户端连接 Beta 专服。
