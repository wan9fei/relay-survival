# 开源发布记录（OPEN-SOURCE）

本文件记录「接力生存 · Relay Survival」从**私有开发工作区**整理为**独立开源仓库**的过程与结果，供维护者追溯。本文件本身也随仓库公开。

## 一、发布结果

| 项 | 值 |
| --- | --- |
| 仓库地址 | <https://github.com/wan9fei/relay-survival> |
| 可见性 | **public** |
| 默认分支 | **main** |
| 发布提交（v1.48.1 快照） | `d8a4e51702fc140599b35bfeef417c6fbab08039` —— `chore: initial public release v1.48.1` |
| 证据文档提交（本文件） | `d3587ce328d767e92310718b488e744ef4c6c21a` —— `docs: add open-source release record` |
| 提交者身份 | `JHJack <wan9fei@163.com>` |
| 提交内容 | **127 个文件 / 3,381,612 字节（约 3.22 MB）** |
| 许可证 | **MIT License**（版权人 **JHJack**，年份 **2026**），见 [`LICENSE`](../LICENSE) |
| 公开文档 | 新写面向公众的 [`README.md`](../README.md)；原 65 KB 开发日志整体保留为 [`CHANGELOG.md`](../CHANGELOG.md) |
| 第三方声明 | [`NOTICE`](../NOTICE) + [`libs/README.md`](../libs/README.md)（含 LGPL-3.0 / Apache-2.0 许可证全文） |
| 联调记录 | 2026-11-29，GitHub API 校验通过（`private=false`、`default_branch=main`、远程 HEAD 与本地一致） |

## 二、清理了哪些内容

| 类别 | 数量 / 说明 | 处理 |
| --- | --- | --- |
| 根目录历史调试日志 | `build-log-*.txt` 101 个、`server-log-*.txt` 68 个、`client-log-*.txt` 1 个（共 **170** 个，多数含本机/服务器运行环境细节） | **未入库**；`.gitignore` 增加 `*-log-*.txt` / `build-log*` / `server-log*` / `client-log*` 规则 |
| 本机 API 转储与第三方 jar 副本 | `docs/api/` 下 **103** 个文件（`javap` 转储 + Fabric/Bingo jar 副本，约 7.9 MB） | **未入库**；`.gitignore` 增加 `docs/api/` |
| 本地辅助脚本（硬编码本机绝对路径） | `docs/dump-api.ps1`、`docs/dump-api2.ps1`、`docs/dump-api-fabric.ps1`、`docs/sig.ps1`（含本机用户目录与开发盘符的绝对路径） | **未入库**；`.gitignore` 增加 `docs/dump-api*.ps1` / `docs/sig.ps1` |
| 临时补丁 | `spectator-mirror.patch` | **未入库**；`.gitignore` 增加 `*.patch` |
| Python 缓存 | `tools/__pycache__/rotation_sim.cpython-312.pyc` | **未入库**；`.gitignore` 增加 `__pycache__/` / `*.pyc` |
| 构建/运行产物 | `build/`、`run/`、`.gradle/`、`logs/`、`release/`（已忽略） | 未入库 |
| 真实玩家名（对局日志） | `docs/感染模式重生.md`、`tools/rotation_sim.py` 中 9 个真实玩家名 | 已替换为 **玩家A … 玩家I** |
| 本机绝对路径（脚本） | `docs/make_icon.py` 中硬编码的系统字体路径与开发目录输出路径 | 改为可移植字体查找 + 相对仓库路径 |
| 旧 README（开发期速记，v1.17.0 为止） | 65,294 字节 | 整体迁移为 `CHANGELOG.md`（加注说明） |
| 旧分支历史 | 原 `master` 的 51 次开发提交（历史版本含日志/本机转储） | **本地保留、不推送**；公开仓库以单次 "initial public release" 提交起步 |
| 新增源码/文档（v1.48.1 工作区改动） | 4 个新主源文件 + 3 个新单元测试 + `tools/SoloHudRegression.java` + 7 个发布文件（README/LICENSE/NOTICE/CHANGELOG/.gitattributes/libs 许可证等） | 已入库 |

## 三、安全检查（针对提交内容）

对暂存区（即最终提交）做了逐项模式扫描：

| 检查项 | 结果 |
| --- | --- |
| 认证凭据类关键词（GitHub 访问令牌前缀、云服务密钥、数据库口令、远程控制台口令等，含常见字段名与授权头写法） | **无命中**（`git grep --cached` 返回空） |
| 服务器地址 / IP / 端口 | 唯一一处为开发自测注释里的**本机回环地址示例**，已改为占位符 `<host:port>` 后**无命中** |
| 本机绝对路径（开发盘符路径、用户目录路径等） | **无命中** |
| 真实玩家 UUID | **无命中** |
| SSH 主机 / 密钥 / `git@` | **无命中** |
| 本机用户名 / 原工作区目录名 | **无命中** |
| 真实玩家名 | 已匿名化（见上表） |

**凭据卫生**：本次推送使用临时 `http.extraHeader` Basic 认证（PAT 只存在于该次命令的内存参数中），**remote 地址从始至终为不带凭据的** `https://github.com/wan9fei/relay-survival.git`；推送后检查 `.git/config` 中 token/Authorization 模式匹配数 = **0**，PAT 未写入任何文件、提交或 README。

## 四、仓库结构与内容

```
.
├── README.md          # 面向公众的项目介绍（中文）
├── CHANGELOG.md       # 原开发日志（v1.17.0 及以前的逐条记录）
├── LICENSE            # MIT
├── NOTICE             # Mojang/Minecraft、Fabric、Bingo、Kotlin、皮肤纹理声明
├── .gitattributes     # 统一 LF，jar/png 标记为 binary
├── .gitignore         # 排除日志/补丁/本机转储/缓存
├── build.gradle · settings.gradle · gradle.properties · gradlew · gradlew.bat · gradle/wrapper/
├── src/main/java      # 74 个 Java 源文件（含 mixin、网络包、命令、任务、Bingo 桥接等）
├── src/main/resources # fabric.mod.json、mixin 配置、维度 JSON、物品标签、图标/皮肤纹理
├── src/test/java      # 3 个 JUnit 5 测试
├── libs/              # compileOnly：Bingo API(LGPL-3.0) + Kotlin stdlib(Apache-2.0)，附许可证全文
├── docs/              # 12 篇中文设计文档 + TaskDump.java + make_icon.py + 本文件
└── tools/             # 离线躯体轮换仿真脚本 + 单人 HUD 回归脚本
```

## 五、未处理项 / 遗留风险

1. **开发历史未公开**：原 51 次提交（含大量调试日志、本机 API 转储的历史版本）保留在本地 `master` 分支，**未推送到 GitHub**，避免历史快照中的服务器日志与本机路径进入公开历史。因此 v1.18.0–v1.34.x 的逐条变更未整理进 `CHANGELOG.md`（该文件完整保留 v1.17.0 以前的记录）；README 的版本历史表覆盖 v1.35.0–v1.48.1。
2. **第三方编译期 jar 随仓库分发**：`libs/bingo-api-2.15.1.jar`（Yet Another Minecraft BINGO 官方 API，**LGPL-3.0-only**）与 `libs/kotlin-stdlib-2.4.21.jar`（**Apache-2.0**）为未修改的上游构建产物，仅 `compileOnly`、不进入发布 jar；已附许可证全文、来源与 `NOTICE`。如需更严格合规，可改为发布时自行获取或从仓库移除（源码不受影响）。
3. **Dream 皮肤纹理**：`src/main/resources/assets/relay_survival/textures/skin/dream.png` 仅用于可选外观功能（"通关者显示为 Dream 皮肤"），权利归皮肤原作者；`NOTICE` 已注明，可按权利人要求删除并关闭对应开关。
4. **本地分支**：本地仓库现为 `main`（已跟踪 `origin/main`）+ 未推送的 `master`（历史备份）；`origin` 无凭据。
5. **未做干净环境构建验证**：本次发布未执行完整 `./gradlew build`（需联网下载 Minecraft 26.3 / Fabric 依赖）。源码树与本地开发工作区一致，`libs/` 编译期依赖齐备；建议后续用 CI 或本地构建复核。
6. **未配置 CI / Release / Tag**：仓库暂无 GitHub Actions、`v1.48.1` tag 与 Release（未附构建产物 jar）。可在构建验证通过后补充。

## 六、发布后校验证据（2026-11-29）

```
GET /repos/wan9fei/relay-survival
  full_name=wan9fei/relay-survival  private=False  default_branch=main

GET /repos/wan9fei/relay-survival/commits/main
  sha=d8a4e51702fc140599b35bfeef417c6fbab08039
  message=chore: initial public release v1.48.1
  author=JHJack <wan9fei@163.com>     （与本地 git rev-parse HEAD 一致）

GET /repos/wan9fei/relay-survival/git/trees/main?recursive=1
  首次推送 167 entries（127 个文件 + 40 个目录）；加入本证据文件后 168 entries（128 个文件）  truncated=False
  未发现调试日志 / docs/api / 补丁 / 缓存等不应公开的路径（0 处）
```

---

*本文件由独立发布流程生成；如需修订发布策略（例如补充 CI、发布 Release、清理 `master` 本地历史），请同步更新本文件。*
