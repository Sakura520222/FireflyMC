# FireflyMC 发布分支迁移

五条线各自在独立工作树构建与验证。`1.21.1-neoforge` 从本地 `3.1.0` 的 `ab31c9d` 起步。版本和平台依赖以各线 Gradle 配置为准，构建任务会另行检查编译器和成品 JAR。

| 正式分支 | Java | 平台 | Release tag | 发布资产 | GitHub Latest |
| --- | --- | --- | --- | --- | --- |
| `1.21.1-neoforge` | 21 | Minecraft 1.21.1 / NeoForge | `v{版本}` | `FireflyMC-{版本}.jar` | 新建稳定 Release 时设为 Latest |
| `26.3-fabric` | 25 | Minecraft 26.3 / Fabric | `26.3-fabric-v{版本}` | `FireflyMC-26.3-fabric-{版本}.jar` | 预览，`--latest=false` |
| `26.4-fabric` | 25 | Minecraft 26.4 / Fabric | `26.4-fabric-v{版本}` | `FireflyMC-26.4-fabric-{版本}.jar` | 预览，`--latest=false` |
| `26.3-paper` | 25 | Minecraft 26.3 / Paper Stable API | `26.3-paper-v{版本}` | `FireflyMC-26.3-paper-{版本}.jar` | 预览，`--latest=false` |
| `26.4-paper` | 25 | Minecraft 26.4 / Paper Alpha API | `26.4-paper-v{版本}` | `FireflyMC-26.4-paper-{版本}.jar` | 强制预览，`--latest=false` |

官网 `/api/version` 优先提供已启用的本站上传，模组的 GitHub 回退调用 `/releases/latest`，从 tag 推导整合包版本并挑选 JAR。Android 下载页也消费 `/api/version`。旧 NeoForge 客户端直接调用 GitHub Latest，将 `v` 前缀后的点分数字用于版本比较。以 `v` 起始筛选的消费者只会看到旧命名空间。`v3.0.2` 等已发布 tag 和资产 URL 继续使用原名。新线有稳定版需求时，需要先明确下载渠道和平台选择规则，再改变发布状态。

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

远端切换需单独批准。启用五线的发布前，确认默认分支已包含新版工作流并切换分支保护和必需检查。旧 `main` 本身携带旧的自动发布工作流，迁移期应暂停向它合并发布类 PR，避免并行更新 NeoForge Release。启用新线后，使用各线 Build 检查，核对默认下载仍指向 NeoForge；必要时可把默认分支及保护规则切回原设置，保留两套引用用于回查。回退已有公开发布需单独决定，避免改写已下载的 tag 或资产。

## 构建与发布

本地在对应 Java 环境运行以下命令。Windows PowerShell 可使用 `./gradlew.bat` 和 `python`。

```bash
./gradlew -I .github/release/gradle-metadata.init.gradle clean build fireflyReleaseMetadata --no-configuration-cache --no-daemon
python3 .github/release/targets.py 1.21.1-neoforge --stage build/firefly-release/staged
python3 -B -m unittest discover -s .github/release -p 'test_*.py'
```

Build 对 PR 检查目标分支，对 push 检查推送的正式分支。发布从已经合并进目标分支的 SHA 构建，手动触发使用选定正式分支的 SHA。发布作业接收同次构建校验过的单个 JAR。首次创建 Release 以该 SHA 为 tag 目标，版本不变时在原 tag 更新说明和同名 JAR。

参考 [GitHub Actions 事件](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#running-your-pull_request_target-workflow-when-a-pull-request-merges)、[发布队列](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency#example-queueing-multiple-pending-runs)、[`gh release create`](https://cli.github.com/manual/gh_release_create)、[`gh release edit`](https://cli.github.com/manual/gh_release_edit)、[Latest Release API](https://docs.github.com/en/rest/releases/releases#get-the-latest-release)。
