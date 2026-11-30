package com.jhjack.relay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 模组配置（config/relay-survival.json）。字段全部公开，Gson 直接读写。
 */
public class RelayConfig {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static RelayConfig INSTANCE;

    // ------------------------------------------------------------ 回合
    /** 每位玩家的基础操作时长（秒）。 */
    public int baseTurnSeconds = 600;
    /** 扣时惩罚的保底剩余时间（秒）。 */
    public int minRemainingSeconds = 10;
    /** 单个回合通过任务获得的净时间奖励上限（秒）。 */
    public int maxRewardSecondsPerTurn = 360;
    /** "下一位 +Xs" 的叠加上限（秒）。 */
    public int maxBonusForNextTurnSeconds = 180;
    /** 交接时是否把背包/装备交给下一位（共享角色模式）。 */
    public boolean handoverInventory = true;
    /** 快捷栏偏好（v1.48.2）：下一位接力者处于旁观时，允许按 E 预调整物品栏顺序并于交接时应用。 */
    public boolean hotbarPreferenceEnabled = true;
    /** 交接时是否把经验等级交给下一位。 */
    public boolean handoverXp = true;
    /** 交接时把下一位传送到交接点（同维度）。 */
    public boolean teleportNextToHandover = true;
    /** 交接时清除下一位身上的状态效果。 */
    public boolean clearEffectsOnHandover = true;
    /** 非当前回合玩家强制进入旁观模式。 */
    public boolean forceSpectatorForOthers = true;
    /** 旁观模式玩家与生存模式玩家的最大距离（格）；超过会被直接传送回生存玩家身边。0 = 关闭。 */
    public int spectatorLeashRadius = 32;

    /**
     * 旁观玩家牵引总开关（v1.48.0，默认 {@code true}）。
     *
     * <p>{@code false} = 所有模式的旁观牵引全部关闭（旁观者想去哪去哪）。
     * 界面里叫「旁观玩家牵引至生存玩家：是/否」。
     */
    public boolean spectatorLeashEnabled = true;

    /**
     * 「牵引距离最右侧 = 无上限」的哨兵值（v1.48.0）。
     *
     * <p>界面滑块范围 8–256，拖到最右（256）表示**不做距离限制**：
     * 只要同维度有生存玩家就不传送（等价于"永远算在范围内"）。
     */
    public static final int LEASH_RADIUS_UNLIMITED = 256;

    /**
     * 「设置界面配置串」的结构版本号（v1.48.0）。
     *
     * <p>每次增删 {@link #respawnCfg()} 里的项都要 +1。客户端与它不一致时会提示"版本不匹配"，
     * 免得因为索引错位而把设置显示成默认值（这是"重开界面回退默认值"的常见来源：两端版本不一样）。
     */
    public static final int SETUP_CFG_VERSION = 49;
    /** 任务缩放的基准回合时长（秒）：以 10min 为基准，x min 的回合按 x/10 缩放任务。 */
    public int taskScaleReferenceSeconds = 600;
    /** 是否按回合时长缩放任务（数量/时限/加时/惩罚）。 */
    public boolean scaleTasksByTurnLength = true;
    /** 交接前播放的倒计时秒数（每秒一声提示音，结束时一声提示音）。 */
    public int handoverCountdownSeconds = 5;
    /** 接力者/下一位掉线后的等待期秒数（期间 tick freeze）。 */
    public int disconnectWaitSeconds = 300;

    // ------------------------------------------------------------ 任务
    /**
     * 任务系统总开关（v1.41.9，默认 {@code true}）。
     *
     * <p>关掉之后：**不再给任何队伍派发主线 / 突发任务**，HUD 的任务板块也随之隐藏；
     * 赛点、计时、交接、奖励、无敌等其它机制不受影响。感染队本来就不发任务，与这个开关无关。
     * 设置界面 ① 里的「任务系统」按钮可随时切换，保存后立刻生效。
     */
    public boolean tasksEnabled = true;
    /** 每回合安排的任务数量（当前版本固定为 1：常规任务与结算任务里随机挑一个）。 */
    public int normalTasksPerTurn = 1;
    /** 一个回合内触发突发任务的概率（0~1）。 */
    public double suddenTaskChance = 0.40;
    /** 突发任务触发时刻的范围（回合进度比例）。 */
    public double suddenTaskWindowStart = 0.25;
    public double suddenTaskWindowEnd = 0.70;

    // ------------------------------------------------------------ 聊天
    /**
     * 按"游戏模式"隔离聊天：<b>单向导通</b>——
     * 生存模式玩家的发言所有人都能看到；旁观模式玩家的发言只有旁观者能看到。
     * （系统播报不受影响。）
     */
    public boolean isolateChatByGameMode = true;
    /** 是否连私聊（/msg、/tell、/w）一起隔离。 */
    public boolean isolatePrivateMessages = true;
    /**
     * 旁观模式消息隔离（v1.46.0，默认 {@code true}）。
     *
     * <p>{@code true} = 旁观模式玩家的发言**只有旁观者能看到**（接力者看不到）；
     * {@code false} = 关闭这一层，**接力者也能看到旁观者的发言**（生存发言本来就人人可见）。
     *
     * <p>只在 {@link #isolateChatByGameMode} 打开时才有意义；私聊同样套用这条规则。
     */
    public boolean isolateSpectatorChat = true;

    // ------------------------------------------------------------ HUD
    /** HUD 距屏幕右上角的偏移。 */
    public int hudOffsetX = 4;
    public int hudOffsetY = 4;
    /** 旁观者是否也能看到 HUD。 */
    public boolean showHudForSpectators = true;
    /** HUD 整体缩放（1.0 = 原始大小，默认 0.6 ≈ 原来的 60%）。 */
    public float hudScale = 0.6f;

    // ------------------------------------------------------------ 目标
    /** 击杀末影龙后结束整局并播报统计。 */
    public boolean endOnDragonKill = true;
    /** 开局把所有人传送到同一个出生点并设定世界出生点。 */
    public boolean alignStartPositions = true;

    // ------------------------------------------------------------ 旁观小游戏
    /** 参加小游戏的门槛：距离自己的接力回合至少这么多秒（默认 1200 = 20 分钟）。 */
    public int minigameMinEtaSeconds = 1200;
    /** 谁是卧底：每人描述限时（秒），超时自动跳过。 */
    public int undercoverDescribeSeconds = 60;

    // ------------------------------------------------------------ 模式 / 感染模式
    /** 设置界面固化的模式：classic（普通通关）/ challenge（挑战赛）/ infection（感染模式）。 */
    public String gameMode = "classic";
    /** 挑战赛队伍数（2–4）。 */
    public int challengeTeams = 2;

    // ------------------------------------------------------------ Bingo 竞速模式（v1.42.0）
    /**
     * 开局时是否自动开始一局 Bingo（等价 {@code /bingo start}）。
     *
     * <p>关掉时：relay 只"接管"已经开始的 Bingo 对局，玩家需要自己先 {@code /bingo start}。
     */
    public boolean bingoAutoStart = true;
    /**
     * 是否把 Bingo 的结束条件改成「第一支获胜队伍出现即结束」（{@code EndWhen.FirstWin}）。
     *
     * <p>relay 自己也会盯着"某队完成 Bingo 卡"来判胜负，所以即使关掉这里也能正常结束，
     * 只是 Bingo 自己的对局可能继续跑。
     */
    public boolean bingoEndWhenFirstWin = true;
    /**
     * Bingo 开局超时（秒，v1.42.4，默认 60；0 = 永不取消）。
     *
     * <p>请求开局后这么久还没进入 PLAYING → **取消 relay 启动**并提示原因。
     * 典型场景：服务器里有 Carpet 假人（假人不发移动包，Bingo 会一直卡在 loading）。
     */
    public int bingoAbortIfNotStartedSeconds = 60;
    /**
     * Bingo 模式是否给假人"补移动包"（v1.42.6，默认 true）。
     *
     * <p>Carpet 假人不发移动包，而 Bingo 的 LOADING→PLAYING 判定要求"每名队员都发过移动包"；
     * 打开后 relay 会定期调用 Bingo 自己的 {@code onPlayerMove}，让假人能正常进局参与测试。
     */
    /**
     * Bingo 开局硬超时（秒，v1.43.2，默认 10；0 = 不强制）。
     *
     * <p>超过这个时间还没进入 PLAYING，relay **直接把状态置为 PLAYING**，保证"relay 开始 = Bingo 开始"，
     * 不会因为假人/客户端加载问题卡在 loading。
     */
    public int bingoForceStartSeconds = 10;
    public boolean bingoFakeMotionPump = true;

    /**
     * Bingo 模式的旁观牵引开关（v1.45.0，默认 {@code true}）。
     *
     * <p>{@code true} = 按「最近的**生存玩家**（不分队伍）」牵引：旁观者所在维度 {@code spectatorLeashRadius}
     * 格内有任何非旁观、未死亡的玩家就不动；否则传送到最近的生存玩家（同维度优先，本维度没有就跨维度兜底）。
     *
     * <p>{@code false} = **完全关闭** Bingo 的旁观牵引（旁观者想去哪去哪）。
     *
     * <p>注意：这**不是**"只拴本队接力者"——v1.42.0 ~ v1.44.0 的旧行为（拴本队接力者）已被本项取代。
     */
    public boolean bingoLeashSpectators = true;

    // ------------------------------------------------------------ Bingo 轮换补给（v1.47.0）
    /**
     * Bingo 模式：进行多少**轮**接力者轮换后仍未通关，就给当前接力者发放"轮换补给"（默认 3）。
     *
     * <p>{@code 0} = 关闭。轮数可用设置界面的**输入框**直接改（不是滑块）。
     */
    public int bingoSupplyAfterRounds = 3;

    /**
     * 轮换补给的物品清单（JSON 数组，**只记录物品、不记录槽位**）。
     *
     * <p>语义：
     * <ul>
     *   <li>空字符串（从没设置过）→ 用内置默认：**无法破坏的鞘翅 + 无限烟花火箭**
     *       （与感染模式 800 格追踪奖励完全同一件物品）；</li>
     *   <li>{@code []}（执行过 {@code /relay supply save} 但物品栏是空的）→ **不发放任何物品**
     *       （= 该功能关闭）。</li>
     * </ul>
     * 用 {@code /relay supply save} 保存、{@code /relay supply load} 取回修改。
     */
    public String bingoSupplyItemsJson = "";

    /** 补移动包的持续时间（秒，v1.42.6，默认 120，0 = 一直补）。 */
    public int bingoFakeMotionSeconds = 120;
    /** 感染模式：感染队回合秒数（默认 180 = 3 分钟）。 */
    public int infectionTurnSeconds = 180;
    /** 感染模式：感染队玩家最大生命值（默认 30）。 */
    public float infectionMaxHealth = 30.0f;
    /** 感染模式：感染队开局多少秒后才能移动（默认 60）。 */
    public int infectionFreezeSeconds = 60;
    /**
     * 感染模式：感染队开局失明持续多少秒（默认 60，v1.40.9）。
     *
     * <p>与 {@link #infectionFreezeSeconds} 分开：失明比冻结长就能"能动了但还看不见"，
     * 比冻结短则冻结期内就提前恢复视野。
     */
    public int infectionBlindSeconds = 60;

    // ------------------------------------------------------------ 感染者躯体（v1.31.0）
    /**
     * 感染者可操纵的躯体数量（1–4，默认 1 = 现在的单人接力）。
     * 2 时：观战者 → 躯体A，A 的操纵者 → 躯体B，B 的操纵者 → 观战。
     */
    public int infectedBodyCount = 1;

    // ------------------------------------------------------------ 动态血量上限（通关者，v1.30.0）
    /** 通关者基础血量上限 p（默认 20）。 */
    public float clearBaseMaxHealth = 20.0f;
    /** 每多一名范围内感染者，上限增加的 q（默认 10；0 = 关闭动态上限）。 */
    public float clearBonusMaxHealthPerInfector = 10.0f;
    /** 动态血量的判定半径 x（默认 20 格；0 = 关闭）。 */
    public double clearHealthRange = 20.0;

    // ------------------------------------------------------------ 感染者不完全死亡不掉落（v1.30.0）
    /** 判定半径 x：感染者距通关者多少格以内死亡才算（默认 20；0 = 关闭）。 */
    public double infectedDropRange = 20.0;
    /** 掉落百分比 y（默认 30；0 = 关闭）。 */
    public int infectedDropPercent = 30;
    /**
     * 感染者阵亡时损失的经验百分比（默认 50，0 = 关闭，v1.41.5）。
     *
     * <p>条件与「不完全死亡掉落」一致：被通关者击杀，或死亡时距通关者足够近。
     * 损失的经验值**直接加到通关队接力者身上**。
     */
    public int infectedXpLossPercent = 50;

    // ------------------------------------------------------------ 通关者不完全死亡掉落（v1.44.0）
    /**
     * 通关者（接力者）阵亡时**掉落**的物品百分比（默认 100 = 全部掉落，等同原版）。
     *
     * <p>语义与感染者的 {@link #infectedDropPercent} 一致：从背包里随机挑 {@code x%} 的槽位丢到地上。
     * 只有 {@code 100} 才是"原版行为"；小于 100 会开启 {@code keep_inventory=true}，由本模组手动执行掉落。
     * 四种模式都会生效。
     */
    public int clearDropPercent = 100;
    /**
     * 通关者阵亡**损失**的经验百分比（默认 100 = 全部损失，等同原版）。
     *
     * <p>同样只有 100 才是原版行为；小于 100 时由本模组按比例扣除（其余保留）。
     */
    public int clearXpLossPercent = 100;

    /**
     * 是否需要开 {@code keep_inventory}（= 不能交给原版自动处理"全掉/全损"）。
     *
     * <p>规则（v1.44.0）：通关者的掉落% 与经验% 都为 100 → 原版处理（{@code keep_inventory=false}）；
     * 感染模式还要再加上感染者那两项，**四项全 100** 才 false。
     *
     * @param infection 当前是不是感染模式（只有感染模式才把感染者的两项算进来）
     */
    public boolean needsPartialDeathKeep(boolean infection) {
        boolean clearFull = clearDropPercent >= 100 && clearXpLossPercent >= 100;
        if (!clearFull) {
            return true;
        }
        if (!infection) {
            return false;
        }
        return !(infectedDropPercent >= 100 && infectedXpLossPercent >= 100);
    }

    /** 通关者（接力者）皮肤是否显示为 Dream（需要客户端也装本 mod，默认开）。 */
    public boolean clearRunnerDreamSkin = true;

    /** 旁观者第二态「无法穿墙」总开关（客户端也需装本 mod，默认开）。 */
    public boolean solidSpectatorEnabled = true;
    /**
     * 旁观者第二态：两名接力者相距多少格以内时**所有旁观者强制撞墙**（默认 32，v1.41.1 可调）。
     *
     * <p>设 0 = 关闭这条「近距离交战」规则，只按「镜头锁着哪一队」判断。
     */
    public int solidSpectatorCloseRadius = 32;

    // ------------------------------------------------------------ 轮换无敌（v1.41.4）
    /**
     * 通关者（接力者）每次上手后的无敌秒数（默认 3，0 = 关闭，最大 20）。
     *
     * <p>无敌期间：**不会受到任何伤害**，但也**打不到其他玩家**（打生物照常）。用来防"刚接手就被人贴脸秒"。
     */
    public int clearGraceSeconds = 3;
    /** 感染者（躯体驾驶员）每次上手后的无敌秒数（默认 3，0 = 关闭，最大 20；只在感染模式生效）。 */
    public int infectionGraceSeconds = 3;

    // ------------------------------------------------------------ 感染模式 · 重生冷却（v1.20.0）
    /** 感染者重生基础等待秒数（默认 60）。 */
    public int infectionRespawnBaseSeconds = 60;
    /** 距离惩罚 x 的上限（默认 120，= 感染者重生点与通关者距离 0 格时）。 */
    public int infectionRespawnMaxBonusSeconds = 120;
    /** x 衰减到 0 的距离（格，默认 200）：距离 ≥ 该值 → x = 0。 */
    public int infectionRespawnRangeBlocks = 200;
    /** 通关者阵亡后，下一位重生接力前的等待秒数（默认 5）。 */
    public int clearRespawnDelaySeconds = 5;

    /**
     * 四个重生参数打包成一行（设置界面传输用，避开 {@code StreamCodec.composite} 最多 15 个字段的限制）：
     * {@code 基础秒数,x上限,衰减距离,通关者等待}。
     */
    public String respawnCfg() {
        // 13 项打包：4 项重生冷却 + 7 项高级参数 + 3 项开局限制（网络包字段数有上限，只能这样塞）
        //
        // v1.48.1：**最前面加版本前缀 `#v<版本>,`**，而不是给网络包再加一个字段 ——
        // 加字段会让"旧服务端 + 新客户端"直接解码崩溃（IndexOutOfBoundsException → 被踢出）。
        //
        // 现在字段数恒为 13，旧客户端收到带前缀的串只会 parseInt 失败 → 走默认值（安全降级），
        // 不会崩；新客户端能读到版本号并给出"版本不一致"提示。
        return "#v" + SETUP_CFG_VERSION + ","
                + infectionRespawnBaseSeconds + "," + infectionRespawnMaxBonusSeconds + ","
                + infectionRespawnRangeBlocks + "," + clearRespawnDelaySeconds + ","
                + infectedBodyCount + "," + (int) clearBaseMaxHealth + ","
                + (int) clearBonusMaxHealthPerInfector + "," + (int) clearHealthRange + ","
                + (int) infectedDropRange + "," + infectedDropPercent + ","
                + (clearRunnerDreamSkin ? 1 : 0) + ","
                + infectionFreezeSeconds + "," + infectionBlindSeconds + ","
                + (solidSpectatorEnabled ? 1 : 0) + "," + solidSpectatorCloseRadius + ","
                + rewardGrantsMax + "," + clearGraceSeconds + "," + infectionGraceSeconds + ","
                + infectedXpLossPercent + "," + (tasksEnabled ? 1 : 0) + ","
                + (bingoAutoStart ? 1 : 0) + "," + (bingoEndWhenFirstWin ? 1 : 0)
                // 第 22–23 项（v1.44.0）：通关者不完全死亡掉落 / 经验损失
                + "," + clearDropPercent + "," + clearXpLossPercent
                // 第 24 项（v1.46.0）：旁观模式消息隔离
                + "," + (isolateSpectatorChat ? 1 : 0)
                // 第 25 项（v1.47.0）：Bingo 轮换 N 轮后发放补给
                + "," + bingoSupplyAfterRounds
                // 第 26–27 项（v1.48.0）：旁观牵引开关 / 半径（256 = 无上限）
                + "," + (spectatorLeashEnabled ? 1 : 0) + "," + spectatorLeashRadius
                // 第 28–31 项：Bingo 专属项（设置界面不发送，保持服务端原值）
                + "," + bingoAbortIfNotStartedSeconds
                + "," + (bingoFakeMotionPump ? 1 : 0) + "," + bingoFakeMotionSeconds + "," + bingoForceStartSeconds
                // 第 32 项（v1.48.2）：快捷栏偏好开关
                + "," + (hotbarPreferenceEnabled ? 1 : 0);
    }

    /** 解析 {@link #respawnCfg()} 并写回字段（容错：解析不了的项保持原值）。 */
    public void applyRespawnCfg(String packed) {
        if (packed == null || packed.isBlank()) {
            return;
        }
        String body = packed;
        // v1.48.1：剥离版本前缀 `#v<版本>,`（旧格式没有前缀 → 原样解析，双端兼容）
        int offset = 0;
        int comma = packed.indexOf(',');
        if (packed.startsWith("#v") && comma > 0) {
            body = packed.substring(comma + 1);
        }
        String[] parts = body.split(",", -1);
        try {
            if (parts.length > 0) {
                infectionRespawnBaseSeconds = Math.max(0, Math.min(600, Integer.parseInt(parts[0].trim())));
            }
            if (parts.length > 1) {
                infectionRespawnMaxBonusSeconds = Math.max(0, Math.min(600, Integer.parseInt(parts[1].trim())));
            }
            if (parts.length > 2) {
                infectionRespawnRangeBlocks = Math.max(1, Math.min(2000, Integer.parseInt(parts[2].trim())));
            }
            if (parts.length > 3) {
                clearRespawnDelaySeconds = Math.max(0, Math.min(120, Integer.parseInt(parts[3].trim())));
            }
            // 第 5–10 项：高级参数（兼容旧配置：没有就保持原值）
            if (parts.length > 4) {
                infectedBodyCount = Math.max(1, Math.min(4, Integer.parseInt(parts[4].trim())));
            }
            if (parts.length > 5) {
                clearBaseMaxHealth = Math.max(1, Math.min(200, Integer.parseInt(parts[5].trim())));
            }
            if (parts.length > 6) {
                clearBonusMaxHealthPerInfector =
                        Math.max(0, Math.min(100, Integer.parseInt(parts[6].trim())));
            }
            if (parts.length > 7) {
                clearHealthRange = Math.max(0, Math.min(128, Integer.parseInt(parts[7].trim())));
            }
            if (parts.length > 8) {
                infectedDropRange = Math.max(0, Math.min(128, Integer.parseInt(parts[8].trim())));
            }
            if (parts.length > 9) {
                infectedDropPercent = Math.max(0, Math.min(100, Integer.parseInt(parts[9].trim())));
            }
            if (parts.length > 10) {
                clearRunnerDreamSkin = !"0".equals(parts[10].trim());
            }
            // 第 12–14 项（v1.40.9）：感染队冻结秒数 / 失明秒数 / 旁观者第二态总开关
            if (parts.length > 11) {
                infectionFreezeSeconds = Math.max(0, Math.min(600, Integer.parseInt(parts[11].trim())));
            }
            if (parts.length > 12) {
                infectionBlindSeconds = Math.max(0, Math.min(600, Integer.parseInt(parts[12].trim())));
            }
            if (parts.length > 13) {
                solidSpectatorEnabled = !"0".equals(parts[13].trim());
            }
            if (parts.length > 14) {
                solidSpectatorCloseRadius = Math.max(0, Math.min(128, Integer.parseInt(parts[14].trim())));
            }
            // 第 16–18 项（v1.41.4）：每次奖励个数上限、通关者/感染者轮换无敌秒数
            if (parts.length > 15) {
                rewardGrantsMax = Math.max(1, Math.min(3, Integer.parseInt(parts[15].trim())));
            }
            if (parts.length > 16) {
                clearGraceSeconds = Math.max(0, Math.min(20, Integer.parseInt(parts[16].trim())));
            }
            if (parts.length > 17) {
                infectionGraceSeconds = Math.max(0, Math.min(20, Integer.parseInt(parts[17].trim())));
            }
            // 第 19 项（v1.41.5）：感染者阵亡经验损失百分比
            if (parts.length > 18) {
                infectedXpLossPercent = Math.max(0, Math.min(100, Integer.parseInt(parts[18].trim())));
            }
            // 第 20 项（v1.41.9）：任务系统总开关
            if (parts.length > 19) {
                tasksEnabled = !"0".equals(parts[19].trim());
            }
            // 第 21–22 项（v1.42.0）：Bingo 自动开局 / 一旦有人赢就结束
            if (parts.length > 20) {
                bingoAutoStart = !"0".equals(parts[20].trim());
            }
            if (parts.length > 21) {
                bingoEndWhenFirstWin = !"0".equals(parts[21].trim());
            }
            // 第 23–24 项（v1.44.0）：通关者不完全死亡掉落 / 经验损失百分比
            if (parts.length > 22) {
                clearDropPercent = Math.max(0, Math.min(100, Integer.parseInt(parts[22].trim())));
            }
            if (parts.length > 23) {
                clearXpLossPercent = Math.max(0, Math.min(100, Integer.parseInt(parts[23].trim())));
            }
            // 第 25 项（v1.46.0）：旁观模式消息隔离
            if (parts.length > 24) {
                isolateSpectatorChat = !"0".equals(parts[24].trim());
            }
            // 第 26 项（v1.47.0）：Bingo 轮换 N 轮后发放补给（0 = 关闭）
            if (parts.length > 25) {
                bingoSupplyAfterRounds = Math.max(0, Math.min(99, Integer.parseInt(parts[25].trim())));
            }
            // 第 27–28 项（v1.48.0）：旁观牵引开关 / 半径（256 = 无上限）
            if (parts.length > 26) {
                spectatorLeashEnabled = !"0".equals(parts[26].trim());
            }
            if (parts.length > 27) {
                spectatorLeashRadius = Math.max(8, Math.min(LEASH_RADIUS_UNLIMITED,
                        Integer.parseInt(parts[27].trim())));
            }
            // 第 29 项（v1.42.4）：Bingo 开局超时秒数（0 = 永不取消）
            if (parts.length > 28 && !parts[28].trim().isEmpty()) {
                bingoAbortIfNotStartedSeconds = Math.max(0, Math.min(300, Integer.parseInt(parts[28].trim())));
            }
            // 第 30/31 项（v1.42.6）：假人补移动包开关与持续时间
            if (parts.length > 29 && !parts[29].trim().isEmpty()) {
                bingoFakeMotionPump = !"0".equals(parts[29].trim());
            }
            if (parts.length > 30 && !parts[30].trim().isEmpty()) {
                bingoFakeMotionSeconds = Math.max(0, Math.min(600, Integer.parseInt(parts[30].trim())));
            }
            // 第 32 项（v1.43.2）：Bingo 开局硬超时
            if (parts.length > 31 && !parts[31].trim().isEmpty()) {
                bingoForceStartSeconds = Math.max(0, Math.min(120, Integer.parseInt(parts[31].trim())));
            }
            // 第 33 项（v1.48.2）：快捷栏偏好开关
            if (parts.length > 32 && !parts[32].trim().isEmpty()) {
                hotbarPreferenceEnabled = !"0".equals(parts[32].trim());
            }
        } catch (NumberFormatException e) {
            RelayMod.LOGGER.warn("[RelaySurvival] 重生参数解析失败：{}", packed);
        }
    }

    // ------------------------------------------------------------ 高级参数打包（v1.33.0）
    /**
     * 把"设置界面里后加的那批参数"打包成一个字符串传给服务端
     * （网络包字段数有上限，所以和 respawnCfg 一样用逗号串）。
     *
     * <p>顺序：感染者躯体数, 通关者基础血量 p, 每名感染者加成的 q, 动态血量半径 x,
     * 感染者掉落判定半径 x, 感染者掉落百分比 y。
     */
    public String advancedCfg() {
        return infectedBodyCount + "," + (int) clearBaseMaxHealth + ","
                + (int) clearBonusMaxHealthPerInfector + "," + (int) clearHealthRange + ","
                + (int) infectedDropRange + "," + infectedDropPercent;
    }

    /** 解析 {@link #advancedCfg()} 并写回字段（容错）。 */
    public void applyAdvancedCfg(String packed) {
        if (packed == null || packed.isBlank()) {
            return;
        }
        String[] parts = packed.split(",");
        try {
            if (parts.length > 0) {
                infectedBodyCount = Math.max(1, Math.min(4, Integer.parseInt(parts[0].trim())));
            }
            if (parts.length > 1) {
                clearBaseMaxHealth = Math.max(1, Math.min(200, Integer.parseInt(parts[1].trim())));
            }
            if (parts.length > 2) {
                clearBonusMaxHealthPerInfector =
                        Math.max(0, Math.min(100, Integer.parseInt(parts[2].trim())));
            }
            if (parts.length > 3) {
                clearHealthRange = Math.max(0, Math.min(128, Integer.parseInt(parts[3].trim())));
            }
            if (parts.length > 4) {
                infectedDropRange = Math.max(0, Math.min(128, Integer.parseInt(parts[4].trim())));
            }
            if (parts.length > 5) {
                infectedDropPercent = Math.max(0, Math.min(100, Integer.parseInt(parts[5].trim())));
            }
        } catch (NumberFormatException e) {
            RelayMod.LOGGER.warn("[RelaySurvival] 高级参数解析失败：{}", packed);
        }
    }

    // ------------------------------------------------------------ 通关队奖励（见 docs/感染模式奖励.md）
    /** 完成任务后"增加操作时长"的概率（默认 50）。 */
    public int rewardTimeChance = 50;
    /** 完成任务后"获得随机奖励"的概率（默认 80）；若 x+y<100 则开局时改为 100-x。 */
    public int rewardItemChance = 80;
    /** 奖励发放后多少分钟未使用即失效（默认 10）。 */
    public int rewardExpireMinutes = 10;
    /**
     * 奖励过期时间的滑块上限（分钟）：设置界面把滑块拖到最右侧（= 这个值）时视为**永久**，
     * 奖励一直保留到被消耗为止（v1.41.4）。
     */
    public static final int REWARD_EXPIRE_PERMANENT_AT = 30;
    /**
     * 单次获得随机奖励的**个数上限**（1–3，默认 3，v1.41.4）：
     * 每次完成任务 / 击杀感染者，随机发 1 ~ 该值 个奖励。
     */
    public int rewardGrantsMax = 3;

    /** 奖励是否"永久有效，直到被消耗"（设置界面把过期滑块拖到最右）。 */
    public boolean rewardIsPermanent() {
        return rewardExpireMinutes >= REWARD_EXPIRE_PERMANENT_AT;
    }
    /** 击杀感染者获得奖励的冷却（分钟，默认 x/2 = 5）。 */
    public int rewardKillCooldownMinutes = 5;
    /** "时长奖励"每次给多少秒操作时长（默认 60）。 */
    public int rewardTimeBonusSeconds = 60;

    // ------------------------------------------------------------ 感染队追踪（指南针 + 距离越远越强）
    /** 是否给感染队发追踪指南针（针尖指向通关队接力者）。 */
    public boolean trackingCompassEnabled = true;
    /** 是否启用"距离越远越强"的距离档位（200/400/600/800 格）。 */
    public boolean trackingTiersEnabled = true;
    /** 是否启用 800 格以外的「无法破坏的鞘翅 + 无限烟花」（自动发放，可在设置界面开关）。 */
    public boolean elytraRewardEnabled = true;
    /** 通关队初始装备（JSON 字符串，含槽位；空 = 用内置默认装备）。 */
    public String infectionKitJson = "";

    public static RelayConfig get() {
        if (INSTANCE == null) {
            INSTANCE = load();
        }
        return INSTANCE;
    }

    public static RelayConfig load() {
        Path path = FabricLoader.getInstance().getConfigDir().resolve("relay-survival.json");
        RelayConfig config = new RelayConfig();
        if (Files.exists(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                RelayConfig loaded = GSON.fromJson(reader, RelayConfig.class);
                if (loaded != null) {
                    config = loaded;
                }
            } catch (Exception e) {
                RelayMod.LOGGER.warn("[RelaySurvival] 配置读取失败，使用默认值", e);
            }
        }
        INSTANCE = config;
        config.save();
        return config;
    }

    public void save() {
        Path path = FabricLoader.getInstance().getConfigDir().resolve("relay-survival.json");
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                GSON.toJson(this, writer);
            }
        } catch (IOException e) {
            RelayMod.LOGGER.warn("[RelaySurvival] 配置写入失败", e);
        }
    }
}
