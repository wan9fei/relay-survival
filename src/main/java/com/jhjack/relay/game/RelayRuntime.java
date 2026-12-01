package com.jhjack.relay.game;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.RelayMod;
import com.jhjack.relay.net.HudData;
import com.jhjack.relay.net.RelayNetworking;
import com.jhjack.relay.task.RelayTasks;
import com.jhjack.relay.task.ReqType;
import com.jhjack.relay.task.Reward;
import com.jhjack.relay.task.RewardKind;
import com.jhjack.relay.task.TaskDefinition;
import com.jhjack.relay.task.TaskKind;
import com.jhjack.relay.task.TaskEvaluator;
import com.jhjack.relay.util.RelaySupport;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * 接力生存的核心状态机（服务端权威）。
 */
public final class RelayRuntime {

    public enum Phase {
        /** 未开始。 */
        IDLE,
        /** 回合进行中。 */
        RUNNING,
        /** 管理员暂停。 */
        PAUSED,
        /** 交接前的 5 秒倒计时。 */
        COUNTDOWN,
        /** 接力者（或下一位）掉线后的等待期：tick freeze。 */
        WAITING,
        /** 已通关。 */
        FINISHED
    }

    /** 所属管理器（负责服务端引用、广播、聊天隔离、胜负判定等跨队事务）。 */
    private final RelayGame manager;
    /** 队伍序号（经典模式固定 0）。 */
    private final int teamIndex;
    /** 队伍名（经典模式为"全员"）。 */
    private final String teamName;
    /** 本队三个维度的 key。 */
    private final ResourceKey<Level> overworldDim;
    private final ResourceKey<Level> netherDim;
    private final ResourceKey<Level> endDim;

    private final Random random = new Random();

    private MinecraftServer server;
    private Phase phase = Phase.IDLE;

    private final List<UUID> order = new ArrayList<>();
    private final Map<UUID, PlayerStats> stats = new LinkedHashMap<>();
    private int index;
    private int round = 1;
    private int turnNumber;

    private int remainingTicks;
    private int soloHudTicks, soloHudTotal, soloHudLastCue = -1;

    /** Gameplay owns this optional dimension timer; it may also run alongside /relay start. */
    public boolean updateSoloDimensionTimer(int remainingTicks, int totalTicks, boolean cue) {
        if (totalTicks <= 0 || remainingTicks < 0 || manager == null
                || order.size() != 1 || !isRunning()) {
            soloHudTotal = 0;
            soloHudLastCue = -1;
            return false;
        }
        int previous = CountdownClock.seconds(soloHudTicks);
        if (remainingTicks > soloHudTicks || soloHudTotal != totalTicks) soloHudLastCue = -1;
        boolean refresh = previous != CountdownClock.seconds(remainingTicks) || soloHudTotal != totalTicks;
        soloHudTicks = remainingTicks;
        soloHudTotal = totalTicks;
        int seconds = CountdownClock.seconds(remainingTicks);
        if (cue && CountdownClock.audible(seconds) && soloHudLastCue != seconds) {
            soloHudLastCue = seconds;
            CountdownCue.play(currentRunner(), seconds, null); // caller supplies unmodded visual fallback
        }
        if (refresh && server != null) {
            for (ServerPlayer p : onlineMembers()) RelayNetworking.sendHud(p);
        }
        return true;
    }
    private int turnTotalTicks;
    private int bonusPool;
    private final List<Reward> pendingNextEffects = new ArrayList<>();
    private int rewardEarnedThisTurn;
    private int hudCountdown;

    private TaskInstance normalTask;
    private TaskInstance suddenTask;
    private final List<TaskInstance> endTasks = new ArrayList<>();
    private int suddenTriggerTick = -1;
    private boolean suddenSpawned;
    /** 突发任务前的 5 秒提示倒计时（剩余秒数，0 = 未在倒计时）。 */
    private int suddenCountdownTicks;
    private int suddenCountdownLast = -1;
    /** 倒计时期间就抽好、提前显示在 HUD 上的突发任务定义。 */
    private TaskDefinition pendingSuddenDef;
    /** 本轮总用时（毫秒，IGT）：只在游戏进行且未暂停/未冻结时累加，杀龙后停止。 */
    private long runTimeMs;
    private long runTimeStartNanos = -1L;
    private boolean runTimeStopped;
    private final Set<Integer> suddenUsedThisTurn = new HashSet<>();
    private final Set<Integer> usedNormalThisRound = new HashSet<>();
    /** /relay debug offlinenext 插入的假玩家（等待期结束时清理）。 */
    private final Set<UUID> debugOfflineIds = new HashSet<>();

    private Vec3 handoverPos;
    private ResourceKey<Level> handoverDim = Level.OVERWORLD;
    /** 本队是否已经击杀自己的末影龙。 */
    private boolean finished;
    /** 是否是玩家手动 /relay pause 暂停的（用于区分"误判暂停"并自动恢复）。 */
    private boolean pausedByCommand;

    /** 本队回合秒数覆盖（&lt;=0 表示用配置里的全局值）。感染模式给感染队用。 */
    public int turnSecondsOverride = -1;
    /** 本队是否发放任务（感染队不发任务）。 */
    public boolean tasksEnabled = true;

    /** 本队是不是"感染队"（感染模式里那支不发任务、按躯体轮换的队伍）。 */
    public boolean isInfectionSide() {
        return manager != null && manager.isInfection() && manager.infectionTeam() == this;
    }

    /**
     * 本队**应该**发任务吗：全局开关开 + 不是感染队 + 不是 Bingo 模式。
     *
     * <p>Bingo 模式的"目标"就是完成 Bingo 卡，再塞 relay 任务只会互相干扰，所以那里不发任务
     * （设置界面的「任务系统」开关在 Bingo 模式下同样不生效）。
     */
    private boolean tasksWanted() {
        return RelayConfig.get().tasksEnabled
                && !isInfectionSide()
                && (manager == null || !manager.isBingo());
    }

    /**
     * 按「全局开关 + 是不是感染队」刷新本队是否发任务（开局 / 读配置 / 设置界面改动时调用）。
     *
     * <p>关掉时把已排上的主线、突发、结算任务一起清空，HUD 的任务板块随之消失。
     */
    public boolean refreshTasksEnabled() {
        boolean want = tasksWanted();
        if (want == tasksEnabled) {
            return false;
        }
        tasksEnabled = want;
        if (!want) {
            normalTask = null;
            suddenTask = null;
            endTasks.clear();
            pendingSuddenDef = null;
            suddenSpawned = true;
            suddenTriggerTick = -1;
            suddenCountdownTicks = 0;
        }
        RelayMod.LOGGER.info("[RelaySurvival][{}] 任务系统 → {}", teamName, want ? "启用" : "关闭");
        return true;
    }
    /** 开局移动锁定：>0 时本队成员被强制旁观（不能移动/攻击），每 tick 递减。 */
    public int moveLockTicks;
    /**
     * 开局失明剩余 tick（v1.40.9）：与移动锁定分开计时——
     * 冻结结束后失明可以再持续一会儿（{@code infectionBlindSeconds} 可配）。
     */
    private int blindTicksLeft;
    /** 开局移动锁定的锚点（每个成员一个），防止旁观者飞走。 */
    private final Map<UUID, Vec3> lockAnchors = new LinkedHashMap<>();
    private final Map<UUID, ResourceKey<Level>> lockAnchorDims = new LinkedHashMap<>();

    // ---- 队伍重生点（v1.26.4）
    /**
     * 本队的**重生点**：感染队记一个、通关队记一个。
     *
     * <p>规则：队友没有自己的床/重生锚（或者床被挖了）时，就重生到这里。
     * 所以"通关者 A 在远处阵亡 → 交棒给 B → B 重生到**通关者的重生点**"，
     * 而"A 加入感染队后死亡 → 重生到**感染者的重生点**"。
     */
    private ResourceKey<Level> respawnDim;
    private Vec3 respawnPos;

    /** 记录本队的重生点（开局时用本队集合点，之后可用 {@code /relay respawnpoint set} 改）。 */
    public void recordRespawnPoint(ResourceKey<Level> dim, Vec3 pos) {
        if (pos == null) {
            return;
        }
        this.respawnDim = dim != null ? dim : overworldDim;
        this.respawnPos = pos;
        RelayMod.LOGGER.info("[RelaySurvival][{}] 队伍重生点已记录：{} {}",
                teamName, this.respawnDim.identifier(), pos);
    }

    public ResourceKey<Level> respawnDim() {
        return respawnDim;
    }

    public Vec3 respawnPos() {
        return respawnPos;
    }

    /** 赛点：通关队只剩 1 人时为 true（不再派发任务，改给永久抗性提升 I）。 */
    public boolean matchPoint;
    // Renewable lease: a disconnected player or an effect restored from a snapshot cannot carry
    // an infinite match-point buff into a later game. Never remove another source's resistance.
    private UUID matchResistanceOwner;
    private net.minecraft.world.effect.MobEffectInstance matchResistance;
    private static final int MATCH_RESISTANCE_TICKS = 40;
    /** 赛点 2：通关队接力者已进入末地。 */
    public boolean matchPointEnd;
    /** 赛点 title 是否已经放过（只放第一次）。 */
    private boolean matchTitleShown;
    /**
     * 任务调试沙盒（{@code /relay task <编号>} 在开局前使用）：
     * 只把这名玩家当作"当前接力者"来单独试一个任务的判定，<b>不做</b>开局动作
     * （不传送、不改游戏模式、不进计分板队伍、不计时、不安排突发任务、不触发赛点）。
     */
    public boolean debugSandbox;

    // ---- 重生冷却（感染模式）
    /** 剩余冷却 tick（>0 = 本队正在等某人重生：接力倒计时与任务计时全部暂停）。 */
    private int respawnPauseTicks;
    /** 冷却结束后是否要自动交棒（接力者被淘汰时用）。 */
    private boolean pendingHandoverAfterRespawn;
    /** 被淘汰的接力者与其角色快照（交接时把角色交给下一位）。 */
    private UUID pendingEliminatedFrom;
    private CharacterSnapshot pendingEliminatedSnapshot;
    private String pendingHandoverReason = "接力者阵亡，交给下一位";

    /** 本队是否处于重生冷却中（接力倒计时暂停）。 */
    public boolean isRespawnPaused() {
        return respawnPauseTicks > 0;
    }

    public int respawnPauseSeconds() {
        return (respawnPauseTicks + 19) / 20;
    }

    /** 进入重生冷却：本队接力倒计时暂停若干秒。 */
    public void beginRespawnPause(int seconds) {
        respawnPauseTicks = Math.max(respawnPauseTicks, Math.max(0, seconds) * 20);
    }

    /** 直接设定重生冷却剩余秒数（0 = 结束冷却）；用于"多人同时等重生"时取最大值同步。 */
    public void setRespawnPause(int seconds) {
        respawnPauseTicks = Math.max(0, seconds) * 20;
    }

    /** 进入重生冷却，并在冷却结束时把角色交给"当时的下一位"（接力者被淘汰时用）。 */
    public void beginEliminatedHandover(ServerPlayer deadRunner, int seconds, String reason) {
        pendingEliminatedFrom = deadRunner != null ? deadRunner.getUUID() : null;
        pendingEliminatedSnapshot = deadRunner != null ? snapshotOf(deadRunner) : null;
        // 他这一轮的任务作废（感染模式本来也没有惩罚）
        normalTask = null;
        suddenTask = null;
        endTasks.clear();
        pendingHandoverAfterRespawn = true;
        if (reason != null && !reason.isEmpty()) {
            pendingHandoverReason = reason;
        }
        beginRespawnPause(seconds);
        RelayMod.LOGGER.info("[RelaySurvival][{}] 接力者被淘汰：{} 秒后把角色交给下一位（快照已冻结）",
                teamName, seconds);
    }

    /**
     * 淘汰交接：把角色（位置/背包/装备/经验）交给"当前 index 指向的那位"。
     *
     * <p>关键点：被淘汰者已经从 order 里移除，{@code index} 已经指向下一位，
     * 所以这里必须<b>显式</b>指定接手人（{@code handover(prev, next)}），
     * 不能走 {@code endTurn()}——那会再前进一位，把 b 的回合直接跳给 c。
     */
    private void finishEliminatedHandover() {
        ServerPlayer next = currentRunner();
        if (next == null) {
            phase = Phase.PAUSED;
            return;
        }
        ServerPlayer source = pendingEliminatedFrom != null && server != null
                ? server.getPlayerList().getPlayer(pendingEliminatedFrom) : null;
        outgoingSnapshot = pendingEliminatedSnapshot;
        pendingEliminatedSnapshot = null;
        pendingEliminatedFrom = null;
        phase = Phase.RUNNING;
        handover(source, next);
        // 位置规则（不可配置）：接手的人**只在自己的重生点**出现，绝不在上一个通关者的死亡点。
        Vec3 own = RelayGame.get().placeAtOwnRespawn(next);
        if (own != null) {
            handoverPos = own;
            handoverDim = next.level().dimension();
        }
        if (phase == Phase.RUNNING || phase == Phase.PAUSED || phase == Phase.COUNTDOWN) {
            phase = Phase.RUNNING;
            startTurn();
        }
    }

    /** 强制结束冷却（整局结束时用）。 */
    public void clearRespawnPause() {
        respawnPauseTicks = 0;
        pendingHandoverAfterRespawn = false;
    }

    /**
     * 开局锁定本队 movement 若干秒（感染队用）：期间强制旁观 + 持续失明 + 每秒拉回原位，
     * 结束后恢复。
     */
    public void lockMovement(int seconds) {
        moveLockTicks = Math.max(moveLockTicks, Math.max(0, seconds) * 20);
        // 失明时长独立可配（默认与冻结同为 60 秒；配大一点 = 冻结束之后还能短暂失明）
        int blindSeconds = Math.max(0, RelayConfig.get().infectionBlindSeconds);
        blindTicksLeft = Math.max(blindTicksLeft, Math.max(Math.max(0, seconds), blindSeconds) * 20);
        lockAnchors.clear();
        lockAnchorDims.clear();
        for (ServerPlayer p : onlineMembers()) {
            lockAnchors.put(p.getUUID(), p.position());
            lockAnchorDims.put(p.getUUID(), p.level().dimension());
        }
        RelayMod.LOGGER.info("[RelaySurvival][{}] 移动锁定 {} 秒 / 失明 {} 秒（{} 人，锚点已记录）",
                teamName, seconds, Math.max(seconds, blindSeconds), lockAnchors.size());
    }

    /** 本队是否处于开局移动锁定中（感染队前 60 秒）。 */
    public boolean isMovementLocked() {
        return moveLockTicks > 0;
    }

    // ---- 感染者躯体（v1.31.0 模型；本轮先落地数据结构与自检）
    private final List<InfectedBody> bodies = new ArrayList<>();
    /** 本队可用躯体数量（默认 1 = 单人接力）。 */
    public int bodyCount = 1;
    /** 多躯体：掉线驾驶员 UUID → 他当时驾驶的躯体编号（重进时立刻绑回并还原状态；可以有多个）。 */
    private final Map<UUID, Integer> droppedBodies = new LinkedHashMap<>();
    /**
     * 每名玩家的「躯体驾驶统计」（v1.41.3）——用于"最少驾驶优先 + 同躯体禁止连任"的调度：
     * 谁开得最少谁先上，谁上一回合刚开过这具躯体就先跳过，保证没人能长期霸占某一具躯体。
     */
    private static final class DriveStats {
        /** 累计驾驶回合数。 */
        int turns;
        /** 最近一次驾驶的回合号（-1 = 从没开过）。 */
        int lastTurn = -1;
        /** 最近一次驾驶的躯体编号（-1 = 从没开过）。 */
        int lastBody = -1;
        /** 在该躯体上连续驾驶的回合数。 */
        int bodyRun;
    }

    private final Map<UUID, DriveStats> driveStats = new java.util.HashMap<>();

    /** 按编号找躯体（找不到返回 null）。 */
    public InfectedBody bodyById(int id) {
        for (InfectedBody body : bodies) {
            if (body.id == id) {
                return body;
            }
        }
        return null;
    }

    /** 给"没有驾驶员"的躯体补人（从在线且尚未驾驶其它躯体的队员里挑）。 */
    public void reassignBodies() {
        if (bodyCount <= 1 || bodies.isEmpty() || server == null) {
            return;
        }
        java.util.Set<UUID> used = new java.util.HashSet<>();
        for (InfectedBody body : bodies) {
            if (body.controller != null) {
                used.add(body.controller);
            }
        }
        for (InfectedBody body : bodies) {
            if (body.controller != null) {
                continue;
            }
            for (UUID id : order) {
                if (used.contains(id)) {
                    continue;
                }
                ServerPlayer p = playerOf(id);
                if (p == null || p.hasDisconnected()) {
                    continue;
                }
                body.controller = id;
                used.add(id);
                RelayMod.LOGGER.info("[RelaySurvival][{}] 躯体#{} 补上驾驶员 {}", teamName, body.id,
                        p.getName().getString());
                break;
            }
        }
        applyBodies();
        RelayNetworking.broadcastHud();
    }

    /**
     * 躯体归属兜底检查（v1.41.1，每 20 tick）：<b>每具躯体只能有一个驾驶员，一个人也只能占一具躯体</b>。
     *
     * <p>只要发现"同一个人占了两具躯体"或"驾驶员已经离线"就把那份占用交还，再交给 {@link #reassignBodies()}
     * 重新补位。用来兜住"某一具躯体被同一个玩家一直霸占、怎么轮换都不变"的情况
     * （多半是死亡兜底里强制绑定到 {@code bodies.get(0)} 把别人的躯体抢走了）。
     */
    private void tickBodyIntegrity() {
        if (bodyCount <= 1 || bodies.isEmpty() || server == null) {
            return;
        }
        boolean changed = false;
        java.util.Set<UUID> seen = new java.util.HashSet<>();
        for (InfectedBody body : bodies) {
            if (body.controller == null) {
                continue;
            }
            ServerPlayer p = playerOf(body.controller);
            if (p == null || p.hasDisconnected()) {
                RelayMod.LOGGER.info("[RelaySurvival][{}] 躯体#{} 的驾驶员已离线，交还给轮换", teamName, body.id);
                body.controller = null;
                changed = true;
                continue;
            }
            if (!seen.add(body.controller)) {
                RelayMod.LOGGER.warn("[RelaySurvival][{}] {} 同时占了多具躯体，已交还躯体#{}",
                        teamName, p.getName().getString(), body.id);
                body.controller = null;
                changed = true;
            }
        }
        if (changed) {
            reassignBodies();
        }
    }

    /**
     * 给非 0 号躯体挑驾驶员（v1.41.3）：候选 = 在线且本轮还没被其它躯体占用的成员；
     * 先排除"上一回合刚开过这具躯体"的人（**同一躯体禁止连任**，没人可选时自动放开），
     * 再按 ① 累计驾驶回合最少 ② 最久没上车 ③ 队列里靠前（离接力者近）取第一。
     */
    private UUID pickBodyDriver(int bodyId, java.util.List<UUID> others,
                                java.util.Set<UUID> assignedThisTurn) {
        java.util.List<UUID> cand = new java.util.ArrayList<>();
        for (UUID id : others) {
            if (!assignedThisTurn.contains(id)) {
                cand.add(id);
            }
        }
        if (cand.isEmpty()) {
            return null;
        }
        java.util.List<UUID> fresh = new java.util.ArrayList<>();
        for (UUID id : cand) {
            DriveStats st = driveStats.get(id);
            boolean justHadIt = st != null && st.lastBody == bodyId && st.lastTurn == turnNumber - 1;
            if (!justHadIt) {
                fresh.add(id);
            }
        }
        java.util.List<UUID> pool = fresh.isEmpty() ? cand : fresh;
        UUID best = null;
        int bestTurns = Integer.MAX_VALUE;
        int bestLastTurn = Integer.MAX_VALUE;
        for (int pos = 0; pos < pool.size(); pos++) {
            UUID id = pool.get(pos);
            DriveStats st = driveStats.get(id);
            int turns = st == null ? 0 : st.turns;
            int lastTurn = st == null ? -1 : st.lastTurn;
            boolean better = turns < bestTurns
                    || (turns == bestTurns && lastTurn < bestLastTurn);
            if (better) {
                best = id;
                bestTurns = turns;
                bestLastTurn = lastTurn;
            }
        }
        return best;
    }

    /** 本回合结束后记账：累计驾驶回合 + 同躯体连任计数（供下一回合选人用）。 */
    private void recordBodyDriving() {
        for (InfectedBody body : bodies) {
            if (body.controller == null) {
                continue;
            }
            DriveStats st = driveStats.computeIfAbsent(body.controller, k -> new DriveStats());
            boolean consecutive = st.lastBody == body.id && st.lastTurn == turnNumber - 1;
            st.bodyRun = consecutive ? st.bodyRun + 1 : 1;
            st.turns++;
            st.lastTurn = turnNumber;
            st.lastBody = body.id;
        }
    }

    /**
     * 轮换无敌（v1.41.4）：给"本回合在场的每位驾驶员"挂 N 秒无敌。
     *
     * <p>通关队用 {@code clearGraceSeconds}，感染队用 {@code infectionGraceSeconds}；
     * 感染模式多躯体时，每一具在场躯体的人都算（不只是 0 号）。
     */
    private void grantTurnGrace() {
        RelayConfig cfg = RelayConfig.get();
        // v1.41.8：按"是不是感染队"选参数（以前用 tasksEnabled 推断，队伍配置一变就可能取错值）
        boolean isInfectionTeam = manager != null && manager.isInfection() && manager.infectionTeam() == this;
        int seconds = isInfectionTeam ? cfg.infectionGraceSeconds : cfg.clearGraceSeconds;
        if (seconds <= 0 || manager == null) {
            return;
        }
        java.util.List<ServerPlayer> onStage = new ArrayList<>();
        ServerPlayer runner = currentRunner();
        if (runner != null) {
            onStage.add(runner);
        }
        for (InfectedBody body : bodies) {
            ServerPlayer p = playerOf(body.controller);
            if (p != null && !body.isDead() && !onStage.contains(p)) {
                onStage.add(p);
            }
        }
        for (ServerPlayer p : onStage) {
            manager.grantGrace(p, seconds);
        }
    }

    /** 初始化躯体（感染队开局时调用）。 */
    public void initBodies(int count) {
        bodyCount = Math.max(1, Math.min(4, count));
        bodies.clear();
        driveStats.clear();
        for (int i = 0; i < bodyCount; i++) {
            InfectedBody body = new InfectedBody(i);
            if (i < order.size()) {
                body.controller = order.get(i);
                ServerPlayer p = playerOf(body.controller);
                if (p != null) {
                    body.state = snapshotOf(p);   // 以开局集合点/当前状态作为该躯体起点
                }
            }
            bodies.add(body);
        }
        RelayMod.LOGGER.info("[RelaySurvival][{}] 感染者躯体已初始化：{} 具（{}）",
                teamName, bodies.size(), bodies);
    }

    public List<InfectedBody> bodies() {
        return bodies;
    }

    /** 这名玩家当前操纵的躯体（没有则 null）。 */
    public InfectedBody bodyFor(ServerPlayer player) {
        if (player == null || bodies.isEmpty()) {
            return null;
        }
        for (InfectedBody body : bodies) {
            if (player.getUUID().equals(body.controller)) {
                return body;
            }
        }
        return null;
    }

    /**
     * 让这名玩家操纵的**躯体**进入死亡冷却（v1.32.0）：接力倒计时<b>照常走</b>，不暂停。
     *
     * @return true = 已按躯体处理
     */
    public boolean beginBodyDeath(ServerPlayer player, int seconds, int totalSeconds) {
        InfectedBody body = bodyFor(player);
        if (body == null) {
            // 兜底：找不到映射时，只绑**真正没人驾驶**的躯体（v1.41.1 起绝不抢占别人正在开的躯体，
            // 以前这里会强制绑到 bodies.get(0)，把别人的躯体抢走 → "某具躯体被一个人一直霸占"）
            RelayMod.LOGGER.warn("[RelaySurvival][{}] {} 不是任何躯体的操纵者，尝试补绑空闲躯体（bodies={}）",
                    teamName, player.getName().getString(), bodies);
            for (InfectedBody candidate : bodies) {
                if (candidate.controller == null && !candidate.isDead()) {
                    candidate.controller = player.getUUID();
                    body = candidate;
                    RelayMod.LOGGER.info("[RelaySurvival][{}] {} 补绑到空闲躯体#{}", teamName,
                            player.getName().getString(), body.id);
                    break;
                }
            }
        }
        if (body == null) {
            RelayMod.LOGGER.warn("[RelaySurvival][{}] {} 阵亡但没有空闲躯体，改走个人重生冷却",
                    teamName, player.getName().getString());
            return false;
        }
        // 躯体的完整状态存进 body.state（背包/装备/末影箱/效果/重生点/骑乘），
        // 然后把玩家身上清空——东西"在躯体身上"，换人时再整套交出去。
        body.state = snapshotOf(player);
        body.deathTicksLeft = Math.max(1, seconds) * 20;
        body.deathTotalSeconds = Math.max(1, totalSeconds);
        body.lastDeadName = player.getName().getString();
        try {
            player.setGameMode(GameType.SPECTATOR);
            stripCharacter(player);
        } catch (Throwable ignored) {
        }
        broadcastTeam(Component.literal("☠ " + body.lastDeadName + " 被击倒："
                        + seconds + " 秒后可再用（接力计时继续）")
                .withStyle(ChatFormatting.DARK_RED));
        RelayMod.LOGGER.info("[RelaySurvival][{}] 躯体#{} 进入冷却 {} 秒（操纵者 {}，位置 {}）",
                teamName, body.id, seconds, body.lastDeadName, body.state.pos());
        RelayNetworking.broadcastHud();
        return true;
    }

    /** 每 tick 推进躯体冷却。 */
    private void tickBodies() {        if (bodyCount <= 1 || bodies.isEmpty()) {
            return;
        }
        boolean changed = false;
        for (InfectedBody body : bodies) {
            if (body.deathTicksLeft <= 0) {
                continue;
            }
            if (body.deathTicksLeft <= 100 && body.deathTicksLeft % 20 == 0) {
                CountdownCue.play(playerOf(body.controller), body.deathTicksLeft / 20, "躯体重生");
            }
            body.deathTicksLeft--;
            if (body.deathTicksLeft == 0) {
                // 复活：把躯体放回它死亡的位置（找安全落点，避免卡墙窒息）
                ServerPlayer p = playerOf(body.controller);
                if (p != null && body.state != null) {
                    grantCharacter(p, body.state, false);
                    // 复活点：优先自己的床/重生锚，其次"队伍重生点"，都没有才留在死亡位置
                    try {
                        var spot = RelayGame.get().resolveRespawnSpot(p);
                        ServerLevel respawnLevel = spot == null || spot.dim() == null
                                ? null : server.getLevel(spot.dim());
                        if (respawnLevel != null && spot.pos() != null) {
                            Vec3 safe = RelayGame.get().findSafeStand(respawnLevel, spot.pos());
                            if (safe != null) {
                                RelaySupport.teleport(p, respawnLevel, safe);
                                RelayMod.LOGGER.info("[RelaySurvival][{}] 躯体#{} 复活到重生点 {} {}",
                                        teamName, body.id, spot.dim().identifier(), safe);
                            }
                        }
                    } catch (Throwable t) {
                        RelayMod.LOGGER.warn("[RelaySurvival] 复活到重生点失败", t);
                    }
                    // 复活满血（死亡瞬间抓的快照血量是 0，不能带着 1 点血复活）
                    try {
                        p.setHealth(p.getMaxHealth());
                        p.getFoodData().setFoodLevel(Math.max(20, p.getFoodData().getFoodLevel()));
                    } catch (Throwable ignored) {
                    }
                    p.setGameMode(GameType.SURVIVAL);
                    RelayMod.LOGGER.info("[RelaySurvival][{}] 躯体#{} 复活完成：{}（位置 {}）", teamName,
                            body.id, p.getName().getString(), p.position());
                }
                // 只说人名（v1.40.9）：优先"这具躯体现在的驾驶员"，没有就用最后倒下的人
                ServerPlayer owner = playerOf(body.controller);
                String revivedName = owner != null ? owner.getName().getString() : body.deathLabel();
                broadcastTeam(Component.literal("✔ " + revivedName + " 已恢复，可以再次上场")
                        .withStyle(ChatFormatting.GREEN));
                RelayMod.LOGGER.info("[RelaySurvival][{}] 躯体#{} 冷却结束（操纵者 {}）",
                        teamName, body.id, p == null ? "离线" : p.getName().getString());
            }
            changed = true;
        }
        if (changed) {
            for (InfectedBody body : bodies) {
                if (!body.isDead() || body.controller == null || server == null) {
                    continue;
                }
                ServerPlayer p = server.getPlayerList().getPlayer(body.controller);
                if (p != null && !p.isSpectator()) {
                    p.setGameMode(GameType.SPECTATOR);   // 冷却期间该躯体不能上人
                }
            }
            RelayNetworking.broadcastHud();
        }
    }

    /** 自检文本（/relay debug bodies）。 */
    public List<String> describeBodies() {
        List<String> out = new ArrayList<>();
        out.add("【" + teamName + "】躯体数 " + bodyCount + "（order=" + order.size() + "）");
        for (InfectedBody body : bodies) {
            out.add("  " + body + " 死亡=" + body.deathLabel()
                    + (body.isDead() ? ("（剩 " + (body.deathTicksLeft + 19) / 20 + " 秒）") : ""));
        }
        // 驾驶统计（v1.41.3）：用来核对"每个人的驾驶回合数是否平均"
        if (bodyCount > 1 && !driveStats.isEmpty()) {
            StringBuilder sb = new StringBuilder("  驾驶回合数：");
            for (UUID id : order) {
                DriveStats st = driveStats.get(id);
                ServerPlayer p = playerOf(id);
                String name = p != null ? p.getName().getString() : id.toString().substring(0, 8);
                if (sb.length() > 6 + "驾驶回合数：".length()) {
                    sb.append("、");
                }
                sb.append(name).append("=").append(st == null ? 0 : st.turns);
            }
            out.add(sb.toString());
        }
        return out;
    }

    /** 只推进"开局移动锁定"（5 秒开局倒计时期间用：那时整局还没开始 tick）。 */
    public void tickMovementLockOnly() {
        tickMoveLock();
        tickBlindOnly();
    }

    private void tickMoveLock() {
        if (blindTicksLeft > 0) {
            blindTicksLeft--;
        }
        if (moveLockTicks <= 0) {
            return;
        }
        int before = moveLockTicks;
        moveLockTicks--;
        if (server != null) {
            boolean refresh = moveLockTicks % 20 == 0;   // 每秒
            if (refresh && moveLockTicks > 0 && moveLockTicks % 200 == 0 && manager != null) {
                for (ServerPlayer online : manager.onlinePlayers()) {
                    if (!RelayNetworking.hasCountdownHud(online)) {
                        online.sendSystemMessage(Component.literal("感染者出发 · " + moveLockTicks / 20 + " 秒"), true);
                    }
                }
            }
            for (ServerPlayer p : onlineMembers()) {
                if (p.gameMode() != GameType.SPECTATOR) {
                    p.setGameMode(GameType.SPECTATOR);
                }
                if (before <= 100 && before % 20 == 0) {
                    CountdownCue.play(p, before / 20, "感染者出发");
                }
                if (!refresh) {
                    continue;
                }
                // 持续失明（时长由 infectionBlindSeconds 决定，可以比冻结更长）
                if (blindTicksLeft > 0) {
                    try {
                        p.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, 40, 0, false, true, true));
                    } catch (Throwable ignored) {
                    }
                }
                // 每秒把人拉回锚点：旁观者能飞，不拉就会乱跑、还会被旁观牵引带去通关者身边
                Vec3 anchor = lockAnchors.get(p.getUUID());
                ResourceKey<Level> dim = lockAnchorDims.get(p.getUUID());
                if (anchor == null || dim == null) {
                    continue;
                }
                ServerLevel level = server.getLevel(dim);
                if (level == null) {
                    continue;
                }
                if (!dim.equals(p.level().dimension()) || p.position().distanceToSqr(anchor) > 4.0) {
                    RelaySupport.teleport(p, level, anchor);
                }
            }
        }
        if (moveLockTicks == 0) {
            lockAnchors.clear();
            lockAnchorDims.clear();
            applyGameModes();
            broadcastTeam(Component.literal("行动限制解除，可以出发了！").withStyle(ChatFormatting.GREEN));
            RelayNetworking.broadcastHud();
            RelayMod.LOGGER.info("[RelaySurvival][{}] 移动锁定结束", teamName);
        }
    }

    /**
     * 冻结结束之后、失明还没结束的那一段（v1.40.9）。
     *
     * <p>冻结期内由 {@link #tickMoveLock()} 负责挂失明；这里只在"已经能动了、但还看不见"时生效，
     * 让「感染队失明时长」可以和「冻结时长」设成两个不同的值。
     */
    private void tickBlindOnly() {
        if (moveLockTicks > 0 || blindTicksLeft <= 0 || server == null) {
            return;
        }
        blindTicksLeft--;
        for (ServerPlayer p : onlineMembers()) {
            if (p.isSpectator()) {
                continue;       // 未上场 / 冷却中（旁观）：不打扰
            }
            try {
                p.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, 40, 0, false, true, true));
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 两种赛点（v1.32.0）：
     * <ol>
     *   <li><b>赛点 1</b>：通关队只剩 1 人 → 该玩家获得永久抗性提升 I（与赛点 2 是否达成无关）；</li>
     *   <li><b>赛点 2</b>：通关队接力者进入末地 → 只播报，不给抗性。</li>
     * </ol>
     * title 只在"第一次达成任一赛点"时放一次，之后不再 title。
     * 抗性提升 I 会被"喝牛奶"清掉 → 检测到效果消失就立刻重新给予。
     */
    public void checkMatchPoint() {
        if (debugSandbox) {
            return;     // 调试沙盒是单人，不能被当成"赛点"
        }
        if (manager == null || manager.clearTeam() != this) {
            return;     // clearTeam() 仅在感染模式返回通关队；非感染队不等于通关队。
        }
        ServerPlayer runner = currentRunner();
        if (runner == null) {
            return;
        }
        boolean solo = order.size() == 1;
        boolean inEnd = Level.END.equals(runner.level().dimension());

        // 赛点 1：只剩 1 人
        if (solo && !matchPoint) {
            matchPoint = true;
            normalTask = null;
            suddenTask = null;
            endTasks.clear();
            broadcastTeam(Component.literal("★ 赛点：通关队只剩 1 人了！").withStyle(ChatFormatting.GOLD));
            RelayMod.LOGGER.info("[RelaySurvival] 赛点 1 达成：通关队只剩 1 人（{}）",
                    runner.getName().getString());
            RelayNetworking.broadcastHud();
        }
        // 赛点 2：进入末地
        if (inEnd && !matchPointEnd) {
            matchPointEnd = true;
            broadcastTeam(Component.literal("★ 赛点：通关队进入了末地！").withStyle(ChatFormatting.LIGHT_PURPLE));
            RelayMod.LOGGER.info("[RelaySurvival] 赛点 2 达成：通关队进入末地（{}）",
                    runner.getName().getString());
            RelayNetworking.broadcastHud();
        }
        // title 只在第一次达成任一赛点时放一次（v1.41.0：**全体玩家**都要看到 + 听到，不只是通关队）
        if (!matchTitleShown && (matchPoint || matchPointEnd)) {
            matchTitleShown = true;
            Component sub = matchPoint ? Component.literal("你是通关队最后的希望")
                    : Component.literal("终点就在眼前");
            java.util.List<ServerPlayer> audience = manager != null ? manager.onlinePlayers() : onlineMembers();
            for (ServerPlayer mate : audience) {
                RelaySupport.title(mate, Component.literal("赛点")
                                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD),
                        sub, 5, 60, 20);
                // 音效：电子琴（音符盒 pling），所有人一起听
                RelaySupport.playSound(mate, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING,
                        1.0f, matchPoint ? 1.2f : 1.6f);
            }
            RelayMod.LOGGER.info("[RelaySurvival] 赛点提示已广播给 {} 人", audience.size());
        }
        // 赛点 1 的永久抗性提升 I：给一次；被牛奶清掉（效果消失）就立刻补回
        if (solo) {
            var active = runner.getEffect(net.minecraft.world.effect.MobEffects.RESISTANCE);
            if (active == null || (active == matchResistance && active.getAmplifier() == 0
                    && !active.isInfiniteDuration() && active.getDuration() <= MATCH_RESISTANCE_TICKS / 2)) {
                var lease = new net.minecraft.world.effect.MobEffectInstance(
                        net.minecraft.world.effect.MobEffects.RESISTANCE, MATCH_RESISTANCE_TICKS, 0,
                        false, false, true);
                if (runner.addEffect(lease)) {
                    matchResistanceOwner = runner.getUUID();
                    matchResistance = runner.getEffect(net.minecraft.world.effect.MobEffects.RESISTANCE);
                }
            } else if (active != matchResistance || active.getAmplifier() != 0 || active.isInfiniteDuration()
                    || active.getDuration() > MATCH_RESISTANCE_TICKS) {
                // Vanilla can update an existing instance in place when another source applies an effect.
                matchResistance = null;
            }
        }
    }

    private void clearMatchResistance() {
        ServerPlayer owner = matchResistanceOwner == null || server == null ? null
                : server.getPlayerList().getPlayer(matchResistanceOwner);
        if (owner != null && matchResistance != null
                && owner.getEffect(net.minecraft.world.effect.MobEffects.RESISTANCE) == matchResistance
                && matchResistance.getAmplifier() == 0 && !matchResistance.isInfiniteDuration()
                && matchResistance.getDuration() <= MATCH_RESISTANCE_TICKS) {
            owner.removeEffect(net.minecraft.world.effect.MobEffects.RESISTANCE);
        }
        matchResistance = null;
        matchResistanceOwner = null;
    }

    /** 回到"单人队"状态：计时归满、任务清空（单人时这些都没有意义）。 */
    private void resetToSoloTurn() {
        remainingTicks = turnTotalTicks;
        normalTask = null;
        suddenTask = null;
        endTasks.clear();
        suddenSpawned = false;
        suddenCountdownTicks = 0;
        pendingSuddenDef = null;
        endWarningSecond = -1;
        RelayNetworking.broadcastHud();
    }

    /** 本队是否还有成员。 */
    public boolean isEmpty() {
        return order.isEmpty();
    }

    /**
     * 调试用：把本队"当前所有任务的实时判定"写成若干行（{@code /relay debug eval}）。
     *
     * <p>只做只读判定：{@code STAY_MOVING} 的违反检查带状态副作用（会推进静止计时），这里跳过它。
     */
    public List<String> evaluateReport() {
        List<String> out = new ArrayList<>();
        ServerPlayer runner = currentRunner();
        out.add("【" + teamName + "】阶段=" + phase + " ｜ 当前接力者="
                + (runner != null ? runner.getName().getString() : "无")
                + " ｜ 本回合 " + formatTime(turnTotalSeconds()) + "（剩 " + formatTime(remainingSeconds()) + "）");
        if (runner == null) {
            return out;
        }
        out.addAll(taskReport("主线", normalTask, runner));
        out.addAll(taskReport("突发", suddenTask, runner));
        for (TaskInstance inst : endTasks) {
            out.addAll(taskReport("结算", inst, runner));
        }
        if (normalTask == null && suddenTask == null && endTasks.isEmpty()) {
            out.add(!RelayConfig.get().tasksEnabled
                    ? "（任务系统已禁用：本回合不会派发任何任务）"
                    : "（本回合没有任务：单人队 / 赛点 / 感染队不发任务，或任务池被维度过滤空了）");
        }
        return out;
    }

    private List<String> taskReport(String label, TaskInstance inst, ServerPlayer runner) {
        List<String> out = new ArrayList<>();
        if (inst == null) {
            return out;
        }
        ReqType type = inst.def.requirement().type();
        boolean satisfied = !inst.resolved && TaskEvaluator.isSatisfied(runner, inst, this);
        boolean violated = !inst.resolved && type.isContinuous() && type != ReqType.STAY_MOVING
                && TaskEvaluator.isViolated(runner, inst, this);
        int[] numbers = TaskEvaluator.progressNumbers(runner, inst, this);
        String progress = TaskEvaluator.progressText(runner, inst, this);
        StringBuilder sb = new StringBuilder();
        sb.append("[").append(label).append("] #").append(inst.def.id()).append(" ")
                .append(inst.def.displayName());
        sb.append(" ｜ ").append(inst.resolved ? "已结算" : violated ? "已违反（会被判失败）"
                : satisfied ? "已达成（本 tick 结算）" : "进行中");
        if (inst.isTimed()) {
            sb.append(" ｜ 剩余 ").append(inst.remainingSeconds()).append("s");
        }
        sb.append(" ｜ 判定 ").append(type.name()).append("：").append(inst.def.requirement().describe());
        if (!progress.isEmpty()) {
            sb.append(" ｜ 进度 ").append(progress);
        }
        if (numbers[1] > 0) {
            sb.append("（").append(numbers[0]).append("/").append(numbers[1]).append("）");
        }
        out.add(sb.toString());
        return out;
    }

    // ------------------------------------------------------------------ 总用时（IGT）

    /** 累加"当前总用时"：只在游戏进行、且未暂停/未冻结时走表。 */
    private void tickRunTime() {
        if (runTimeStopped) {
            return;
        }
        boolean active = isRunning() && phase != Phase.PAUSED && !ticksFrozen() && respawnPauseTicks <= 0;
        long now = System.nanoTime();
        if (active) {
            if (runTimeStartNanos < 0L) {
                runTimeStartNanos = now;
            }
        } else if (runTimeStartNanos >= 0L) {
            runTimeMs += (now - runTimeStartNanos) / 1_000_000L;
            runTimeStartNanos = -1L;
        }
    }

    /** 停表（击杀末影龙 / 整局结束）。 */
    public void stopRunTime() {
        if (runTimeStartNanos >= 0L) {
            runTimeMs += (System.nanoTime() - runTimeStartNanos) / 1_000_000L;
            runTimeStartNanos = -1L;
        }
        runTimeStopped = true;
    }

    public long runTimeMillis() {
        long total = runTimeMs;
        if (runTimeStartNanos >= 0L) {
            total += (System.nanoTime() - runTimeStartNanos) / 1_000_000L;
        }
        return total;
    }

    /** HUD 上的总用时文字，形如 {@code IGT: 00:09.733}。 */
    public String igtText() {
        long ms = Math.max(0L, runTimeMillis());
        long minutes = ms / 60_000L;
        long seconds = (ms % 60_000L) / 1000L;
        long millis = ms % 1000L;
        return String.format("IGT: %02d:%02d.%03d", minutes, seconds, millis);
    }

    /** 队伍成员变动后，把玩家交给另一个队伍（感染模式：通关队成员阵亡后加入感染队）。 */
    public boolean moveMemberTo(RelayRuntime other, ServerPlayer player) {
        if (other == null || player == null || !order.contains(player.getUUID())) {
            return false;
        }
        order.remove(player.getUUID());
        PlayerStats st = stats.get(player.getUUID());
        if (index >= order.size()) {
            index = 0;
        }
        if (!other.order.contains(player.getUUID())) {
            other.order.add(player.getUUID());
            other.stats.put(player.getUUID(), st != null ? st : new PlayerStats(player.getUUID()));
            // 对方原来是单人队：现在有 2 人了 → 回合重新开始（否则会卡在满时长/暂停状态）
            if (other.order.size() == 2) {
                other.restartTurnForNewMember();
            }
        }
        syncScoreboardTeam();
        other.syncScoreboardTeam();
        return true;
    }

    /** 立刻结束当前回合并交给下一位（感染模式：通关队接力者阵亡时用）。 */
    public void advanceTurnNow(String reason) {
        if (phase == Phase.RUNNING) {
            endTurn(reason);
        } else if (phase == Phase.IDLE || phase == Phase.WAITING) {
            phase = Phase.RUNNING;
            startTurn();
        }
    }

    // ---- 回合内计数器 ----
    private int breakCount;
    private int placeCount;
    private int arrowCount;
    private double boatDistance;
    private Vec3 lastTickPos;
    private boolean firedPenaltyBottom;

    // 放置方块的两段式确认
    private net.minecraft.core.BlockPos pendingPlacePos;
    private net.minecraft.world.level.block.Block pendingPlacePrevious;
    private ServerLevel pendingPlaceLevel;
    private int pendingPlaceTick = -1;

    // ---- 5 秒交接倒计时 ----
    private int countdownTicks;
    private int countdownLastSecond = -1;
    private UUID countdownFrom;
    /** 回合最后 5 秒的提示音已经播到第几秒（-1 = 还没开始）。 */
    private int endWarningSecond = -1;

    // ---- 掉线等待期（tick freeze）----
    /** 等待中的原因：RUNNER_DROPPED（接力者掉线）/ NEXT_OFFLINE（下一位掉线）。 */
    private boolean waitForDroppedRunner;
    private int waitTicksLeft;
    private int waitReminderCooldown;
    private int droppedRemainingTicks;
    private String waitingForName = "";
    private boolean ticksFrozen;
    /** 接力者掉线时的"角色快照"；回合正常结束时也会冻结一份（交接点）。 */
    private CharacterSnapshot outgoingSnapshot;
    /** 结算型任务判定结果，等真正交接时作用到接手的人。 */
    private final List<PendingOutcome> pendingEndOutcomes = new ArrayList<>();
    /** 随身物资已被下一位继承的掉线玩家：他们再上线时清空随身物品，避免复制。 */
    private final Set<UUID> strippedPlayers = new HashSet<>();

    /** 一名玩家的完整"角色"：位置/维度/背包/装备/末影箱/重生点/经验/血量饥饿。 */
    public record CharacterSnapshot(UUID playerId, String name, Vec3 pos, ResourceKey<Level> dim,
                                    List<ItemStack> inventory, List<ItemStack> equipment,
                                    List<ItemStack> enderChest,
                                    List<net.minecraft.world.effect.MobEffectInstance> effects,
                                    net.minecraft.world.level.storage.LevelData.RespawnData respawn,
                                    boolean respawnForced,
                                    int selectedSlot,
                                    int xpLevel, int xpTotal, float xpProgress,
                                    float health, int food, float saturation,
                                    java.util.UUID vehicle) {
    }

    public RelayRuntime(RelayGame manager, int teamIndex, String teamName,
                        ResourceKey<Level> overworldDim, ResourceKey<Level> netherDim, ResourceKey<Level> endDim) {
        this.manager = manager;
        this.teamIndex = teamIndex;
        this.teamName = teamName;
        this.overworldDim = overworldDim;
        this.netherDim = netherDim;
        this.endDim = endDim;
    }

    /** 队伍颜色覆盖（Bingo 模式用；null = 按 teamIndex 的默认颜色）。 */
    private ChatFormatting colorOverride;
    private net.minecraft.world.scores.TeamColor teamColorOverride;
    /** Bingo 模式：本队对应的 Bingo 队伍 id（如 {@code bingo_red}；其它模式为 null）。 */
    private String bingoTeamId;

    public String bingoTeamId() {
        return bingoTeamId;
    }

    public void setBingoTeamId(String id) {
        this.bingoTeamId = id;
    }

    public RelayGame manager() {
        return manager;
    }

    public int teamIndex() {
        return teamIndex;
    }

    public String teamName() {
        return teamName;
    }

    public ResourceKey<Level> overworldDim() {
        return overworldDim;
    }

    public ResourceKey<Level> netherDim() {
        return netherDim;
    }

    public ResourceKey<Level> endDim() {
        return endDim;
    }

    // ================================================================= 查询

    public MinecraftServer server() {
        return server;
    }

    public Phase phase() {
        return phase;
    }

    public boolean isRunning() {
        return phase == Phase.RUNNING || phase == Phase.PAUSED
                || phase == Phase.COUNTDOWN || phase == Phase.WAITING;
    }

    public boolean isWaiting() {
        return phase == Phase.WAITING;
    }

    public boolean isCountdown() {
        return phase == Phase.COUNTDOWN;
    }

    /** 是否是开局倒计时（用于只给即将接手的人显示倒计时面板）。 */
    public boolean isStartCountdown() {
        return phase == Phase.COUNTDOWN;
    }

    /** 倒计时剩余秒数（向上取整）。 */
    public int countdownSeconds() {
        return Math.max(0, (countdownTicks + 19) / 20);
    }

    /** 等待期剩余秒数。 */
    public int waitSecondsLeft() {
        return Math.max(0, waitTicksLeft / 20);
    }

    public boolean waitingForDroppedRunner() {
        return waitForDroppedRunner;
    }

    public String waitingForName() {
        return waitingForName;
    }

    public ServerPlayer currentRunner() {
        if (server == null || order.isEmpty()) {
            return null;
        }
        ServerPlayer player = server.getPlayerList().getPlayer(order.get(index));
        if (player != null) {
            return player;
        }
        // 当前玩家掉线：顺延到下一个在线玩家
        for (int i = 1; i <= order.size(); i++) {
            ServerPlayer candidate = server.getPlayerList().getPlayer(order.get((index + i) % order.size()));
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    public UUID currentRunnerId() {
        return order.isEmpty() ? null : order.get(index);
    }

    public boolean isRunner(ServerPlayer player) {
        return player != null && player.getUUID().equals(currentRunnerId());
    }

    public List<UUID> order() {
        return Collections.unmodifiableList(order);
    }

    public Map<UUID, PlayerStats> stats() {
        return stats;
    }

    public int remainingSeconds() {
        return Math.max(0, remainingTicks / 20);
    }

    public int round() {
        return round;
    }

    public int turnNumber() {
        return turnNumber;
    }

    public int index() {
        return index;
    }

    public Vec3 handoverPos() {
        return handoverPos;
    }

    public ResourceKey<Level> handoverDim() {
        return handoverDim;
    }

    public TaskInstance normalTask() {
        return normalTask;
    }

    public TaskInstance suddenTask() {
        return suddenTask;
    }

    public List<TaskInstance> endTasks() {
        return endTasks;
    }

    public int breakCount() {
        return breakCount;
    }

    public int placeCount() {
        return placeCount;
    }

    public int arrowCount() {
        return arrowCount;
    }

    public double boatDistance() {
        return boatDistance;
    }

    // ================================================================= 生命周期

    public void attachServer(MinecraftServer server) {
        this.server = server;
    }

    public void onServerStopped() {
        this.server = null;
        this.phase = Phase.IDLE;
        this.order.clear();
        this.stats.clear();
        this.normalTask = null;
        this.suddenTask = null;
        this.endTasks.clear();
    }

    /**
     * 组队准备：登记队员、抽签决定首位、把队员拉到一起、切换游戏模式。
     * <b>不</b>启动回合——开局倒计时由 {@link RelayGame} 统一负责，倒计时结束后调用 {@link #startFirstTurn()}。
     */
    public void prepareTeam(List<ServerPlayer> players, int baseSecondsOverride) {
        if (server == null || players.isEmpty()) {
            return;
        }
        this.order.clear();
        this.stats.clear();
        for (ServerPlayer p : players) {
            order.add(p.getUUID());
            PlayerStats st = stats.computeIfAbsent(p.getUUID(), PlayerStats::new);
            st.name = p.getName().getString();
        }
        this.index = 0;   // 总是由队首的玩家开第一棒（/relay move 可以调整队首）
        this.round = 1;
        this.turnNumber = 0;
        this.bonusPool = 0;
        // v1.41.9：开局就把「任务系统」开关应用上（感染队永远不发任务）
        this.tasksEnabled = tasksWanted();
        this.rewardEarnedThisTurn = 0;
        this.pendingNextEffects.clear();
        this.usedNormalThisRound.clear();
        this.phase = Phase.COUNTDOWN;

        // 注意：这里**不能**回写 RelayConfig.baseTurnSeconds。
        // 感染模式里 teamIndex==0 的是"感染队"，它的 override 是感染队回合（默认 3 分钟），
        // 以前回写会把"普通/通关队回合"永久改成 3 分钟。
        turnTotalTicks = Math.max(1, baseSecondsOverride > 0
                ? baseSecondsOverride : RelayConfig.get().baseTurnSeconds) * 20;

        ServerPlayer first = currentRunner();
        if (first != null) {
            // 开局集合点 = **本队主世界的世界出生点**（不是某位玩家的当前位置）
            ServerLevel teamLevel = server.getLevel(overworldDim);
            if (RelayConfig.get().alignStartPositions && teamLevel != null) {
                var spawnPos = teamLevel.getRespawnData().pos();
                Vec3 anchor = new Vec3(spawnPos.getX() + 0.5, spawnPos.getY(), spawnPos.getZ() + 0.5);
                for (ServerPlayer p : players) {
                    RelaySupport.teleport(p, teamLevel, anchor);
                }
                handoverPos = anchor;
                handoverDim = overworldDim;
            } else {
                handoverPos = first.position();
                handoverDim = first.level().dimension();
            }
        }
        // 记录**本队的重生点**（感染队/通关队各一个；队友没有自己的床时就用它）
        if (handoverPos != null) {
            recordRespawnPoint(handoverDim, handoverPos);
        } else {
            ServerLevel teamLevel = server.getLevel(overworldDim);
            if (teamLevel != null) {
                var sp = teamLevel.getRespawnData().pos();
                recordRespawnPoint(overworldDim, new Vec3(sp.getX() + 0.5, sp.getY(), sp.getZ() + 0.5));
            }
        }
        applyGameModes();
        syncScoreboardTeam();     // 写进原版计分板队伍：/teammsg 队内聊天 + /team join 兼容
        broadcastQueueOrder();
    }

    /** 开局倒计时结束后，由管理器统一调用：正式开始第一回合。 */
    public void startFirstTurn() {
        this.phase = Phase.RUNNING;
        startTurn();
    }

    /**
     * 任务调试沙盒：把 {@code player} 当成唯一的"接力者"，立刻派发一条任务给他单独试判定。
     *
     * <p>刻意<b>不</b>做任何开局动作：不传送、不改游戏模式、不写计分板队伍、不计时（单人队本来就不走表）、
     * 不安排突发任务、不触发赛点；只是让 {@code onServerTick} 照常跑判定。
     */
    public void startDebugTask(ServerPlayer player, TaskDefinition def) {
        startDebugTask(player, def, -1);
    }

    /**
     * 调试沙盒：给这名玩家派一条任务。
     *
     * @param seconds &gt; 0 时用这个限时（秒）；结算类任务也会变成"时间到后判定"
     */
    public void startDebugTask(ServerPlayer player, TaskDefinition def, int seconds) {
        this.debugSandbox = true;
        this.order.clear();
        this.stats.clear();
        this.order.add(player.getUUID());
        PlayerStats st = stats.computeIfAbsent(player.getUUID(), PlayerStats::new);
        st.name = player.getName().getString();
        this.index = 0;
        this.round = 1;
        this.turnNumber = 0;
        this.bonusPool = 0;
        this.rewardEarnedThisTurn = 0;
        this.pendingNextEffects.clear();
        this.usedNormalThisRound.clear();
        this.endTasks.clear();
        this.normalTask = null;
        this.suddenTask = null;
        this.pendingSuddenDef = null;
        this.suddenSpawned = true;
        this.suddenTriggerTick = -1;
        this.suddenCountdownTicks = 0;
        // v1.41.9：强制派发只影响"这一条"，不改变本队后续是否继续自动派任务
        // （全局任务开关关掉时，管理员手动 /relay task 仍然能派这一条，下一回合不会又自己派）
        this.tasksEnabled = tasksWanted() || this.debugSandbox;
        this.matchPoint = false;
        this.finished = false;
        this.turnTotalTicks = Math.max(1, RelayConfig.get().baseTurnSeconds) * 20;
        this.remainingTicks = turnTotalTicks;
        this.firedPenaltyBottom = false;
        this.phase = Phase.RUNNING;
        this.lastTickPos = player.position();
        forceTask(def.id(), seconds);
    }

    /** 本队的回合基准秒数。 */
    public int turnTotalSeconds() {
        return Math.max(1, turnTotalTicks / 20);
    }

    /** 本队在线队员。 */
    public List<ServerPlayer> onlineMembers() {
        List<ServerPlayer> list = new ArrayList<>();
        if (server == null) {
            return list;
        }
        for (UUID id : order) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                list.add(p);
            }
        }
        return list;
    }

    /** 这个维度是否属于本队的世界（主世界/下界/末地）。 */
    public boolean containsDimension(ResourceKey<Level> dimension) {
        return dimension != null && (dimension.equals(overworldDim)
                || dimension.equals(netherDim) || dimension.equals(endDim));
    }

    /** 等待期替身（mannequin）标记用的实体 tag。 */
    public static final String WAIT_MARKER_TAG = "relay_wait_marker";

    /** 等待期替身：玩家 UUID → 假人实体。 */
    private final Map<UUID, net.minecraft.world.entity.Entity> waitMarkers = new LinkedHashMap<>();

    /**
     * 在指定位置放一个 {@code minecraft:mannequin}，表示"这位接力者暂时不在"（掉线/暂停）。
     */
    public void spawnWaitMarker(ServerPlayer player, Vec3 pos, ResourceKey<Level> dimension, String label) {
        if (server == null || player == null || waitMarkers.containsKey(player.getUUID())) {
            return;
        }
        ServerLevel level = server.getLevel(dimension);
        if (level == null) {
            return;
        }
        try {
            var mannequin = net.minecraft.world.entity.decoration.Mannequin.create(
                    net.minecraft.world.entity.EntityTypes.MANNEQUIN, level);
            if (mannequin == null) {
                return;
            }
            mannequin.setPos(pos.x, pos.y, pos.z);
            mannequin.setCustomName(Component.literal(label).withStyle(ChatFormatting.GRAY));
            mannequin.setCustomNameVisible(true);
            mannequin.setNoGravity(true);
            try {
                mannequin.setPermanentlyInvulnerable(true);   // 打不掉
            } catch (Throwable ignored) {
                // 老版本没有这个 API 时忽略
            }
            mannequin.addTag(WAIT_MARKER_TAG);
            level.addFreshEntity(mannequin);
            waitMarkers.put(player.getUUID(), mannequin);
            RelayMod.LOGGER.info("[RelaySurvival][{}] 已放置替身标记：{} @ {} {}",
                    teamName, label, dimension.identifier(), pos);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 放置替身标记失败", t);
        }
    }

    /**
     * 等待期开始时，给**当前接力者**（在线的那位）在他位置放一个替身。
     * 只认"当前接力者"本身，绝不在旁观者身上放替身。
     */
    public void markRunnerAsWaiting() {
        UUID runnerId = currentRunnerId();
        ServerPlayer runner = runnerId == null ? null : server.getPlayerList().getPlayer(runnerId);
        if (runner != null && !runner.isSpectator()) {
            spawnWaitMarker(runner, runner.position(), runner.level().dimension(),
                    runner.getName().getString() + "（掉线）");
        }
    }

    /** 移除本队所有替身标记（接力者回来后 / 等待期结束）。 */
    public void clearWaitMarkers() {
        for (var entry : waitMarkers.entrySet()) {
            var entity = entry.getValue();
            if (entity != null && !entity.isRemoved()) {
                entity.discard();
            }
        }
        if (!waitMarkers.isEmpty()) {
            RelayMod.LOGGER.info("[RelaySurvival][{}] 已移除 {} 个替身标记", teamName, waitMarkers.size());
        }
        waitMarkers.clear();
        // 兜底：把世界里任何带标记 tag 的残留假人也清掉（重启/异常路径留下的）
        if (server == null) {
            return;
        }
        try {
            int swept = 0;
            for (ServerLevel level : server.getAllLevels()) {
                for (net.minecraft.world.entity.Entity entity : level.getAllEntities()) {
                    if (entity.entityTags().contains(WAIT_MARKER_TAG)) {
                        entity.discard();
                        swept++;
                    }
                }
            }
            if (swept > 0) {
                RelayMod.LOGGER.info("[RelaySurvival][{}] 兜底清理了 {} 个残留替身", teamName, swept);
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 兜底清理替身失败", t);
        }
    }

    /** 本队是否已经击杀自己的末影龙。 */
    public boolean isFinished() {
        return finished;
    }

    /** 停止本队（整局结束时由管理器调用）。 */
    public void stopTeam() {
        clearMatchResistance();
        setTicksFrozen(false);
        stopWaitWatchdog();
        clearWaitMarkers();
        for (UUID id : order) {
            ServerPlayer p = server != null ? server.getPlayerList().getPlayer(id) : null;
            if (p != null) {
                p.setGameMode(GameType.SURVIVAL);
            }
        }
        this.phase = Phase.IDLE;
        this.normalTask = null;
        this.suddenTask = null;
        this.endTasks.clear();
        this.waitForDroppedRunner = false;
        this.waitTicksLeft = 0;
    }

    public void pause() {
        if (phase == Phase.RUNNING) {
            pausedByCommand = true;
            phase = Phase.PAUSED;
            broadcastTeam(Component.literal("接力已暂停").withStyle(ChatFormatting.YELLOW));
        }
    }

    public void resume() {
        if (phase == Phase.PAUSED) {
            pausedByCommand = false;
            phase = Phase.RUNNING;
            broadcastTeam(Component.literal("接力继续").withStyle(ChatFormatting.GREEN));
        }
    }

    /** 时间耗尽 / 被扣到保底时调用：交接给下一位。 */
    public void endTurn(String reason) {
        if (phase == Phase.IDLE || phase == Phase.FINISHED) {
            return;
        }
        ServerPlayer runner = currentRunner();
        if (runner != null) {
            PlayerStats st = statsOf(runner);
            st.turnsPlayed++;
            st.totalSecondsPlayed += Math.max(0, (turnTotalTicks - remainingTicks) / 20);
        }
        broadcastTeam(Component.literal("—— 回合结束（" + reason + "）——").withStyle(ChatFormatting.GOLD));

        // 0) 冻结"交接点"：此刻的位置/背包/装备/经验/血量，之后无论隔多久交接都用这一份，
        //    避免上一位变成旁观后飞走，导致下一位被传送到别处
        outgoingSnapshot = runner != null ? snapshotOf(runner) : null;

        // 1) 结算型任务：先算结果，等真正交接时再作用到"实际接手的那位"
        pendingEndOutcomes.clear();
        for (TaskInstance inst : new ArrayList<>(endTasks)) {
            boolean ok = runner != null && TaskEvaluator.isSatisfied(runner, inst, this);
            pendingEndOutcomes.add(new PendingOutcome(inst, ok));
        }

        // 2) 未完成的任务按惩罚结算
        if (normalTask != null && !normalTask.resolved) {
            resolveTask(normalTask, false, "回合结束时仍未完成", runner);
        }
        normalTask = null;
        if (suddenTask != null && !suddenTask.resolved) {
            resolveTask(suddenTask, false, "回合结束时仍未完成", runner);
        }
        suddenTask = null;

        // 3) 交接：倒计时已经在回合最后 5 秒里播过，这里直接换人
        handover(runner);
        if (phase == Phase.RUNNING || phase == Phase.PAUSED || phase == Phase.COUNTDOWN) {
            phase = Phase.RUNNING;
            startTurn();
        }
    }

    /** 结算型任务的判定结果，等到真正交接时再作用到接手的人。 */
    private record PendingOutcome(TaskInstance instance, boolean success) {
    }

    /** 强制跳过当前回合（/relay skip）；等待期中则等价于跳过等待。 */
    public void skipTurn() {
        if (phase == Phase.WAITING) {
            skipWait();
            return;
        }
        endTurn("手动跳过");
    }

    // ================================================================= 交接倒计时

    /**
     * 开局前的倒计时：对所有人播 5 秒提示音，结束时随机抽中的玩家接手。
     * （回合之间的倒计时不在这里——它发生在上一回合仅剩 5 秒时，见 {@link #tickEndWarning()}。）
     */
    private void beginStartCountdown() {
        RelayConfig config = RelayConfig.get();
        this.countdownTicks = Math.max(1, config.handoverCountdownSeconds * 20);
        this.countdownLastSecond = -1;
        this.countdownFrom = null;
        this.phase = Phase.COUNTDOWN;

        ServerPlayer next = currentRunner();
        String nextName = next != null ? next.getName().getString() : "（无人）";
        // 即将上场的人：多躯体时不止一位（躯体#0/#1…的驾驶员），统一列出来
        StringBuilder upcoming = new StringBuilder();
        for (ServerPlayer d : cueTargets()) {
            if (upcoming.length() > 0) {
                upcoming.append("、");
            }
            upcoming.append(d.getName().getString());
        }
        String who = upcoming.length() > 0 ? upcoming.toString() : nextName;
        Component message = Component.literal("⏳ " + config.handoverCountdownSeconds + " 秒后由 ")
                .withStyle(ChatFormatting.YELLOW)
                .append(Component.literal(who).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" 接手").withStyle(ChatFormatting.YELLOW));
        // 提醒"所有即将上场的人"（以前只发给 next，多躯体时其他驾驶员收不到）
        for (ServerPlayer d : cueTargets()) {
            d.sendSystemMessage(message);
        }
        if (cueTargets().isEmpty() && next != null) {
            next.sendSystemMessage(message);
        }
        RelayMod.LOGGER.info("[RelaySurvival] {}", message.getString());
        RelayNetworking.broadcastHud();
    }

    /**
     * 回合最后 5 秒的倒计时：每秒一声提示音，时间归零时立刻交接（不再有"空档期"）。
     *
     * <p>提示音与倒计时文字<b>只发给"当前接力者 + 名单里下一位"</b>——它的作用是接棒提醒，
     * 防止该接棒的人挂机忘记；其他玩家不被打扰。
     */
    private void tickEndWarning() {
        // 单人队：没有交接对象，不做 5 秒倒计时与提示音
        if (order.size() <= 1 || matchPoint) {
            return;
        }
        int secondsLeft = CountdownClock.seconds(remainingTicks);
        if (secondsLeft <= 0 || secondsLeft > RelayConfig.get().handoverCountdownSeconds) {
            return;
        }
        if (secondsLeft == endWarningSecond) {
            return;
        }
        endWarningSecond = secondsLeft;
        ServerPlayer runner = currentRunner();
        ServerPlayer incoming = immediateNextRunner();
        for (ServerPlayer target : cueTargets()) {
            CountdownCue.play(target, secondsLeft, "交接");
            boolean incomingSpectator = target.isSpectator()
                    && (runner == null || !target.getUUID().equals(runner.getUUID()))
                    && (bodyCount <= 1 || !isInfectionSide()
                    || (incoming != null && target.getUUID().equals(incoming.getUUID())));
            if (incomingSpectator) {
                CountdownCue.showIncomingHandoverTitle(target, secondsLeft);
            }
        }
        if (secondsLeft == RelayConfig.get().handoverCountdownSeconds) {
            // 用"名单里的下一位"通报，避免与实际交接对象不一致
            ServerPlayer immediate = immediateNextRunner();
            String nextName = immediate != null
                    ? immediate.getName().getString()
                    : (waitingNameOfImmediateNext() + "（掉线中，将进入等待）");
            sendHandoverCue(Component.literal("⏳ 还有 " + secondsLeft + " 秒交接给 ")
                    .withStyle(ChatFormatting.YELLOW)
                    .append(Component.literal(nextName).withStyle(ChatFormatting.WHITE)));
        }
        RelayNetworking.broadcastHud();
    }

    /** 接棒提示音的接收人：当前接力者 + 名单里下一位（在线时）；开局倒计时只给即将接手的那位。 */
    private List<ServerPlayer> cueTargets() {
        List<ServerPlayer> targets = new ArrayList<>(4);
        ServerPlayer runner = currentRunner();
        // 多躯体：**每一位即将上场/正在驾驶的人**都要收到提示
        if (bodyCount > 1 && !bodies.isEmpty() && !order.isEmpty()) {
            int n = order.size();
            if (phase == Phase.COUNTDOWN) {
                // 还在倒计时：真正的驾驶员要等 startTurn 才换，按"环转后"的人算
                for (int i = 0; i < bodies.size() && i < n; i++) {
                    ServerPlayer d = playerOf(order.get((index + i) % n));
                    if (d != null) {
                        targets.add(d);
                    }
                }
            } else {
                for (InfectedBody body : bodies) {
                    ServerPlayer d = playerOf(body.controller);
                    if (d != null) {
                        targets.add(d);
                    }
                }
            }
            ServerPlayer next = immediateNextRunner();
            if (next != null && targets.stream().noneMatch(t -> t.getUUID().equals(next.getUUID()))) {
                targets.add(next);
            }
            return targets;
        }
        if (phase == Phase.COUNTDOWN) {
            if (runner != null) {
                targets.add(runner);
            }
            return targets;
        }
        ServerPlayer next = immediateNextRunner();
        if (runner != null) {
            targets.add(runner);
        }
        if (next != null && (runner == null || !next.getUUID().equals(runner.getUUID()))) {
            targets.add(next);
        }
        return targets;
    }

    /** 该玩家是否是"该接棒的人"（HUD 倒计时提示只发给他和当前接力者）。 */
    public boolean isHandoverCueTarget(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        return cueTargets().stream().anyMatch(p -> p.getUUID().equals(player.getUUID()));
    }

    private void sendHandoverCue(Component message) {
        for (ServerPlayer p : cueTargets()) {
            p.sendSystemMessage(message);
        }
        RelayMod.LOGGER.info("[RelaySurvival] {}", message.getString());
    }

    /** 名单里下一位玩家的名字（不管在不在线）。 */
    private String waitingNameOfImmediateNext() {
        if (order.isEmpty()) {
            return "下一位";
        }
        UUID nextId = order.get((index + 1) % order.size());
        PlayerStats st = stats.get(nextId);
        return st != null ? st.name : "下一位";
    }

    /** 开局倒计时的推进（回合之间的交接不再经过这个阶段）。 */
    private void tickCountdown() {
        int secondsLeft = (countdownTicks + 19) / 20;
        if (secondsLeft != countdownLastSecond && secondsLeft > 0) {
            countdownLastSecond = secondsLeft;
            List<ServerPlayer> targets = cueTargets();
            if (targets.isEmpty()) {
                ServerPlayer runner = currentRunner();
                if (runner != null) {
                    CountdownCue.play(runner, secondsLeft, "开局");
                    CountdownCue.showStartTitle(runner, secondsLeft);
                }
            } else {
                for (ServerPlayer target : targets) {
                    CountdownCue.play(target, secondsLeft, "开局");
                    CountdownCue.showStartTitle(target, secondsLeft);
                }
            }
        }
        if (--countdownTicks > 0) {
            return;
        }
        countdownFrom = null;
        ServerPlayer starter = currentRunner();
        if (starter != null) {
            RelaySupport.playSound(starter, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL, 1.0f, 1.2f);
        }
        for (ServerPlayer member : onlineMembers()) {
            CountdownCue.playGameStartSound(member);
        }
        phase = Phase.RUNNING;
        startTurn();
    }

    // ================================================================= 回合

    private void startTurn() {
        ServerPlayer runner = currentRunner();
        if (runner == null) {
            phase = Phase.PAUSED;
            broadcastTeam(Component.literal("没有在线玩家，接力暂停").withStyle(ChatFormatting.RED));
            return;
        }
        if (!runner.getUUID().equals(currentRunnerId())) {
            // 当前玩家掉线，索引顺延
            index = order.indexOf(runner.getUUID());
        }
        turnNumber++;
        RelayConfig config = RelayConfig.get();
        int base = (turnSecondsOverride > 0 ? turnSecondsOverride : config.baseTurnSeconds) + bonusPool;
        bonusPool = 0;
        turnTotalTicks = base * 20;
        remainingTicks = turnTotalTicks;
        rewardEarnedThisTurn = 0;
        firedPenaltyBottom = false;
        resetTurnCounters();

        normalTask = null;
        suddenTask = null;
        endTasks.clear();
        suddenSpawned = false;
        suddenTriggerTick = -1;
        endWarningSecond = -1;

        applyGameModes();
        // 感染者多躯体：每回合按"环转"重排操纵者（bodyCount=1 时什么都不做）
        rotateBodyControllers();
        // 轮换无敌（v1.41.4）：本回合**在场的每位驾驶员**都获得 N 秒无敌
        // （通关者用 clearGraceSeconds；感染队用 infectionGraceSeconds；0 = 关闭）
        grantTurnGrace();
        // 注意：这里**不能**清空状态效果！交接时 grantCharacter 已经把上一位的效果整套搬过来了，
        // 以前这里有个 runner.removeAllEffects()，正好把继承来的效果清掉（"效果不继承"的真正原因）。
        // 开局时的效果清理由 RelayGame.applyStartConditions 负责。

        // 每回合只安排 1 个任务（常规 or 结算），完成后不再刷新
        if (tasksEnabled) {
            assignTurnTask();
        }
        RelayMod.LOGGER.info("[RelaySurvival] 回合 {}（{}）任务：{}", turnNumber,
                RelayRuntime.formatTime(base),
                !tasksEnabled ? "无（本队不发任务）"
                        : normalTask != null ? ("#" + normalTask.def.id() + " " + normalTask.def.displayName()
                        + " · " + normalTask.def.requirement().describe())
                        : (endTasks.isEmpty() ? "无（任务池被维度/时长过滤空了）"
                        : "结算型 #" + endTasks.get(0).def.id() + " " + endTasks.get(0).def.displayName()));
        if (tasksEnabled) {
            scheduleSudden();
        }

        broadcastTeam(Component.literal("▶ 第 " + round + " 轮 · 第 " + turnNumber + " 回合 · 轮到 ")
                .withStyle(ChatFormatting.AQUA)
                .append(Component.literal(runner.getName().getString()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal("（" + formatTime(base) + "）").withStyle(ChatFormatting.GRAY)));
        if (order.size() > 1) {
            // 大标题统一：所有"本回合真正在场的人"（接力者 / 多躯体的每位驾驶员）都看到同样的
            // 「mm:ss 轮到你了！」
            for (ServerPlayer member : onlineMembers()) {
                boolean onStage = member.getUUID().equals(runner.getUUID())
                        || (bodyCount > 1 && bodyFor(member) != null);
                if (onStage) {
                    RelaySupport.title(member, Component.literal(formatTime(base)),
                            Component.literal("轮到你了！"), 5, 40, 10);
                }
            }
        } else {
            // 单人队：不做 title 提醒，只给一次简单提示音
            RelaySupport.playSound(runner, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING, 0.8f, 1.2f);
        }
        RelayNetworking.broadcastHud();
    }

    private void resetTurnCounters() {
        breakCount = 0;
        placeCount = 0;
        arrowCount = 0;
        boatDistance = 0;
        ServerPlayer runner = currentRunner();
        lastTickPos = runner != null ? runner.position() : null;
    }

    public ServerPlayer peekNextRunner() {
        if (server == null || order.isEmpty()) {
            return null;
        }
        for (int i = 1; i <= order.size(); i++) {
            int candidate = (index + i) % order.size();
            ServerPlayer p = server.getPlayerList().getPlayer(order.get(candidate));
            // 注意：要额外判断"连接是否已断"——掉线但还没从玩家列表移除的瞬间，
            // getPlayer() 仍会返回他，会被误判成"在线"（连续掉两人时就会露出来）
            if (p != null && !p.hasDisconnected()) {
                return p;
            }
        }
        return null;
    }

    /** 名单里的下一位（不看是否在线）。 */
    private ServerPlayer immediateNextRunner() {
        if (server == null || order.isEmpty()) {
            return null;
        }
        ServerPlayer p = server.getPlayerList().getPlayer(order.get((index + 1) % order.size()));
        return p != null && !p.hasDisconnected() ? p : null;
    }

    /** 当前在线的所有玩家。 */
    public List<ServerPlayer> onlinePlayers() {
        return server == null ? List.of() : server.getPlayerList().getPlayers();
    }

    /** 正常交接：交给名单里的下一位（他在线才行，否则进入等待期）。 */
    private void handover(ServerPlayer prev) {
        handover(prev, immediateNextRunner());
    }

    /**
     * 交接给指定玩家。
     *
     * @param next 目标玩家；为 null 表示名单里下一位不在线 → 进入等待期
     */
    private void handover(ServerPlayer prev, ServerPlayer next) {
        RelayConfig config = RelayConfig.get();
        if (prev != null) {
            handoverPos = prev.position();
            handoverDim = prev.level().dimension();
        }
        if (next == null) {
            // 下一位正好掉线：进入 5 分钟等待期（tick freeze），等他上线或由玩家点击跳过
            UUID nextId = order.isEmpty() ? null : order.get((index + 1) % order.size());
            String name = nextId != null && stats.containsKey(nextId) ? stats.get(nextId).name : "下一位玩家";
            pendingHandoverFrom = prev != null ? prev.getUUID() : null;
            beginWait(false, name);
            return;
        }
        int nextIndex = order.indexOf(next.getUUID());
        if (nextIndex >= 0) {
            boolean wrapped = nextIndex <= index;
            index = nextIndex;
            if (wrapped) {
                round++;
                usedNormalThisRound.clear();
            }
        }

        // 角色交接：优先用"回合结束时冻结的那份快照"，这样即便中间经历等待期/旁观者飞走，
        // 下一位仍然落在上一回合结束的那一刻所在的位置与维度
        CharacterSnapshot snap = outgoingSnapshot;
        if (snap != null && prev != null && !snap.playerId().equals(prev.getUUID())) {
            snap = null;    // 快照不是这次的交出方，作废
        }
        if (snap == null && prev != null) {
            snap = snapshotOf(prev);
        }
        // 多躯体感染队（bodyCount>1）：**不做角色交接**——位置/效果/末影箱由躯体决定，
        // 物品栏留在玩家身上。否则就会出现"两副躯体被传到同一个点 / 物品栏串位"。
        // v1.41.9：判据改成"是不是感染队"，不再借 tasksEnabled 推断（否则关掉任务系统就会误判）。
        boolean bodyMode = bodyCount > 1 && isInfectionSide();
        if (bodyMode) {
            HotbarPreferenceManager.clearForTeam(this);
            // 什么都不传；位置由 applyBodies()/rotateBodyControllers() 负责
        } else if (snap != null && (prev == null || !prev.getUUID().equals(next.getUUID()))) {
            snap = HotbarPreferenceManager.applyOnHandover(this, prev, next, snap);
            ServerPlayer source = server != null ? server.getPlayerList().getPlayer(snap.playerId()) : null;
            boolean sourceOnline = source != null;
            grantCharacter(next, snap, sourceOnline);
            handoverPos = snap.pos();
            handoverDim = snap.dim();
        } else {
            HotbarPreferenceManager.clearForTeam(this);
            if (prev != null && config.teleportNextToHandover) {
                RelaySupport.teleport(next, prev.level(), prev.position());
            }
        }
        outgoingSnapshot = null;

        // 结算型任务：作用到"真正接手的那位"
        for (PendingOutcome outcome : pendingEndOutcomes) {
            resolveTask(outcome.instance(), outcome.success(),
                    outcome.success() ? "结算达成" : "结算未达成", next);
        }
        pendingEndOutcomes.clear();

        // 下一位的加时与状态效果在 startTurn 后施加
        if (!pendingNextEffects.isEmpty()) {
            for (Reward effect : pendingNextEffects) {
                if (effect.kind() == RewardKind.EFFECT_NEXT) {
                    RelaySupport.applyEffect(next, effect.id(), effect.value());
                }
            }
            pendingNextEffects.clear();
        }

        applyGameModes();
        // 奖励属于"接力角色"：把上一位身上的奖励整套交给接手的人（饱腹/避火…换人后依然有效）
        if (prev != null && next != null) {
            RewardSystem.transferAll(prev, next);
        }
        // 交接时把"仇恨还在交出方身上"的怪转给接手方（否则下一位一接手就被一群怪追着上一位打）
        transferMobAggro(prev, next);
        endWarningSecond = -1;
        // 接手提示音：只给交出方与接手方；同时在交接点播放幻术师分身音效（带距离衰减）
        RelaySupport.playSound(next, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL, 1.0f, 1.2f);
        if (prev != null && !prev.getUUID().equals(next.getUUID())) {
            RelaySupport.playSound(prev, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL, 0.6f, 0.9f);
        }
        if (!bodyMode && next != null && (prev == null || !prev.getUUID().equals(next.getUUID()))) {
            ServerLevel soundLevel = handoverDim != null && server != null ? server.getLevel(handoverDim) : null;
            if (soundLevel == null) {
                soundLevel = next.level();
            }
            Vec3 soundPos = handoverPos != null && soundLevel == next.level() ? handoverPos : next.position();
            RelaySupport.playWorldSound(soundLevel, soundPos,
                    net.minecraft.sounds.SoundEvents.ILLUSIONER_MIRROR_MOVE,
                    net.minecraft.sounds.SoundSource.PLAYERS, 1.2f, 1.0f);
        }
        broadcastTeam(Component.literal("接力棒交给 " + next.getName().getString())
                .withStyle(ChatFormatting.LIGHT_PURPLE));
        // 其他队伍只看到一行"谁交给了谁"（队色，名字前带头像）
        // 多躯体感染队（v1.40.9）：此时已经有一条"🔄 [感染队] 当前的感染者为 …"，
        // 这条"a ➜ b"会重复、而且会误导（交接的不是一个人，而是"按环转换躯体"），所以不显示。
        if (!bodyMode && (manager.isChallenge() || manager.isInfection())) {
            Component line = Component.literal("[" + teamName + "] ").withStyle(teamColor());
            if (prev != null) {
                line = line.copy().append(avatarOf(prev)).append(Component.literal(" "));
            }
            line = line.copy().append(Component.literal(
                            (prev != null ? prev.getName().getString() : "?") + " ➜ ")
                    .withStyle(teamColor()));
            if (next != null) {
                line = line.copy().append(avatarOf(next)).append(Component.literal(" "));
            }
            line = line.copy().append(Component.literal(next != null ? next.getName().getString() : "?")
                    .withStyle(teamColor()));
            manager.broadcastToOthers(this, line);
        }
        if (order.size() > 1) {
            RelaySupport.title(next, Component.literal("该你了！"), Component.literal("接力交接完成"), 5, 40, 10);
        } else if (next != null) {
            RelaySupport.playSound(next, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING, 0.8f, 1.2f);
        }
    }

    /**
     * 交接时把"仇恨还在交出方身上"的怪转给接手方：
     * 普通怪改 {@code setTarget}，中立怪（末影人 / 僵尸猪灵 / 铁傀儡 / 狼 / 蜜蜂…）连"持续怒气"一起转。
     * 只在同一维度内转移，避免把目标的仇恨指到别的维度的玩家身上。
     */
    private void transferMobAggro(ServerPlayer prev, ServerPlayer next) {
        if (prev == null || next == null || prev.getUUID().equals(next.getUUID())) {
            return;
        }
        try {
            if (!prev.level().dimension().equals(next.level().dimension())) {
                return;
            }
            AABB box = prev.getBoundingBox().inflate(48.0);
            for (net.minecraft.world.entity.Mob mob : prev.level()
                    .getEntitiesOfClass(net.minecraft.world.entity.Mob.class, box)) {
                if (mob.getTarget() == prev) {
                    mob.setTarget(next);
                }
                if (mob instanceof net.minecraft.world.entity.NeutralMob neutral) {
                    net.minecraft.world.entity.LivingEntity angryAt =
                            net.minecraft.world.entity.EntityReference.getLivingEntity(
                                    neutral.getPersistentAngerTarget(), prev.level());
                    if (angryAt == prev) {
                        neutral.setPersistentAngerTarget(
                                net.minecraft.world.entity.EntityReference
                                        .<net.minecraft.world.entity.LivingEntity>of(next));
                        neutral.startPersistentAngerTimer();
                    }
                }
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 交接转移怪仇恨失败", t);
        }
    }

    /** 等待期：把名单里的在线玩家全部切成旁观（谁都不该在冻结期间继续操作）。 */
    private void forceEveryoneSpectator() {
        if (server == null || !RelayConfig.get().forceSpectatorForOthers) {
            return;
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (order.contains(p.getUUID()) && p.gameMode() != GameType.SPECTATOR) {
                p.setGameMode(GameType.SPECTATOR);
            }
        }
    }

    /** 把本队在线成员全部切成旁观（用于全局等待期：世界冻结时谁都不该继续操作）。 */
    public void forceAllSpectator() {
        if (server == null || !RelayConfig.get().forceSpectatorForOthers) {
            return;
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (order.contains(p.getUUID()) && p.gameMode() != GameType.SPECTATOR) {
                p.setGameMode(GameType.SPECTATOR);
            }
        }
    }

    /** 按"当前接力者生存、其他人旁观"重新应用游戏模式（等待期结束后恢复用）。 */
    public void applyGameModes() {
        if (server == null || !RelayConfig.get().forceSpectatorForOthers) {
            return;
        }
        UUID runnerId = currentRunnerId();
        java.util.Set<UUID> survivors = new java.util.HashSet<>();
        if (runnerId != null) {
            survivors.add(runnerId);
        }
        // 感染者多躯体（bodyCount > 1）：每具存活躯体的操纵者都是生存
        if (bodyCount > 1 && !bodies.isEmpty()) {
            for (InfectedBody body : bodies) {
                if (body.controller != null && !body.isDead()) {
                    survivors.add(body.controller);
                }
            }
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!order.contains(p.getUUID())) {
                continue;
            }
            GameType want = survivors.contains(p.getUUID()) ? GameType.SURVIVAL : GameType.SPECTATOR;
            if (p.gameMode() != want) {
                p.setGameMode(want);
            }
        }
    }

    /**
     * 一具躯体保存的状态：位置/维度/状态效果/末影箱/朝向。
     *
     * <p>注意：**物品栏不属于躯体**（轮换时物品栏跟着玩家走），所以这里不存背包。
     */
    public record BodyState(Vec3 pos, ResourceKey<Level> dim,
                            List<net.minecraft.world.effect.MobEffectInstance> effects,
                            List<ItemStack> enderChest, float yRot, float xRot) {
    }

    /** 把玩家当前状态记进躯体。 */
    public BodyState captureBodyState(ServerPlayer player) {
        List<net.minecraft.world.effect.MobEffectInstance> effects = new ArrayList<>();
        for (var effect : player.getActiveEffects()) {
            effects.add(new net.minecraft.world.effect.MobEffectInstance(effect));
        }
        List<ItemStack> ender = new ArrayList<>();
        var enderChest = player.getEnderChestInventory();
        for (int i = 0; i < enderChest.getContainerSize(); i++) {
            ender.add(enderChest.getItem(i).copy());
        }
        return new BodyState(player.position(), player.level().dimension(), effects, ender,
                player.getYRot(), player.getXRot());
    }

    /**
     * 把躯体状态套到玩家身上：传送到安全落点 + 换效果 + 换末影箱 + 朝向。
     *
     * <p>落点用 {@link RelayGame#findSafeStand} 找"可站立格"，避免复活在墙里窒息。
     */
    public void applyBodyState(ServerPlayer player, BodyState state) {
        if (player == null || state == null) {
            return;
        }
        ServerLevel level = server == null ? null : server.getLevel(state.dim());
        if (level != null) {
            Vec3 safe = RelayGame.get().findSafeStand(level,
                    net.minecraft.core.BlockPos.containing(state.pos()));
            RelaySupport.teleport(player, level, safe != null ? safe : state.pos());
            player.setYRot(state.yRot());
            player.setYHeadRot(state.yRot());
            player.setXRot(state.xRot());
        }
        try {
            player.removeAllEffects();
            for (var effect : state.effects()) {
                var copy = new net.minecraft.world.effect.MobEffectInstance(effect);
                if (!player.addEffect(copy)) {
                    player.forceAddEffect(copy, null);
                }
            }
            var enderChest = player.getEnderChestInventory();
            for (int i = 0; i < enderChest.getContainerSize(); i++) {
                enderChest.setItem(i, i < state.enderChest().size()
                        ? state.enderChest().get(i).copy() : ItemStack.EMPTY);
            }
            player.containerMenu.broadcastChanges();
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 应用躯体状态失败", t);
        }
    }

    private ServerPlayer playerOf(UUID id) {
        return id == null || server == null ? null : server.getPlayerList().getPlayer(id);
    }

    /**
     * 感染者多躯体：按"环转"重排操纵者（{@code 躯体 i → order[(index + i) % n]}）。
     *
     * <p>等价于"观战者补 A、A 的操纵者去 B、B 的操纵者变观战"，对 3/4 具通用。
     * <b>不走 handover 的角色交接</b>：位置/效果/末影箱按躯体还原，物品栏留在玩家身上。
     */
    public void rotateBodyControllers() {
        if (bodyCount <= 1 || bodies.isEmpty() || order.isEmpty() || server == null) {
            applyGameModes();
            return;
        }
        // 1) 采集：每具躯体当前操纵者的**完整状态**（背包/装备/末影箱/效果/位置/重生点/骑乘）
        for (InfectedBody body : bodies) {
            ServerPlayer current = playerOf(body.controller);
            if (current != null && !current.isSpectator() && !body.isDead()) {
                body.state = snapshotOf(current);
            }
        }
        // 2) 选人（v1.41.3）：「最少驾驶优先 + 同一躯体禁止连任」
        //
        // 0 号躯体固定给本轮接力者（order[index]）；其余躯体在"剩下的在线成员"里挑**累计驾驶回合最少**的人，
        // 并且**同一具躯体不允许连续两回合给同一个人**（没人可选时自动放开）。
        //
        // 为什么不再用 body i → order[(index+i)%n]：正赛日志（10-24 21:36–21:54）里，存活者阵亡会不断
        // 追加到 order 末尾，index 总停在末尾、n 也不断变大，(index+1)%n 每次都绕回 order[0]，
        // 那一具躯体被 order[0] 的玩家一个人占了 30 分钟。
        // 离线仿真（tools/rotation_sim4.py，3000 次随机加入）对比：
        //   旧公式   不公平度 0.58 ｜ 同躯体最长连任 1.88
        //   1.41.2   不公平度 0.68 ｜ 同躯体最长连任 2.31
        //   现在     不公平度 0.09 ｜ 同躯体最长连任 1.00 ｜ 新玩家平均 1.2 回合就能上车
        int n = order.size();
        java.util.Set<UUID> prevControllers = new java.util.HashSet<>();
        for (InfectedBody body : bodies) {
            if (body.controller != null) {
                prevControllers.add(body.controller);
            }
        }
        UUID runnerId = order.get(index);
        java.util.List<UUID> others = new java.util.ArrayList<>();
        for (int k = 1; k <= n; k++) {
            UUID id = order.get((index + k) % n);
            if (id.equals(runnerId) || others.contains(id)) {
                continue;
            }
            ServerPlayer p = playerOf(id);
            if (p != null && !p.hasDisconnected()) {
                others.add(id);
            }
        }
        java.util.Set<UUID> nextControllers = new java.util.HashSet<>();
        java.util.Set<UUID> assignedThisTurn = new java.util.HashSet<>();
        StringBuilder who = new StringBuilder();
        for (int i = 0; i < bodies.size(); i++) {
            InfectedBody body = bodies.get(i);
            UUID next;
            if (i == 0) {
                next = runnerId;                       // 本轮接力者开 0 号躯体
            } else {
                next = pickBodyDriver(body.id, others, assignedThisTurn);
            }
            if (next == null) {
                body.controller = null;
                continue;
            }
            assignedThisTurn.add(next);
            nextControllers.add(next);
            if (next.equals(body.controller)) {
                continue;
            }
            body.controller = next;
            ServerPlayer p = playerOf(next);
            if (who.length() > 0) {
                who.append("、");
            }
            who.append("躯体#").append(body.id).append("→")
                    .append(p == null ? next : p.getName().getString());
        }
        // 记账：本回合每位上场驾驶员的累计回合 / 连任计数
        recordBodyDriving();
        if (1 + others.size() < bodies.size()) {
            RelayMod.LOGGER.info("[RelaySurvival][{}] 本轮可上场 {} 人 / {} 具躯体（多出来的躯体空缺）",
                    teamName, 1 + others.size(), bodies.size());
        }
        // 3) 应用：新操纵者套用该躯体的完整状态
        for (InfectedBody body : bodies) {
            ServerPlayer p = playerOf(body.controller);
            if (p == null) {
                continue;
            }
            if (body.isDead()) {
                p.setGameMode(GameType.SPECTATOR);
                stripCharacter(p);      // 躯体的东西已经存在 body.state 里
                continue;
            }
            if (body.state != null) {
                grantCharacter(p, body.state, false);
            }
        }
        // 4) 变成旁观的玩家：身上的东西已经存进他刚才的躯体，清空以免复制
        for (ServerPlayer p : onlineMembers()) {
            if (!nextControllers.contains(p.getUUID())) {
                stripCharacter(p);
            }
        }
        applyGameModes();
        if (who.length() > 0) {
            for (InfectedBody body : bodies) {
                if (body.isDead()) {
                    continue;
                }
                ServerPlayer bp = playerOf(body.controller);
                if (bp != null) {
                    RelaySupport.playWorldSound(bp.level(), bp.position(),
                            net.minecraft.sounds.SoundEvents.ILLUSIONER_MIRROR_MOVE,
                            net.minecraft.sounds.SoundSource.PLAYERS, 1.2f, 1.0f);
                }
            }
            // 面向全体（尤其是通关队）：不要"谁换到哪"的细节，只报"当前在场的感染者是谁"
            StringBuilder roster = new StringBuilder();
            for (InfectedBody body : bodies) {
                ServerPlayer bp = playerOf(body.controller);
                if (bp == null) {
                    continue;
                }
                if (roster.length() > 0) {
                    roster.append("、");
                }
                roster.append(bp.getName().getString());
            }
            String line = roster.length() == 0
                    ? "🔄 [感染队] 当前没有在场上行动的感染者"
                    : "🔄 [感染队] 当前的感染者为 " + roster;
            broadcastTeam(Component.literal(line).withStyle(ChatFormatting.LIGHT_PURPLE));
            // 通关队也要看到（他们需要知道有几个感染者/分别是谁）；
            // 用 broadcastToOthers 而不是 broadcast：broadcast 会把本队再发一遍（v1.41.0 修重复）
            if (manager != null) {
                manager.broadcastToOthers(this, Component.literal(line).withStyle(ChatFormatting.LIGHT_PURPLE));
            }
            RelayMod.LOGGER.info("[RelaySurvival][{}] 躯体轮换：{}", teamName, who);
        }
        // 提示统一交给原版流程：交接倒计时由 RelayGame.beginGlobalCountdown 统一广播（含聊天栏 + 音效），
        // 回合开始的「mm:ss 轮到你了！」在大标题里统一发给所有驾驶员（见 startTurn）。
        for (ServerPlayer p : onlineMembers()) {
            if (nextControllers.contains(p.getUUID()) && !prevControllers.contains(p.getUUID())) {
                InfectedBody mine = bodyFor(p);
                if (mine != null) {
                    RelayMod.LOGGER.info("[RelaySurvival][{}] {} 从旁观转为驾驶 躯体#{}", teamName,
                            p.getName().getString(), mine.id);
                }
            }
        }
    }

    /** 按当前操纵者把每具躯体的状态应用上去（存活 → 生存 + 完整状态；死亡 → 旁观）。 */
    public void applyBodies() {
        if (bodyCount <= 1) {
            applyGameModes();
            return;
        }
        for (InfectedBody body : bodies) {
            ServerPlayer p = playerOf(body.controller);
            if (p == null) {
                continue;
            }
            if (body.isDead()) {
                p.setGameMode(GameType.SPECTATOR);
                continue;
            }
            if (body.state == null) {
                body.state = snapshotOf(p);   // 第一次：以他当前状态作为该躯体起点
            } else {
                grantCharacter(p, body.state, false);
            }
        }
        applyGameModes();
    }

    /** 有人进来：不再自动入队，改为弹一个"点击加入"的按钮。 */
    public void onPlayerJoin(ServerPlayer player) {
        if (!isRunning()) {
            return;
        }
        // 情况零（多躯体，v1.40.9）：掉线的驾驶员回来了 → 立刻绑回原来那具躯体并还原状态。
        // 之前这里什么都不做：躯体一直"空缺"、位置还留在他旁观时飞出去的地方、死亡也不走感染逻辑。
        if (bodyCount > 1 && droppedBodies.containsKey(player.getUUID())) {
            int restoredId = droppedBodies.remove(player.getUUID());
            InfectedBody body = bodyById(restoredId);
            if (body != null && body.controller == null) {
                boolean wasWaiting = phase == Phase.WAITING && waitForDroppedRunner;
                body.controller = player.getUUID();
                if (body.isDead()) {
                    // 躯体还在冷却：人先旁观，装备留在躯体里，冷却结束由 tickBodies 交还
                    player.setGameMode(GameType.SPECTATOR);
                } else if (body.state != null) {
                    grantCharacter(player, body.state, false);   // 位置/背包/效果/血量/重生点全部还原
                }
                if (wasWaiting) {
                    setTicksFrozen(false);
                    stopWaitWatchdog();
                    clearWaitMarkers();                 // 撤掉离线替身
                    remainingTicks = Math.max(20, droppedRemainingTicks);
                    outgoingSnapshot = null;
                    phase = Phase.RUNNING;
                }
                strippedPlayers.remove(player.getUUID());
                applyGameModes();
                RelayMod.LOGGER.info("[RelaySurvival][{}] 进服分支：掉线驾驶员 {} 回来了 → 绑回躯体#{}（位置已还原）",
                        teamName, player.getName().getString(), restoredId);
                broadcastTeam(Component.literal("感染者 " + player.getName().getString()
                        + " 已回到场上（位置与装备已还原）").withStyle(ChatFormatting.GREEN));
                RelayNetworking.broadcastHud();
                return;
            }
        }
        // 情况一：掉线的接力者回来了 —— 解冻并继续他自己的回合（剩余时间与随身物资都还在他身上）
        if (phase == Phase.WAITING && waitForDroppedRunner && player.getUUID().equals(currentRunnerId())) {
            RelayMod.LOGGER.info("[RelaySurvival][{}] 进服分支：掉线接力者 {} 回来了（解冻）", teamName,
                    player.getName().getString());
            setTicksFrozen(false);
            stopWaitWatchdog();
            clearWaitMarkers();               // 接力者回来了：撤掉替身
            remainingTicks = Math.max(20, droppedRemainingTicks);
            outgoingSnapshot = null;          // 没交给别人，作废快照
            strippedPlayers.remove(player.getUUID());
            phase = Phase.RUNNING;
            applyGameModes();
            broadcastTeam(Component.literal("接力者 " + player.getName().getString() + " 已回来，继续他的回合（剩余 "
                    + formatTime(remainingSeconds()) + "）").withStyle(ChatFormatting.GREEN));
            RelayNetworking.broadcastHud();
            return;
        }
        // 情况二：等待期里下一位上线了 —— 立刻完成交接，不必等满 5 分钟
        if (phase == Phase.WAITING && !waitForDroppedRunner && isPendingNext(player)) {
            RelayMod.LOGGER.info("[RelaySurvival][{}] 进服分支：等待中的下一位 {} 上线了（立刻交接）", teamName,
                    player.getName().getString());
            broadcastTeam(Component.literal(player.getName().getString() + " 已上线，继续接力")
                    .withStyle(ChatFormatting.GREEN));
            finishWait(false);
            return;
        }
        // 情况三：随身物资已经被下一位继承的玩家：清空他身上的东西，避免复制
        if (strippedPlayers.remove(player.getUUID())) {
            RelayMod.LOGGER.info("[RelaySurvival][{}] 进服分支：{} 的物资已交给下一位（清空他身上）", teamName,
                    player.getName().getString());
            stripCharacter(player);
            broadcastTeam(Component.literal(player.getName().getString()
                    + " 回来了：他的角色物资已经随接力棒交给下一位，身上清空").withStyle(ChatFormatting.GRAY));
        }

        if (order.contains(player.getUUID())) {
            RelayMod.LOGGER.info("[RelaySurvival][{}] 进服分支：{} 在队列里（旁观={}）", teamName,
                    player.getName().getString(), !isRunner(player));
            if (RelayConfig.get().forceSpectatorForOthers && !isRunner(player)) {
                player.setGameMode(GameType.SPECTATOR);
            }
            RelayNetworking.sendHud(player);
            return;
        }

        // 不在队列：保持旁观 + 弹"点击加入"按钮（不再自动入队）
        RelayMod.LOGGER.info("[RelaySurvival][{}] 进服分支：{} 不在队列（旁观 + 加入按钮）", teamName,
                player.getName().getString());
        if (RelayConfig.get().forceSpectatorForOthers) {
            player.setGameMode(GameType.SPECTATOR);
        }
        player.sendSystemMessage(Component.literal("你现在是旁观者。").withStyle(ChatFormatting.GRAY)
                .append(joinQueueButton()));
        RelayNetworking.sendHud(player);
    }

    /** "点击加入接力队列"按钮（点击后执行 /relayjoin）。 */
    public static Component joinQueueButton() {
        return Component.literal(" [ 点击加入接力队列 ]")
                .withStyle(net.minecraft.network.chat.Style.EMPTY
                        .withColor(ChatFormatting.AQUA)
                        .withBold(true)
                        .withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/relayjoin"))
                        .withHoverEvent(new net.minecraft.network.chat.HoverEvent.ShowText(
                                Component.literal("加入队尾，轮到你时自动接手"))));
    }

    /** 把一名玩家加入队尾（/relay add 或点击按钮）。 */
    public boolean addToQueue(ServerPlayer player) {
        if (player == null || order.contains(player.getUUID())) {
            return false;
        }
        order.add(player.getUUID());
        PlayerStats st = stats.computeIfAbsent(player.getUUID(), PlayerStats::new);
        st.name = player.getName().getString();
        applyGameModes();
        syncScoreboardTeam();   // 同步原版队伍：/team join relay_xxx <玩家>
        // 原来是单人队（不派发任务、计时也没走）：现在凑够 2 人了，本回合**重新开始**
        if (order.size() == 2) {
            restartTurnForNewMember();
        } else {
            RelayNetworking.broadcastHud();
        }
        broadcastTeam(Component.literal(player.getName().getString() + " 加入了接力队列（队尾第 "
                + order.size() + " 位）").withStyle(ChatFormatting.GRAY));
        return true;
    }

    /**
     * 队伍从"单人"变成多人（加入队列 / 从别的队转来）时调用：
     * 把回合状态重置为**全新回合**（满时长 + 新任务），并把卡在 PAUSED 的状态恢复成 RUNNING。
     */
    public void restartTurnForNewMember() {
        if (phase == Phase.IDLE || phase == Phase.COUNTDOWN) {
            return;
        }
        remainingTicks = turnTotalTicks;
        normalTask = null;
        suddenTask = null;
        endTasks.clear();
        suddenSpawned = false;
        suddenCountdownTicks = 0;
        pendingSuddenDef = null;
        endWarningSecond = -1;
        if (phase == Phase.PAUSED) {
            pausedByCommand = false;
            phase = Phase.RUNNING;
        }
        // 注意：这里必须尊重 tasksEnabled —— 感染模式里"有人加入感染队"会走到这里，
        // 之前无条件派任务，导致感染者也会拿到主线/突发任务。
        if (tasksEnabled) {
            assignTurnTask();
            scheduleSudden();
        } else {
            suddenTriggerTick = -1;
            suddenCountdownTicks = 0;
        }
        broadcastTeam(Component.literal("现在有 " + order.size() + " 人：本回合从完整时长重新开始")
                .withStyle(ChatFormatting.YELLOW));
        RelayNetworking.broadcastHud();
    }

    /** 该队是否有人在线。 */
    public boolean hasOnlineMember() {
        return !onlineMembers().isEmpty();
    }

    /** 卡在 PAUSED 但实际有人在线时自动恢复（例如成员转队后索引失效）。 */
    public void ensureRunnable() {
        if (phase == Phase.PAUSED && !pausedByCommand && hasOnlineMember()) {
            phase = Phase.RUNNING;
            startTurn();
        }
    }

    /** 把一名玩家移出队列（/relay remove <玩家名>）。 */
    public boolean removeFromQueue(String name) {
        if (name == null || order.isEmpty()) {
            return false;
        }
        ServerPlayer target = server != null ? server.getPlayerList().getPlayer(name) : null;
        UUID id = target != null ? target.getUUID() : null;
        if (id == null) {
            for (PlayerStats st : stats.values()) {
                if (st.name.equalsIgnoreCase(name)) {
                    id = st.uuid;
                    break;
                }
            }
        }
        if (id == null || !order.contains(id)) {
            return false;
        }
        if (id.equals(currentRunnerId()) && (phase == Phase.RUNNING || phase == Phase.COUNTDOWN)) {
            endTurn("该玩家被移出队列");
        }
        int idx = order.indexOf(id);
        order.remove(idx);
        if (order.isEmpty()) {
            phase = Phase.IDLE;
            broadcastTeam(Component.literal("接力队列已空，游戏结束").withStyle(ChatFormatting.RED));
            syncScoreboardTeam();
            RelayNetworking.broadcastHud();
            return true;
        }
        if (idx < index) {
            index--;
        }
        if (index >= order.size()) {
            index = 0;
        }
        // 多躯体：被移出的人如果是驾驶员，他的躯体交还给别人（不能变灰没人开）
        if (bodyCount > 1) {
            boolean released = false;
            for (InfectedBody body : bodies) {
                if (id.equals(body.controller)) {
                    body.controller = null;
                    released = true;
                    RelayMod.LOGGER.info("[RelaySurvival][{}] 驾驶员被移出，躯体#{} 空缺，重新分配",
                            teamName, body.id);
                }
            }
            if (released) {
                reassignBodies();
            }
        }
        if (target != null) {
            // 被移出队列后保持旁观（他还要继续观战，不该回到生存模式）
            target.setGameMode(GameType.SPECTATOR);
        }
        // 变回单人队：把回合状态清干净（否则下次有人加入会接着残局计时）
        if (order.size() <= 1 || matchPoint) {
            resetToSoloTurn();
        }
        applyGameModes();
        syncScoreboardTeam();   // 同步原版队伍：/team leave relay_xxx
        if (order.size() > 1 && !matchPoint) {
            RelayNetworking.broadcastHud();
        }
        broadcastTeam(Component.literal(name + " 已被移出接力队列").withStyle(ChatFormatting.GRAY));
        return true;
    }

    /**
     * 把"上一位接力者"换回来接替当前接力者（/relay back）。
     *
     * <p>角色（位置/背包/装备/经验/效果）从当前接力者交给上一位，随后开始他的新回合。
     */
    public boolean switchToPreviousRunner(String reason) {
        if (!isRunning() || order.size() < 2 || phase == Phase.WAITING) {
            return false;
        }
        ServerPlayer current = currentRunner();
        if (current == null) {
            return false;
        }
        int prevIndex = (index - 1 + order.size()) % order.size();
        ServerPlayer prev = server != null ? server.getPlayerList().getPlayer(order.get(prevIndex)) : null;
        if (prev == null) {
            broadcastTeam(Component.literal("上一位接力者不在线，无法换回").withStyle(ChatFormatting.RED));
            return false;
        }
        if (prev.getUUID().equals(current.getUUID())) {
            return false;
        }
        // 冻结当前角色的快照，交给上一位
        outgoingSnapshot = snapshotOf(current);
        broadcastTeam(Component.literal("↩ " + (reason == null ? "换回上一位接力者" : reason)
                + "：" + prev.getName().getString()).withStyle(ChatFormatting.AQUA));
        RelayMod.LOGGER.info("[RelaySurvival][{}] 换回上一位接力者：{} → {}",
                teamName, current.getName().getString(), prev.getName().getString());
        phase = Phase.RUNNING;
        handover(current, prev);
        if (phase == Phase.RUNNING || phase == Phase.PAUSED || phase == Phase.COUNTDOWN) {
            phase = Phase.RUNNING;
            startTurn();
        }
        return true;
    }

    /**
     * 把队列里的某位玩家向前/向后挪一个位置（{@code delta = -1} 向前，{@code +1} 向后）。
     *
     * @return 是否移动成功
     */
    public boolean moveInQueue(String name, int delta) {
        if (name == null || delta == 0 || order.size() < 2) {
            return false;
        }
        ServerPlayer target = server != null ? server.getPlayerList().getPlayer(name) : null;
        UUID id = target != null ? target.getUUID() : null;
        if (id == null) {
            for (PlayerStats st : stats.values()) {
                if (st.name.equalsIgnoreCase(name)) {
                    id = st.uuid;
                    break;
                }
            }
        }
        if (id == null) {
            return false;
        }
        int from = order.indexOf(id);
        if (from < 0) {
            return false;
        }
        int to = (from + (delta > 0 ? 1 : -1) + order.size()) % order.size();   // 队首/队尾自动绕回
        if (to == from) {
            return false;
        }
        UUID runnerId = currentRunnerId();
        order.remove(from);
        order.add(to, id);
        // 保持"当前接力者"不变：index 重新指向他
        if (runnerId != null) {
            int newIndex = order.indexOf(runnerId);
            if (newIndex >= 0) {
                index = newIndex;
            }
        }
        broadcastQueueOrder();
        syncScoreboardTeam();
        String who = stats.containsKey(id) ? stats.get(id).name : name;
        broadcastTeam(Component.literal("🔀 " + who + (delta < 0 ? " 向前" : " 向后")
                + "挪到第 " + (to + 1) + " 棒").withStyle(ChatFormatting.AQUA));
        RelayMod.LOGGER.info("[RelaySurvival][{}] 队列调整：{} {} → 第 {} 位",
                teamName, who, delta < 0 ? "上移" : "下移", to + 1);
        return true;
    }

    public boolean isInQueue(ServerPlayer player) {
        return player != null && order.contains(player.getUUID());
    }

    /** 任务代号：按维度前缀 + 三位编号（如 EXP-012 / NET-004 / END-002 / SUD-007）。 */
    private String taskCode(TaskDefinition def) {
        String prefix = switch (def.dimension()) {
            case NETHER_ONLY -> "NET";
            case END_ONLY -> "END";
            default -> "EXP";
        };
        if (def.kind() == TaskKind.SUDDEN) {
            prefix = "SUD";
        }
        return String.format("%s-%03d", prefix, def.id());
    }

    /** 玩家头像（聊天栏内联，26.x 原生支持）。 */
    public static Component avatarOf(ServerPlayer player) {
        if (player == null) {
            return Component.empty();
        }
        try {
            return Component.object(new net.minecraft.network.chat.contents.objects.PlayerSprite(
                    net.minecraft.world.item.component.ResolvableProfile.createResolved(player.getGameProfile()), true));
        } catch (Throwable t) {
            return Component.literal("●");
        }
    }

    /** 播报队列顺序：每个名字前带头像。 */
    public void broadcastQueueOrder() {
        Component line = Component.literal("接力顺序：").withStyle(ChatFormatting.GRAY);
        for (int i = 0; i < order.size(); i++) {
            UUID id = order.get(i);
            ServerPlayer p = server != null ? server.getPlayerList().getPlayer(id) : null;
            PlayerStats st = stats.get(id);
            String name = p != null ? p.getName().getString() : (st != null ? st.name : "?");
            if (p != null) {
                line = line.copy().append(avatarOf(p));
            }
            line = line.copy().append(Component.literal(" " + name).withStyle(i == index
                    ? ChatFormatting.GOLD : ChatFormatting.WHITE));
            if (i < order.size() - 1) {
                line = line.copy().append(Component.literal(" ➜ ").withStyle(ChatFormatting.DARK_GRAY));
            }
        }
        broadcastTeam(line);
    }

    /** 队列顺序描述（序号 + 名字 + 在线状态 + 当前接力者）。 */
    public String queueDescription() {
        if (order.isEmpty()) {
            return "（空）";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < order.size(); i++) {
            UUID id = order.get(i);
            PlayerStats st = stats.get(id);
            String name = st != null ? st.name : id.toString().substring(0, 8);
            boolean online = server != null && server.getPlayerList().getPlayer(id) != null;
            sb.append(i + 1).append('.').append(name);
            if (i == index) {
                sb.append("(当前)");
            }
            if (!online) {
                sb.append("[离线]");
            }
            if (i < order.size() - 1) {
                sb.append(" → ");
            }
        }
        return sb.toString();
    }

    /** 旁观者跟随：离当前接力者太远就直接拉回来（防止旁观者跑丢）。 */
    private void enforceSpectatorLeash() {
        int radius = RelayConfig.get().spectatorLeashRadius;
        if (radius <= 0 || server == null || phase != Phase.RUNNING) {
            return;
        }
        ServerPlayer runner = currentRunner();
        if (runner == null || runner.isSpectator()) {
            return;
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!p.isSpectator() || p.getUUID().equals(runner.getUUID())) {
                continue;
            }
            boolean far = !p.level().dimension().equals(runner.level().dimension())
                    || RelaySupport.horizontalDistance(p.position(), runner.position()) > radius
                    || Math.abs(p.getY() - runner.getY()) > radius;
            if (far) {
                RelaySupport.teleport(p, runner.level(), runner.position());
            }
        }
    }

    /** 当前接力者在回合中途掉线。 */
    public void onPlayerDisconnect(ServerPlayer player) {
        if (!isRunning() || player == null) {
            return;
        }
        // 多躯体：驾驶员掉线 → 该躯体交还，并复用原来的"异常退出"流程（冻结世界 + 全员旁观 + 5:00 等待）
        if (bodyCount > 1) {
            InfectedBody body = bodyFor(player);
            if (body != null) {
                // 记住"这具躯体现在归谁 + 他掉线那一刻的完整状态"（背包/位置/效果/血量）：
                // 重进时按这份还原，避免"他在旁观期间飞出去的位置"变成下一次上场的落点。
                body.state = snapshotOf(player);
                body.controller = null;
                droppedBodies.put(player.getUUID(), body.id);
                try {
                    stripCharacter(player);   // 人身上清空：物品已存进躯体，避免离线存档里再留一份
                } catch (Throwable t) {
                    RelayMod.LOGGER.warn("[RelaySurvival] 清空掉线驾驶员随身物品失败（不影响暂停）", t);
                }
                RelayMod.LOGGER.info("[RelaySurvival][{}] 驾驶员 {} 掉线，躯体#{} 进入异常等待",
                        teamName, player.getName().getString(), body.id);
                droppedRemainingTicks = Math.max(20, remainingTicks);
                beginWait(true, player.getName().getString());
                RelayNetworking.broadcastHud();
                return;
            }
        }
        if (phase == Phase.RUNNING && player.getUUID().equals(currentRunnerId())) {
            droppedRemainingTicks = Math.max(20, remainingTicks);
            outgoingSnapshot = snapshotOf(player);
            // 在掉线者的位置放一个假人（mannequin），表示"接力者掉线了"
            spawnWaitMarker(player, player.position(), player.level().dimension(),
                    player.getName().getString() + "（掉线）");
            beginWait(true, player.getName().getString());
        } else {
            // 其他人掉线：如果他们身上带着"角色"（例如刚接手），记录一下位置，便于后续排查
            RelayMod.LOGGER.info("[RelaySurvival] {} 掉线（非当前接力者）", player.getName().getString());
        }
    }

    /** 记录一名玩家的完整角色状态。 */
    private CharacterSnapshot snapshotOf(ServerPlayer player) {
        List<ItemStack> inv = new ArrayList<>();
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            inv.add(inventory.getItem(i).copy());
        }
        List<ItemStack> equipment = new ArrayList<>();
        for (net.minecraft.world.entity.EquipmentSlot slot : net.minecraft.world.entity.EquipmentSlot.values()) {
            equipment.add(player.getItemBySlot(slot).copy());
        }
        List<ItemStack> enderChest = new ArrayList<>();
        var ender = player.getEnderChestInventory();
        for (int i = 0; i < ender.getContainerSize(); i++) {
            enderChest.add(ender.getItem(i).copy());
        }
        net.minecraft.server.level.ServerPlayer.RespawnConfig respawnConfig = player.getRespawnConfig();
        List<net.minecraft.world.effect.MobEffectInstance> effects = new ArrayList<>();
        for (var effect : player.getActiveEffects()) {
            effects.add(new net.minecraft.world.effect.MobEffectInstance(effect));
        }
        return new CharacterSnapshot(player.getUUID(), player.getName().getString(),
                player.position(), player.level().dimension(),
                inv, equipment, enderChest, effects,
                respawnConfig != null ? respawnConfig.respawnData() : null,
                respawnConfig != null && respawnConfig.forced(),
                inventory.getSelectedSlot(),
                player.experienceLevel, player.totalExperience, player.experienceProgress,
                player.getHealth(), player.getFoodData().getFoodLevel(),
                player.getFoodData().getSaturationLevel(),
                player.getVehicle() == null ? null : player.getVehicle().getUUID());
    }

    /**
     * 把一份"角色"交给接手的人。
     *
     * @param clearSource true = 同时清空原主身上的东西（原主在线时用，避免复制）；
     *                    false = 原主已离线，改由清空其存档（{@link #scrubOfflinePlayerData}）
     */
    private void grantCharacter(ServerPlayer next, CharacterSnapshot snap, boolean clearSource) {
        ServerPlayer source = server != null ? server.getPlayerList().getPlayer(snap.playerId()) : null;
        ServerLevel level = server != null ? server.getLevel(snap.dim()) : null;

        // 位置与维度（用快照，而不是原主"现在"在哪）
        ServerLevel targetLevel = level != null ? level : next.level();
        Vec3 targetPos = snap.pos();
        Vec3 safePos = RelayGame.get().findSafeStand(targetLevel,
                net.minecraft.core.BlockPos.containing(targetPos));
        RelaySupport.teleport(next, targetLevel, safePos != null ? safePos : targetPos);

        // 背包与装备
        var inventory = next.getInventory();
        int size = Math.min(inventory.getContainerSize(), snap.inventory().size());
        for (int i = 0; i < size; i++) {
            inventory.setItem(i, snap.inventory().get(i).copy());
        }
        var slots = net.minecraft.world.entity.EquipmentSlot.values();
        for (int i = 0; i < slots.length && i < snap.equipment().size(); i++) {
            // ⚠ MAINHAND 不是独立格子，它是"当前选中的快捷栏槽位"的别名：
            // 写它会覆盖接手人**当前选中**的那一格（而不是写回物品原本所在的格子）。
            // 快捷栏物品已经在上面按格子复制好了，这里必须跳过 MAINHAND。
            if (slots[i] == net.minecraft.world.entity.EquipmentSlot.MAINHAND) {
                continue;
            }
            next.setItemSlot(slots[i], snap.equipment().get(i).copy());
        }
        // 手持槽位也随角色走（不然接手人手里会是他自己原来的格位对应的物品）
        try {
            int selected = Math.max(0, Math.min(8, snap.selectedSlot()));
            inventory.setSelectedSlot(selected);
            next.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket(selected));
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 同步手持槽位失败", t);
        }
        next.experienceLevel = snap.xpLevel();
        next.totalExperience = snap.xpTotal();
        next.experienceProgress = snap.xpProgress();
        next.setHealth(Math.max(1.0f, snap.health()));
        next.getFoodData().setFoodLevel(snap.food());
        next.getFoodData().setSaturation(snap.saturation());
        next.setDeltaMovement(Vec3.ZERO);
        next.fallDistance = 0f;

        // 末影箱
        var nextEnder = next.getEnderChestInventory();
        for (int i = 0; i < snap.enderChest().size() && i < nextEnder.getContainerSize(); i++) {
            nextEnder.setItem(i, snap.enderChest().get(i).copy());
        }
        // 状态效果：先清掉接手人自己的，再把原主身上的效果整套搬过来
        next.removeAllEffects();
        for (var effect : snap.effects()) {
            try {
                if (!next.addEffect(new net.minecraft.world.effect.MobEffectInstance(effect))) {
                    next.forceAddEffect(new net.minecraft.world.effect.MobEffectInstance(effect), null);
                }
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 继承状态效果失败", t);
            }
        }
        // 重生点（床/重生锚）
        if (snap.respawn() != null) {
            next.setRespawnPosition(new ServerPlayer.RespawnConfig(snap.respawn(), snap.respawnForced()), false);
        }
        // 骑乘状态：原来的载具还在就重新骑上去
        if (snap.vehicle() != null) {
            try {
                var vehicle = next.level() instanceof ServerLevel serverLevel
                        ? serverLevel.getEntity(snap.vehicle()) : null;
                if (vehicle != null) {
                    next.startRiding(vehicle, true, true);
                }
            } catch (Throwable t) {
                RelayMod.LOGGER.debug("[RelaySurvival] 恢复骑乘失败", t);
            }
        }

        // 进度（成就）与配方：从原主完整搬一份过来
        if (source != null) {
            transferProgress(source, next);
        } else {
            transferProgressFromFile(snap.playerId(), next);
        }

        next.containerMenu.broadcastChanges();
        // 骑乘状态：原主骑着的载具一并交给接手人（同维度、同交接点）
        if (source != null && !source.getUUID().equals(next.getUUID())) {
            try {
                var vehicle = source.getVehicle();
                if (vehicle != null) {
                    source.stopRiding();
                    vehicle.setPos(next.getX(), next.getY(), next.getZ());
                    next.startRiding(vehicle);
                }
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 交接骑乘状态失败", t);
            }
        }

        if (clearSource && source != null && !source.getUUID().equals(next.getUUID())) {
            stripCharacter(source);
            source.setHealth(Math.max(1.0f, source.getHealth()));
        } else if (!clearSource && !snap.playerId().equals(next.getUUID())) {
            // 原主已离线 → 清掉他的存档，避免物资复制。
            // v1.40.9：快照的主人**就是**接手人（掉线重进、原样还给他）时不能清，
            // 否则会把他的存档连同进度一起洗掉。
            strippedPlayers.add(snap.playerId());
            scrubOfflinePlayerData(snap.playerId());
        }
        RelayMod.LOGGER.info("[RelaySurvival] 已把 {} 的角色（位置/背包/末影箱/重生点/经验/进度）交给 {}",
                snap.name(), next.getName().getString());
    }

    /**
     * 原主已离线时，直接读他的进度存档（{@code world/advancements/<uuid>.json}）把已完成的条件补到接手人身上。
     */
    private void transferProgressFromFile(UUID fromId, ServerPlayer to) {
        if (server == null) {
            return;
        }
        try {
            java.nio.file.Path path = server.getWorldPath(
                    net.minecraft.world.level.storage.LevelResource.PLAYER_ADVANCEMENTS_DIR)
                    .resolve(fromId + ".json");
            if (!java.nio.file.Files.exists(path)) {
                return;
            }
            com.google.gson.JsonObject root;
            try (java.io.Reader reader = java.nio.file.Files.newBufferedReader(
                    path, java.nio.charset.StandardCharsets.UTF_8)) {
                root = com.google.gson.JsonParser.parseReader(reader).getAsJsonObject();
            }
            var manager = server.getAdvancements();
            var target = to.getAdvancements();
            int criteria = 0;
            int advancements = 0;
            for (var entry : root.entrySet()) {
                Identifier id = Identifier.tryParse(entry.getKey());
                if (id == null || !entry.getValue().isJsonObject()) {
                    continue;
                }
                var holder = manager.get(id);
                if (holder == null) {
                    continue;
                }
                com.google.gson.JsonObject obj = entry.getValue().getAsJsonObject();
                if (!obj.has("criteria") || !obj.get("criteria").isJsonObject()) {
                    continue;
                }
                boolean any = false;
                for (String criterion : obj.getAsJsonObject("criteria").keySet()) {
                    if (holder.value().criteria().containsKey(criterion)) {
                        target.award(holder, criterion);
                        criteria++;
                        any = true;
                    }
                }
                if (any) {
                    advancements++;
                }
            }
            target.flushDirty(to, true);
            if (advancements > 0) {
                RelayMod.LOGGER.info("[RelaySurvival] 从存档同步进度：成就 {} 项 / 条件 {} 条 → {}",
                        advancements, criteria, to.getName().getString());
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 从存档同步进度失败", t);
        }
    }

    /**
     * 把"进度（成就）+ 已解锁配方"从一名玩家搬到另一名玩家。
     * 只做复制（原主保留自己的记录），保证接力后任何人都能看到完整进度。
     */
    private void transferProgress(ServerPlayer from, ServerPlayer to) {
        if (server == null || from.getUUID().equals(to.getUUID())) {
            return;
        }
        int advancements = 0;
        try {
            var manager = server.getAdvancements();
            var target = to.getAdvancements();
            for (var holder : manager.getAllAdvancements()) {
                var srcProgress = from.getAdvancements().getOrStartProgress(holder);
                if (!srcProgress.hasProgress()) {
                    continue;
                }
                java.util.Set<String> remaining = new java.util.HashSet<>();
                srcProgress.getRemainingCriteria().forEach(remaining::add);
                boolean any = false;
                for (String criterion : holder.value().criteria().keySet()) {
                    if (!remaining.contains(criterion)) {
                        target.award(holder, criterion);
                        any = true;
                    }
                }
                if (any) {
                    advancements++;
                }
            }
            target.flushDirty(to, true);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 同步进度失败", t);
        }

        int recipes = 0;
        try {
            var fromBook = from.getRecipeBook();
            var toBook = to.getRecipeBook();
            for (var recipe : server.getRecipeManager().getRecipes()) {
                if (fromBook.contains(recipe.id()) && !toBook.contains(recipe.id())) {
                    toBook.add(recipe.id());
                    recipes++;
                }
            }
            if (recipes > 0) {
                toBook.sendInitialRecipeBook(to);
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 同步配方失败", t);
        }

        if (advancements > 0 || recipes > 0) {
            RelayMod.LOGGER.info("[RelaySurvival] 进度/配方同步：成就 {} 项、配方 {} 条 → {}",
                    advancements, recipes, to.getName().getString());
        }
    }

    /** 清空掉线玩家存档里的随身物品与经验（物资已经交给下一位，避免复制）。 */
    private void scrubOfflinePlayerData(UUID id) {
        if (server == null) {
            return;
        }
        try {
            java.nio.file.Path path = server.getWorldPath(
                    net.minecraft.world.level.storage.LevelResource.PLAYER_DATA_DIR).resolve(id + ".dat");
            if (!java.nio.file.Files.exists(path)) {
                return;
            }
            net.minecraft.nbt.CompoundTag tag = net.minecraft.nbt.NbtIo.readCompressed(
                    path, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            tag.remove("Inventory");
            tag.remove("equipment");
            tag.remove("EnderItems");
            tag.remove("respawn");
            tag.remove("SpawnX");
            tag.remove("SpawnY");
            tag.remove("SpawnZ");
            tag.remove("SpawnDimension");
            tag.remove("SpawnAngle");
            tag.remove("SpawnForced");
            tag.putInt("XpLevel", 0);
            tag.putInt("XpTotal", 0);
            tag.putFloat("XpP", 0.0f);
            // 先写临时文件再原子替换：万一写一半被打断，也不会把玩家存档写坏（写坏 = 重进进不来）
            java.nio.file.Path tmp = path.resolveSibling(id + ".dat.tmp");
            net.minecraft.nbt.NbtIo.writeCompressed(tag, tmp);
            try {
                java.nio.file.Files.move(tmp, path,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable atomicFailed) {
                java.nio.file.Files.move(tmp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            RelayMod.LOGGER.info("[RelaySurvival] 已清空掉线玩家 {} 的存档随身物品", id);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 清理掉线玩家存档失败（其上线时会再清一次）", t);
        }
    }

    /** 清空一名在线玩家的随身物品、末影箱、重生点与经验。 */
    private void stripCharacter(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            inventory.setItem(i, ItemStack.EMPTY);
        }
        for (net.minecraft.world.entity.EquipmentSlot slot : net.minecraft.world.entity.EquipmentSlot.values()) {
            // MAINHAND 是"当前选中快捷栏槽位"的别名，上面按格子清空时已经处理过了
            if (slot == net.minecraft.world.entity.EquipmentSlot.MAINHAND) {
                continue;
            }
            player.setItemSlot(slot, ItemStack.EMPTY);
        }
        var ender = player.getEnderChestInventory();
        for (int i = 0; i < ender.getContainerSize(); i++) {
            ender.setItem(i, ItemStack.EMPTY);
        }
        player.setRespawnPosition(null, false);   // 重生点随角色一起交出去
        player.removeAllEffects();                // 状态效果随角色一起交出去
        player.experienceLevel = 0;
        player.totalExperience = 0;
        player.experienceProgress = 0f;
        player.containerMenu.broadcastChanges();
    }

    // ================================================================= 掉线等待期

    private void beginWait(boolean forDroppedRunner, String name) {
        this.phase = Phase.WAITING;
        this.waitForDroppedRunner = forDroppedRunner;
        this.waitingForName = name;
        this.waitTicksLeft = Math.max(20, RelayConfig.get().disconnectWaitSeconds * 20);
        this.waitDeadlineNanos = System.nanoTime() + (long) RelayConfig.get().disconnectWaitSeconds * 1_000_000_000L;
        this.waitReminderCooldown = 8;
        setTicksFrozen(true);
        // 等待期内没有任何人"在操作"：全体切成旁观，避免上一位接力者利用冻结期继续行动
        forceEveryoneSpectator();
        startWaitWatchdog();

        if (forDroppedRunner) {
            broadcast(Component.literal("⚠ 接力者 " + name + " 掉线了，世界已冻结（tick freeze）")
                    .withStyle(ChatFormatting.RED));
        } else {
            broadcast(Component.literal("⚠ 下一位玩家 " + name + " 不在线，世界已冻结（tick freeze）")
                    .withStyle(ChatFormatting.RED));
        }
        broadcastWaitPrompt();
        RelayNetworking.broadcastHud();
    }

    private void broadcastWaitPrompt() {
        Component button = Component.literal("[ 点击这里：直接跳到下一位 ]")
                .withStyle(net.minecraft.network.chat.Style.EMPTY
                        .withColor(ChatFormatting.AQUA)
                        .withBold(true)
                        .withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/relaywait skip"))
                        .withHoverEvent(new net.minecraft.network.chat.HoverEvent.ShowText(
                                Component.literal("不必等满 5 分钟，立刻换人"))));
        broadcast(Component.literal("等待中：" + formatTime(waitSecondsLeft())
                + (waitForDroppedRunner ? " · 可选择等接力者回来，或 " : " · 可等待其上线，或 "))
                .withStyle(ChatFormatting.YELLOW)
                .append(button));
    }

    /** 等待期结束（timeout=true 表示 5 分钟到了）。 */
    public void finishWait(boolean timeout) {
        if (phase != Phase.WAITING) {
            return;
        }
        setTicksFrozen(false);
        stopWaitWatchdog();
        clearWaitMarkers();          // 无论走哪条出路（回来/跳过/超时），替身都要撤掉
        purgeDebugOffline();
        // 等待结束（超时/跳过）：这次掉线的重绑定机会作废，别在很久以后把他塞回已经换人的躯体
        droppedBodies.clear();
        boolean forRunner = waitForDroppedRunner;
        waitForDroppedRunner = false;

        if (forRunner) {
            // 接力者没回来：跳到下一个在线玩家（背包留在他身上，下一位从自己位置开始）
            ServerPlayer next = peekNextRunner();
            if (next == null) {
                broadcast(Component.literal("仍然没有其他在线玩家，继续等待").withStyle(ChatFormatting.RED));
                waitTicksLeft = Math.max(20, RelayConfig.get().disconnectWaitSeconds * 20);
                waitDeadlineNanos = System.nanoTime()
                        + (long) RelayConfig.get().disconnectWaitSeconds * 1_000_000_000L;
                waitForDroppedRunner = true;
                setTicksFrozen(true);
                startWaitWatchdog();
                return;
            }
            broadcast(Component.literal("接力者未归，跳过他的回合").withStyle(ChatFormatting.YELLOW));
            int nextIndex = order.indexOf(next.getUUID());
            if (nextIndex >= 0) {
                if (nextIndex <= index) {
                    round++;
                    usedNormalThisRound.clear();
                }
                index = nextIndex;
            }
            // 掉线接力者的"角色"（位置/维度/背包/装备/经验/血量饥饿）交给接手的人；
            // 走统一的 handover 逻辑：快照里的位置 + 原主离线 → 清空其存档
            phase = Phase.RUNNING;
            pendingHandoverFrom = null;
            handover(null, next);
            if (phase == Phase.RUNNING) {
                startTurn();
            }
            return;
        }

        // 等下一位上线的情况：找不到就继续等；找到就交给"名单里下一个在线的玩家"
        ServerPlayer next = peekNextRunner();
        if (next == null) {
            broadcast(Component.literal("仍然没有人在线，继续等待").withStyle(ChatFormatting.RED));
            waitTicksLeft = Math.max(20, RelayConfig.get().disconnectWaitSeconds * 20);
            waitDeadlineNanos = System.nanoTime()
                    + (long) RelayConfig.get().disconnectWaitSeconds * 1_000_000_000L;
            setTicksFrozen(true);
            startWaitWatchdog();
            return;
        }
        ServerPlayer prev = pendingHandoverFrom != null && server != null
                ? server.getPlayerList().getPlayer(pendingHandoverFrom) : null;
        pendingHandoverFrom = null;
        // 如果跳过了掉线的玩家，明确告知（避免"跳过了却还是同一个人"的错觉）
        ServerPlayer immediate = immediateNextRunner();
        if (immediate == null || !immediate.getUUID().equals(next.getUUID())) {
            UUID skippedId = order.isEmpty() ? null : order.get((index + 1) % order.size());
            PlayerStats skippedStats = skippedId != null ? stats.get(skippedId) : null;
            String skipped = skippedStats != null ? skippedStats.name : "掉线玩家";
            broadcast(Component.literal("跳过掉线的 " + skipped + "，接力棒交给 " + next.getName().getString())
                    .withStyle(ChatFormatting.YELLOW));
        }
        phase = Phase.RUNNING;
        handover(prev, next);
        if (phase == Phase.RUNNING) {
            startTurn();
        }
    }

    /** 由 /relaywait skip 或管理员调用：立刻结束等待。 */
    public void skipWait() {
        if (phase != Phase.WAITING) {
            return;
        }
        broadcast(Component.literal("有人选择了跳过等待").withStyle(ChatFormatting.YELLOW));
        finishWait(false);
    }

    /** 清掉 /relay debug offlinenext 插进来的假玩家，避免污染后续轮次。 */
    private void purgeDebugOffline() {
        if (debugOfflineIds.isEmpty()) {
            return;
        }
        int newIndex = index;
        for (int i = 0; i < order.size(); i++) {
            if (debugOfflineIds.contains(order.get(i)) && i < index) {
                newIndex--;
            }
        }
        order.removeIf(debugOfflineIds::contains);
        debugOfflineIds.forEach(stats::remove);
        debugOfflineIds.clear();
        index = order.isEmpty() ? 0 : Math.max(0, Math.min(newIndex, order.size() - 1));
    }

    /**
     * 调试用：在当前接力者后面塞一个"永远掉线"的假玩家，然后立刻结束本回合，
     * 复现"下一位掉线 → 进入等待期"的场景，用来验证跳过按钮。
     */
    public boolean debugInsertOfflineNext(String name) {
        if (!isRunning() || order.isEmpty()) {
            return false;
        }
        UUID fakeId = UUID.nameUUIDFromBytes(("relay-offline:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        int insertAt = (index + 1) % (order.size() + 1);
        if (order.contains(fakeId) || order.contains(null)) {
            return false;
        }
        order.add(insertAt, fakeId);
        debugOfflineIds.add(fakeId);
        PlayerStats st = stats.computeIfAbsent(fakeId, PlayerStats::new);
        st.name = name;
        broadcast(Component.literal("（调试）已在第 " + (insertAt + 1) + " 位插入掉线玩家 " + name
                + "，随后结束本回合以触发等待期").withStyle(ChatFormatting.LIGHT_PURPLE));
        endTurn("调试：模拟下一位掉线");
        return true;
    }

    /** 调试用：直接进入一段等待期，验证 tick freeze 与看门狗（/relay debug wait <秒>）。 */
    public void debugBeginWait(int seconds) {
        this.phase = Phase.WAITING;
        this.waitForDroppedRunner = true;
        this.waitingForName = "（调试）";
        this.waitTicksLeft = seconds * 20;
        this.waitDeadlineNanos = System.nanoTime() + (long) seconds * 1_000_000_000L;
        this.waitReminderCooldown = 0;
        setTicksFrozen(true);
        startWaitWatchdog();
        broadcast(Component.literal("（调试）进入 " + seconds + " 秒等待期，世界已冻结")
                .withStyle(ChatFormatting.LIGHT_PURPLE));
        broadcastWaitPrompt();
    }

    private boolean isPendingNext(ServerPlayer player) {        if (order.isEmpty()) {
            return false;
        }
        UUID nextId = order.get((index + 1) % order.size());
        return player.getUUID().equals(nextId);
    }

    private void setTicksFrozen(boolean frozen) {
        if (server == null) {
            return;
        }
        try {
            server.tickRateManager().setFrozen(frozen);
            this.ticksFrozen = frozen;
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] tick freeze 失败", t);
        }
    }

    public boolean ticksFrozen() {
        // 全局等待期（别的队伍有人掉线）时整个世界都被冻结了，IGT 也一起停（v1.41.0）
        return ticksFrozen || (manager != null && manager.isWaiting());
    }

    // 等待期的看门狗：即使 tick freeze 让事件不再触发，也能按真实时间推进
    private java.util.concurrent.ScheduledExecutorService waitWatchdog;
    private long waitDeadlineNanos;
    private UUID pendingHandoverFrom;

    private void startWaitWatchdog() {
        stopWaitWatchdog();
        waitWatchdog = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "relay-survival-wait");
            t.setDaemon(true);
            return t;
        });
        waitWatchdog.scheduleAtFixedRate(() -> {
            MinecraftServer srv = this.server;
            if (srv != null) {
                srv.execute(this::onWaitWatchdogTick);
            }
        }, 1, 1, java.util.concurrent.TimeUnit.SECONDS);
    }

    private void stopWaitWatchdog() {
        if (waitWatchdog != null) {
            waitWatchdog.shutdownNow();
            waitWatchdog = null;
        }
    }

    /** 每秒执行一次（服务端线程）：更新倒计时、播报剩余时间、到点结束等待。 */
    private void onWaitWatchdogTick() {
        if (phase != Phase.WAITING) {
            stopWaitWatchdog();
            return;
        }
        long left = (waitDeadlineNanos - System.nanoTime()) / 1_000_000_000L;
        waitTicksLeft = (int) Math.max(0, left * 20);
        RelayNetworking.broadcastHud();
        if (waitReminderCooldown-- <= 0) {
            waitReminderCooldown = 20;
            broadcastWaitPrompt();
        }
        if (left <= 0) {
            finishWait(true);
        }
    }

    // ================================================================= 任务

    /** 按当前回合计时缩放任务；返回 null 表示缩放后做不成（数量 ≤ 0.5），本轮不出现。 */
    private TaskDefinition scaleTask(TaskDefinition base) {
        RelayConfig config = RelayConfig.get();
        if (!config.scaleTasksByTurnLength) {
            return base;
        }
        return base.scaledFor(Math.max(1, turnTotalTicks / 20), config.taskScaleReferenceSeconds);
    }

    /**
     * 回合开始只安排 <b>1 个</b>任务：在"常规任务 + 结算任务"里随机挑一个（按回合时长缩放）。
     * 完成/失败之后都不会再刷新新任务，直到下一位接力者接手时才给他安排。
     */
    private void assignTurnTask() {
        // 单人队：不存在轮换，任务没有意义 → 不派发
        if (order.size() <= 1 || matchPoint) {
            return;
        }
        ServerPlayer runner = currentRunner();
        List<TaskDefinition> pool = new ArrayList<>();
        for (TaskDefinition def : RelayTasks.byKind(TaskKind.NORMAL)) {
            pool.add(def);
        }
        for (TaskDefinition def : RelayTasks.byKind(TaskKind.END)) {
            pool.add(def);
        }
        // 维度过滤：当前维度做不成的任务不发（下界的"进入下界"、末地的"收集原木"等）
        if (runner != null) {
            pool.removeIf(def -> !TaskEvaluator.allowsDimension(runner, def));
        }
        pool.removeIf(def -> usedNormalThisRound.contains(def.id()));
        if (pool.isEmpty()) {
            usedNormalThisRound.clear();
            pool.addAll(RelayTasks.byKind(TaskKind.NORMAL));
            pool.addAll(RelayTasks.byKind(TaskKind.END));
            if (runner != null) {
                pool.removeIf(def -> !TaskEvaluator.allowsDimension(runner, def));
            }
        }
        // 随机抽一个"缩放后仍然可做"的任务
        TaskDefinition def = null;
        while (!pool.isEmpty() && def == null) {
            TaskDefinition candidate = pool.remove(random.nextInt(pool.size()));
            def = scaleTask(candidate);
            if (def == null) {
                usedNormalThisRound.add(candidate.id());   // 本轮不再考虑
            } else {
                usedNormalThisRound.add(candidate.id());
            }
        }
        if (def == null) {
            return;
        }
        TaskInstance inst = new TaskInstance(def, def.durationTicks(), server != null ? server.getTickCount() : 0);
        if (runner != null) {
            inst.anchor = runner.position();
            inst.anchorDim = runner.level().dimension();
        }
        if (def.kind() == TaskKind.END) {
            endTasks.add(inst);
            announceTask(runner, inst, "结算任务（回合结束时判定）");
            return;
        }
        normalTask = inst;
        announceTask(runner, inst, "常规任务");
    }

    /** 管理员强制派发某个任务（/relay task <id>）。 */
    public boolean forceTask(int id) {
        return forceTask(id, -1);
    }

    /**
     * 强制派发一条任务。
     *
     * @param seconds &gt; 0 时改用这个限时（秒）：此时**即使原本是结算类任务**也当成
     *                "限时的主线任务"——从"立即判定"改为"时间到后判定"（调试用）
     */
    public boolean forceTask(int id, int seconds) {
        TaskDefinition def = RelayTasks.byId(id);
        if (def == null || !isRunning()) {
            return false;
        }
        ServerPlayer runner = currentRunner();
        int ticks = seconds > 0 ? seconds * 20 : def.durationTicks();
        TaskInstance inst = new TaskInstance(def, ticks, server != null ? server.getTickCount() : 0);
        if (runner != null) {
            inst.anchor = runner.position();
            inst.anchorDim = runner.level().dimension();
        }
        if (seconds > 0) {
            // 有后跟限时参数：统一按"限时任务"处理（到点判定）
            normalTask = inst;
        } else if (def.kind() == TaskKind.END) {
            endTasks.add(inst);
        } else if (def.kind() == TaskKind.SUDDEN) {
            suddenTask = inst;
            suddenSpawned = true;
        } else {
            normalTask = inst;
        }
        announceTask(runner, inst, seconds > 0 ? "管理员派发（限时 " + seconds + " 秒）" : "管理员派发");
        return true;
    }

    private void scheduleSudden() {
        // 单人队 / 赛点 / 感染模式：不安排突发任务（感染模式只有每回合 1 个随机任务）
        if (order.size() <= 1 || matchPoint || manager.isInfection()) {
            suddenTriggerTick = -1;
            suddenCountdownTicks = 0;
            return;
        }
        RelayConfig config = RelayConfig.get();
        if (random.nextDouble() > config.suddenTaskChance) {
            suddenTriggerTick = -1;
            return;
        }
        double start = Math.max(0.0, config.suddenTaskWindowStart) * turnTotalTicks;
        double end = Math.min(0.95, config.suddenTaskWindowEnd) * turnTotalTicks;
        if (end <= start) {
            end = start + 20;
        }
        suddenTriggerTick = (int) (start + random.nextDouble() * (end - start));
    }

    /** 抽一个突发任务定义（按维度过滤 + 本回合不重复 + 按回合时长缩放）。 */
    private TaskDefinition pickSuddenDefinition() {
        ServerPlayer runner = currentRunner();
        List<TaskDefinition> pool = new ArrayList<>(RelayTasks.byKind(TaskKind.SUDDEN));
        if (runner != null) {
            pool.removeIf(def -> !TaskEvaluator.allowsDimension(runner, def));
        }
        pool.removeIf(def -> suddenUsedThisTurn.contains(def.id()));
        TaskDefinition def = null;
        while (!pool.isEmpty() && def == null) {
            TaskDefinition candidate = pool.remove(random.nextInt(pool.size()));
            suddenUsedThisTurn.add(candidate.id());
            def = scaleTask(candidate);
        }
        return def;
    }

    private void spawnSuddenTask() {
        ServerPlayer runner = currentRunner();
        TaskDefinition def = pendingSuddenDef != null ? pendingSuddenDef : pickSuddenDefinition();
        pendingSuddenDef = null;
        if (def == null) {
            return;
        }
        suddenSpawned = true;
        TaskInstance inst = new TaskInstance(def, def.durationTicks(), server != null ? server.getTickCount() : 0);
        if (runner != null) {
            inst.anchor = runner.position();
            inst.anchorDim = runner.level().dimension();
        }
        suddenTask = inst;
        announceTask(runner, inst, "突发任务！");
        RelaySupport.title(runner, Component.literal("突发任务"), Component.literal(def.displayName()), 5, 30, 10);
    }

    private void announceTask(ServerPlayer runner, TaskInstance inst, String label) {
        String time = inst.isTimed() ? formatTime(inst.remainingTicks / 20) : "回合结束";
        String tail = rewardsOnly()
                ? "｜ 完成奖励：加时 或 随机奖励"
                : "｜ 奖励 " + inst.def.reward().describe() + " ｜ 惩罚 " + inst.def.penalty().describe();
        broadcastTeam(Component.literal("【" + label + "】").withStyle(ChatFormatting.YELLOW)
                .append(Component.literal(inst.def.displayName()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" ｜ " + time + " " + tail).withStyle(ChatFormatting.GRAY)));
        if (runner != null) {
            RelaySupport.title(runner, Component.literal(inst.def.displayName()), Component.literal(label), 5, 30, 10);
        }
        RelayNetworking.broadcastHud();
    }

    /**
     * 感染模式的通关队：任务本身<b>不带自有奖惩</b>，完成只走"随机奖励结算"（加时 / 随机奖励），
     * 未完成也没有惩罚（与正赛规则一致）。
     */
    public boolean rewardsOnly() {
        return manager.isInfection() && manager.clearTeam() == this;
    }

    /** HUD 上任务板块的"奖励"文字。 */
    public String hudRewardText(TaskDefinition def) {
        return rewardsOnly() ? "加时 或 随机奖励" : def.reward().describe();
    }

    /** HUD 上任务板块的"惩罚"文字（感染模式没有惩罚 → 空串，客户端只显示奖励）。 */
    public String hudPenaltyText(TaskDefinition def) {
        return rewardsOnly() ? "" : def.penalty().describe();
    }

    private void resolveTask(TaskInstance inst, boolean success, String detail) {
        resolveTask(inst, success, detail, null);
    }

    private void resolveTask(TaskInstance inst, boolean success, String detail, ServerPlayer beneficiary) {
        if (inst.resolved) {
            return;
        }
        inst.resolved = true;
        ServerPlayer runner = currentRunner();
        // 感染模式的通关队：任务本身没有奖惩，成败只影响聊天播报；成功时走随机奖励结算
        boolean rewardsOnly = rewardsOnly();
        Reward outcome = success ? inst.def.reward() : inst.def.penalty();
        boolean toNext = false;
        switch (outcome.kind()) {
            case TIME_NEXT, EFFECT_NEXT -> toNext = true;
            default -> {
            }
        }
        if (!rewardsOnly) {
            applyReward(outcome, toNext ? beneficiary : runner);
        }

        PlayerStats st = runner != null ? statsOf(runner) : null;
        if (st != null) {
            if (success) {
                st.tasksCompleted++;
                if (inst.def.kind() == TaskKind.SUDDEN) {
                    st.suddenCompleted++;
                }
            } else {
                st.tasksFailed++;
                if (inst.def.kind() == TaskKind.SUDDEN) {
                    st.suddenFailed++;
                }
            }
        }
        String outcomeText = rewardsOnly
                ? (success ? "随机奖励结算" : "无奖励")
                : (success ? "奖励 " + outcome.describe() : "惩罚 " + outcome.describe());
        String head = success ? "✔ 完成：" : "✘ 失败：";
        broadcastTeam(Component.literal(head).withStyle(success ? ChatFormatting.GREEN : ChatFormatting.RED)
                .append(Component.literal(inst.def.displayName()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal("（" + detail + "，" + outcomeText + "）").withStyle(ChatFormatting.GRAY)));
        // 感染模式的通关队：完成任务触发奖励结算（时长 / 随机奖励，二者必有其一）
        if (success && rewardsOnly) {
            RewardSystem.onTaskCompleted(beneficiary != null ? beneficiary : runner);
        }
        if (runner != null) {
            RelaySupport.title(runner,
                    Component.literal(success ? "任务完成" : "任务失败").withStyle(success ? ChatFormatting.GREEN : ChatFormatting.RED),
                    Component.literal(rewardsOnly ? (success ? "随机奖励结算" : "无奖励") : outcome.describe()),
                    5, 25, 10);
        }

        if (inst == normalTask) {
            normalTask = null;
            // 本回合不再刷新任务：等下一位接力者接手时再给他安排
        }
        if (inst == suddenTask) {
            suddenTask = null;
        }
        endTasks.remove(inst);
        RelayNetworking.broadcastHud();
    }

    // ================================================================= 奖惩

    private void applyReward(Reward reward, ServerPlayer target) {
        if (reward == null || reward.isNone()) {
            return;
        }
        switch (reward.kind()) {
            case TIME_SELF -> {
                if (reward.value() >= 0) {
                    addTime(reward.value());
                } else {
                    removeTime(-reward.value());
                }
            }
            case TIME_NEXT -> bonusPool = Math.min(RelayConfig.get().maxBonusForNextTurnSeconds,
                    bonusPool + reward.value());
            case EFFECT_SELF -> {
                if (target != null) {
                    RelaySupport.applyEffect(target, reward.id(), reward.value());
                }
            }
            case EFFECT_NEXT -> {
                if (target != null && !target.getUUID().equals(currentRunnerId())) {
                    RelaySupport.applyEffect(target, reward.id(), reward.value());
                } else {
                    pendingNextEffects.add(reward);
                }
            }
            case DROP_ITEMS -> {
                if (target != null) {
                    RelaySupport.dropRandomLowValueItems(target);
                }
            }
            case NONE -> {
            }
        }
    }

    public int addTime(int seconds) {
        int allowed = Math.max(0, RelayConfig.get().maxRewardSecondsPerTurn - rewardEarnedThisTurn);
        int gain = Math.min(seconds, allowed);
        if (gain <= 0) {
            return 0;
        }
        remainingTicks += gain * 20;
        rewardEarnedThisTurn += gain;
        ServerPlayer runner = currentRunner();
        if (runner != null) {
            statsOf(runner).secondsEarned += gain;
        }
        return gain;
    }

    public void removeTime(int seconds) {
        int floor = RelayConfig.get().minRemainingSeconds * 20;
        int before = remainingTicks;
        remainingTicks = Math.max(floor, remainingTicks - seconds * 20);
        ServerPlayer runner = currentRunner();
        if (runner != null) {
            statsOf(runner).secondsLost += Math.max(0, (before - remainingTicks) / 20);
        }
        if (remainingTicks <= floor && before <= floor) {
            firedPenaltyBottom = true;
        }
    }

    public void setRemainingSeconds(int seconds) {
        this.remainingTicks = Math.max(0, seconds * 20);
    }

    public PlayerStats statsOf(ServerPlayer player) {
        return stats.computeIfAbsent(player.getUUID(), PlayerStats::new);
    }

    // ================================================================= Tick

    public void onServerTick(MinecraftServer server) {
        this.server = server;
        tickRunTime();
        tickMoveLock();
        tickBlindOnly();        // 冻结结束后可能还剩一段失明
        tickBodies();           // 感染者多躯体：推进每具躯体的死亡冷却
        if (server.getTickCount() % 20 == 0) {
            tickBodyIntegrity();    // 兜底：不允许一个人占两具躯体 / 离线驾驶员占位
        }
        checkMatchPoint();
        if (phase == Phase.COUNTDOWN) {
            // 开局倒计时由 RelayGame 统一驱动，这里什么都不做
            return;
        }
        if (phase == Phase.WAITING) {
            // 等待期由看门狗按真实时间推进（tick freeze 时事件可能不再触发）
            if (--hudCountdown <= 0) {
                hudCountdown = 20;
                RelayNetworking.broadcastHud();
            }
            return;
        }
        if (phase != Phase.RUNNING) {
            ensureRunnable();   // 卡在 PAUSED 但有人在线 → 自动恢复
            return;
        }
        // 全局等待期（任意一队有人掉线 → 世界冻结，见 RelayGame#handleGlobalWaitTransitions）：
        // 本队也一起停表，别把冻结的 5 分钟算进剩下的回合时间里（v1.41.0 修"通关者计时照走"）
        if (manager != null && manager.isWaiting()) {
            if (--hudCountdown <= 0) {
                hudCountdown = 10;
                RelayNetworking.broadcastHud();
            }
            return;
        }
        ServerPlayer runner = currentRunner();
        if (runner == null) {
            // 索引指向的人不在线：先尝试顺延到下一个在线成员，实在没人再暂停
            for (int i = 0; i < order.size(); i++) {
                ServerPlayer candidate = server.getPlayerList().getPlayer(order.get(i));
                if (candidate != null) {
                    index = i;
                    runner = candidate;
                    break;
                }
            }
            if (runner == null) {
                phase = Phase.PAUSED;
                return;
            }
        }

        // 开局移动锁定（感染队的 60 秒等待）：期间接力倒计时暂停，别把等待时间算进回合里
        if (moveLockTicks > 0) {
            if (--hudCountdown <= 0) {
                hudCountdown = 10;
                RelayNetworking.broadcastHud();
            }
            return;
        }

        // 重生冷却：本队的接力倒计时与任务计时全部暂停（感染模式：感染者/通关者正在等重生）
        if (respawnPauseTicks > 0) {
            respawnPauseTicks--;
            if (--hudCountdown <= 0) {
                hudCountdown = 10;
                RelayNetworking.broadcastHud();
            }
            if (respawnPauseTicks <= 0 && pendingHandoverAfterRespawn) {
                pendingHandoverAfterRespawn = false;
                broadcastTeam(Component.literal("⏱ 重生冷却结束，交棒给下一位").withStyle(ChatFormatting.GOLD));
                // 被淘汰的接力者已不在 order 里，index 已指向"下一位"：
                // 必须显式把角色交给他，不能走 endTurn()（那会再前进一位，把 b 的回合跳给 c）
                finishEliminatedHandover();
            }
            return;
        }

        // 单人队：没有轮换对象，回合计时没有意义 → 不走表、也永远不会因时间结束
        if (order.size() > 1) {
            remainingTicks--;
            tickEndWarning();
        }
        if (normalTask != null && normalTask.isTimed()) {
            normalTask.remainingTicks--;
            if (normalTask.remainingTicks <= 0) {
                if (normalTask.def.kind() == TaskKind.END) {
                    // 结算类任务限时：时间到的那一刻才判定
                    boolean ok = TaskEvaluator.isSatisfied(runner, normalTask, this);
                    resolveTask(normalTask, ok, ok ? "时间到：达成" : "时间到：未达成");
                } else {
                    resolveTask(normalTask, false, "超时");
                }
            }
        }
        if (suddenTask != null && suddenTask.isTimed()) {
            suddenTask.remainingTicks--;
            if (suddenTask.remainingTicks <= 0) {
                resolveTask(suddenTask, true, "坚持到底");
            }
        }

        int elapsed = turnTotalTicks - remainingTicks;
        // 突发任务前 5 秒提示倒计时（按 tick 计时，按"秒"播报）
        if (!suddenSpawned && suddenTriggerTick >= 0 && suddenCountdownTicks <= 0) {
            int left = suddenTriggerTick - elapsed;
            if (left > 0 && left <= 100) {
                suddenCountdownTicks = 100;   // 5 秒 = 100 tick
                suddenCountdownLast = -1;
                // 第 5 秒就把突发任务板块放进 HUD（先抽好定义，到 0 才真正生效）
                if (pendingSuddenDef == null) {
                    pendingSuddenDef = pickSuddenDefinition();
                }
                RelayNetworking.broadcastHud();
            }
        }
        if (suddenCountdownTicks > 0) {
            int seconds = (suddenCountdownTicks + 19) / 20;
            if (seconds != suddenCountdownLast) {
                suddenCountdownLast = seconds;
                CountdownCue.play(currentRunner(), seconds, "突发任务");
            }
            if (--suddenCountdownTicks <= 0) {
                suddenSpawned = true;
                spawnSuddenTask();
            }
        } else if (!suddenSpawned && suddenTriggerTick >= 0 && elapsed >= suddenTriggerTick) {
            spawnSuddenTask();
        }

        trackMovement(runner);
        pollEntitySpawns(runner);
        checkPendingPlace();
        evaluateTasks(runner);
        // 感染模式通关队：奖励触发检查（着火/中毒/看末影人/感染者接近）
        if (manager.isInfection() && manager.clearTeam() == this) {
            RewardSystem.tick(this, runner);
        }

        if (--hudCountdown <= 0) {
            hudCountdown = 10;
            RelayNetworking.broadcastHud();
        }

        // 单人队不因时间结束回合（也不会走扣光惩罚那条路）
        if (order.size() > 1 && (remainingTicks <= 0 || firedPenaltyBottom)) {
            endTurn(firedPenaltyBottom ? "时间被扣光" : "时间耗尽");
        }
    }

    private void trackMovement(ServerPlayer runner) {
        Vec3 now = runner.position();
        if (lastTickPos != null) {
            double dx = now.x - lastTickPos.x;
            double dz = now.z - lastTickPos.z;
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (runner.getVehicle() != null && !runner.getVehicle().getType().toShortString().isEmpty()) {
                boatDistance += dist;
            }
            if (suddenTask != null && suddenTask.def.requirement().type() == ReqType.STAY_MOVING) {
                suddenTask.quietDistance += dist;
            }
        }
        lastTickPos = now;
    }

    private void pollEntitySpawns(ServerPlayer runner) {
        ServerLevel level = runner.level();
        AABB box = runner.getBoundingBox().inflate(24.0);
        for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (item.tickCount <= 1 && item.getOwner() == runner) {
                onItemDropped(runner);
            }
        }
        // 统计"射出的箭"：Arrow（普通/药水箭）与 SpectralArrow（光灵箭）都算，
        // 但排除三叉戟（ThrownTrident 也继承 AbstractArrow）
        for (net.minecraft.world.entity.projectile.arrow.AbstractArrow arrow
                : level.getEntitiesOfClass(net.minecraft.world.entity.projectile.arrow.AbstractArrow.class, box)) {
            if (arrow instanceof net.minecraft.world.entity.projectile.arrow.ThrownTrident) {
                continue;
            }
            if (arrow.tickCount <= 1 && arrow.getOwner() == runner) {
                arrowCount++;
            }
        }
    }

    private void evaluateTasks(ServerPlayer runner) {
        if (normalTask != null && !normalTask.resolved) {
            // 结算类任务 + 限时（/relay debug task <id> <秒>）：**到点才判定**，不做"本 tick 即时判定"
            boolean judgeAtExpiry = normalTask.def.kind() == TaskKind.END && normalTask.isTimed();
            if (judgeAtExpiry) {
                // 只更新进度；判定等 remainingTicks 归零
            } else if (TaskEvaluator.isSatisfied(runner, normalTask, this)) {
                resolveTask(normalTask, true, "达成");
            } else if (normalTask.def.requirement().type().isContinuous()
                    && TaskEvaluator.isViolated(runner, normalTask, this)) {
                resolveTask(normalTask, false, "违反约束");
            }
        }
        if (suddenTask != null && !suddenTask.resolved) {
            if (TaskEvaluator.isSatisfied(runner, suddenTask, this)) {
                resolveTask(suddenTask, true, "达成");
            } else if (suddenTask.def.requirement().type().isContinuous()
                    && TaskEvaluator.isViolated(runner, suddenTask, this)) {
                resolveTask(suddenTask, false, "违反约束");
            }
        }
        for (TaskInstance inst : new ArrayList<>(endTasks)) {
            if (inst.def.requirement().type().isContinuous() && TaskEvaluator.isViolated(runner, inst, this)) {
                resolveTask(inst, false, "违反约束");
            }
        }
    }

    // ================================================================= 事件入口

    public void onBlockBroken(ServerPlayer player) {
        if (!isRunning() || !isRunner(player)) {
            return;
        }
        breakCount++;
        if (normalTask != null && normalTask.def.requirement().type() == ReqType.BREAK_COUNT) {
            normalTask.progress = breakCount;
        }
    }

    public void onBlockPlaced(ServerPlayer player) {
        if (!isRunning() || !isRunner(player)) {
            return;
        }
        countPlacement();
    }

    private void countPlacement() {
        placeCount++;
        if (normalTask != null && !normalTask.resolved
                && normalTask.def.requirement().type() == ReqType.PLACE_COUNT) {
            normalTask.progress = placeCount;
        }
    }

    /**
     * 玩家用方块物品右键：先记下目标位置，下一 tick 确认方块真的变了再计数，
     * 避免"拿着方块右键交互方块但没放下"的误判。
     */
    public void onUseBlockItem(ServerPlayer player, net.minecraft.core.BlockPos clicked,
                               net.minecraft.core.Direction face) {
        if (!isRunning() || !isRunner(player) || server == null) {
            return;
        }
        net.minecraft.core.BlockPos target = clicked.relative(face);
        ServerLevel level = player.level();
        this.pendingPlacePos = target;
        this.pendingPlacePrevious = level.getBlockState(target).getBlock();
        this.pendingPlaceLevel = level;
        this.pendingPlaceTick = server.getTickCount();
    }

    private void checkPendingPlace() {
        if (pendingPlacePos == null || server == null || pendingPlaceLevel == null) {
            return;
        }
        if (server.getTickCount() - pendingPlaceTick < 1) {
            return;
        }
        net.minecraft.world.level.block.state.BlockState now = pendingPlaceLevel.getBlockState(pendingPlacePos);
        if (!now.isAir() && now.getBlock() != pendingPlacePrevious && isRunning()) {
            countPlacement();
            countSpecificPlacement(now);
        }
        pendingPlacePos = null;
        pendingPlacePrevious = null;
        pendingPlaceLevel = null;
        pendingPlaceTick = -1;
    }

    /** "放置 1 个金块" 这类指定方块的任务计数。 */
    private void countSpecificPlacement(net.minecraft.world.level.block.state.BlockState state) {
        if (normalTask != null && !normalTask.resolved
                && normalTask.def.requirement().type() == ReqType.PLACE_SPECIFIC
                && TaskEvaluator.matchesBlock(state, normalTask.def.requirement().param(0))) {
            normalTask.progress++;
        }
        if (suddenTask != null && !suddenTask.resolved
                && suddenTask.def.requirement().type() == ReqType.PLACE_SPECIFIC
                && TaskEvaluator.matchesBlock(state, suddenTask.def.requirement().param(0))) {
            suddenTask.progress++;
        }
    }

    public void onAttack(ServerPlayer player, net.minecraft.world.entity.Entity target) {
        if (!isRunning() || !isRunner(player)) {
            return;
        }
        // "不准攻击任何生物"：只有生物才算，非生物实体（船/矿车…）可以打
        if (target != null && !(target instanceof net.minecraft.world.entity.LivingEntity)) {
            return;
        }
        failContinuous(player, ReqType.NO_ATTACK, "攻击了生物");
    }

    public void onDamaged(ServerPlayer player) {
        if (!isRunning() || !isRunner(player)) {
            return;
        }
        failContinuous(player, ReqType.NO_DAMAGE, "受到了伤害");
    }

    public void onItemDropped(ServerPlayer player) {
        if (!isRunning() || !isRunner(player)) {
            return;
        }
        failContinuous(player, ReqType.NO_DROP, "丢出了物品");
    }

    public void onKill(net.minecraft.world.entity.Entity killer, net.minecraft.world.entity.LivingEntity killed) {
        if (!isRunning() || !(killer instanceof ServerPlayer player) || !isRunner(player)) {
            return;
        }
        if (normalTask != null && !normalTask.resolved && TaskEvaluator.matchesKill(normalTask.def, killed)) {
            normalTask.progress++;
        }
        // 感染模式：击杀感染者额外获得一次随机奖励（冷却见 RewardSystem）
        if (killed instanceof ServerPlayer victim && manager.isInfection() && manager.clearTeam() == this) {
            RelayRuntime infection = manager.infectionTeam();
            if (infection != null && infection.isInQueue(victim)) {
                RewardSystem.onInfectorKilled(player);
            }
        }
    }

    /** 与猪灵完成一次交易（手持金锭右键猪灵，任务 #46）。 */
    public void onPiglinTrade(ServerPlayer player) {
        if (!isRunning() || !isRunner(player)) {
            return;
        }
        if (normalTask != null && !normalTask.resolved
                && normalTask.def.requirement().type() == ReqType.PIGLIN_TRADE) {
            normalTask.progress++;
        }
        if (suddenTask != null && !suddenTask.resolved
                && suddenTask.def.requirement().type() == ReqType.PIGLIN_TRADE) {
            suddenTask.progress++;
        }
    }

    public void onPlayerChangedLevel(ServerPlayer player) {
        RelayNetworking.sendHud(player);
    }

    /** 本队击杀自己的末影龙：本队通关结算（整局是否结束由管理器决定）。 */
    public void onTeamDragonKilled() {
        if (finished) {
            return;
        }
        finished = true;
        stopRunTime();          // 击杀末影龙：总用时停表
        phase = Phase.FINISHED;
        setTicksFrozen(false);
        stopWaitWatchdog();
        broadcast(Component.literal("★★★ " + teamName + " 击败了本队的末影龙！ ★★★").withStyle(ChatFormatting.GOLD));
        for (UUID id : order) {
            PlayerStats st = stats.get(id);
            if (st != null) {
                st.survivedToEnd = true;
                broadcast(Component.literal(st.summary()).withStyle(ChatFormatting.AQUA));
            }
        }
        // 本队成员：传送到接力者身边并恢复生存，一起迎接通关
        ServerPlayer runner = currentRunner();
        for (UUID id : order) {
            ServerPlayer p = server != null ? server.getPlayerList().getPlayer(id) : null;
            if (p == null) {
                continue;
            }
            if (runner != null && !p.getUUID().equals(runner.getUUID())) {
                RelaySupport.teleport(p, runner.level(), runner.position());
                RelaySupport.title(p, Component.literal("通关！"), Component.literal(teamName + " 已击败末影龙"), 5, 60, 20);
            }
            p.setGameMode(GameType.SURVIVAL);
            RelaySupport.playSound(p, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL, 1.0f, 1.0f);
        }
        RelayNetworking.broadcastHud();
    }

    private void failContinuous(ServerPlayer player, ReqType type, String detail) {
        if (normalTask != null && !normalTask.resolved && normalTask.def.requirement().type() == type) {
            resolveTask(normalTask, false, detail);
        }
        if (suddenTask != null && !suddenTask.resolved && suddenTask.def.requirement().type() == type) {
            resolveTask(suddenTask, false, detail);
        }
        for (TaskInstance inst : new ArrayList<>(endTasks)) {
            if (!inst.resolved && inst.def.requirement().type() == type) {
                resolveTask(inst, false, detail);
            }
        }
    }

    // ================================================================= 展示

    public void broadcast(Component message) {
        manager.broadcast(message);
    }

    /** 本队颜色（红/蓝/绿/黄）。 */
    public ChatFormatting teamColor() {
        if (colorOverride != null) {
            return colorOverride;
        }
        return switch (teamIndex) {
            case 0 -> ChatFormatting.RED;
            case 1 -> ChatFormatting.BLUE;
            case 2 -> ChatFormatting.GREEN;
            default -> ChatFormatting.YELLOW;
        };
    }

    /** 计分板队伍颜色（26.x 用 TeamColor 而非 ChatFormatting）。 */
    public net.minecraft.world.scores.TeamColor teamColorValue() {
        if (teamColorOverride != null) {
            return teamColorOverride;
        }
        return switch (teamIndex) {
            case 0 -> net.minecraft.world.scores.TeamColor.RED;
            case 1 -> net.minecraft.world.scores.TeamColor.BLUE;
            case 2 -> net.minecraft.world.scores.TeamColor.GREEN;
            default -> net.minecraft.world.scores.TeamColor.YELLOW;
        };
    }

    /**
     * 覆盖队伍颜色（Bingo 模式用：颜色以 Bingo 的队伍预设为准，见 {@code docs/bingo模式.md}）。
     *
     * <p>不设置时仍按 teamIndex 取默认的 红/蓝/绿/黄。
     */
    public void setColorOverride(ChatFormatting color, net.minecraft.world.scores.TeamColor value) {
        this.colorOverride = color;
        this.teamColorOverride = value;
    }

    /** 计分板队伍名（原版 {@code /team} 与 {@code /teammsg} 用）。 */
    public String scoreboardTeamName() {
        return switch (teamIndex) {
            case 0 -> "relay_red";
            case 1 -> "relay_blue";
            case 2 -> "relay_green";
            default -> "relay_yellow";
        };
    }

    /** 队内消息（本队成员 + 无队伍旁观者）。 */
    public void broadcastTeam(Component message) {
        manager.broadcastToTeam(this, message);
    }

    /** 跨队精简提示：只报"谁交接给了谁"。 */
    public void broadcastHandoverCompact(String fromName, String toName) {
        manager.broadcastToOthers(this, Component.literal("[" + teamName + "] " + fromName + " ➜ " + toName)
                .withStyle(teamColor()));
    }

    /**
     * 把本队成员写进原版计分板队伍（颜色 = 队色），这样 {@code /teammsg} 就能队内聊天，
     * 而 {@code /team join} 也能反过来决定分队（见 {@link RelayGame#beginChallenge}）。
     */
    public void syncScoreboardTeam() {
        if (server == null) {
            return;
        }
        // Bingo 模式：队伍（含原版计分板队伍、颜色、名牌）**全部归 Bingo 管**，
        // relay 绝不把人塞进自己的 relay_xxx 队伍——否则会把玩家从 Bingo 队伍里踢出来，
        // 形成"两套队伍系统互相打架"（见 docs/bingo模式.md）。
        if (manager != null && manager.isBingo()) {
            return;
        }
        try {
            var scoreboard = server.getScoreboard();
            var team = scoreboard.getPlayerTeam(scoreboardTeamName());
            if (team == null) {
                team = scoreboard.addPlayerTeam(scoreboardTeamName());
            }
            team.setColor(java.util.Optional.of(teamColorValue()));
            team.setDisplayName(Component.literal(teamName));
            // 本队在线成员 → /team join；已不在名单里的在线玩家 → /team leave
            for (UUID id : order) {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p != null) {
                    scoreboard.addPlayerToTeam(p.getScoreboardName(), team);
                }
            }
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (!order.contains(p.getUUID())
                        && p.getScoreboardName() != null
                        && team.equals(scoreboard.getPlayersTeam(p.getScoreboardName()))) {
                    scoreboard.removePlayerFromTeam(p.getScoreboardName(), team);
                }
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 同步计分板队伍失败", t);
        }
    }

    public HudData buildHudData() {
        RelayConfig config = RelayConfig.get();
        HudData data = new HudData();
        ServerPlayer runner = currentRunner();
        if (!isRunning() || (runner == null && phase != Phase.WAITING)) {
            data.active = false;
            data.idleHint = phase == Phase.FINISHED ? "已通关！用 /relay start 再来一局" : "等待 /relay start 开始";
            return data;
        }
        data.active = true;
        data.paused = phase == Phase.PAUSED;
        boolean endingSoon = order.size() > 1 && !matchPoint && moveLockTicks == 0 && respawnPauseTicks == 0 && phase == Phase.RUNNING
                && CountdownClock.seconds(remainingTicks) <= RelayConfig.get().handoverCountdownSeconds;
        data.countdown = phase == Phase.COUNTDOWN || endingSoon;
        data.countdownStart = phase == Phase.COUNTDOWN;
        data.countdownSeconds = phase == Phase.COUNTDOWN ? countdownSeconds() : CountdownClock.seconds(remainingTicks);
        data.waiting = phase == Phase.WAITING;
        data.waitingSeconds = waitSecondsLeft();
        data.waitingFor = waitingForName;
        data.waitingForDroppedRunner = waitForDroppedRunner;
        data.runnerName = runner != null ? runner.getName().getString() : waitingForName + "（掉线）";
        data.remainingSeconds = remainingSeconds();
        data.turnTotalSeconds = turnTotalSeconds();
        data.suddenArrivalSeconds = CountdownClock.seconds(suddenCountdownTicks);
        if (SoloHudPolicy.showDimensionTimer(order.size(), soloHudTotal)) {
            data.soloDimensionTimer = true;
            data.remainingSeconds = CountdownClock.seconds(soloHudTicks);
            data.turnTotalSeconds = CountdownClock.seconds(soloHudTotal);
        }
        data.igtText = igtText();
        data.igtMillis = runTimeMillis();
        data.igtRunning = !runTimeStopped;
        data.totalTurnSeconds = turnTotalTicks / 20;
        data.round = round;
        data.turnNumber = turnNumber;
        data.index = index + 1;
        data.playerCount = order.size();

        if (runner != null) {
            PlayerStats st = statsOf(runner);
            data.completedTasks = st.tasksCompleted;
            data.failedTasks = st.tasksFailed;
            data.earnedSeconds = st.secondsEarned;
            if (manager.isInfection() && manager.clearTeam() == this) {
                data.rewards = RewardSystem.hudNames(runner).toArray(new String[0]);
            }
        }

        if (normalTask != null) {
            data.hasTask = true;
            data.taskName = normalTask.def.displayName();
            data.taskDesc = normalTask.def.requirement().describe();
            data.taskProgress = runner != null ? TaskEvaluator.progressText(runner, normalTask, this) : "";
            data.taskCode = taskCode(normalTask.def);
            if (runner != null) {
                int[] numbers = TaskEvaluator.progressNumbers(runner, normalTask, this);
                data.taskCurrent = numbers[0];
                data.taskTarget = numbers[1];
            }
            data.taskRemainingSeconds = normalTask.remainingSeconds();
            data.taskTotalSeconds = normalTask.totalSeconds() > 0
                    ? normalTask.totalSeconds() : normalTask.def.durationSeconds();
            data.taskIsEnd = normalTask.def.kind() == TaskKind.END && !normalTask.isTimed();
            data.reward = hudRewardText(normalTask.def);
            data.penalty = hudPenaltyText(normalTask.def);
        }
        if (suddenTask != null) {
            data.hasSudden = true;
            data.suddenName = suddenTask.def.displayName();
            data.suddenDesc = suddenTask.def.requirement().describe();
            data.suddenProgress = runner != null ? TaskEvaluator.progressText(runner, suddenTask, this) : "";
            data.suddenCode = taskCode(suddenTask.def);
            if (runner != null) {
                int[] numbers = TaskEvaluator.progressNumbers(runner, suddenTask, this);
                data.suddenCurrent = numbers[0];
                data.suddenTarget = numbers[1];
            }
            data.suddenRemainingSeconds = suddenTask.remainingSeconds();
            data.suddenTotalSeconds = suddenTask.totalSeconds() > 0
                    ? suddenTask.totalSeconds() : suddenTask.def.durationSeconds();
            data.suddenReward = hudRewardText(suddenTask.def);
            data.suddenPenalty = hudPenaltyText(suddenTask.def);
        } else if (pendingSuddenDef != null && suddenCountdownTicks > 0) {
            // 5 秒倒计时期间：提前把突发任务板块放进 HUD（倒计时作为它的"剩余时间"）
            data.hasSudden = true;
            data.suddenName = pendingSuddenDef.displayName();
            data.suddenDesc = "即将开始（" + ((suddenCountdownTicks + 19) / 20) + " 秒后）";
            data.suddenCode = taskCode(pendingSuddenDef);
            data.suddenRemainingSeconds = (suddenCountdownTicks + 19) / 20;
            data.suddenTotalSeconds = 5;
            data.suddenReward = pendingSuddenDef.reward().describe();
            data.suddenPenalty = pendingSuddenDef.penalty().describe();
        }
        // 感染者多躯体（v1.32.0）：每具正在冷却的躯体一个独立板块（接力计时不再被替换）
        if (bodyCount > 1 && !bodies.isEmpty()) {
            List<String> names = new ArrayList<>();
            List<Integer> lefts = new ArrayList<>();
            List<Integer> totals = new ArrayList<>();
            for (InfectedBody body : bodies) {
                if (!body.isDead()) {
                    continue;
                }
                // 板块只写"人名"（v1.40.9）：不暴露躯体编号；名字取**该躯体现在的驾驶员**，
                // 这样轮换后（冷却还没结束时）显示的就自动换成了下一个接力者。
                ServerPlayer ctl = playerOf(body.controller);
                names.add(ctl != null ? ctl.getName().getString() : body.deathLabel());
                lefts.add((body.deathTicksLeft + 19) / 20);
                totals.add(Math.max(1, body.deathTotalSeconds));
            }
            data.bodyDeathNames = names.toArray(new String[0]);
            data.bodyDeathSeconds = lefts.stream().mapToInt(Integer::intValue).toArray();
            data.bodyDeathTotal = totals.stream().mapToInt(Integer::intValue).toArray();

            // 接力顺序头像行（显示顺序）：[上一棒(小)] → 躯体 n-1 … 躯体 0（大） → [下一棒(小)]
            List<String> avatars = new ArrayList<>();
            List<String> avatarNames = new ArrayList<>();
            int count = order.size();
            if (count > 0) {
                UUID prev = order.get((index - 1 + count) % count);
                ServerPlayer pp = playerOf(prev);
                avatars.add(prev.toString());
                avatarNames.add("上一棒 " + (pp == null ? "?" : pp.getName().getString()));
            }
            for (int b = 0; b < bodies.size(); b++) {
                InfectedBody body = bodies.get(b);
                ServerPlayer bp = playerOf(body.controller);
                avatars.add(body.controller == null ? "" : body.controller.toString());
                // 只写玩家名（v1.40.9）：HUD 里不再出现"躯体#n"
                avatarNames.add(bp == null ? "空缺" : bp.getName().getString());
            }
            if (count > 0) {
                UUID next = order.get((index + bodies.size()) % count);
                ServerPlayer np = playerOf(next);
                avatars.add(next.toString());
                avatarNames.add("下一棒 " + (np == null ? "?" : np.getName().getString()));
            }
            data.bodyAvatars = avatars.toArray(new String[0]);
            data.bodyAvatarNames = avatarNames.toArray(new String[0]);
        }
        // 通关队接力者阵亡后的 5 秒等待：**全队**都用红色重生倒计时显示（和感染者重生冷却一致）
        if (respawnPauseTicks > 0 && pendingHandoverAfterRespawn) {
            int secs = (respawnPauseTicks + 19) / 20;
            data.respawnSeconds = Math.max(data.respawnSeconds, secs);
            data.respawnTotalSeconds = Math.max(data.respawnTotalSeconds,
                    Math.max(secs, Math.max(1, RelayConfig.get().clearRespawnDelaySeconds)));
            data.respawnHint = "☠ 下一位 " + secs + " 秒后接手";
        }
        List<String> ends = new ArrayList<>();
        for (TaskInstance inst : endTasks) {
            ends.add(inst.def.displayName());
        }
        data.endTasks = ends.toArray(new String[0]);
        StringBuilder footer = new StringBuilder();
        if (bonusPool > 0) {
            footer.append("下一位加时 +").append(bonusPool).append("s");
        }
        if (remainingTicks <= 30 * 20) {
            if (footer.length() > 0) {
                footer.append(" ｜ ");
            }
            footer.append("目标：击败末影龙");
        }
        data.footer = footer.toString();

        // 头像条：上一位 / 当前 / 下一位（注意：等待期/回合间隙可能没有当前接力者）
        int size = order.size();
        if (size > 0) {
            ServerPlayer prevP = null;
            ServerPlayer nextP = null;
            if (size > 1) {
                prevP = server != null ? server.getPlayerList().getPlayer(order.get((index - 1 + size) % size)) : null;
                nextP = immediateNextRunner();
            }
            if (runner != null) {
                data.runnerUuid = runner.getUUID().toString();
                data.dreamSkin = RelayConfig.get().clearRunnerDreamSkin;   // 是否把接力者皮肤换成 Dream
            }
            if (prevP != null) {
                data.prevName = prevP.getName().getString();
                data.prevUuid = prevP.getUUID().toString();
            }
            if (nextP != null) {
                data.nextName = nextP.getName().getString();
                data.nextUuid = nextP.getUUID().toString();
            }
        }
        return data;
    }

    /**
     * 计算"这名玩家距离轮到自己还剩几人 / 大约多久"。
     *
     * @return int[]{剩余人数, 预计秒数}；不在队列时返回 {-1, -1}
     */
    public int[] queueAheadFor(ServerPlayer player) {
        if (player == null || order.isEmpty() || !order.contains(player.getUUID())) {
            return new int[]{-1, -1};
        }
        // 多躯体：自己正在驾驶某一具躯体 → 已经在场上了，不再显示"还剩几人"
        if (bodyCount > 1 && bodyFor(player) != null) {
            return new int[]{0, remainingSeconds()};
        }
        int size = order.size();
        int target = order.indexOf(player.getUUID());
        int ahead = (target - index + size) % size;      // 0 = 我就是当前接力者
        if (ahead <= 1) {
            // 轮到我了 / 马上就轮到我 → 不显示"还剩几人"（避免"还剩 1 名"这种废话）
            return new int[]{0, remainingSeconds()};
        }
        RelayConfig config = RelayConfig.get();
        int playersAhead = ahead - 1;                    // 真正排在我前面的人数
        int eta = remainingSeconds()
                + playersAhead * (config.baseTurnSeconds + config.handoverCountdownSeconds);
        return new int[]{playersAhead, eta};
    }

    public static String formatTime(int seconds) {
        int m = Math.max(0, seconds) / 60;
        int s = Math.max(0, seconds) % 60;
        return String.format("%d:%02d", m, s);
    }
}
