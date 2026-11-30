package com.jhjack.relay.net;

/**
 * HUD 显示数据（服务端算好，客户端只负责画）。
 * 用 Gson 序列化成 JSON 字符串塞进单个自定义包，避免多字段编解码出错。
 */
public class HudData {
    /** 游戏是否进行中。 */
    public boolean active;
    /** 结束/未开始时的提示。 */
    public String idleHint = "";

    public String runnerName = "";
    public int remainingSeconds;
    /** 本回合总时长（计时进度条用）。 */
    public int turnTotalSeconds = 600;
    /** 当前总用时文字（IGT: 00:09.733）——服务端基准，客户端会用本地时间插值到每帧。 */
    public String igtText = "";
    /** 基准值（毫秒）与"是否还在走表"，供客户端插值。 */
    public long igtMillis;
    public boolean igtRunning;
    /** true = 只显示对手信息（观看别的队伍时，隐藏计时器与任务板块）。 */
    public boolean hideTimer;
    public int totalTurnSeconds;
    public int round;
    public int turnNumber;
    public int index;
    public int playerCount;
    public boolean paused;

    /** 交接前的 5 秒倒计时。 */
    public boolean countdown;
    /** true = 开局倒计时（"N 秒后开始"），false = 回合末交接倒计时（"N 秒后交接"）。 */
    public boolean countdownStart;
    public int countdownSeconds;
    public int globalStartSeconds;
    public int infectionDepartureSeconds;
    public int suddenArrivalSeconds;
    public boolean soloDimensionTimer;
    /** 掉线等待期（tick freeze）。 */
    public boolean waiting;
    public int waitingSeconds;
    public String waitingFor = "";
    public boolean waitingForDroppedRunner;

    // ---- 接力头像条（上一位 / 当前 / 下一位）----
    public String prevName = "";
    public String prevUuid = "";
    public String runnerUuid = "";
    /** 是否启用「通关者皮肤显示为 Dream」（总开关，保留兼容）。 */
    public boolean dreamSkin;
    /**
     * Dream 皮肤的**目标玩家 UUID**（v1.40.9）：只有"通关队当前接力者"会被换成 Dream，
     * 空字符串 = 不替换。以前客户端用 {@code runnerUuid} 推断，会让感染队驾驶员把自己看成了 Dream。
     */
    public String dreamSkinTarget = "";
    /** 该玩家当前是否处于旁观者第二态「无法穿墙」（客户端据此把 noPhysics 保持为 false）。 */
    public boolean solidSpectator;
    public String nextName = "";
    public String nextUuid = "";
    /** 当前玩家（作为下一棒旁观者）是否允许按 E 预调整物品栏顺序作为交接偏好。 */
    public boolean hotbarPrefEditable;

    // ---- 针对"看到这块 HUD 的这名玩家"的信息 ----
    /** 距离轮到自己还剩几名玩家（-1 = 不在队列）。 */
    public int queueAhead = -1;
    /** 预计还要多久轮到自己（秒，粗略估算）。 */
    public int queueEtaSeconds = -1;

    public int completedTasks;
    public int failedTasks;
    public int earnedSeconds;

    /** 当前接力者身上的"通关队奖励"（冒号前的两个字，如 避火 / 扭曲×3）。 */
    public String[] rewards = new String[0];

    // ---- 重生冷却（感染模式）----
    /** 距离重生还剩多少秒（0 = 不在冷却中）。 */
    public int respawnSeconds;
    /** 本次冷却的总秒数（HUD 进度条用）。 */
    public int respawnTotalSeconds;
    /** 重生提示文字（死亡界面 / HUD 用）。 */
    public String respawnHint = "";
    /** 队友正在等重生：队友名字 + 剩余秒数（0 = 没有）。 */
    public String teammateRespawnName = "";
    public int teammateRespawnSeconds;

    // ---- 感染者躯体死亡冷却（v1.32.0：每具躯体一个板块，接力计时不再被替换）----
    /** 每具正在冷却的躯体的"死亡者名字"。 */
    public String[] bodyDeathNames = new String[0];
    /** 对应剩余秒数与总秒数（进度条用）。 */
    public int[] bodyDeathSeconds = new int[0];
    public int[] bodyDeathTotal = new int[0];
    /** 感染者接力顺序：每具躯体一个头像 UUID + 名字 + 是否"在场"（不透明）。 */
    public String[] bodyAvatars = new String[0];
    public String[] bodyAvatarNames = new String[0];
    public boolean[] bodyAvatarActive = new boolean[0];

    /** 常规任务。 */
    public boolean hasTask;    public String taskName = "";
    public String taskDesc = "";
    /** 实时进度文字（如 "3/5"、"y=63 / 140"）。 */
    public String taskProgress = "";
    /** 任务代号（如 EXP-012）与数值进度（完成度进度条用）。 */
    public String taskCode = "";
    public int taskCurrent = -1;
    public int taskTarget = -1;
    public int taskRemainingSeconds = -1;
    public int taskTotalSeconds = -1;
    public boolean taskIsEnd = false;
    public String reward = "";
    public String penalty = "";

    /** 突发任务。 */
    public boolean hasSudden;
    public String suddenName = "";
    public String suddenDesc = "";
    public String suddenProgress = "";
    public String suddenCode = "";
    public int suddenCurrent = -1;
    public int suddenTarget = -1;
    public int suddenRemainingSeconds = -1;
    public int suddenTotalSeconds = -1;
    public String suddenReward = "";
    public String suddenPenalty = "";

    /** 结算任务（可能多个）。 */
    public String[] endTasks = new String[0];

    /** 其他提示（下一位加时等）。 */
    public String footer = "";

    // ---- 挑战赛模式 ----
    /** 是否挑战赛模式。 */
    public boolean challenge;
    /** 本队队名（经典模式为空）。 */
    public String teamName = "";
    /** 对手概况（队名 + 剩余时间 / 是否已击杀末影龙）。 */
    public String opponents = "";
    /** 对手队当前接力者（HUD 上显示头像 + 名字）。 */
    public String opponentName = "";
    public String opponentUuid = "";
}
