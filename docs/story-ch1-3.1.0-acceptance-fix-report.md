# FireflyMC 3.1.0 实机验收问题排查与修复报告

> **状态**：已完成排查、修复与全部自动化验证；实机多客户端渲染与联机验收项标注「待 owner 实机执行」  
> **工作分支**：`feat/story-prologue-ch1`（仅本地小步提交，未推送、未修改 `mod_version=3.1.0`、未改动/未提交 `docs/report.md`）

---

## 1. 修复前根因判断总览（先定因、再动手）

1. **专服崩溃（致命，FireflyMC 自身缺陷）**：`Chapter1Blocks.populateNoticeBoard:205` 在服务端对 Supplementaries 的 `NoticeBoardBlockTile` 调用 `be.getClass().getMethod("setWaxed", boolean.class)`。由于 `NoticeBoardBlockTile` 声明了客户端专属返回类型的公开方法 `public net.minecraft.client.resources.model.Material getCachedPattern()`，`Class.getMethod(...)` 会急切解析该类全部 public 方法签名，在无客户端类的真实 Dedicated Server 上立即抛出 `java.lang.NoClassDefFoundError: net/minecraft/client/resources/model/Material`，击穿主 tick 线程导致专服崩溃。
2. **yuan_he 客户端 YSM Molang 报错（非致命、与专服崩溃无因果、全部源自 YSM 2.6.5 内置模型）**：任务书列出的全部 Molang 解析失败（`LeftM1~5`、extra `RPAREN`、`in_shield_block_cooldown`、`o`、`[;`/`];`）均 **100% 源自 `ysm-2.6.5-neoforge+mc1.21.1-release.jar` 自带的 `assets/yes_steve_model/builtin/wine_fox/*` 内置模型**，且日志级别为 `[DEBUG]`（仅写 `debug.log`，未写 `latest.log`）。FireflyMC 内嵌的 `流萤-春日手信v1.0.ysm` 经静态全量扫描（381 条 Molang 表达式）存在 **0 处解析错误**。
3. **交叉归因**：`yuan_he` 进入服务器后触发专服崩溃仅为**触发时机巧合**（任一完成序章、通过 `StorySessionGate` 且 `chapter1:find_station == ACTIVE` 的玩家都会在首次构建低地中继站时于 `onServerTick:283` 触发同一服务端缺陷），与 `yuan_he` 客户端的 YSM Molang 调试日志不存在因果关系。
4. **模型嵌入与自动释放审计**：内嵌 `.ysm` 文件本身与源文件 SHA-256 完全一致，但原有 `Chapter1YsmModelExtractor` 缺少**内置资源版本/完整性清单校验**与**防旧覆盖新/自定义保护**，本次已补齐。

---

## 2. yuan_he 客户端异常的实际根因与证据边界

### 2.1 证据边界（如实说明）

- **工作区与本机缺失的文件**：`run/logs/`、`run-client/logs/`、`build/` 以及本机整合包目录 `D:\Game\MC\.minecraft\versions\FireflyMC\logs\` 中**没有 `yuan_he` 机器上的客户端日志**，也**没有远端专服的 `latest.log` / `crash-reports/`**。
- **本机可用的一手实机证据**：本机整合包目录存在同日实机验收会话（2026-12-07 16:36–17:27，账号 `CherrySakura321`）的 `D:\Game\MC\.minecraft\versions\FireflyMC\logs\latest.log`（8.1 MB）与 `debug.log`（19.5 MB）。
  - `latest.log` 中可见 `yuan_he` 于 16:48、16:55、17:03、17:11 多次登录游戏并聊天询问流萤 YSM 模型，但 `latest.log` 中 **0 条** `yes_steve_model` Molang 报错（仅有 5 条 `touhou_little_maid` 启动期 `eyelib.add_glow()` 报错）。
  - `debug.log` 中在客户端 16:39:20 接入专服同步 YSM 配置后（16:39:25–16:39:30），后台模型编译线程 `Thread-55..69` 完整复现了任务书点名的**全部 6 类 YSM Molang `[DEBUG]` 解析失败记录**（共 735 条）。

### 2.2 客户端异常的真实根因

- 每当任意客户端接入安装了 YSM 2.6.5 的多人服务器，YSM 都会在后台工作线程异步解析并编译服务端模型清单——该清单**必然包含 YSM 2.6.5 自带的 22 套 `builtin/wine_fox/*` 内置模型**。
- 这批内置模型中存在若干由原模型作者留下的 Molang 语法笔误、非规范注释字符串及旧属性名，YSM 2.6.5 的 Molang 解析器将其记录在 `debug.log`（`[DEBUG] [yes_steve_model/]`）并跳过失败表达式，**不会导致客户端崩溃，也与 FireflyMC 内嵌模型无关**。
- **已验证的 `流萤-春日手信v1.0.ysm` 静态审计**：
  - 源包：`C:\Users\Firefly\Documents\Projects\FireflyModel\流萤-春日手信v1.0.ysm`（410,089 字节）
  - 仓库内嵌：`src/main/resources/assets/fireflymc/ysm/流萤-春日手信v1.0.ysm`（410,089 字节）
  - 实机释放：`D:\Game\MC\.minecraft\versions\FireflyMC\config\yes_steve_model\custom\流萤-春日手信v1.0.ysm`（410,089 字节）
  - 三方 SHA-256 完全一致：`D3A3B02AF38B2484F9EBB55EDD01F38E97835A44B3865F69940D78F60D2CBE1A`，头字节 `\xEF\xBB\xBFYSGP`，内嵌 `<hash> 43554e65d408b272121377ef4ce01968`。
  - 对应解包资产（`converted/流萤-春日手信v1.0/`）：`ysm.json` 的 `animation_controllers` 为空数组 `[]`，无 `.molang` 控制器脚本；`arm.animation.json`（246 条表达式）、`main.animation.json`（135 条表达式）、`extra.animation.json`（0 条表达式）全部使用 YSM 2.6.5 原生支持的 `ysm.head_pitch`、`ysm.head_yaw`、`ysm.elytra_rot_z`、`ysm.bone_rot`、`ysm.second_order` 及标准 `math.*` / `q.*` / `v.*`，**0 处括号失配、0 处引号失配、0 处非法属性名**。

---

## 3. YSM Molang 错误逐条映射表（全部来自 YSM 2.6.5 内置 JAR）

以下全部条目已在 `D:\Game\MC\.minecraft\versions\FireflyMC\mods\【是，史蒂夫模型】ysm-2.6.5-neoforge+mc1.21.1-release.jar` 内部资源与 `config/yes_steve_model/builtin/` 逐一比对确认：

| # | 报错信息（`debug.log` 级别均为 `DEBUG`） | 涉及表达式 / 原文 | 精确来源模型文件与动画/控制器 | 性质判定 |
| --- | --- | --- | --- | --- |
| 1 | `Expected a semicolon, but was IDENTIFIER(leftm1)` ~ `IDENTIFIER(leftm5)`（col 24，共 10 项 `.x`/`.z`） | `'注释：ysm.bone_rot('LeftM1').x决定了LeftM1 x轴的增量，如果要修改则下面两个参数要一致';`（`LeftM1`~`LeftM5` 的 `.x` 和 `.z`） | `assets/yes_steve_model/builtin/wine_fox/10_zhiban/animations/main.animation.json` → `animations.parallel0.timeline["0.0"]` 索引 `234, 245, 256, 267, 278, 300, 311, 322, 333, 344` | **模型脚本语法错误**：作者在单引号伪注释字符串中嵌套了未转义单引号 `'LeftM1'`，词法器在 `'注释：ysm.bone_rot('` 提前闭合字符串后直接遇到裸标识符 `LeftM1` |
| 2 | `Expected an expression.`（col 1） | `[;`、`];`、`['头发长链增量模块';` | `assets/yes_steve_model/builtin/wine_fox/10_zhiban/animations/main.animation.json` → `animations.parallel0.timeline["0.0"]` 索引 `2, 59, 60, 106, 107, 142, 188, 189, 353` | **模型脚本语法错误**：作者在 Molang timeline 数组元素里写了非法的 `[;` / `];` 分组符号与缺少右引号的 `['头发长链增量模块';` |
| 3 | `Expected a semicolon, but was RPAREN`（col 30） | `(-7.5+(1-0.7)*ysm.head_pitch))+(ctrl.elytra_fly==true?-30:0)` | YSM 内置 12 套 `wine_fox` 模型（`01_taisho_maid`、`02_new_year`、`04_kongfu`、`06_hanfu`、`07_jk`、`11_salesperson`、`12_little`、`13_matured`、`14_momo`、`19_nine_tailed`、`21_saint`、`22_elf`）各自的 `animations/tac.animation.json` → `tac:hold:pistol` / `tac:aim:pistol` / `tac:hold:fire:pistol` / `tac:aim:fire:pistol` → `bones.Head.rotation["0.0"].post[0]`（单次加载 48 处） | **模型脚本语法错误**：`ysm.head_pitch` 后多写了一个右括号 `)`（2 个 `(` 对应 3 个 `)`）；`ysm.head_pitch` 与 `ctrl.elytra_fly` 本身均为 YSM 2.6.5 合法属性 |
| 4 | `Expected a semicolon, but was RPAREN`（col 28） | `math.sin(q.head_y_rotation))*(query.position(0) - ysm.second_order('DroneX', query.position(0), 1,  1.1, 1)) * -10` | `assets/yes_steve_model/builtin/wine_fox/21_saint/animations/main.animation.json` → `animations.parallel0.bones.ysmGlowHalo.position[0]` | **模型脚本语法错误**：`math.sin(q.head_y_rotation)` 后多写了一个右括号 `)`；`ysm.second_order()` 本身为 YSM 2.6.5 原生支持函数（已于 YSM 字节码 `Oo000O00O0OOoO00OOOO000O.class` 确认） |
| 5 | `Failed to get property: in_shield_block_cooldown`（line 53, col 34） | `ysm.in_shield_block_cooldown ? { ... }`（`//印度格挡(连续防御)控制器by羊毛`） | `assets/yes_steve_model/builtin/wine_fox/18_wedding/functions/印度格挡（格挡连招控制器）@player_ctrl_use.molang` | **属性名不匹配 / YSM 版本 API 差异**：反编译 YSM 2.6.5 字节码 `com.elfmcys.yesstevemodel.O0OOO0O0O0o0O00O0OOoOooO` 确认，YSM 2.6.5 在 `LivingShieldBlockEvent` 写入持久化键 `ysm$shield_block_cooldown`，Molang 上下文未提供 `in_shield_block_cooldown` 属性 |
| 6 | `Failed to get property: o`（line 0, col 1） | `O` | `wine_fox/19_nine_tailed/animations/iss.animation.json`、`21_saint/animations/iss.animation.json`、`22_elf/animations/iss.animation.json`（均在 `iss:cast_t_pose` → `bones.ysmGlowmofazhenL.scale`）以及 `22_elf/animations/arm.animation.json`（`use_mainhand:shield` → `bones.RightHandLocator.scale`） | **模型脚本笔误**：将数字 `0` 误输入为大写字母 `O`，Molang 解析器小写化后查找属性 `o` 失败 |

> 遵循约束「保留 YSM 第三方依赖的原有实现，不随意修改第三方代码」，本次**未修改** YSM 2.6.5 JAR 及任何第三方内置模型。

---

## 4. 模型嵌入与自动释放审计结论

- **嵌入状态**：`流萤-春日手信v1.0.ysm` 已完整内嵌至 `src/main/resources/assets/fireflymc/ysm/流萤-春日手信v1.0.ysm`，构建产物 `build/libs/fireflymc-3.1.0.jar` 已验证包含该文件、新增 `manifest.json` 以及 LGPL 合规要求的 `NOTICE.md` 与 `licenses/`。
- **释放路径与多客户端行为**：
  - 服务端启动（`ServerStartedEvent`）释放至 `<configDir>/yes_steve_model/custom/流萤-春日手信v1.0.ysm`（YSM 2.2.1+ 免授权目录，服务端权威同步至所有客户端缓存 `config/yes_steve_model/cache/client/`，客户端不需要本地手动安装该 `.ysm`）。
  - 同一份文件以原子临时文件写 + `ATOMIC_MOVE` 落盘，无半写损坏风险。
- **审计发现并已修复的两项原实现缺陷**：
  1. **缺少内嵌资源版本标识与完整性校验**：原代码直接读取流并落盘，不校验内嵌包 SHA-256 / 字节数 / `YSGP` 魔数，也不记录版本修订号。
  2. **存在旧模型覆盖新模型/管理员自定义模型的风险**：原代码在 `existingHash != bundledHash` 时无条件覆盖目标 `.ysm`，若服主手动放入更新/修复版 `.ysm` 或回滚到旧版 FireflyMC JAR，旧模型会覆盖新模型。
- **修复后的机制**：
  - 新增 `src/main/resources/assets/fireflymc/ysm/manifest.json` 与 `Chapter1Ids` 常量（`version=1.0.0`、`revision=1`、`sha256=d3a3b02a...`、`byteLength=410089`、`YSGP` 魔数校验），并在写入后执行二次 SHA-256 落盘核验；
  - 将受管版本元数据写入独立路径 `config/fireflymc/chapter1_ysm_model.json`（**绝不写入** `config/yes_steve_model/custom/`，避免污染 YSM 模型扫描目录）；
  - 同哈希直接返回 `SKIPPED_UNCHANGED`（严格幂等，重复启动不写盘不重载）；
  - 哈希不同时，仅允许两种覆盖：① 磁盘文件已损坏/截断（非合法 `YSGP` 头或 0 字节）；② 磁盘文件哈希匹配元数据记录的旧版受管副本且 `recordedRevision < bundledRevision`（受管升级）。遇到更高修订号（降级保护）或服主手动放入的合法 `YSGP` 模型时返回 `SKIPPED_NEWER_OR_CUSTOM` 并保留现有文件。

---

## 5. 服务端崩溃的实际根因、调用链与物理端隔离修复

### 5.1 崩溃调用链与字节码实证

```text
Chapter1Runtime.onServerTick:283
  -> Chapter1Runtime.ensureStationForPlayer:112
    -> Chapter1SiteBuilder.ensureStationBound:65
      -> Chapter1SiteBuilder.buildStationDeckAndFixtures:147
        -> Chapter1Blocks.populateNoticeBoard:205
           be.getClass().getMethod("setWaxed", boolean.class)
           ==> java.lang.NoClassDefFoundError: net/minecraft/client/resources/model/Material
```

通过 `javap -p` 检查 `【锦致装饰】supplementaries-neoforge-1.21.1-3.8.3.jar` 中的 `net.mehvahdjukaar.supplementaries.common.block.tiles.NoticeBoardBlockTile`：
```java
private net.minecraft.client.resources.model.Material cachedPattern;
public net.minecraft.client.resources.model.Material getCachedPattern();
public boolean isWaxed();
public void setWaxed(boolean);
```
OpenJDK 的 `Class.getMethod(...)` 内部扫描并解析目标类全部 `public` 方法的参数与返回值类型；在真实 Dedicated Server 上 `net.minecraft.client.resources.model.Material` 不存在，因此哪怕只是查找 `setWaxed(boolean)` 也会立即因 `getCachedPattern()` 的返回类型触发 `NoClassDefFoundError`（属于 `LinkageError` → `Error`，不会被 `catch (ReflectiveOperationException | RuntimeException)` 捕获）。

### 5.2 同类隐患排查与彻底修复

对 `story/` 全量扫描后发现：
- `PrologueBlocks` / `PrologueSiteBuilder` 及序章其余服务端路径无任何反射或 `net.minecraft.client.*` 引用；
- `Chapter1Blocks.emitAnonymousSpeakerPulse`（对 `SpeakerBlockTile` 调用 `Class.getMethod`）与 `FireflyNpcService`（对 `EntityMaid` 调用 `Class.getMethod` / `Class.getField`）存在同款急切解析隐患。
- **修复方式（物理隔离，非 try-catch 掩盖）**：
  - 新增 `ServerSafeMemberAccess`，全面改用 `MethodHandles.publicLookup().findVirtual(...)` 与 `findGetter(...)`（配 `ClassValue` 缓存）按精确 `(name, MethodType)` 解析单一目标成员，**完全不会触碰或加载无关客户端方法/字段签名**；同时显式拒绝调用方传入任何 `net.minecraft.client.*` 类型签名，且**绝不吞掉 `Error` / `LinkageError`**。
  - 在 `Chapter1Blocks.populateNoticeBoard` 中同时完善了无 Supplementaries 时的原版 `LecternBlockEntity` 回退（`lectern.setBook(book)` + `LecternBlock.HAS_BOOK = true`），并在 `Chapter1SiteBuilder.repairMissingFixtures` 修复告示板后同步补回旧缓存书本，完整保留告示板与剧情功能。

---

## 6. 已修复的问题及修改文件清单

| 文件路径 | 变更说明 |
| --- | --- |
| `src/main/java/firefly520/fireflymc/story/chapter1/ServerSafeMemberAccess.java` | **新增**：基于 `MethodHandles.publicLookup()` 的专服安全成员调用工具（按精确描述符解析，避免急切加载无关客户端类型；拒绝客户端签名；不吞 `Error`） |
| `src/main/java/firefly520/fireflymc/story/chapter1/Chapter1Blocks.java` | 移除 `populateNoticeBoard` 与 `emitAnonymousSpeakerPulse` 中的 `Class.getMethod` 和宽泛异常忽略，改用 `ServerSafeMemberAccess`；补齐原版 `LecternBlockEntity` 写入 |
| `src/main/java/firefly520/fireflymc/story/chapter1/FireflyNpcService.java` | 将对 `EntityMaid` 的全部 10 处 `Class.getMethod` / `Class.getField` 切换为 `ServerSafeMemberAccess` |
| `src/main/java/firefly520/fireflymc/story/chapter1/Chapter1SiteBuilder.java` | 抽离告示板书本常量，并在 `repairMissingFixtures` 修复 `S2_CACHE_BOARD` 后重新填充书本 |
| `src/main/resources/assets/fireflymc/ysm/manifest.json` | **新增**：内嵌流萤 YSM 模型的版本、修订号、SHA-256、字节长度与 `YSGP` 头清单 |
| `src/main/java/firefly520/fireflymc/story/chapter1/Chapter1Ids.java` | 新增内嵌 YSM 模型清单路径、版本号、修订号、SHA-256 与字节长度常量 |
| `src/main/java/firefly520/fireflymc/story/chapter1/Chapter1YsmModelExtractor.java` | 增加内嵌资源完整性校验、落盘后 SHA-256 二次校验、独立目录元数据（`config/fireflymc/chapter1_ysm_model.json`）、降级保护与服主自定义合法 `YSGP` 保护（`SKIPPED_NEWER_OR_CUSTOM`） |
| `src/test/java/firefly520/fireflymc/story/chapter1/DedicatedServerIsolationTest.java` | **新增**：通过屏蔽 `net.minecraft.client.*` 的独立 ClassLoader 复现 `Class.getMethod` 抛 `NoClassDefFoundError: Material` 并验证 `ServerSafeMemberAccess` 正常执行；增加全量静态防回归扫描单测 |
| `src/test/java/firefly520/fireflymc/story/chapter1/Chapter1YsmModelExtractorTest.java` | **新增 4 个单测**（保留全部 7 个原有单测）：清单完整性校验、损坏内嵌资源拒写、降级防覆盖、服主自定义 `YSGP` 保护与受管升级/损坏修复 |
| `src/main/java/firefly520/fireflymc/story/StoryChapter1GameTests.java` | 增强 `fiveStageNormalPlaythrough...` 对真实 `NoticeBoardBlockTile` 书本与 `isWaxed()` 的断言；增强 `bundledYsmModelExtracts...` 对自定义 `YSGP` 保护的验证；新增 `noticeBoardPopulatesBookSafelyInDedicatedServerMode` GameTest（含 ASM 动态生成带 `Material` 签名的无客户端类探针验证） |

---

## 7. 完整自动化测试与静态扫描结果

### 7.1 修复前基线

- 命令：`.\gradlew.bat test --rerun-tasks`
- 结果：`BUILD SUCCESSFUL in 1m 9s` — **194 suites, 1,192 tests, 0 failures, 0 errors, 0 skipped**

### 7.2 修复后完整构建与全量单元测试

- 命令：`.\gradlew.bat build --rerun-tasks`
- 结果：`BUILD SUCCESSFUL in 1m 8s` — **195 suites, 1,199 tests, 0 failures, 0 errors, 0 skipped**
  - 新增通过：`DedicatedServerIsolationTest`（3/3）、`Chapter1YsmModelExtractorTest`（11/11，原 7 + 新增 4）
- 打包产物核验（`build/libs/fireflymc-3.1.0.jar`）：
  - `assets/fireflymc/ysm/流萤-春日手信v1.0.ysm`: `True`
  - `assets/fireflymc/ysm/manifest.json`: `True`
  - `NOTICE.md`: `True`
  - `licenses/`: `['licenses/', 'licenses/jlayer-LGPL-2.1.txt', 'licenses/jsoup-MIT.txt']`

### 7.3 GameTest 全量验证

1. **无整合包基线**（仅 `FireflyMC 3.1.0 + Minecraft 1.21.1 + NeoForge 21.1.264`，验证原版 `LecternBlockEntity` + `Villager` + `YSM_NOT_LOADED` + ASM 无客户端类隔离探针）：
   - 命令：`.\gradlew.bat runGameTestServer`（空 `mods/`）
   - 关键输出：
     ```text
     ========= 84 GAME TESTS COMPLETE IN 10.59 s ======================
     All 84 required tests passed :)
     BUILD SUCCESSFUL in 37s
     ```
2. **第一章核心整合包配置**（`FireflyMC + Touhou Little Maid 1.5.3 + Yes Steve Model 2.6.5 + Supplementaries 3.8.3 + Moonlight 3.1.2`）：
   - 命令：`.\gradlew.bat runGameTestServer -Pai4TestMods=chapter1`
   - 关键输出：
     ```text
     [Chapter1] Extracted Firefly YSM model v1.0.0 (rev 1) to ...\build\gameTestServer-chapter1\config\yes_steve_model\custom\流萤-春日手信v1.0.ysm ...
     [Chapter1] Existing file ... is corrupted or non-YSGP (9 bytes); repairing atomically
     [Chapter1] Preserving existing valid custom/newer YSM model ...
     Running test batch 'story-chapter1-ysm:0' (1 tests)...
     Running test batch 'story-chapter1-hard:0' (1 tests)...
     Running test batch 'story-chapter1-normal:0' (2 tests)...
     ========= 88 GAME TESTS COMPLETE IN 11.65 s ======================
     All 88 required tests passed :)
     BUILD SUCCESSFUL in 43s
     ```
   - 同步验证 `build/gameTestServer-chapter1/config/fireflymc/chapter1_ysm_model.json` 正确写入，`config/yes_steve_model/custom/` 目录中仅存在 410,089 字节的 `流萤-春日手信v1.0.ysm`（无残留 `.tmp`、无额外非模型文件）。
3. **扩展整合包组合**（含 `Explorify 1.6.5 + owo + TLM 1.5.3 + YSM 2.6.5 + Supplementaries 3.8.3 + Moonlight 3.1.2`）：
   - 关键输出：`All 88 required tests passed :)`（12.73 s）

### 7.4 全仓库静态物理端隔离扫描

- 扫描范围：`src/main/java/firefly520/fireflymc/` 下全部非 `client/`、非 `mixin/` 的 Java 源码。
- 扫描结果：
  - **0 处** `net.minecraft.client.*` 直接导入或类型引用；
  - 仅有的 `firefly520.fireflymc.client.*` 引用均位于已放行的客户端专属入口或 `Dist.CLIENT` 隔离分发点（`FireflyMCMod` 的 `FMLEnvironment.dist == Dist.CLIENT` 块、`ModNetwork` / `AiNetworking` / `Chapter1Networking` 的客户端包分发点）；
  - `story/` 服务端路径（非 GameTest）中**0 处** `Class.getMethod` / `Class.getField` 等急切反射调用（仅 `Chapter1Networking.java:60` 位于 `if (FMLEnvironment.dist != Dist.CLIENT) return;` 之后）。

---

## 8. 尚未解决的问题、待 owner 拍板事项、待实机验收清单与所需材料

### 8.1 尚未解决的问题与待 owner 拍板事项

1. **YSM 2.6.5 内置 `wine_fox` 模型的 `[DEBUG]` Molang 报错**：
   - 这些错误全部位于第三方 Mod `ysm-2.6.5-neoforge+mc1.21.1-release.jar` 的 `builtin/wine_fox/*` 内部（详见第 3 节），未动第三方 JAR/模型；
   - 它们仅出现在 `debug.log`（`DEBUG` 级别），不影响 `流萤-春日手信v1.0.ysm` 与正常游戏流程。
   - **请 owner 确认**：是否保持原样不修改 YSM 第三方内置模型，待 YSM 上游新版本修复即可？（如希望向 YSM 作者提交 issue，可直接附第 3 节逐条定位表。）
2. **远端专服真机启动与多客户端实机渲染**：本环境无法启动远端真实 Dedicated Server 集群或带 OpenGL GPU 的多客户端实机联机，需按下方清单由 owner 实机执行验收。

### 8.2 需要 owner 提供的材料（如后续需继续追查 `yuan_he` 侧其他异常）

若需进一步核对 `yuan_he` 机器是否存在本机未复现的额外问题，请提供以下文件并放置于工作区外的临时排查目录（例如 `run/diagnostics/`，不要提交入库）：
1. **`yuan_he` 客户端的 `logs/latest.log` 与 `logs/debug.log`**（位于 `yuan_he` 的整合包实例目录 `<gameDir>/logs/`）——用于核对其是否安装了额外自定义 YSM 模型或存在其他客户端报错。
2. **远端专服崩溃当次的 `logs/latest.log` 与 `crash-reports/crash-*-server.txt`**（位于专服目录）——用于交叉确认崩溃前后是否还有其他非 `NoticeBoardBlockTile` 异常。

### 8.3 实机验收测试步骤清单（**待 owner 实机执行**）

> **声明**：以下实机渲染、真实 Dedicated Server 联机与多客户端验证项**均尚未执行**，标注为「待 owner 实机执行」。

#### A. 真实 Dedicated Server 专服崩溃回归测试（待 owner 实机执行）
1. 将本次在 `feat/story-prologue-ch1` 构建的 `build/libs/fireflymc-3.1.0.jar` 部署到真实 NeoForge 21.1.264 Dedicated Server 的 `mods/`（同时保留 Supplementaries 3.8.3、Moonlight 3.1.2、Touhou Little Maid 1.5.3、YSM 2.6.5）。
2. 启动专服，检查专服 `logs/latest.log`：
   - 确认输出 `[Chapter1] Extracted Firefly YSM model v1.0.0 (rev 1, sha256=d3a3b02a...)` 或 `already up to date`；
   - 确认生成 `config/yes_steve_model/custom/流萤-春日手信v1.0.ysm`（410,089 字节）及 `config/fireflymc/chapter1_ysm_model.json`，且 `custom/` 目录无多余 `.tmp`/`.json` 文件。
3. 使用已完成序章（`chapter1:find_station == ACTIVE`）的账号登录专服并通过密码/规则确认：
   - 预期：专服**不崩溃**，日志无 `NoClassDefFoundError: net/minecraft/client/resources/model/Material`；
   - 玩家收到低地中继站坐标播报；前往站点检查 `supplementaries:notice_board` 告示板：应正常展示《RLY-04 Cache Log》成书，右键交互可推进第 2 场缓存核查。
4. 重启专服 1 次：
   - 预期：再次启动时跳过写盘与重载（幂等）；手动破坏告示板并等待 10 秒后，站点自动修复告示板并重新填充书本，专服不崩溃。

#### B. YSM 模型版本保护与多客户端渲染测试（待 owner 实机执行）
1. **单客户端首次连服渲染**：客户端 A 清空 `config/yes_steve_model/cache/` 后接入专服，前往低地中继站观察流萤 NPC：
   - 预期：流萤 NPC 正确渲染为「流萤-春日手信v1.0」模型（非史蒂夫/默认女仆）；
   - 手持蛋糕右键流萤：蛋糕不被消耗、不弹出女仆驯服/GUI，正常弹出第一章选项对话窗口，流萤播放挥手/点头等轮盘动作并在对话后回正待机。
2. **多客户端并发与升级重启**：同时登录客户端 A（已完成序章）与客户端 B（未完成序章）：
   - 预期：两名客户端均可看到同一驻点流萤模型与动作；客户端 B 无法提前操作中继站机关；两端 `latest.log` 无 `流萤-春日手信v1.0` 相关报错（`debug.log` 中 `wine_fox` 内置模型调试信息属 YSM 2.6.5 既有现象，不影响游戏）。
3. **防旧覆盖新验证**：在专服关闭状态下，将一份任意合法 `YSGP` 头自定义 `.ysm` 覆盖到 `config/yes_steve_model/custom/流萤-春日手信v1.0.ysm`，重启专服：
   - 预期：专服日志输出 `Preserving existing valid custom/newer YSM model`，**不覆盖**该文件；测试完毕后删掉自定义文件并重启专服即可恢复内置版本。

#### C. 序章与第一章完整实机流程抽检（待 owner 实机执行）
1. 在测试存档中以普通难度完成序章 5 场（含分水闸与钢铁守护者遭遇）→ 验证自动解锁第一章第 1 场并触发站点绑定（不崩溃）。
2. 完成第一章第 1~5 场（含假回环判定、主线隔离供电校准、匿名扬声器脉冲、正式回执核验与告别对话）→ 验证全流程可正常收尾，服务端与客户端均无异常堆栈。
