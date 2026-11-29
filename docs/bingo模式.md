# Bingo 竞速模式（v1.42.0）

> 一句话：**队伍、颜色、胜负全部交给 Bingo，relay 只负责"每队内部轮换接力"。**
> 结束条件从"击杀末影龙"改成"**某队率先完成 Bingo 卡**"。

这个功能原本由 `infinity-gameplay` 用反射去同步 relay 与 bingo（`BingoProbe` / `BingoTeamSync` 等），
既脆弱又难维护。v1.42.0 起**内置进 relay**，只使用 Bingo 的**官方 API**
（`yet-another-minecraft-bingo-api`），不再反射 Bingo 内部类。`infinity-gameplay` 里那部分同步逻辑可以移除。

---

## 一、依赖与兼容

| 项 | 说明 |
| --- | --- |
| 需要装的模组 | **Yet Another Minecraft BINGO**（`yet-another-minecraft-bingo` ≥ 2.15.1），它自带 API 子模组 `yet-another-minecraft-bingo-api` |
| 装在哪 | **服务端必须装**（队伍/成绩/胜负都在服务端判定）；客户端装 bingo 才有卡片界面，但 **relay 的 HUD 不依赖客户端装 bingo** |
| 没装 bingo 时 | 其它模式（普通 / 挑战赛 / 感染）完全不受影响；`/relay bingo` 会直接报"没有检测到 BINGO" |
| 编译期依赖 | 仓库 `libs/bingo-api-2.15.1.jar`（官方 API，仅 `compileOnly`）+ `libs/kotlin-stdlib-2.4.21.jar`（API 是 Kotlin 写的，仅 `compileOnly`）。**都不会打进 relay 的 jar** |

启动自检会给出一行：

```
[RelaySurvival] Bingo 自检：已对接（/relay bingo 可用，状态 PREGAME）
[RelaySurvival] Bingo 自检：未检测到 yet-another-minecraft-bingo（Bingo 模式不可用，其余模式不受影响）
```

---

## 二、队伍系统：只保留 Bingo 那一套

以前 relay 会自己建 4 支原版计分板队伍（`relay_red` / `relay_blue` / `relay_green` / `relay_yellow`）
并在开局时把玩家 `/team join` 进去。Bingo 也用它自己的一套队伍，两者会互相踢人 —— 这就是"两套队伍系统"。

**Bingo 模式下的规则（v1.42.0）**：

| 项 | 行为 |
| --- | --- |
| 队伍来源 | `BingoAdapter.teams()` 读 Bingo 的 `IBingoTeams`（每队：id / 成员 / 分数） |
| 颜色 | **跟随 Bingo 队伍预设**（见下表），relay 不再按"第几队"硬编码红蓝绿黄 |
| 计分板队伍 | relay **完全不碰**：`RelayRuntime#syncScoreboardTeam()` 在 Bingo 模式下直接 return |
| 未编队的玩家 | 开局时自动补进**人数最少**的队伍（他们照样能接力，只是不给队伍累计 Bingo 进度）；分队列本身走官方 `/bingo shuffleteams`（见下） |
| 队长/队名 | 用 Bingo 队伍 id → 中文队名（`bingo_red` → 红队） |

> **注意：2.15.1 没有 `/bingo join` 这条指令。** 服务端真实注册的子指令只有 16 条：
> `book, card, difficulty, end, filter, goal, lobby, mode, options, reroll, reset, resume, shuffleteams, start, timelimit, world`。
> 给玩家分队的官方途径只有两个：
> * **`/bingo book`** — 打开书本界面，自己点选队伍（适合"想按约定分组"）；
> * **`/bingo shuffleteams <队伍数>`** — 把当前在线玩家**随机**分到 N 队（适合一键开局）。
>
> 玩家在客户端敲不出 `/bingo`（提示"指令不存在"）通常是**权限问题**：没权限时原版会把整条指令从客户端
> 指令树里过滤掉。relay 自己的分队是**服务端以最高权限**执行的，不受这个影响。

### 队伍颜色映射

| Bingo 队伍 id | relay 队名 | 颜色 |
| --- | --- | --- |
| `bingo_red` | 红队 | 红 |
| `bingo_blue` | 蓝队 | 蓝 |
| `bingo_green` | 绿队 | 绿 |
| `bingo_yellow` | 黄队 | 黄 |
| `bingo_aqua` | 青队 | 青 |
| `bingo_orange` | 橙队 | 金 |
| `bingo_pink` | 粉队 | 淡紫 |
| `bingo_gray` | 灰队 | 灰 |

> 认不出来的 id 会原样当队名、用白色。

---

## 三、开局

```
/relay bingo            # 自动推断队伍数
/relay bingo 3          # 强制自动分成 3 队（2–8）
```

流程（v1.42.4：顺序很关键）：

0. **先把 Bingo 归位到 PREGAME**：如果它卡在 `STARTING / LOADING / POSTGAME`（上一局被取消、假人卡在 loading），
   这时读 `teams()` 可能是空的 → relay 队拿不到 Bingo id → 进度不计。relay 会先 `/bingo end`，
   再用 API 强制把状态机设回 `PREGAME`；
1. 检查模组是否装了（没装直接报错返回）；
2. 读一次 Bingo 队伍：**如果参与者还没分队（或只有 1 支队有人）**，自动执行官方
   `/bingo shuffleteams <队伍数>`；队伍数优先取"玩家原本用原版 `/team join` 分好的队伍数"，
   其次取设置里的挑战赛队伍数，最后夹在 2–8 之间；
2b. **分完队才真正开局**（`/bingo start ignore_warnings`），开局后再**重读一次队伍表**
   （Bingo 开局时可能按预设调整队伍，先建 relay 队会导致映射错位）；
3. 分桶：
   * 在 Bingo 队伍里的人 → 按 Bingo 队伍成组；
   * **不在任何 Bingo 队伍里的人 → 补进人数最少的组**（不会出现"没进任何队伍"），并提示这些人不计 Bingo 进度；
   * **一个 Bingo 队伍都没有时 → 按原版 `/team join` 的队伍分组兜底**，照样能开局（只是 Bingo 卡不计成绩）；
4. **只有"有人"的队伍**才生成 relay 队，每队一个 `RelayRuntime`，**所有队共用同一套维度**
   （`overworld / the_nether / the_end`）—— Bingo 是同一个世界里的找物品竞速；
5. 把 Bingo 的结束条件改成「第一支获胜的队伍出现即结束」（`EndWhen.FirstWin`，可用设置关掉）；
6. 5 秒开局倒计时后，每队从队首开始接力。

### LOADING → PLAYING 的判定条件（v1.42.5 补充）

Bingo 的状态机是 `PREGAME → STARTING → PRELOADING → LOADING → COUNTDOWN → PLAYING`，
其中 **LOADING → COUNTDOWN** 由 `WaitUntilLoadedController` 每 tick 检查（源码级结论）：

1. 只统计**在 Bingo 队伍里**的玩家（`TeamService#isPlaying` = `getPlayerTeam(player) != null`）；
2. 这些玩家**每一个**都必须在「进入 LOADING 的时刻 + 40ms」之后发过一个
   `ServerboundMovePlayerPacket`（`ServerGamePacketListenerImpl#handleMovePlayer` 被 Bingo 的 mixin
   记到 `ServerPlayNetworkHandlerMixinHandler.playerMap`）；40ms 是为了跳过加载瞬间还在路上的旧包；
3. 全部满足 **且**总耗时 ≤ **40 秒** → `changeState(GameAction.START)` → COUNTDOWN → PLAYING。

**超过 40 秒还没全部满足，控制器就直接 return 并且不再重试** → 永久停在 LOADING。
（只有外部改状态才能救回来，比如 relay 的 `/relay stop` 或强制 `PREGAME`。）

因此 **Carpet 假人是致命阻塞**：

| 情况 | 结果 |
| --- | --- |
| 假人被分进 Bingo 队伍 | 假人没有真实客户端，**永远不发移动包** → `all { 已移动 }` 永远 false → **全服卡 LOADING**，真人再怎么走动也没用 |
| 假人不在任何 Bingo 队伍 | `isPlaying` 为 false，被过滤掉 → 不影响加载 |
| 假人在 40 秒后才"动" | 也没用：窗口已过，控制器不再推进 |

> 这条同时解释了：`/bingo shuffleteams` 会把**在线所有人**（含假人）分进队伍，所以"先开假人再 `/relay bingo`"必然卡住。

**relay 的处理（v1.42.6：假人照常参战）**：不排除假人，而是**替它们补移动包** ——
`bingoFakeMotionPump`（默认开）会在开局后每 20 tick 调用 Bingo 自己的
`ServerPlayNetworkHandlerMixinHandler#onPlayerMove(假人)`（这正是它的 mixin 收到移动包时调用的入口），
等价于"假人发了一次移动包"，于是 loading 判定能正常通过。

| 配置 | 说明 |
| --- | --- |
| `bingoFakeMotionPump` | 默认 `true`；关掉后假人会让对局卡在 loading（用于对照实验） |
| `bingoFakeMotionSeconds` | 补包持续时间，默认 120 秒（0 = 一直补） |

日志：`已为 N 个假人补移动包（Bingo 状态 …）`。

**实测对照（4 人 / 2 队，其中 3 个是 Carpet 假人）**：

| 配置 | 结果 |
| --- | --- |
| `bingoFakeMotionPump=true` | `preloading → loading` 后 **5 秒** `loading → countdown`，随后 `countdown → playing`，relay 2 队正常开局 |
| `bingoFakeMotionPump=false` | 一直停在 `loading`（6 秒、20 秒都一样），从未进入 countdown |

> 假人虽然能进局，但**它们不会自己走路/捡东西**。测试时用 Carpet 的 `/player BotA move …`、
> `/player BotA use …`，或直接 `/give BotA <物品>`；Bingo 统计的是**队伍成员背包里的物品**，
> 所以给假人东西同样会让卡打勾。

### 开局硬保证（v1.43.2）：绝不卡 loading

| 配置 | 默认 | 说明 |
| --- | --- | --- |
| `bingoForceStartSeconds` | 10 | 超过这么多秒仍未 `PLAYING`，relay **直接把状态置为 PLAYING**（卡已在 PREGAME 生成，计分照常），并播报"已强制开始" |

实测（把 `bingoFakeMotionPump` 关掉、故意让假人卡 loading）：

```
[loading] 5 秒后
Bingo 在 5 秒内没有进入 PLAYING（STARTING），已**强制开始**：卡片与计分照常，不会再卡 loading
第二局 15 秒后：PLAYING ｜ 卡组=83d188fb ｜ 成绩 青队 0/0/0、粉队 0/0/0
```

> **假人移动补包只作用于假人**：`BingoFakeMotion.feed()` 遍历在线玩家后会 `if (!FakePlayers.isFake(player)) continue;`，
> 真人是被跳过的；而且 `onPlayerMove` 只是 Bingo 服务端的"记录移动时间戳"入口，**不向任何客户端发包**。

Bingo 的 5×5 牌面**完全由 `options.cardSeed` 决定**。日志里会打印：

```
[CardService] Using random BINGO card seed: 8963713348494089451
```

如果每局都是同一个数字，牌面就**逐格完全相同**（只有 card id 是新的 UUID，看起来"换卡了"，其实内容一样）。
这就是"第二局拿上一局相同的物品、在相同格子记分"的原因。

relay 之前只切状态、没换种子。现在**每局开始前**执行官方指令：

```
/bingo card seed <随机 long>
```

实测两局：

```
第一局  Using random BINGO card seed: -85696177
第二局  Using random BINGO card seed: -1331385650950608454   ← relay 换的新种子
```

> 想固定牌面（例如比赛复盘）可以把 `bingoFakeMotionPump` 之外的种子逻辑关掉；
> 目前没有开关，如需"固定种子"模式可以后续加配置项。

Bingo 的客户端界面完全由**网络包**驱动，直接改服务端状态机（`setState`）不会通知客户端，
于是会出现"第二局还是第一局牌、方格一直挂着"。v1.42.9 起按包的语义分别处理：

| 时机 | 调用 | 效果 |
| --- | --- | --- |
| `/relay stop` | `GameService.end(Command("relay stop"))` —— **和正常获胜完全同一条路** | 写统计 → POSTGAME → `GameOverPacket`（Bingo 原生结算画面，同时关掉左上角方格）→ 自动回 PREGAME |
| 每局开始前 | `clearStaleState()` + `POSTGAME→PREGAME`（`changeState`） + `CardViewService.sendClearDisplayPacket()` | 清旧成绩、重发新卡、清掉残留卡片显示 |
| 进入 PLAYING 时 | `CardViewService.sendUpdatePackets()` | **把新一局的卡片重新推给客户端**（修"第二局还是第一局牌"） |
| 结束提示 | relay 标题 + 音效 | "接力结束 / 原因" |

**为什么不用 Bingo 的结算包（GameOverPacket）**：它会在客户端打开一个带「Close」按钮的全屏结算界面，
会**挡住玩家操作**，而且下一局自动开始时也不会自动关闭（relay 自动开局就卡死）。
所以 relay 改用自己的标题提示；想要 Bingo 原生结算界面的话可以后续加开关。

**为什么不用 `/bingo reset` / `ResetService.resetGame`**：它被
`hasPermission(CONFIGURE_GAME) && isLobbyMode` 门控，生存模式下**直接抛异常**
（"This shouldn't be happening. Tell fennith to stop writing bad code."）；
强行打开 `isLobbyMode` 还会触发 `teleportToLobby`（lobby world 为 null）并清空队伍。

### 两局之间的清理（v1.42.8，很重要）

`POSTGAME → PREGAME` 这次切换，Bingo **会重新发卡**（日志 `[CardService] Generating initial cards`），
但**不会清队伍成绩**。所以如果直接开第二局，一进入 `PLAYING`，Bingo 的 `ScoredItemCheck`
就会拿上一局的 `items/lines/cards` 立刻判"某队完成卡" → **瞬间 postgame**（此时 relay 还在跑）。

relay 的处理：每局开始前（且不在对局中）调 `sanitizePreviousRound()`，用反射只清这几样：

| 清什么 | 原因 |
| --- | --- |
| 每队 `currentScore` / `persistentScore` → `TeamScore(0,0,0)` | 旧分数会导致瞬间判赢 |
| 每队 `completedCards` | 旧的"已完成卡"在进 PLAYING 时会被重新判定 |
| `state.gameOverInfo` / `state.endedAt` | 上一局的结算信息残留 |

**不清**：卡组（让 PREGAME 切换自己重发）、队伍成员、世界、玩家数据。

> 为什么不直接调官方 `/bingo reset`：它被 `hasPermission(CONFIGURE_GAME) && hasLobby(state.isLobbyMode)`
> 门控 —— 正常游戏模式下不开放；强行临时打开 `isLobbyMode` 会触发 `teleportToLobby`（lobby world 为 null 会报错）
> 并可能清空队伍，副作用太大。所以 relay 走"最小清理"。

实测（4 人 2 队，含 3 个假人）：

```
Bingo 清理上一局成绩=true ｜ 卡组=1 张：75dce1df
postgame -> pregame
[CardService] Generating initial cards from game-options.json   ← 新卡
pregame -> starting -> preloading -> loading -> countdown -> playing
第二局：PLAYING ｜ 卡组=688b217a ｜ 成绩 橙队 0/0/0、绿队 0/0/0   ← 不再瞬间结束
```

### 开局看门狗（v1.42.4）

| 时间点 | 行为 |
| --- | --- |
| 5 秒还没 `PLAYING` | 再发一次 `/bingo start` |
| 15 秒仍没 `PLAYING` | 提示"常见原因是服务器里有 **Carpet 假人**（假人不发移动包，Bingo 会一直停在 loading）或客户端没加载完" |
| `bingoAbortIfNotStartedSeconds`（默认 60，0=永不） | **取消 relay 启动**，并说明恢复步骤：`/bingo end` → 确认没有假人 → 重新 `/relay start` |

> **假人（`/player xxx spawn`）不能用来验证 Bingo 开局**：它们不发移动包，Bingo 必然停在 loading。
> 之前"Bingo 没开"的会话就是这样留下的残局（状态停在 STARTING/POSTGAME）；现在 relay 开新局前会自动归位。
>
> **`/relay stop` 会连带停掉 Bingo**（v1.42.4）：先 `endGame`，再把状态机强制设回 `PREGAME`，
> 玩家的 Bingo 界面/计分板随之消失；旧的 `GAME_ENDED` 标记也会被清掉，下一次开局不会被误判"已经结束"。

> `shuffleteams` 是**随机**分组。想按约定分组（例如"红队都是熟人"），让玩家自己用
> `/bingo book` 选队，或在开局前由管理员执行 `/bingo shuffleteams` 后再 `/relay bingo`
> （已经有队伍时 relay 不会再打乱）。

也可以用设置界面：模式选「Bingo（接力 + Bingo 卡竞速）」→ 保存并开始。

---

## 四、胜负

| 情形 | 行为 |
| --- | --- |
| **某队完成 Bingo 卡**（Bingo 的 `cards ≥ 1`） | 每 20 tick 检查一次 → 该队获胜：全体播放「标题 + 挑战完成音效」、聊天栏播报、`stopGame` 收尾、顺带 `/bingo end` 收掉 Bingo 对局 |
| 多队同时完成 | 按「卡 > 线 > 物」取最高的一队 |
| **Bingo 自己判定结束**（超时/平局） | relay 监听 `GAME_ENDED`，按当前成绩播报领先队并结束整局 |
| **击杀末影龙** | **不再结束对局**，只在聊天栏提示一句（Bingo 模式仍以 Bingo 卡为准） |

胜负标题长这样：

```
红队 Bingo 获胜！
1 卡 / 2 线 / 17 物
```

---

## 五、HUD

| 板块 | 内容 |
| --- | --- |
| Bingo 进度 | **由 Bingo 自带的 HUD 显示**；relay 不再重复画进度板块（v1.42.3 移除） |
| 对手头像栏 | 保留：显示对手队当前接力者 |
| 计时器 / 交接 / 等待期 | 与挑战赛一致 |

---

## 六、其它机制的取舍

| 机制 | Bingo 模式下的行为 |
| --- | --- |
| relay 任务（主线/突发/结算） | **不派发**。Bingo 卡本身就是目标，再叠 relay 任务只会互相干扰。`/relay task` 仍可手动派单条 |
| 赛点（只剩 1 人 / 进末地） | 照常判定（它属于游戏规则，不属于任务系统） |
| 奖励（感染模式那套） | 不生效（Bingo 模式不是感染模式） |
| 轮换无敌 | 生效，用「通关者轮换无敌」的秒数 |
| 旁观牵引 | **v1.45.0 起改为「最近的生存玩家（不分队伍）」**：所在维度 32 格内有任何非旁观、未死亡的玩家就不动；否则传送到最近的生存玩家（同维度优先，本维度没有就跨维度兜底）。开关 `bingoLeashSpectators`（默认 `true`，`false` = 完全关闭 Bingo 牵引）。**不再以「本队接力者」为判断依据** |
| 玩家交接 | 与挑战赛一致：位置/背包/效果整套交给下一位（`teleportNextToHandover`） |
| 掉线等待 / tick freeze | 与挑战赛一致 |

### 轮换补给（v1.47.0）

玩家长时间打不完时给接力者"续命"用的补给药。

| 配置 | 默认 | 说明 |
| --- | --- | --- |
| `bingoSupplyAfterRounds` | 3 | 轮换到第 N 轮后仍未通关 → 给该队当前接力者发放补给；`0` = 关闭 |
| `bingoSupplyItemsJson` | `""` | 补给清单（JSON，**只记物品、不记槽位**） |

**默认清单**：`追踪者的鞘翅`（无法破坏）+ `追踪者的烟花`（64 个，用完自动补）——
与感染模式「距通关者 800 格开外」给感染者的是**完全同一件物品**（`TrackingSystem` 里复用的工厂方法）。

**怎么改清单**：

```
/relay supply load     # 把当前清单取到物品栏（供修改）
/relay supply save     # 把物品栏里的非空物品存为清单（忽略槽位，按顺序塞背包）
```

| 保存时物品栏 | 结果 |
| --- | --- |
| 有物品 | 按物品清单发放 |
| **空** | 存成 `[]` = **不发放任何物品**（该功能关闭） |

**设置界面**：⑤ 进阶 里有一个**输入框**（不是滑块）直接输轮数（0 = 关闭），旁边按钮显示当前状态；
物品清单不通过界面改（必须用上面的指令）。

**发放规则**：每队"每轮每人只发一次"（记账键 `玩家UUID@轮数`），所以：

* 第 N 轮轮到 A → A 拿到补给；
* 换到 B（还是第 N 轮）→ B 也会拿到一次（他还没领过）；
* 下一轮再轮到 A → A 再拿一次。

`/relay stop` 会清空记账，下次开局重新计。

**实测**（`bingoSupplyAfterRounds=1`、回合 25 秒、2 队）：

```
🎁 BotC（灰队）已轮换 2 轮，获得轮换补给 2 件
🎁 Player514（粉队）已轮换 2 轮，获得轮换补给 2 件
🎁 BotA（灰队）已轮换 2 轮，获得轮换补给 2 件
🎁 BOTB（粉队）已轮换 3 轮，获得轮换补给 2 件
🎁 BotC（灰队）已轮换 3 轮，获得轮换补给 2 件
```

`/relay debug bingo` 里有「轮换补给」一行，显示轮数/清单/已发放记录条数。
### Bingo 旁观牵引（v1.45.0）

| 配置 | 默认 | 说明 |
| --- | --- | --- |
| `bingoLeashSpectators` | `true` | `true` = 按「最近的生存玩家（不分队伍）」牵引；`false` = **完全关闭** Bingo 旁观牵引 |

规则细节（`RelayGame#bingoLeash`）：

1. 旁观者所在维度 `spectatorLeashRadius`（默认 32）格以内有**任何**非旁观、未死亡的玩家 → **不传送**（不分队伍）；
2. 否则传送到**离他最近的生存玩家**：同维度优先按坐标距离；本维度没有生存玩家 → 跨维度兜底；
3. 传送前做 `hasChunkAt` 防御 + `findSafeStand` 找安全落点；
4. 等重生中 / 开局移动锁定 / 本身是接力者 → 不动。

> 只有 `bingoLeashSpectators` 写在 `config/relay-survival.json`，**不在设置界面**（避免界面保存时把它覆盖回默认值）。

---

## 七、设置界面

① 基本规则里新增两个开关（只在 Bingo 模式起作用）：

| 开关 | 默认 | 作用 |
| --- | --- | --- |
| **Bingo 自动开局** | 是 | `/relay bingo` 时用**官方指令** `/bingo start ignore_warnings` 让 Bingo 完整开局（v1.42.3 起不再只改状态机） |
| **Bingo 一旦有人赢就结束** | 是 | 把 Bingo 的结束条件设为 `EndWhen.FirstWin` |

对应配置项：`bingoAutoStart` / `bingoEndWhenFirstWin`（写进 `config/relay-survival.json`）。

> **为什么必须用指令开局（v1.42.3 修）**：之前直接调 `IBingoGame#changeState(GameAction.START)`，
> 只把状态机推了一步，Bingo 自己的"建卡 / 分配出生点 / 通知客户端"流程没跑完，于是
> **玩家进了队伍、收物品却不涨进度**。改走 `/bingo start` 后 Bingo 会完整走 `countdown → playing`；
> relay 还加了看门狗：5 秒仍未进入 PLAYING 会再补一次 `/bingo start`，15 秒提示"是否有假人卡在 loading"，到 `bingoAbortIfNotStartedSeconds`（默认 60）还没开起来就取消 relay 启动。

---

## 八、调试

| 手段 | 看什么 |
| --- | --- |
| `/relay debug bingo` | **排查"收物品不涨进度"首选**：打印 Bingo 状态 / 状态机 / 每队卡·线·物 / 成员、relay 队与 Bingo 队伍 id 的映射、看门狗倒计时 |
| `/relay bingo [队伍数]` | 先回显一行 `[自检] Bingo 状态=… ｜ 队伍=… ｜ 指令树：/bingo 子指令 …`，再开局；队伍数可选（2–8） |
| `/relay status` | 第一行会显示 `Bingo N 队` |
| 日志 | `Bingo 开局：/bingo start ignore_warnings → …`、`Bingo 对局已进入 PLAYING，Bingo 卡开始计进度`、`Bingo 胜负：红队 获胜（…）` |
| 日志（失败） | `读取 Bingo 队伍失败`、`/bingo shuffleteams N → 失败：…`、`Bingo 开局失败：状态 …`、`Bingo 队伍为空：改用原版队伍分组兜底` |

### 队伍变更（v1.42.3）

`/relay add <玩家> <队伍>`、`/relay team <玩家> <队伍>`、`/relay remove <玩家>` 在 Bingo 模式下会**同时改 Bingo 队伍**：

* 底层只能反射 `BingoState.teams[..].addPlayer/removePlayer`（Bingo 2.15.1 没有可脚本化的入队指令）；
* 成功 → 聊天栏提示"Bingo 队伍已同步为 X"；
* 失败 → 明确提示"接力队列已加入，但 Bingo 卡进度可能不计入"，让玩家自己 `/bingo book` 选队；
* 不影响 relay 本身：即使 Bingo 侧失败，接力队列照常生效。

---

## 九、和 infinity-gameplay 的关系（迁移说明）

`infinity-gameplay` 里这些类原本负责 Bingo 同步，现在可以删掉/停用：

| 类 | 原来做什么 | 现在 |
| --- | --- | --- |
| `BingoProbe` | 反射读 Bingo 状态、改 `GameState` | relay 用官方 API（`IBingoGame#getStatus/getState`） |
| `BingoTeamSync` | 反射读 Bingo 队伍、把 relay 队名/颜色改写成 Bingo 的 | relay 直接以 Bingo 队伍为准，不再同步两套 |
| `bingo/BingoBridge` | 起停 Bingo、清理残留状态 | relay 内置起停（`startGame` / `endGame`） |
| `relay/BingoProbe`（同上） | — | — |

留在 `infinity-gameplay` 的应该只剩"维度传送"那部分玩法逻辑。
