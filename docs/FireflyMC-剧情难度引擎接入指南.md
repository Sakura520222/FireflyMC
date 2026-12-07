# FireflyMC 剧情难度引擎接入指南（Phase 2 / Phase 3）

本文面向第二阶段（序章五场重制）与第三阶段（第一章实现），说明第 1 阶段落地的剧情难度引擎数据格式、可用条件与动作、服务端事件与难度读取接口、调档运行机制，以及开发/测试中的常见陷阱。

> 所有字段名、类名与方法签名均以当前仓库代码实现为准；不得改动 `docs/report.md` 或绕过已有网络/命令契约。

---

## 一、数据格式怎么写

剧情数据包位于 `src/main/resources/data/fireflymc/story/`：
- 章节：`chapters/<chapter_id>.json`
- 任务：`quests/<chapter_id>/<quest_id>.json`（完整 ID 形如 `fireflymc:<chapter_id>/<quest_id>`）

### 1. 章节定义（`chapters/*.json`）

```json
{
  "title": { "translate": "story.fireflymc.prologue.title" },
  "subtitle": { "translate": "story.fireflymc.prologue.subtitle" },
  "index": 0
}
```

### 2. 任务定义（`quests/**/*.json`）

旧格式（仅 `requirements`）完全兼容，旧任务不改即可正常运行。需要按游戏难度自适应的任务，可同时使用共享 `requirements` 与按难度分派的 `difficulty_requirements`、`difficulty_hints` 及条件 `label`：

```json
{
  "chapter": "fireflymc:prologue",
  "title": { "translate": "story.fireflymc.prologue.sample" },
  "subtitle": { "text": "" },
  "description": [
    { "translate": "story.fireflymc.prologue.sample.desc" }
  ],
  "icon": "minecraft:echo_shard",
  "initial": false,
  "requirements": [
    {
      "id": "shared_shard",
      "state_version": 1,
      "label": { "translate": "story.fireflymc.prologue.sample.req.shard" },
      "type": "fireflymc:pickup",
      "item": "minecraft:echo_shard",
      "count": 1
    }
  ],
  "difficulty_hints": {
    "peaceful": { "translate": "story.fireflymc.prologue.sample.hint.peaceful" },
    "easy": { "translate": "story.fireflymc.prologue.sample.hint.easy" },
    "normal": { "translate": "story.fireflymc.prologue.sample.hint.normal" },
    "hard": { "translate": "story.fireflymc.prologue.sample.hint.hard" },
    "hardcore": { "translate": "story.fireflymc.prologue.sample.hint.hardcore" },
    "no_mob_spawning": { "translate": "story.fireflymc.prologue.sample.hint.no_spawning" }
  },
  "difficulty_requirements": {
    "peaceful": [
      {
        "id": "inspect_nodes",
        "state_version": 1,
        "label": { "text": "检修信号节点" },
        "type": "fireflymc:custom_event",
        "event": "fireflymc:prologue/inspect_node",
        "count": 2
      }
    ],
    "easy": [
      {
        "id": "defeat_wave",
        "state_version": 1,
        "label": { "text": "击败敌人" },
        "type": "fireflymc:kill",
        "entity": "minecraft:zombie",
        "count": 3
      }
    ],
    "normal": [
      {
        "id": "defeat_wave",
        "state_version": 1,
        "label": { "text": "击败敌人" },
        "type": "fireflymc:kill",
        "entity": "minecraft:zombie",
        "count": 6
      }
    ],
    "hard": [
      {
        "id": "defeat_wave",
        "state_version": 1,
        "label": { "text": "击败敌人" },
        "type": "fireflymc:kill",
        "entity": "minecraft:zombie",
        "count": 10
      },
      {
        "id": "breaker_check",
        "state_version": 1,
        "label": { "text": "重置过载断路器" },
        "type": "fireflymc:custom_event",
        "event": "fireflymc:prologue/breaker",
        "count": 1
      }
    ],
    "no_mob_spawning": [
      {
        "id": "inspect_nodes",
        "state_version": 1,
        "label": { "text": "关闭自然刷怪：完成设备检修" },
        "type": "fireflymc:custom_event",
        "event": "fireflymc:prologue/inspect_node",
        "count": 3
      }
    ]
  },
  "on_complete": [
    { "type": "fireflymc:unlock_quest", "quest": "fireflymc:prologue/next_node" }
  ]
}
```

### 3. `difficulty_requirements` 解析与校验规则（`StoryCodecs` / `DifficultyRequirements`）

- **必填档位**：只要写出了 `"difficulty_requirements"`，就必须同时提供 `"peaceful"`、`"easy"`、`"normal"`、`"hard"` 四个键（可为空数组 `[]`，但不能缺省）。
- **极限模式（`hardcore`）**：可选。未显式提供时默认继承 `"hard"`；需要强化机制时直接写出 `"hardcore": [...]` 即可覆盖。
- **关闭自然刷怪兜底（`no_mob_spawning`）**：可选。当世界游戏难度不为和平（即 `easy`/`normal`/`hard`/`hardcore`）且 `!(server.isSpawningMonsters() && gamerule doMobSpawning)` 时激活（见 `StoryDifficultyContext.isCombatAllowed()`）。支持两种写法：
  1. **共享数组**：`"no_mob_spawning": [ ... ]`，所有非和平难度关闭刷怪时共用该数组。
  2. **分难度对象**：`"no_mob_spawning": { "easy": [...], "normal": [...], "hard": [...], "hardcore": [...] }`；其中 `easy`/`normal`/`hard` 必填，`hardcore` 可选并默认继承对象内的 `hard`。
- **`effectiveRequirements` 生效顺序**：`共享 requirements` 在前 + `当前命中难度分支` 在后。提示语 `difficulty_hints` 同理：关闭刷怪且存在 `no_mob_spawning` 提示时优先使用它，否则按档位取（`hardcore` 若未单独配置则回落 `hard`）。
- **条件 `id` 复用与分开**：
  - **同一动作只改阈值**（如简单击杀 3、普通击杀 6、困难击杀 10）：在不同难度分支下**使用相同的 `id`（且 `state_version` 与持久化类型一致）**，引擎会复用同一条 `RequirementProgressKey(questId, id, stateVersion)` 计数，调档升档不归零、降档达标即过。
  - **不同路线**（如击杀 vs 非战斗检修、不同难度各自计数互不抵扣）：使用**不同的 `id`**，存档会将两者分开保存，切换难度时不丢失。
  - **校验禁令**：`difficulty_requirements` 中的 `id` 不得与同任务共享 `requirements` 中的 `id` 重复；跨分支复用同一 `id` 时，`state_version` 与 `ConditionPersistence`（`COUNTER`/`STICKY`/`DYNAMIC`）必须完全一致，否则加载/重载时直接拒绝并保留上一快照。
- **可选 `label` 字段**：每条 requirement 可加 `"label"`（Minecraft Text Component JSON），用于玩家调档/激活提示时显示可读条件名；缺省时引擎自动用 `story.fireflymc.condition.*` 本地化模板回落。
- **老存档 / `state_version`**：旧进度以 `RequirementProgressKey(questId, requirementId, stateVersion)` 存储；若要沿用序章等线上存档的已有击杀/拾取计数，保持原有 `questId`、`requirement.id` 和 `state_version` 不变即可；若某次内容重构需让旧进度作废重算，递增该条件的 `state_version`。

---

## 二、可用条件类型与动作

### 1. 内置条件类型（`ConditionTypes`）

| `type` | 必填/互斥字段 | 持久性 (`persistence`) | 说明 |
| --- | --- | --- | --- |
| `fireflymc:pickup` | `item` (ResourceLocation), `count` (>0) | `COUNTER` | 实际拾取入包数量累计（见 `ItemEntityPickupEvent.Post`） |
| `fireflymc:kill` | `entity` **或** `entity_tag`（二选一）, `count` (>0) | `COUNTER` | 服务端玩家亲自击杀目标累计 |
| `fireflymc:custom_event` | `event` (ResourceLocation), `count` (>0) | `COUNTER` | 服务端调用 `StoryTriggers.fireCustomEvent` 触发累计 |
| `fireflymc:enter_dimension` | `dimension` (ResourceLocation) | `STICKY` | 进入过指定维度即永久满足 |
| `fireflymc:enter_biome` | `biome` **或** `biome_tag`（二选一） | `STICKY` | 在线处于匹配生物群系（每 tick 持续监听或触发检查） |
| `fireflymc:enter_structure` | `structure` **或** `structure_tag`（二选一） | `STICKY` | 在线处于匹配结构碰撞箱内 |
| `fireflymc:advancement` | `advancement` (ResourceLocation，兼容旧字段 `id`) | `STICKY` | 达成原版或模组进度 |
| `fireflymc:location` | `dimension`, `x`, `y`, `z`, `radius` (>=0) | `STICKY` | 位于目标维度指定坐标半径内（达到即记住） |
| `fireflymc:inventory` | `item` (ResourceLocation), `count` (>0) | `DYNAMIC` | 实时检查背包持有数量（持续监听；完成判定时刻须满足） |
| `fireflymc:flag` | `flag` (合法状态名), `value` (boolean), `scope` (`"player"` \| `"world"`) | `DYNAMIC` | 实时检查玩家或世界布尔标志 |

> 注意：`state_version` 在 `StoryCodecs` 中默认为 `1`（正整数），`COUNTER`/`STICKY` 会以 `(questId, id, stateVersion)` 写入 `StoryProgress`。此外同一任务内不允许把同一个状态名同时用于 `flag` 和 `set_var`。

### 2. 内置动作类型（`ActionTypes`，用于 `on_complete`）

| `type` | 字段 | 说明 |
| --- | --- | --- |
| `fireflymc:set_flag` | `flag`, `value` (boolean), `scope` (`"player"` \| `"world"`) | 设置玩家或世界布尔标记；注意不要与同任务变量名冲突 |
| `fireflymc:set_var` | `var`, `op` (`"set"` \| `"add"`), `amount` (int), 可选 `min`, `max` | 修改玩家整数变量（触发玩家变量变更索引） |
| `fireflymc:unlock_quest` | `quest` (ResourceLocation) | 激活后续节点（必须在图中有定义且不得成环） |
| `fireflymc:give_item` | `item` (ResourceLocation), `count` (>0) | 发放物品给玩家，背包满时掉落在脚下 |
| `fireflymc:play_sound` | `sound` (ResourceLocation), `volume` (float), `pitch` (float) | 播放玩家提示音效 |
| `fireflymc:show_title` | `title` (Component), 可选 `subtitle`, `fade_in`, `stay`, `fade_out` (int) | 向玩家发送大标题/副标题 |
| `fireflymc:send_message` | `text` (Component) | 向玩家聊天栏发送系统消息 |
| `fireflymc:execute_command` | `command` (非空字符串) | 以权限等级 2、玩家视角执行静态指令（`on_complete` 仅写静态指令，不拼接用户输入） |
| `fireflymc:teleport` | `dimension` (ResourceLocation), `x`, `y`, `z` (double) | 传送玩家到目标维度坐标 |

---

## 三、服务端怎么提交自定义事件与读取当前难度

后两阶段新增剧情交互、场地机关、Boss/波次机制或特殊线索时，应全部通过服务端（server thread）标准入口对接：

### 1. 提交自定义剧情事件：`StoryTriggers.fireCustomEvent`

```java
ResourceLocation EVENT_VALVE = ResourceLocation.parse("fireflymc:prologue/turn_valve");
// 只能在服务端触发；若来自网络包/实体/方块右键交互，务必先校验 player 为当前 ServerPlayer 且处于服务端线程
StoryTriggers.fireCustomEvent(player.server, player, EVENT_VALVE, 1);
```

- 引擎内置 `InterestIndex` 会遍历 `difficulty_requirements` 里所有分支索引出的 `fireflymc:custom_event`，但在 `QuestEvaluator.onEvent` 中**只会对当前服务器难度下实际激活的分支条件推进计数**；非激活分支收到的同类事件会被直接忽略。
- 对应管理调试命令：`/fireflymc story trigger <player> <event_id>`（注意调试命令只对在线玩家有效且受会话门禁控制）。

### 2. 读取当前难度与生效条件

```java
// 1) 获取当前权威难度上下文（包含 Difficulty、hardcore 标记、mobSpawningEnabled）
StoryDifficultyContext difficulty = StoryTriggers.currentDifficulty(server);
StoryDifficultyTier tier = difficulty.tier(); // PEACEFUL / EASY / NORMAL / HARD / HARDCORE
boolean combatAllowed = difficulty.isCombatAllowed();

// 2) 获取某任务在当前世界下真正激活的要求列表（requirements + 当前难度分支）
List<RequirementDefinition> activeReqs = StoryTriggers.effectiveRequirements(questDef, server);

// 3) 主动向单个玩家发送一次当前难度与进行中任务进度总结
StoryTriggers.notifyActiveProgress(player);
```

### 3. 监听剧情难度变更事件（供实体/场地/遭遇机制同步调整参数）

当服务器游戏难度、极限标记或 `doMobSpawning` 在线发生变化时，引擎会在**确保 `WorldData` 已更新为新值后**，在 `NeoForge.EVENT_BUS` 发布 `StoryDifficultyChangeEvent`（服务端线程）：

```java
NeoForge.EVENT_BUS.addListener((StoryDifficultyChangeEvent event) -> {
    MinecraftServer server = event.getServer();
    StoryDifficultyContext previous = event.getPrevious();
    StoryDifficultyContext current = event.getCurrent();
    // 依据 current.tier() / current.isCombatAllowed() 调整场地刷怪节奏、机关参数等
});
```

### 4. 遭遇 / 多阶段挑战检查点：`StoryEncounterCheckpoint`

若阶段 2/3 需要保存遭遇战中段状态（阶段名、当前/最大血量、附加 NBT 元数据如机关已完成数或弱点状态），可直接挂在玩家 `StoryProgress` 的 `encounters` 槽位：

```java
StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
CompoundTag meta = new CompoundTag();
meta.putBoolean("shield_broken", true);
progress.setEncounterCheckpoint(
    "prologue:ember_guardian",
    new StoryEncounterCheckpoint("phase_2", 140.0, 200.0, meta)
);
```

- 存档格式与 NBT 字段向后兼容：未设置或清空时不会写入额外 NBT 键；执行 `/fireflymc story reset player <player>` 时会直接清空所有检查点（单步生效，无需二次确认）。

---

## 四、调档时引擎怎么处理

1. **权威难度判定（`StoryDifficultyContext.fromServer`）**：
   - 取自 `server.getWorldData().getDifficulty()` 与 `isHardcore()`，并结合 `server.isSpawningMonsters() && gamerule doMobSpawning` 判断自然刷怪是否允许。全服共用同一档难度，各玩家 `StoryProgress` 完全独立。
2. **在线调档重算（`/difficulty` 或 `/gamerule doMobSpawning`）**：
   - `DifficultyChangeEvent` 到来时通过 `TickTask` 延后到 `LevelSettings`/`WorldData` 完成赋值后校验，并在 `StoryEngine.onServerTick` 每 tick 兜底比对当前上下文，因此改 `difficulty` 和改 `doMobSpawning` 都能捕获。
   - 变更发生后：发出 `StoryDifficultyChangeEvent` → 对所有已通过登录/密码/规则门禁的在线玩家执行 `reconcileTransaction` → 重建连续条件监听集 `ContinuousWatchSet` → 按当前生效条件立即求值。
   - **升档**：保留已有计数/标记，未达新阈值则维持 `ACTIVE` 继续补足。
   - **降档**：若已有进度已满足新分支的全部条件，节点立刻在当前事务中完成并解锁后续节点。
   - **不可逆与幂等**：已处于 `COMPLETED` 的节点绝不回退，其 `on_complete` 动作与奖励绝不重复触发。
3. **登录、重载与切维度**：
   - **玩家登录 / 通过门禁（`onJoinCompleted`）**：调用 `reconcile` 按当前服务器难度重评。若对比 `StoryProgress.lastDifficultyKey()` 发现玩家离线期间服务器调整过难度，在重算并处理完自动完成/解锁后，发送“离线期间难度变更”提示与最新激活要求；若从未完成过或与上次相同，仅在初次激活含难度分支的新任务时提示当期要求。
   - **数据包重载（`/reload`）**：`StoryReloadListener` 原子替换快照并标记全体重算；重算时跳过所有已不存在/已删除的任务 ID 但保留历史数据，重建连续监听集。
   - **切换维度（`PlayerChangedDimensionEvent`）**：分派维度进入事件后立刻触发一次 `reconcile(player)`，确保背包/位置/多条件组合在新维度及时结算。
4. **多人隔离与玩家提示（`StoryDifficultyMessenger`）**：
   - 所有提示按玩家个人 `StoryProgress`、所在世界状态及实时背包/位置逐一格式化发送聊天栏消息，玩家 A 完成或达标完全不影响玩家 B。
   - 管理员也可运行 `/fireflymc story status <player>` 查看当前服务器 `difficulty=...` 及各激活任务在当前分支下的 `reqId:current/target` 进度。

---

## 五、有哪些坑（必读排查清单）

1. **`initial: true` 任务必须没有条件**：`StoryValidator` 强制要求 `initial` 任务的 `requirements` 与 `difficulty_requirements` 均为空。因此每一章的真正首个挑战（即使是第一场战斗或探索），都应放一个空的引导起点（如 `prologue/first_light`、`diff_test/start`）在 `on_complete` 中解锁它，**不要直接把挑战条件写在 `initial` 任务里**。
2. **不要直接信任 `DifficultyChangeEvent` 回调时机读取世界难度**：NeoForge 的 `DifficultyChangeEvent` 触发于 `PrimaryLevelData` 赋值新值**之前**，且单机集成端还会从客户端线程触发。请始终监听引擎在真实更新后重发的 `StoryDifficultyChangeEvent`，或调用 `StoryTriggers.currentDifficulty(server)`；**不要**直接监听原始 NeoForge `DifficultyChangeEvent` 并当场调用 `server.getWorldData().getDifficulty()`。
3. **`GameTestServer` 默认 `doMobSpawning = false`**：编写或运行涉及战斗分支的 GameTest 时，若不显式在测试前开启 `server.getGameRules().getRule(GameRules.RULE_DOMOBSPAWNING).set(true, server)`（并在 `finally` 还原），所有具备 `no_mob_spawning` 替代分支的任务都会默认落入非刷怪路径。
4. **跨分支 `id`、`state_version` 与 `persistence` 必须自洽**：
   - 同一任务内，`difficulty_requirements` 的 `id` 不能与该任务共享 `requirements` 的 `id` 重名。
   - 如果多个难度分支共用同一个 `id`（目的是升/降档沿用进度），它们的 `state_version` 与持久化类别（例如不能一个写 `fireflymc:kill` 这种 `COUNTER`，另一个分支用同一个 `id` 写成 `fireflymc:inventory` 这种 `DYNAMIC`）必须一致；不同做法必须换用不同 `id`。
   - 此外单任务内所有条件与 `on_complete` 的状态名中，同一个名称不能混用作 `flag` 和 `var`。
5. **非刷怪路径必须真能走通**：`Peaceful` 与 `no_mob_spawning` 下，原版敌对生物不会自然刷新。所有主线必经战斗节点在这两条分支都应使用非刷怪条件（`custom_event`、`pickup`、`inventory`、`location` 等），不要在里面残留必须靠敌对生物掉落或击杀才能满足的条件。
6. **避免在生产或测试里直接修改协议常量与命令树**：`StoryProgressSnapshotPayload` 线缆格式与 `ModNetwork.NETWORK_VERSION = "1.5.0"`、`/fireflymc story` 既有 8 个子命令结构均有专门单测锁定；拓展章节请只改数据 JSON 与服务端 `StoryTriggers` / 检查点接入，不要破坏线缆兼容。
7. **`StorySessionGate` 会拦截未完成密码验证/规则确认的专服会话**：玩家连入专服但在输入密码和同意规则前，`StoryGameEvents` 与 `StoryEngine` 会保持只清理不推进、不发奖励、不重算；因此不要在自定义交互入口绕过 `StoryTriggers.fireCustomEvent` 直接写入 `StoryProgress`（除非刻意要绕过门禁，但一般严禁）。
8. **本地化键不要遗漏**：序章等内置章节若新加翻译键（`story.*`），必须同步补齐 `zh_cn.json` 与 `en_us.json`（`StoryPrologueTest` 会校验全部翻译键存在于双语文件）。
