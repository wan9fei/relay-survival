# 接力生存 · Relay Survival

[![build](https://github.com/wan9fei/relay-survival/actions/workflows/build.yml/badge.svg)](https://github.com/wan9fei/relay-survival/actions/workflows/build.yml)
[![release](https://img.shields.io/github/v/release/wan9fei/relay-survival?label=release)](https://github.com/wan9fei/relay-survival/releases/latest)
[![license](https://img.shields.io/github/license/wan9fei/relay-survival)](LICENSE)

> Minecraft **26.3**（Fabric）多人**接力生存通关**模组：一队人轮流操控**同一个角色**，在倒计时内完成随机任务赚取时间，最终击败末影龙；Bingo 模式下改为"队伍率先完成 Bingo 卡"。

当前版本 **v1.50.3** ｜ 许可证 **MIT** ｜ Minecraft 26.3 · Fabric Loader ≥ 0.19.5 · Java 25

> **下载**：成品 jar 在 [Releases](https://github.com/wan9fei/relay-survival/releases/latest)（`relay-survival-<版本>.jar`，服务端与客户端都要装）。

*An unofficial Fabric mod for Minecraft 26.3: a team takes turns driving one single character, completing random tasks to buy time before fighting the Ender Dragon. Optional Bingo race mode.*

---

## 目录

- [功能概览](#功能概览)
- [四种模式](#四种模式)
- [安装](#安装)
- [快速开始](#快速开始)
- [指令](#指令)
- [配置](#配置)
- [构建](#构建)
- [文档](#文档)
- [版本历史](#版本历史)
- [许可证与致谢](#许可证与致谢)

## 功能概览

| 模块 | 说明 |
| --- | --- |
| **接力核心** | 每队一条队列，队首先上。每位玩家拥有固定操作时长（默认 10 分钟），回合结束时把**角色、背包、装备、经验、状态效果、骑乘状态**整套交给下一位；回合交接前有 5 秒倒计时提示 |
| **任务系统** | 38 条主线任务 + 突发任务；完成给加时/奖励，失败扣时；任务数量、时限与奖惩可按回合时长自动缩放，也可整开关关闭 |
| **HUD** | 右上角 HUD 显示当前接力者、剩余时间、队列、当前任务、奖励与赛点提示；单人与多人、旁观者各有对应布局 |
| **旁观体验** | 非接力玩家强制旁观；旁观玩家可**牵引**到生存玩家附近（开关 + 距离可调）；旁观物品栏镜像；旁观者"第二态"（可调能否穿墙）；可选"通关者显示为 Dream 皮肤" |
| **感染模式** | 非对称对抗：通关队接力闯关，被淘汰的通关者加入感染队并操控多具"躯体"猎杀接力者；含重生冷却、动态血量、不完全死亡掉落、击杀奖励等 |
| **Bingo 竞速** | 与 [Yet Another Minecraft BINGO](https://modrinth.com/mod/yet-another-minecraft-bingo) 官方 API 联动：队伍/颜色/胜负交给 Bingo，本模组只负责每队内部轮换接力 |
| **旁观小游戏** | 等待接力的旁观者可玩「谁是卧底」与「五子棋」（多桌并行），不影响接力主流程 |
| **管理与调试** | 世界重置（`/relay resetworld`）、暂停/继续、跳棒、`/relay debug …` 系列自检指令 |

## 四种模式

| 模式 | 说明 | 胜负条件 |
| --- | --- | --- |
| **普通通关** `classic` | 单支通关队接力，轮流操控同一个角色闯关 | 通关队击败末影龙 |
| **挑战赛** `challenge` | 2–4 支队各占一套独立维度（主世界/下界/末地）同时竞速（队伍数默认 2） | 最先通关（击杀末影龙）的队伍 |
| **感染模式** `infection` | 通关队接力闯关；通关队成员阵亡后被淘汰并加入感染队，感染队玩家操控多具躯体追猎 | 通关队击杀末影龙 → 通关者获胜；通关队全灭 → 感染者获胜 |
| **Bingo 竞速** `bingo` | 需要服务端安装 Yet Another Minecraft BINGO ≥ 2.15.1；队伍与胜负交给 Bingo，本模组负责每队内部接力 | 某队率先完成 Bingo 卡 |

> Bingo 模式为**可选联动**：未安装 Bingo 时其余三种模式完全不受影响，`/relay bingo` 会直接提示"没有检测到 BINGO"。

## 安装

**服务端与客户端都需要安装本模组**（HUD、设置界面、旁观第二态等是客户端逻辑）：

1. 服务端：Minecraft **26.3** + Fabric Loader **≥ 0.19.5** + [Fabric API](https://modrinth.com/mod/fabric-api) `0.162.0+26.3` + **Java 25**，把构建出的 `relay-survival-<版本>.jar` 放进 `mods/`；
2. 客户端：同样装 Fabric Loader、Fabric API 与本模组（版本需与服务端一致，否则设置界面会提示"配置版本不匹配"）；
3. 可选：需要 Bingo 竞速时，在**服务端**安装 `yet-another-minecraft-bingo ≥ 2.15.1`（客户端装 Bingo 才会显示 Bingo 卡片界面，但不影响本模组 HUD）。

> 本模组会改写大量原版规则（强制旁观、清空背包、改天气/时间/gamerule、自定义维度等）。**请先在测试世界验证**，再用于正式服务器。

## 快速开始

```
# 步骤 1：玩家加入接力队列（任何玩家可用；不带参数自动进人最少的队）
/relayjoin
/relayjoin red        # 指定队伍：1-4 / red / blue / green / yellow / gray(灰队=只旁观)

# 步骤 2：OP 打开设置界面（模式、回合时长、队伍数、任务、奖励、重生……），"保存并开始"
/relay settings

# 也可以直接用当前配置开局
/relay start
```

进阶用法：

- 先用原版 `/team join relay_red <玩家>` 预分队，再 `/relay start`（挑战赛会沿用队伍）；
- 队内聊天用原版 `/tm`（`/teammsg`）；
- 开局前可用 `/relay kit save` 保存"通关队初始装备"，`/relay supply save` 保存 Bingo 轮换补给；
- 结束本局用 `/relay stop`；暂停/继续用 `/relay pause` | `/relay resume`；
- 整档重置用 `/relay resetworld confirm [种子]`（会登记→停服→下次启动前删除世界目录）。

## 指令

`/relay` 下的指令需要 **OP 权限 2**；`/relayjoin`、`/relaywait`、`/relayspy`、`/relaygomoku` 所有玩家可用。

| 指令 | 说明 |
| --- | --- |
| `/relay settings` | 打开图形化设置界面（模式/队伍/时间/任务/奖励/重生/进阶选项），写入 `config/relay-survival.json` |
| `/relay start` | 按当前设置立刻开局 |
| `/relay bingo [队伍数]` | Bingo 竞速开局（队伍数 2–8，不填自动推断） |
| `/relay stop` / `pause` / `resume` / `skip` | 结束 / 暂停 / 继续 / 跳过当前回合 |
| `/relay reload` | 重新读取配置文件 |
| `/relay kit load` / `save` | 加载 / 保存通关队初始装备（按槽位，含盔甲与副手） |
| `/relay supply load` / `save` | 加载 / 保存 Bingo 轮换补给清单 |
| `/relay status` / `tasks [页码]` / `task <编号>` | 查询当前状态 / 任务列表 / 手动派发任务 |
| `/relay time <秒数>` | 改写本回合剩余时间（按执行者队伍判定） |
| `/relayjoin [队伍]` | 任何玩家加入接力队列（Bingo 模式下同时同步 Bingo 队伍） |
| `/relay add / remove / move / team` | OP：增删队列成员、调整棒次、局中换队（含灰队） |
| `/relay resetworld confirm [种子]` | 重置整个世界（停服后删除世界目录并写入新种子） |
| `/relay debug …` | 自检与调试（指令树、维度、HUD、奖励、追踪、重生点、Bingo、任务判定等） |

完整指令表（含参数、权限与逐条说明）见 **[docs/指令说明.md](docs/指令说明.md)**。

## 配置

- 首次启动生成 `config/relay-survival.json`；`/relay settings` 图形界面写入、`/relay reload` 重新读取。
- 所有字段都在 [`src/main/java/com/jhjack/relay/RelayConfig.java`](src/main/java/com/jhjack/relay/RelayConfig.java) 中带中文注释，主要有：
  - **回合**：基础时长 `baseTurnSeconds`、交接清单、掉线等待、旁观牵引（`spectatorLeashEnabled` / `spectatorLeashRadius`）；
  - **任务**：任务系统总开关、按回合时长缩放；
  - **感染模式**：感染队血量/回合时长、开局冻结与失明、动态血量、不完全死亡掉落、重生冷却参数；
  - **Bingo**：自动开局、首次获胜即结束、假人（Carpet bot）移动补包、轮换补给、旁观牵引；
  - **奖励与旁观**：奖励概率/过期/个数、轮换无敌、旁观消息隔离、旁观第二态等。

## 构建

要求 **JDK 25**。

```bash
./gradlew build          # 产物：build/libs/relay-survival-<版本>.jar（另附 sources jar）
./gradlew test           # JUnit 5 单元测试
./gradlew runServer      # 开发环境起服务端（run/server）
./gradlew runClient      # 开发环境起客户端（run/client）
```

- 首次构建需要联网，从 Fabric/ Mojang maven 下载 Minecraft 26.3、Fabric API 等依赖；
- Bingo 官方 API 与 Kotlin 标准库以 **compileOnly** 形式放在 `libs/`（**不会打进** jar），因此直接 `./gradlew build` 即可，无需额外配置；
- 更多开发工具（躯体轮换离线仿真、任务缩放核对）见 [`tools/`](tools/) 与 [`docs/TaskDump.java`](docs/TaskDump.java)。

## 文档

`docs/` 保留了开发期的中文设计文档，适合深入了解机制细节：

| 文档 | 内容 |
| --- | --- |
| [docs/指令说明.md](docs/指令说明.md) | 全部指令、权限、开局自动行为 |
| [docs/bingo模式.md](docs/bingo模式.md) | Bingo 竞速模式的队伍映射、开局流程、补给与状态机 |
| [docs/任务列表.md](docs/任务列表.md) | 38 条任务的定义与判定口径 |
| [docs/感染模式重生.md](docs/感染模式重生.md) / [docs/感染模式奖励.md](docs/感染模式奖励.md) | 感染模式的死亡/重生/淘汰与奖励系统 |
| [docs/感染队追踪.md](docs/感染队追踪.md) | 感染者跨维度追踪与距离计算 |
| [docs/旁观者穿墙规则.md](docs/旁观者穿墙规则.md) / [docs/旁观物品栏镜像.md](docs/旁观物品栏镜像.md) | 旁观者第二态与物品栏镜像 |
| [docs/不完全死亡掉落.md](docs/不完全死亡掉落.md) / [docs/不掉落物品标签.md](docs/不掉落物品标签.md) | 掉落百分比与物品标签 |
| [docs/旁观小游戏流程.md](docs/旁观小游戏流程.md) | 谁是卧底 / 五子棋的完整流程 |
| [docs/客户端崩溃排查.md](docs/客户端崩溃排查.md) | 26.3 客户端渲染裁剪的崩溃排查记录 |

## 版本历史

本仓库的 `main` 分支当前为 **v1.50.3**。近期主要版本：

| 版本 | 摘要 |
| --- | --- |
| v1.50.3 | 修复 Issue #1：`/relay remove`、`move`、`skip`、`back`、`add`/`team` 等指令 Tab 自动补全未按已输入内容过滤的问题（改为走原版 `SharedSuggestionProvider.suggest` 匹配，且 `/relay remove` / `move` 仅补全仍在队列中的成员） |
| v1.50.2 | 锁定倒计时音效固定 seed 消除紫水晶块破坏变体随机音高；回合交接最后 5 秒为即将接力的旁观玩家显示居中加粗数字倒计时与副标题「距离你接力还有x秒钟」 |
| v1.50.1 | 全部 5 秒倒计时改为统一同音调的「紫水晶块：破坏」音效（`AMETHYST_BLOCK_BREAK`）；开局附带升高音调的「末地传送门：开启」音效（`END_PORTAL_SPAWN`）并在屏幕中央 Title 显示加粗阿拉伯数字倒计时（5..1） |
| v1.50.0 | 美化与交互升级：`/relay settings` 重构为左侧一级分类栏 + 右侧二级分栏 + 固定顶底栏 + 关键词搜索；玩家交接时在交接位置播放带距离衰减的幻术师分身音效（`ILLUSIONER_MIRROR_MOVE`） |
| v1.49.0 | 新增「快捷栏偏好」设置：下一棒旁观者可按 E 预调整物品栏顺序（不含丢弃/合成），交接时按 5 级强弱匹配与 `快捷栏 > 副手 > 装备栏 > 主背包` 优先级无损应用；支持设置界面开关与 `/relay hotbarpref` 指令 |
| v1.48.1 | 修复打开 `/relay settings` 时客户端被踢出（配置串加版本前缀、网络包字段数不变）；单人玩法时钟归位 |
| v1.48.0 | 旁观玩家牵引开关 + 牵引距离；设置界面配置版本回读校验 |
| v1.47.1 | 不完全死亡掉落改为按物品组件判定，同名物品也能区分 |
| v1.47.0 | Bingo 轮换补给（`/relay supply`）；初始装备覆盖四种模式，空背包也可保存 |
| v1.46.0 | 旁观消息隔离；初始装备（含盔甲/副手）槽位保存；若干修复 |
| v1.45.0 | Bingo 旁观牵引改为跟随最近的生存者（任意队） |
| v1.44.0 | 接力者不完全死亡掉落（物品百分比 + 经验百分比），四种模式通用 |
| v1.43.x | Bingo 对局稳定性：强制开局看门狗、每回合重抽卡种子、`end` 流程与 HUD 推送 |
| v1.42.x | 内置 Bingo 竞速模式（官方 API，`compileOnly`）、队伍映射、加载门与假人修复、Bingo HUD |
| v1.41.x | 奖励系统扩展、躯体调度"最少驾驶优先"、旁观者穿墙规则、全局掉线冻结 |
| v1.40.x | 旁观者"实体碰撞"第二态（不能穿墙）、卡墙救援、镜头判定 |
| v1.38.0 | 通关者 Dream 皮肤（客户端 mixin） |
| v1.35.0–1.37.1 | 多躯体接力重构（躯体独立持有背包/状态）、HUD 头像、跨维度距离与追踪 |

更早版本（**v1.17.0 及以前**）的逐条开发记录见 **[CHANGELOG.md](CHANGELOG.md)**（原始开发日志，保留完整历史细节）。

## 许可证与致谢

- 本模组以 **MIT License** 发布，版权人 **JHJack**（2026），详见 [LICENSE](LICENSE)。
- 第三方组件的版权与许可声明见 [NOTICE](NOTICE)。
- 感谢：
  - [Fabric](https://fabricmc.net/) / [Fabric API](https://github.com/FabricMC/fabric) —— 模组加载与 API；
  - [Yet Another Minecraft BINGO](https://modrinth.com/mod/yet-another-minecraft-bingo)（作者 fennifith）—— 可选联动的 Bingo 官方 API；
  - [Kotlin Standard Library](https://kotlinlang.org/)（JetBrains）—— 编译期依赖；
  - 以及所有参与测试与反馈的服务器玩家。
- Minecraft 是 Mojang Studios / Microsoft 的商标，本模组为**非官方**第三方项目，与 Mojang 无隶属关系；游戏本体与游戏资产版权归 Mojang 所有。
