# FireflyMC 统一发布

`main` 保存发布流程、校验脚本和文档。各版本分支保存自己的源码，仍在 push 和 PR 时单独运行 Build。中央发布流程只监听合并到下表五条线的 PR，以及在 `main` 上手动触发的统一发布。合并文档或工作流到 `main` 时运行脚本测试。

| 源码分支 | Java | 附件名 |
| --- | ---: | --- |
| `1.21.1-neoforge` | 21 | `fireflymc-1.21.1-neoforge-{版本}.jar` |
| `26.3-fabric` | 25 | `fireflymc-26.3-fabric-{版本}.jar` |
| `26.4-fabric` | 25 | `fireflymc-26.4-fabric-{版本}.jar` |
| `26.3-paper` | 25 | `fireflymc-26.3-paper-{版本}.jar` |
| `26.4-paper`（Paper Alpha API） | 25 | `fireflymc-26.4-paper-{版本}.jar` |

## 演练和正式发布

五条线在 `gradle.properties` 中使用完全一致的 `mod_version`，版本大小写也须相同。合并触发用该 PR 的实际合并提交，其余四条线从同一次 Git 抓取固定提交。手动触发从这次抓取固定五条分支提交。版本不一致时，工作流会报告各分支的值，直到统一后才会构建。

```sh
gh workflow run release-on-pr-merge.yml --repo Sakura520222/FireflyMC --ref main -f publish=false
gh run list --repo Sakura520222/FireflyMC --workflow release-on-pr-merge.yml --event workflow_dispatch --branch main --limit 5
gh run watch <run-id> --repo Sakura520222/FireflyMC --exit-status
```

默认的 `publish=false` 只读演练会构建五条线，并在运行摘要列出五个提交、附件名、尺寸和 SHA-256。确认是预期的版本和来源后，可在 `main` 手动选 `publish=true`。正式运行会重新获取五条分支的提交，请按该次运行摘要核对。已合并的 PR 也能自动走正式流程。

正式发布只有一个 tag `v{版本}`，指向本次构建的 NeoForge 提交。预发布版本设为 prerelease 且不占用 GitHub Latest。稳定版本设为 Latest，Paper Alpha API 单独标在发布说明和资产表里。发布作业沿用仓库的 `MY_RELEASE_PAT`，如未配置则使用 `GITHUB_TOKEN`。针对非默认分支提交创建标签或 Release 时，GitHub 可能要求额外的 Workflows 写权限，需用具备该权限的发布令牌。构建与演练作业使用只读权限。

## 草稿恢复

发布作业按 NeoForge 优先的顺序向草稿上传，再从 GitHub 读取资产，核验全部五份的名称、状态、尺寸和 SHA-256。稳定版还须确认官网现有 GitHub 回退规则取到 NeoForge。通过后才创建或验证 tag 并公开草稿。

上传或校验失败时，在 Actions 选择重跑失败作业，复用同一次运行的五份产物。已匹配的草稿附件会保留，GitHub 中断上传留下的空占位会补传。公开的同一批成品只校验，不会覆盖。遇到历史同名 Release、已指向其他提交的 tag、不同的资产内容或额外附件时，工作流会退出，保留现有记录。需要重新构建时，使用新版本号。保留原版本恢复草稿时，先保留故障现场，核对该草稿记录的提交与摘要，并用原运行产物处理。

参考 [发版事件](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#running-your-pull_request_target-workflow-when-a-pull-request-merges)、[队列](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency#example-queueing-multiple-pending-runs) 和 [GitHub Release API](https://docs.github.com/en/rest/releases/releases)。
