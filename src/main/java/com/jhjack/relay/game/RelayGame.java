package com.jhjack.relay.game;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.RelayMod;
import com.jhjack.relay.net.HudData;
import com.jhjack.relay.net.RelayNetworking;
import com.jhjack.relay.task.RelayTasks;
import com.jhjack.relay.task.TaskDefinition;
import com.jhjack.relay.util.RelaySupport;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 接力生存的<b>管理器</b>：负责跨队事务（服务端引用、全局广播、聊天隔离、胜负判定、HUD 分发），
 * 每支队伍的具体回合逻辑放在 {@link RelayRuntime} 里。
 *
 * <ul>
 *   <li>经典模式：1 支队伍（全员）；</li>
 *   <li>挑战赛模式：2–4 支队伍，各自一套维度（队伍 1 用原版主世界/下界/末地，队伍 N 用同种子的额外维度），
 *       各自独立计时、各自击败自己维度的末影龙。</li>
 * </ul>
 */
public final class RelayGame {

    public enum Mode {CLASSIC, CHALLENGE, INFECTION, BINGO}

    private static final RelayGame INSTANCE = new RelayGame();

    public static RelayGame get() {
        return INSTANCE;
    }

    private MinecraftServer server;
    private Mode mode = Mode.CLASSIC;
    private final List<RelayRuntime> runtimes = new ArrayList<>();
    /**
     * 通关者不完全掉落的去重表（v1.44.0）：玩家 UUID → 上次处理时的 tick。
     *
     * <p>同一次致命伤会先走"致命伤拦截"（可能取消死亡），某些兜底路径还会再进"死亡事件"，
     * 用 tick 号保证只掉一次。
     */
    private final java.util.Map<java.util.UUID, Integer> clearDropTick = new java.util.HashMap<>();
    /** Bingo 轮换补给的发放记录（"玩家UUID@轮数"，避免同一轮重复发放，v1.47.0）。 */
    private final java.util.Set<String> supplyGranted = new java.util.HashSet<>();
    /** 触发开局倒计时的剩余 tick（>0 表示正在倒计时）。 */
    private int startCountdownTicks;
    private int startCountdownLastSecond = -1;
    /** 第一个击杀本队末影龙的队伍序号（-1 = 还没决出）。 */
    private int winningTeam = -1;
    /** 上一次 tick 是否处于"全局等待期"（用于切换全队游戏模式）。 */
    private boolean lastGlobalWaiting;

    private RelayGame() {
    }

    // ================================================================= 基础查询

    public MinecraftServer server() {
        return server;
    }

    public Mode mode() {
        return mode;
    }

    /**
     * 多队竞速类模式（挑战赛 / Bingo）。
     *
     * <p>Bingo 也属于"多队竞速"，绝大部分逻辑（HUD 对手栏、队伍加入按钮、末影龙不结束整局、
     * 交接时给对手一行提示…）都和挑战赛一致，所以这里一起返回 true。
     */
    public boolean isChallenge() {
        return mode == Mode.CHALLENGE || mode == Mode.BINGO;
    }

    public boolean isInfection() {
        return mode == Mode.INFECTION;
    }

    /** 是否处于 Bingo 竞速模式（队伍由 Bingo 模组提供，胜负看 Bingo 卡）。 */
    public boolean isBingo() {
        return mode == Mode.BINGO;
    }

    /** 纯挑战赛（不含 Bingo）——需要"每队独立维度"这类挑战赛专属行为时用它。 */
    public boolean isPureChallenge() {
        return mode == Mode.CHALLENGE;
    }

    /** 感染模式的感染队（下标 0）；其它模式返回 null。 */
    public RelayRuntime infectionTeam() {
        if (mode != Mode.INFECTION || runtimes.size() < 2) {
            return null;
        }
        return runtimes.get(0);
    }

    /** 感染模式的通关队（下标 1）；其它模式返回 null。 */
    public RelayRuntime clearTeam() {
        if (mode != Mode.INFECTION || runtimes.size() < 2) {
            return null;
        }
        return runtimes.get(1);
    }

    /** 通关队当前的"自己的操作时长"增加（奖励用）。 */
    public int addTimeToClearTeam(int seconds) {
        RelayRuntime clear = clearTeam();
        return clear == null ? 0 : clear.addTime(seconds);
    }

    /**
     * 感染模式：同一个世界里两队对抗。
     * <ul>
     *   <li><b>感染队</b>（relay_red）：初始 1 人（若已有人 {@code /team join relay_red}，则以他们为准），
     *       回合 {@code infectionTurnSeconds}（默认 180s）、<b>不发任务</b>，目标是杀光通关队；</li>
     *   <li><b>通关队</b>（relay_blue）：其余玩家，回合 {@code baseTurnSeconds}（默认 600s）、正常发任务，
     *       目标是击杀末影龙；</li>
     *   <li>通关队成员阵亡 → 加入感染队，通关队立刻交棒给下一位；</li>
     *   <li>通关队无人 → 感染队胜；击杀末影龙 → 通关队胜。</li>
     * </ul>
     */
    public void beginInfection(List<ServerPlayer> players, int clearSeconds, int infectionSeconds, float infectionHealth) {
        if (server == null || players == null) {
            return;
        }
        players = participantsOf(players);
        if (players.size() < 2) {
            broadcast(Component.literal("感染模式至少需要 2 名玩家（灰队成员不参与接力）")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        cleanupMirrorsBeforeStart();
        runtimes.clear();
        mode = Mode.INFECTION;
        winningTeam = -1;
        // 立即重生：不再区分模式，统一开启（旁观者/意外死亡时不会卡在死亡界面）
        setImmediateRespawn(true);
        RewardSystem.reset();
        TrackingSystem.reset();
        RespawnControl.reset();
        SpectatorMirror.reset();

        // 感染队初始成员：优先已经在 relay_red 里的人，否则随机 1 人
        List<ServerPlayer> infected = new ArrayList<>();
        for (ServerPlayer p : players) {
            if ("relay_red".equals(scoreboardTeamOf(p))) {
                infected.add(p);
            }
        }
        if (infected.isEmpty()) {
            infected.add(players.get(java.util.concurrent.ThreadLocalRandom.current()
                    .nextInt(players.size())));
        }
        List<ServerPlayer> clear = new ArrayList<>(players);
        clear.removeAll(infected);
        if (clear.isEmpty()) {
            broadcast(Component.literal("通关队不能为空（感染队已经包含所有玩家）").withStyle(ChatFormatting.RED));
            return;
        }

        RelayRuntime infection = new RelayRuntime(this, 0, "感染队",
                Level.OVERWORLD, Level.NETHER, Level.END);
        infection.turnSecondsOverride = Math.max(30, infectionSeconds);
        infection.tasksEnabled = false;
        infection.attachServer(server);
        runtimes.add(infection);

        RelayRuntime clearRt = new RelayRuntime(this, 1, "通关队",
                Level.OVERWORLD, Level.NETHER, Level.END);
        clearRt.turnSecondsOverride = Math.max(60, clearSeconds);
        clearRt.attachServer(server);
        runtimes.add(clearRt);

        // 死亡不掉落 + 统一初始状态（20 血 / 20 饱食 / 5 饱和、晴天、时间 1000）
        // v1.44.0：keep_inventory 由"四项百分比是否全 100"决定（不再固定 true）
        applyStartConditions(players);
        // 感染队血量（必须在初始状态之后，否则会被 20 血覆盖）
        for (ServerPlayer p : infected) {
            applyInfectionHealth(p, infectionHealth);
        }

        infection.prepareTeam(infected, infection.turnSecondsOverride);
        // 感染者躯体（v1.31.0）：默认 1 具 = 现在的单人接力
        infection.initBodies(RelayConfig.get().infectedBodyCount);
        // 感染模式：难度设为简单；感染队开局 x 秒内不得移动（默认 60，可配置）
        try {
            server.setDifficulty(net.minecraft.world.Difficulty.EASY, true);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 设置难度失败", t);
        }
        infection.lockMovement(RelayConfig.get().infectionFreezeSeconds);
        // 奖励概率归一：若 x + y < 100，则开局直接把 y 设为 100 - x（见 docs/感染模式奖励.md）
        RelayConfig cfg = RelayConfig.get();
        if (cfg.rewardTimeChance + cfg.rewardItemChance < 100) {
            int fixed = Math.max(0, 100 - Math.max(0, cfg.rewardTimeChance));
            RelayMod.LOGGER.info("[RelaySurvival] 奖励概率归一：x={} -> y={}（原 {}）",
                    cfg.rewardTimeChance, fixed, cfg.rewardItemChance);
            cfg.rewardItemChance = fixed;
            cfg.save();
        }
        RelayMod.LOGGER.info("[RelaySurvival] 通关队奖励参数：时长奖励 {}% / 物品奖励 {}% / 过期 {}min / 击杀冷却 {}min",
                cfg.rewardTimeChance, cfg.rewardItemChance,
                cfg.rewardExpireMinutes, cfg.rewardKillCooldownMinutes);
        clearRt.prepareTeam(clear, clearRt.turnSecondsOverride);

        // 通关队初始装备：优先用 /relay kit save 保存的配置（按槽位精确发放），否则用内置默认装
        KitManager.applyToClearTeam(clear);
        // 感染队：追踪指南针（针尖指向通关队接力者）
        TrackingSystem.giveCompasses(infection);
        broadcast(Component.literal("感染队已获得追踪指南针（针尖指向通关队接力者）；距离越远，感染队的机动性越强")
                .withStyle(ChatFormatting.LIGHT_PURPLE));

        // 开局 5 秒倒计时期间：感染队无法移动 / 无法攻击（切成旁观）并伴有失明
        int countdownTicks = Math.max(1, RelayConfig.get().handoverCountdownSeconds * 20);
        for (ServerPlayer p : infected) {
            try {
                p.setGameMode(GameType.SPECTATOR);
                p.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                        net.minecraft.world.effect.MobEffects.BLINDNESS, countdownTicks + 20, 0,
                        false, true, true));
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 感染队开局限制失败", t);
            }
        }

        broadcast(Component.literal("=== 感染模式开始 ===").withStyle(ChatFormatting.DARK_RED));
        broadcast(Component.literal("感染队：").withStyle(ChatFormatting.RED)
                .append(Component.literal(joinNames(infected)).withStyle(ChatFormatting.WHITE))
                .append(Component.literal("（回合 " + (infection.turnSecondsOverride / 60) + " 分钟 · 无任务 · "
                        + (int) infectionHealth + " 血）").withStyle(ChatFormatting.GRAY)));
        broadcast(Component.literal("通关队：").withStyle(ChatFormatting.BLUE)
                .append(Component.literal(joinNames(clear)).withStyle(ChatFormatting.WHITE))
                .append(Component.literal("（回合 " + (clearRt.turnTotalSeconds() / 60) + " 分钟 · 正常任务）")
                        .withStyle(ChatFormatting.GRAY)));
        broadcast(Component.literal("感染队目标：击杀所有通关队成员；通关队目标：击败末影龙。")
                .withStyle(ChatFormatting.YELLOW));
        beginGlobalCountdown(clearRt.turnTotalSeconds());
    }

    /**
     * 开局统一状态：所有玩家 **20 血 / 20 饱食度 / 5 饱和度**（并复位最大生命值，避免上一局感染模式的 30 血残留），
     * 世界天气设为**晴天**、时间设为 **1000**（上午）。
     */
    public void applyStartConditions(List<ServerPlayer> players) {
        applyStartConditionsBody(players);
    }

    /**
     * 只设 {@code keep_inventory} 这一条 gamerule（不动玩家背包/血量）。
     *
     * <p>v1.46.0：Bingo 模式历来**不调用** {@code applyStartConditions}（它自己不重置背包/血量，
     * 由 Bingo 发卡发装备），结果 {@code keep_inventory} 从来没被设置过 —— 于是"通关者掉 50%"
     * 永远不生效（原版把东西全掉了）。所有模式的开局都要单独调这个方法一次。
     */
    public void applyKeepInventoryRule() {
        if (server == null) {
            return;
        }
        boolean keep = keepInventoryForMode();
        try {
            server.getGameRules().set(net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY,
                    keep, server);
            RelayConfig rc = RelayConfig.get();
            RelayMod.LOGGER.info("[RelaySurvival] keepInventory={}（模式={} ｜ 通关者掉落 {}%/经验 {}%{}）",
                    keep, mode, rc.clearDropPercent, rc.clearXpLossPercent,
                    isInfection()
                            ? "，感染者掉落 " + rc.infectedDropPercent + "%/经验 " + rc.infectedXpLossPercent + "%"
                            : "");
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 设置 keepInventory 失败", t);
        }
    }

    /**
     * 本模式该不该开 {@code keep_inventory}（v1.44.0）。
     *
     * <p>规则：通关者的「掉落%」和「经验%」都为 100 → 交给原版（{@code keep_inventory=false}）；
     * 感染模式还要算上感染者的那两项，**四项全 100** 才 false。
     * 任一项非 100 → {@code keep_inventory=true}，由本模组手动执行"不完全掉落"。
     */
    public boolean keepInventoryForMode() {
        return RelayConfig.get().needsPartialDeathKeep(isInfection());
    }

    /**
     * 开局统一状态（血量/饱食/效果/背包/难度/天气/时间 + {@code keep_inventory}）。
     *
     * <p>注意：Bingo 模式**不调用**这个方法（它自己管背包与装备），只单独调
     * {@link #applyKeepInventoryRule()}。
     */
    private void applyStartConditionsBody(List<ServerPlayer> players) {
        if (server == null) {
            return;
        }
        for (ServerPlayer p : players) {
            try {
                var attribute = p.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                if (attribute != null) {
                    attribute.setBaseValue(20.0);
                }
                p.setHealth(20.0f);
                p.getFoodData().setFoodLevel(20);
                p.getFoodData().setSaturation(5.0f);
                p.setRemainingFireTicks(0);
                p.fallDistance = 0f;
                p.removeAllEffects();       // 开局清空状态效果（之后靠交接继承）
                // 开局清空背包（含盔甲/副手）：接力赛所有人从空背包开始，
                // 通关队的初始装备随后由 KitManager.applyToClearTeam 发放
                var inv = p.getInventory();
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    inv.setItem(i, net.minecraft.world.item.ItemStack.EMPTY);
                }
                p.containerMenu.broadcastChanges();
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 初始化玩家状态失败：{}", p.getName().getString(), t);
            }
        }
        RelayMod.LOGGER.info("[RelaySurvival] 开局已清空 {} 人的背包", players.size());
        try {
            // 非感染模式：难度设为困难
            server.setDifficulty(net.minecraft.world.Difficulty.HARD, true);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 设置难度失败", t);
        }
        try {
            // v1.44.0：keep_inventory 由百分比决定 —— 全 100% 时 false（原版全掉/全损），
            // 任一项非 100% 时 true（由本模组手动执行"不完全掉落"）
            applyKeepInventoryRule();
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 设置 keepInventory 失败", t);
        }
        try {
            // 用原版指令设置：晴天 + 时间 1000（26.3 的 ServerLevel 已无 setWeatherParameters/setDayTime，
            // 天气由 WeatherData 管理；交给原版指令最稳，且对所有维度生效）
            var source = server.createCommandSourceStack();
            server.getCommands().performPrefixedCommand(source, "weather clear 1000000");
            server.getCommands().performPrefixedCommand(source, "time set 1000");
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 设置天气/时间失败", t);
        }
    }

    /**
     * 按当前配置的模式开局，并按**实际队伍分布**做必要回退。
     *
     * <p>判定用的是"**有人的队伍数**"（空队伍不计入）：
     * <ul>
     *   <li>只有 1 人，或所有人都在红队 → 回退**普通模式**；</li>
     *   <li>没人在红队、但**有人的非红队伍 ≥ 2 支** → 回退/沿用**多人竞速模式**；</li>
     *   <li>没人在红队、且所有人都在**同一个**非红队伍里 → 回退**普通模式**，并把所有人归入红队；</li>
     *   <li>有人在红队 → 按所选模式正常开局（挑战赛 / 感染模式）。</li>
     * </ul>
     * 上述回退对**挑战赛与感染模式同样适用**。
     */
    public void startWithConfiguredMode(List<ServerPlayer> players) {
        if (server == null || players == null || players.isEmpty()) {
            return;
        }
        // 灰队成员不参与接力：先剔除（并把他们切成旁观）
        players = participantsOf(players);
        if (players.isEmpty()) {
            broadcast(Component.literal("没有可参与接力的玩家（灰队成员只当旁观者）")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        RelayConfig cfg = RelayConfig.get();
        String mode = cfg.gameMode == null ? "classic" : cfg.gameMode.toLowerCase();
        boolean wantInfection = "infection".equals(mode);

        // Bingo 模式：队伍来自 Bingo，不参与下面"relay_red/蓝绿黄"那套原版队伍判断
        if ("bingo".equals(mode)) {
            beginBingo(players, cfg.baseTurnSeconds);
            return;
        }

        if (!"challenge".equals(mode) && !wantInfection) {
            beginGame(players, cfg.baseTurnSeconds);
            return;
        }

        List<ServerPlayer> red = new ArrayList<>();
        for (ServerPlayer p : players) {
            if ("relay_red".equals(scoreboardTeamOf(p))) {
                red.add(p);
            }
        }
        boolean allRed = red.size() == players.size();

        // "有人的队伍数"（空队伍不计），红队单独算
        int nonRedTeamsWithPlayers = 0;
        try {
            for (var team : server.getScoreboard().getPlayerTeams()) {
                if ("relay_red".equals(team.getName()) || team.getPlayers().isEmpty()) {
                    continue;
                }
                nonRedTeamsWithPlayers++;
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 读取原版队伍失败", t);
        }

        // 1) 人太少 / 全在红队 → 普通模式
        if (players.size() <= 1 || allRed) {
            broadcast(Component.literal("（当前只需要一队人马：本局按【普通模式】进行）")
                    .withStyle(ChatFormatting.YELLOW));
            beginGame(players, cfg.baseTurnSeconds);
            return;
        }

        // 2) 有人在红队 → 按所选模式正常开局
        if (!red.isEmpty()) {
            if (wantInfection) {
                beginInfection(players, cfg.baseTurnSeconds, cfg.infectionTurnSeconds, cfg.infectionMaxHealth);
            } else {
                beginChallenge(players, cfg.challengeTeams, cfg.baseTurnSeconds);
            }
            return;
        }

        // 3) 没人在红队，但有多支"有人的"非红队伍 → 多人竞速模式
        if (nonRedTeamsWithPlayers >= 2) {
            broadcast(Component.literal("检测到 " + nonRedTeamsWithPlayers
                    + " 支有人的队伍：本局按【多人竞速模式】进行").withStyle(ChatFormatting.YELLOW));
            beginChallenge(players, Math.max(2, Math.min(4, nonRedTeamsWithPlayers)), cfg.baseTurnSeconds);
            return;
        }

        // 4) 所有人在同一个非红队伍里 → 普通模式 + 全员归入红队
        broadcast(Component.literal("所有人都在同一支非红队伍：本局按【普通模式】进行，并把所有人归入红队")
                .withStyle(ChatFormatting.YELLOW));
        try {
            var scoreboard = server.getScoreboard();
            var team = scoreboard.getPlayerTeam("relay_red");
            if (team == null) {
                team = scoreboard.addPlayerTeam("relay_red");
            }
            for (ServerPlayer p : players) {
                scoreboard.addPlayerToTeam(p.getScoreboardName(), team);
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 归入红队失败", t);
        }
        beginGame(players, cfg.baseTurnSeconds);
    }

    private static String joinNames(List<ServerPlayer> players) {
        StringBuilder sb = new StringBuilder();
        for (ServerPlayer p : players) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(p.getName().getString());
        }
        return sb.toString();
    }

    /** 感染队玩家最大生命值。 */
    private void applyInfectionHealth(ServerPlayer player, float health) {
        try {
            var attribute = player.getAttribute(
                    net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
            if (attribute != null) {
                attribute.setBaseValue(health);
                player.setHealth(health);
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 设置感染队血量失败", t);
        }
    }

    /** 重生后恢复感染队血量（配置值）。 */
    public void applyInfectionHealth(ServerPlayer player) {
        if (player != null) {
            applyInfectionHealth(player, RelayConfig.get().infectionMaxHealth);
        }
    }

    /**
     * 致命伤拦截（感染模式）：队伍里的玩家受致命伤时<b>不真死</b>，
     * 改为"变旁观 + 重生冷却"（见 {@link RespawnControl}）。这样就不会有死亡界面、
     * 不会有拦复活包、不会走 {@code PlayerList#respawn} 重建实体，从根上避免"服务端/客户端不同步"。
     *
     * @return true = 已处理（调用方应取消这次死亡）
     */
    public boolean interceptLethalDamage(ServerPlayer player) {
        return interceptLethalDamage(player, null);
    }

    /**
     * 致命伤拦截（感染模式）：<b>只有当前接力者</b>的死亡才走"淘汰 / 重生冷却"；
     * 未接力的旁观者死亡按原版处理（不掉队、不进冷却）。
     */
    public boolean interceptLethalDamage(ServerPlayer player, net.minecraft.world.damagesource.DamageSource source) {
        if (!isInfection() || runtimes.size() < 2 || player == null) {
            return false;
        }
        RelayRuntime infection = runtimes.get(0);
        RelayRuntime clear = runtimes.get(1);
        boolean inInfection = infection.isInQueue(player);
        boolean inClear = clear.isInQueue(player);
        if (!inInfection && !inClear) {
            return false;           // 不在任何队伍（旁观/灰队）：正常死亡
        }
        // 只有"当前接力者"才吃淘汰/冷却；旁观者（未接力）死亡走原版
        if (inClear && !clear.isRunner(player)) {
            return false;
        }
        if (inInfection) {
            // 多躯体：**每一具躯体的驾驶员**都算"接力者"，都要有死亡倒计时/掉落
            boolean driver = infection.bodyCount > 1
                    ? infection.bodyFor(player) != null
                    : infection.isRunner(player);
            if (!driver) {
                RelayMod.LOGGER.info("[RelaySurvival] {} 不是任何躯体的驾驶员（bodyCount={}），死亡按原版处理",
                        player.getName().getString(), infection.bodyCount);
                return false;
            }
        }
        if (RespawnControl.isPending(player.getUUID())) {
            return true;            // 已经在冷却里：吃掉这次死亡
        }
        // 不死图腾优先：手上有图腾就先让图腾生效，绝不把图腾"变成旁观"吃掉
        if (tryUseTotem(player)) {
            return true;
        }
        RelayConfig cfg = RelayConfig.get();
        if (inClear) {
            boolean wasRunner = clear.isRunner(player);
            // 通关者不完全死亡掉落（v1.44.0）：keep_inventory=true 时手动按比例掉物品 / 扣经验
            if (wasRunner) {
                maybeDropClearRunner(player);
            }
            // 注意：这里**不能**调用 RewardSystem.onLeaveClearTeam —— 奖励现在属于"通关者（接力角色）"，
            // 由交接时 RewardSystem.transferAll 转移给下一位；在阵亡瞬间清掉会让奖励直接消失。
            clear.moveMemberTo(infection, player);
            applyInfectionHealth(player, cfg.infectionMaxHealth);
            broadcast(Component.literal("☠ " + player.getName().getString() + " 阵亡，加入感染队！")
                    .withStyle(ChatFormatting.DARK_RED));
            if (wasRunner) {
                // 阵亡瞬间清空他身上残留的状态效果（他已经是感染队的人了，不该带着接力角色的 buff）
                try {
                    player.removeAllEffects();
                } catch (Throwable ignored) {
                }
                // 全体玩家（两队都算）听"凋灵生成"音效
                playClearRunnerDeathSound();
            }
            if (clear.isEmpty()) {
                announceWinner(false);
                stopGame("感染队获胜：通关队全灭");
                return true;
            }
            boolean paused = false;
            if (wasRunner) {
                int delay = Math.max(0, cfg.clearRespawnDelaySeconds);
                if (delay > 0) {
                    // 先冻结他的角色快照，稍后显式交给"下一位"（不能走 endTurn，否则会跳过 b）
                    clear.beginEliminatedHandover(player, delay, "接力者阵亡，交给下一位");
                    broadcast(Component.literal("⏳ 通关队下一位将在 " + delay + " 秒后接手（期间通关队倒计时暂停）")
                            .withStyle(ChatFormatting.GOLD));
                    paused = true;
                } else {
                    clear.advanceTurnNow("接力者阵亡，交给下一位");
                }
            }
            if (paused) {
                // 5 秒等待期间：全队旁观（下一位不要以生存形态站在上一位的死亡点旁边）
                clear.forceAllSpectator();
            } else {
                clear.applyGameModes();
            }
            infection.applyGameModes();
            // 位置规则（不可配置）：他只在自己的重生点出现（不是死亡点），且**没有**感染队的死亡冷却
            placeAtOwnRespawn(player);
            return true;
        }
        // 本来就是感染者：只是被击倒
        // 不完全死亡不掉落：被通关者击败，或距通关者 x 格以内 → 随机掉落 y% 物品
        maybeDropInfectedItems(player, clear, source);
        maybeTransferInfectedXp(player, clear, source);   // 经验损失（v1.41.5）
        handleInfectedDeath(player, infection, clear);
        return true;
    }

    /**
     * 感染者「不完全死亡不掉落」（v1.30.0）：满足条件时随机掉落 {@code infectedDropPercent}% 的物品。
     *
     * <p>条件：被通关队接力者击败，或死亡时距通关队接力者 ≤ {@code infectedDropRange} 格。
     * {@code infectedDropPercent <= 0} 或 {@code infectedDropRange <= 0} → 关闭该功能。
     */
    private void maybeDropInfectedItems(ServerPlayer player, RelayRuntime clear,
                                        net.minecraft.world.damagesource.DamageSource source) {
        RelayConfig cfg = RelayConfig.get();
        if (cfg.infectedDropPercent <= 0 || cfg.infectedDropRange <= 0) {
            return;
        }
        try {
            ServerPlayer clearRunner = clear.currentRunner();
            boolean byClear = source != null
                    && source.getEntity() instanceof ServerPlayer killer
                    && clear.isInQueue(killer);
            boolean near = clearRunner != null
                    && clearRunner.level().dimension().equals(player.level().dimension())
                    && clearRunner.position().distanceTo(player.position()) <= cfg.infectedDropRange;
            if (!byClear && !near) {
                return;
            }
            int dropped = dropPercentOfInventory(player, cfg.infectedDropPercent);
            if (dropped <= 0) {
                return;
            }
            broadcast(Component.literal("💀 " + player.getName().getString() + " 掉了 " + dropped
                            + " 件物品在地上（不完全死亡不掉落 " + cfg.infectedDropPercent + "%）")
                    .withStyle(ChatFormatting.RED));
            RelayMod.LOGGER.info("[RelaySurvival] 感染者 {} 掉落 {} 件（被通关者击败={}，靠近={}）",
                    player.getName().getString(), dropped, byClear, near);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 感染者掉落处理失败", t);
        }
    }

    /**
     * 随机丢弃玩家背包里 {@code percent%} 的物品（返回实际丢掉的数量）。
     *
     * <p>这是 v1.30.0 感染者「不完全死亡不掉落」的实现，v1.44.0 起通关者也复用它。
     * {@code percent >= 100} → 全丢；{@code percent <= 0} → 一件不丢。
     *
     * <p>v1.47.0：带 {@code relay_keep_on_partial_death} 物品标签的物品**永不掉落**
     * （即使百分比是 100 也不掉，因为"不完全掉落"本身就是由本模组接管的）。
     */
    private int dropPercentOfInventory(ServerPlayer player, int percent) {
        if (player == null || percent <= 0) {
            return 0;
        }
        var inv = player.getInventory();
        // v1.47.1：只有**不完全掉落**（<100%）才应用"保护"；100% = 原版全掉，照常掉（含带标记的物品）
        boolean protect = percent < 100;
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty() || (protect && isDeathDropProtected(stack))) {
                continue;       // 带保护标记：不参与"掉落槽位"的抽取
            }
            slots.add(i);
        }
        if (slots.isEmpty()) {
            return 0;
        }
        int count = percent >= 100
                ? slots.size()
                : Math.max(1, (int) Math.round(slots.size() * percent / 100.0));
        java.util.Collections.shuffle(slots);
        int dropped = 0;
        for (int k = 0; k < count && k < slots.size(); k++) {
            int slot = slots.get(k);
            var stack = inv.getItem(slot);
            if (stack.isEmpty() || (protect && isDeathDropProtected(stack))) {
                continue;
            }
            player.drop(stack.copy(), false, net.minecraft.util.Prediction.SERVER_ONLY);
            inv.setItem(slot, net.minecraft.world.item.ItemStack.EMPTY);
            dropped++;
        }
        player.containerMenu.broadcastChanges();
        return dropped;
    }

    /**
     * 这是一件"不完全掉落时受保护"的物品吗（v1.47.0 起，v1.47.1 支持按物品组件区分同名物品）。
     *
     * <p>判定顺序（任一命中即保护）：
     * <ol>
     *   <li><b>物品组件 {@code custom_data}</b>（推荐，能区分同名物品）：<br>
     *       {@code custom_data: {replace: false}} —— 只要带这个组件就永不掉落；<br>
     *       也接受语义更直白的 {@code custom_data: {no_drop: true}}。</li>
     *   <li><b>物品标签</b> {@value #KEEP_ON_PARTIAL_DEATH_TAG}（只能按"物品种类"生效，方便整类保护）。</li>
     * </ol>
     *
     * <p>只在"不完全掉落"（{@code percent < 100}，且 {@code keep_inventory=true}）这条由 relay 接管的路径里生效；
     * 100% 全掉是原版行为，relay 不干预（带标记的物品同样照常掉落）。
     */
    public static boolean isDeathDropProtected(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        // ① 物品组件（可区分同名物品）
        try {
            var data = stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
            if (data != null) {
                var tag = data.copyTag();
                if (tag.contains("replace") && !tag.getBoolean("replace").orElse(true)) {
                    return true;
                }
                if (tag.contains("no_drop") && tag.getBoolean("no_drop").orElse(false)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            // 组件读不到就当没保护
        }
        // ② 物品标签（按物品种类保护）
        try {
            return stack.is(KEEP_ON_PARTIAL_DEATH_TAG);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 给物品打上"不完全掉落时保留"的组件标记（{@code custom_data:{replace:false}}，v1.47.1）。
     *
     * <p>用组件而不是标签，才能只保护"我们发的这一件"，不影响同名的普通物品。
     */
    public static ItemStack markKeepOnPartialDeath(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return stack;
        }
        try {
            net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
            tag.putBoolean("replace", false);
            stack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                    net.minecraft.world.item.component.CustomData.of(tag));
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 打不掉落组件失败", t);
        }
        return stack;
    }

    /** 「不完全掉落时受保护」的物品标签（v1.47.0）。 */
    public static final net.minecraft.tags.TagKey<net.minecraft.world.item.Item> KEEP_ON_PARTIAL_DEATH_TAG =
            net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath(
                            "relay_survival", "keep_on_partial_death"));

    /**
     * 扣掉玩家 {@code percent%} 的经验（返回实际损失的点数）。
     *
     * <p>{@code percent >= 100} → 全部损失；{@code percent <= 0} → 不损失。
     * {@code giveExperiencePoints} 原生支持负数（返回的等级/进度会自动校正）。
     */
    private int losePercentXp(ServerPlayer player, int percent) {
        if (player == null || percent <= 0) {
            return 0;
        }
        int total = Math.max(0, player.totalExperience);
        int lost = percent >= 100 ? total : (int) Math.floor(total * percent / 100.0);
        if (lost <= 0) {
            return 0;
        }
        player.giveExperiencePoints(-lost);
        return lost;
    }

    /**
     * 通关者「不完全死亡掉落」（v1.44.0）：通关者（接力者）阵亡时按比例掉落物品 / 损失经验。
     *
     * <p>只有在 {@code keep_inventory=true} 时才需要手动执行（{@code keep_inventory=false} 时原版会全掉/全损）；
     * 掉落与经验的具体实现复用感染者那套（{@link #dropPercentOfInventory} / {@link #losePercentXp}）。
     *
     * <p>对四种模式都生效。同一次死亡只处理一次（拦截路径与兜底路径都可能调用）。
     */
    private void maybeDropClearRunner(ServerPlayer player) {
        try {
            if (player == null || !keepInventoryForMode()) {
                return;         // keep_inventory=false：交给原版
            }
            RelayConfig cfg = RelayConfig.get();
            if (cfg.clearDropPercent <= 0 && cfg.clearXpLossPercent <= 0) {
                return;         // 一件不掉、一点不扣
            }
            if (!claimClearDrop(player)) {
                return;         // 这次死亡已经处理过
            }
            int dropped = dropPercentOfInventory(player, cfg.clearDropPercent);
            int lostXp = losePercentXp(player, cfg.clearXpLossPercent);
            StringBuilder msg = new StringBuilder("💀 " + player.getName().getString() + " 阵亡：");
            if (dropped > 0) {
                msg.append("掉落 ").append(dropped).append(" 件物品（").append(cfg.clearDropPercent).append("%）");
            }
            if (lostXp > 0) {
                if (dropped > 0) {
                    msg.append("，");
                }
                msg.append("损失 ").append(lostXp).append(" 点经验（").append(cfg.clearXpLossPercent).append("%）");
            }
            if (dropped > 0 || lostXp > 0) {
                broadcast(Component.literal(msg.toString()).withStyle(ChatFormatting.RED));
            }
            RelayMod.LOGGER.info("[RelaySurvival] 通关者 {} 不完全掉落：{} 件 / {} 点经验（掉落 {}% ｜ 经验 {}%）",
                    player.getName().getString(), dropped, lostXp,
                    cfg.clearDropPercent, cfg.clearXpLossPercent);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 通关者不完全掉落处理失败", t);
        }
    }

    /** 同一次死亡只处理一次（用 tick 号去重：拦截路径会取消死亡，兜底路径可能再触发一次）。 */
    private boolean claimClearDrop(ServerPlayer player) {
        int tick = server == null ? -1 : server.getTickCount();
        Integer last = clearDropTick.get(player.getUUID());
        if (last != null && last == tick) {
            return false;
        }
        clearDropTick.put(player.getUUID(), tick);
        return true;
    }

    /**
     * 感染者阵亡损失经验（v1.41.5）：条件与「不完全死亡掉落」一致
     * （被通关者击杀，或死亡时距通关者 ≤ {@code infectedDropRange} 格），
     * 按 {@code infectedXpLossPercent}% 扣掉，**直接加给通关队接力者**。
     */
    private void maybeTransferInfectedXp(ServerPlayer player, RelayRuntime clear,
                                         net.minecraft.world.damagesource.DamageSource source) {
        RelayConfig cfg = RelayConfig.get();
        if (cfg.infectedXpLossPercent <= 0) {
            return;
        }
        try {
            ServerPlayer clearRunner = clear.currentRunner();
            boolean byClear = source != null
                    && source.getEntity() instanceof ServerPlayer killer
                    && clear.isInQueue(killer);
            double range = cfg.infectedDropRange;
            boolean near = range > 0 && clearRunner != null
                    && clearRunner.level().dimension().equals(player.level().dimension())
                    && clearRunner.position().distanceTo(player.position()) <= range;
            if (!byClear && !near) {
                return;
            }
            int lost = losePercentXp(player, cfg.infectedXpLossPercent);
            if (lost <= 0) {
                return;
            }
            if (clearRunner != null && clearRunner != player) {
                clearRunner.giveExperiencePoints(lost);
            }
            broadcast(Component.literal("✨ " + player.getName().getString() + " 阵亡损失 " + lost
                            + " 点经验（" + cfg.infectedXpLossPercent + "%）"
                            + (clearRunner != null ? "，已转给 " + clearRunner.getName().getString() : ""))
                    .withStyle(ChatFormatting.LIGHT_PURPLE));
            RelayMod.LOGGER.info("[RelaySurvival] 感染者 {} 阵亡损失经验 {} 点（被通关者击杀={}，靠近={}）→ 转给 {}",
                    player.getName().getString(), lost, byClear, near,
                    clearRunner == null ? "无" : clearRunner.getName().getString());
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 感染者经验转移失败", t);
        }
    }

    /**
     * 通关者阵亡音效：给**所有人**（两队都算）放"凋灵生成"。
     *
     * <p>v1.41.0：以前只发给通关队，感染队听不到；而且兜底路径（{@link #onPlayerDeath}）根本没放，
     * 所以"通关者掉进岩浆死亡"时一点声音都没有。
     */
    private void playClearRunnerDeathSound() {
        for (ServerPlayer p : onlinePlayers()) {
            try {
                RelaySupport.playSound(p, net.minecraft.sounds.SoundEvents.WITHER_SPAWN, 0.8f, 1.0f);
            } catch (Throwable ignored) {
            }
        }
        RelayMod.LOGGER.info("[RelaySurvival] 已向全体玩家播放通关者阵亡音效（凋灵生成）");
    }

    /** 有人阵亡（感染模式的兜底路径 + 其它三种模式的通关者不完全掉落）。 */
    public void onPlayerDeath(ServerPlayer player) {
        if (player == null) {
            return;
        }
        // v1.44.0：非感染模式（普通 / 挑战赛 / Bingo）的接力者阵亡 → 不完全掉落
        if (!isInfection()) {
            for (RelayRuntime rt : runtimes) {
                if (rt.isRunner(player)) {
                    maybeDropClearRunner(player);
                    break;
                }
            }
            return;
        }
        if (runtimes.size() < 2) {
            return;
        }
        RelayRuntime infection = runtimes.get(0);
        RelayRuntime clear = runtimes.get(1);
        // 只有"当前接力者 / 多躯体的驾驶员"的死亡才走淘汰/冷却
        boolean runnerDeath = (clear.isInQueue(player) && clear.isRunner(player))
                || (infection.isInQueue(player) && (infection.bodyCount > 1
                        ? infection.bodyFor(player) != null
                        : infection.isRunner(player)));
        if (!runnerDeath) {
            RelayMod.LOGGER.info("[RelaySurvival] {} 是旁观者，死亡按原版处理（不淘汰、不冷却）",
                    player.getName().getString());
            return;
        }
        if (infection.isInQueue(player)) {
            maybeTransferInfectedXp(player, clear, null);   // 兜底路径也要算经验损失（v1.41.5）
            handleInfectedDeath(player, infection, clear);
            return;
        }
        if (!clear.isInQueue(player)) {
            return;
        }
        boolean wasRunner = clear.isRunner(player);
        if (wasRunner) {
            // 通关者不完全死亡掉落（v1.44.0）：兜底路径（掉岩浆等）也要算
            maybeDropClearRunner(player);
        }
        RewardSystem.onLeaveClearTeam(player);   // 阵亡离开通关队：身上的奖励作废
        // 兜底路径也要有"通关者阵亡"音效（v1.41.0；以前只有拦截路径有，掉岩浆这类走这里就没声音）
        if (wasRunner) {
            playClearRunnerDeathSound();
        }
        clear.moveMemberTo(infection, player);
        applyInfectionHealth(player, RelayConfig.get().infectionMaxHealth);
        broadcast(Component.literal("☠ " + player.getName().getString() + " 阵亡，加入感染队！")
                .withStyle(ChatFormatting.DARK_RED));
        if (clear.isEmpty()) {
            announceWinner(false);
            stopGame("感染队获胜：通关队全灭");
            return;
        }
        if (wasRunner) {
            int delay = Math.max(0, RelayConfig.get().clearRespawnDelaySeconds);
            if (delay > 0) {
                clear.beginEliminatedHandover(player, delay, "接力者阵亡，交给下一位");
                broadcast(Component.literal("⏳ 通关队下一位将在 " + delay + " 秒后接手（期间通关队倒计时暂停）")
                        .withStyle(ChatFormatting.GOLD));
            } else {
                clear.advanceTurnNow("接力者阵亡，交给下一位");
            }
        }
        clear.applyGameModes();
        infection.applyGameModes();
        placeAtOwnRespawn(player);
    }

    /** 感染者阵亡：重生等待 = 基础秒数 + x，x 由"他的重生点到通关队接力者的距离"决定。 */
    private void handleInfectedDeath(ServerPlayer player, RelayRuntime infection, RelayRuntime clear) {
        RelayConfig cfg = RelayConfig.get();
        double distance = respawnDistanceToClear(player, clear);
        // 通关队在末地时：无论距离多少都**不施加距离惩罚**（末地距离本身没有参考意义）
        ServerPlayer clearRunner = clear.currentRunner();
        boolean clearInEnd = clearRunner != null && Level.END.equals(clearRunner.level().dimension());
        int bonus = clearInEnd ? 0 : respawnBonus(distance);
        int total = Math.max(0, cfg.infectionRespawnBaseSeconds) + bonus;
        RespawnSpot spot = resolveRespawnSpot(player);
        // 多躯体模式：死亡冷却挂在**躯体**上，接力倒计时不暂停
        if (infection.bodyCount > 1 && infection.beginBodyDeath(player, total, total)) {
            RelayMod.LOGGER.info("[RelaySurvival] 感染者 {} 阵亡：按躯体冷却 {} 秒（距离惩罚 {}）",
                    player.getName().getString(), total, bonus);
            return;
        }
        RespawnControl.begin(player, total, bonus,
                spot != null && spot.bed() ? spot.dim() : null,
                spot != null && spot.bed() ? spot.pos() : null,
                infection);
        String distanceText = clearInEnd
                ? "通关者在末地（不计算距离惩罚）"
                : (distance < 0 ? "重生点与通关者无法比较（视为很远）"
                : "重生点距通关者 " + (int) Math.round(distance) + " 格");
        String spotText = spot == null ? "世界出生点" : (spot.bed() ? "床/重生锚" : "世界出生点（没有床）");
        broadcast(Component.literal("☠ 感染者 " + player.getName().getString() + " 被击倒：" + distanceText
                        + " → " + total + " 秒后重生（基础 " + cfg.infectionRespawnBaseSeconds
                        + " + 距离惩罚 " + bonus + "），重生点：" + spotText)
                .withStyle(ChatFormatting.DARK_RED));
        RelayMod.LOGGER.info("[RelaySurvival] 感染者 {} 阵亡：距离={} x={} 总等待={}s 重生点={}",
                player.getName().getString(), distance < 0 ? "无法比较" : Math.round(distance), bonus, total, spotText);
    }

    /**
     * 手上有不死图腾时，手动触发一次图腾效果（等价原版：回 1 血 + 再生 II / 抗性吸收 / 抗火 + 图腾音效粒子）。
     *
     * <p>因为我们在 {@code ALLOW_DEATH} 里会"取消死亡、改成变旁观"，一旦图腾没能先触发，
     * 图腾就会被吃掉。这里主动兜住，保证图腾一定先生效。
     *
     * @return true = 图腾已生效（调用方应取消这次死亡，但**不要**变旁观）
     */
    private boolean tryUseTotem(ServerPlayer player) {
        try {
            for (net.minecraft.world.InteractionHand hand : new net.minecraft.world.InteractionHand[]{
                    net.minecraft.world.InteractionHand.MAIN_HAND,
                    net.minecraft.world.InteractionHand.OFF_HAND}) {
                var stack = player.getItemInHand(hand);
                if (stack.isEmpty() || !stack.is(net.minecraft.world.item.Items.TOTEM_OF_UNDYING)) {
                    continue;
                }
                stack.shrink(1);
                player.setHealth(1.0f);
                player.removeAllEffects();
                player.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                        net.minecraft.world.effect.MobEffects.REGENERATION, 900, 1));
                player.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                        net.minecraft.world.effect.MobEffects.ABSORPTION, 100, 1));
                player.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                        net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE, 800, 0));
                try {
                    player.level().broadcastEntityEvent(player, (byte) 35);   // 原版图腾音效 + 粒子
                } catch (Throwable ignored) {
                    // 只是特效
                }
                RelayMod.LOGGER.info("[RelaySurvival] {} 的不死图腾生效（致命伤被图腾挡下）",
                        player.getName().getString());
                return true;
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 图腾处理失败", t);
        }
        return false;
    }

    /** 一名玩家"实际会重生到哪"：{@code bed=true} 表示床/重生锚还在。 */
    public record RespawnSpot(ResourceKey<Level> dim, net.minecraft.core.BlockPos pos, boolean bed) {
    }

    /**
     * 在某个方块位置附近找一个**能站人**的坐标（脚所在格可站立 + 脚下有实体方块）。
     *
     * <p>直接把人传送到"床方块坐标"或"死亡点"时，常常会卡在方块里，客户端一碰撞就被顶到
     * 旁边一两格 —— 这就是"重生点有时候在死亡点不远处"的原因。这里在服务端先算好安全落点。
     */
    public Vec3 findSafeStand(ServerLevel level, net.minecraft.core.BlockPos base) {
        if (level == null || base == null) {
            return null;
        }
        for (int dy = 0; dy <= 5; dy++) {
            net.minecraft.core.BlockPos feet = base.above(dy);
            boolean feetFree = level.getBlockState(feet)
                    .getCollisionShape(level, feet).isEmpty();
            boolean floorSolid = !level.getBlockState(feet.below())
                    .getCollisionShape(level, feet.below()).isEmpty();
            if (feetFree && floorSolid) {
                return new Vec3(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5);
            }
        }
        return new Vec3(base.getX() + 0.5, base.getY() + 1.0, base.getZ() + 0.5);
    }

    /** 玩家重生点的**安全落点**坐标（床/锚点上方可站立处；没床就是世界出生点）。 */
    public Vec3 safeRespawnPos(ServerPlayer player) {
        if (server == null || player == null) {
            return null;
        }
        RespawnSpot spot = resolveRespawnSpot(player);
        if (spot == null || spot.pos() == null) {
            return null;
        }
        ServerLevel level = spot.dim() == null ? null : server.getLevel(spot.dim());
        return level == null ? null : findSafeStand(level, spot.pos());
    }

    /** 把玩家放到他自己的重生点（床/重生锚还在就用自己的床，否则世界出生点），并返回落点。 */
    public Vec3 placeAtOwnRespawn(ServerPlayer player) {
        if (server == null || player == null) {
            return null;
        }
        RespawnSpot spot = resolveRespawnSpot(player);
        if (spot == null || spot.pos() == null) {
            return null;
        }
        ServerLevel level = spot.dim() == null ? null : server.getLevel(spot.dim());
        if (level == null) {
            return null;
        }
        Vec3 pos = findSafeStand(level, spot.pos());
        if (pos == null) {
            return null;
        }
        RelaySupport.teleport(player, level, pos);
        RelayMod.LOGGER.info("[RelaySurvival] 把 {} 放到他自己的重生点 {} {}（床={}）",
                player.getName().getString(), spot.dim().identifier(), pos, spot.bed());
        return pos;
    }

    /**
     * 解析玩家的重生点。优先级：
     * <ol>
     *   <li>他自己的床/重生锚（<b>还在</b>才算）；</li>
     *   <li>他所属队伍的<b>队伍重生点</b>（感染队 / 通关队各记一个，开局时记录，见
     *       {@link RelayRuntime#recordRespawnPoint}）；</li>
     *   <li>世界出生点（兜底）。</li>
     * </ol>
     */
    public RespawnSpot resolveRespawnSpot(ServerPlayer dead) {
        if (dead == null) {
            return null;
        }
        var config = dead.getRespawnConfig();
        if (config != null && config.respawnData() != null) {
            var data = config.respawnData();
            if (isRespawnBlockAlive(data.dimension(), data.pos())) {
                return new RespawnSpot(data.dimension(), data.pos(), true);
            }
        }
        // 队伍重生点（感染者用感染队那个，通关者用通关队那个）
        RelayRuntime team = runtimeOf(dead);
        if (team != null && team.respawnPos() != null) {
            return new RespawnSpot(team.respawnDim(),
                    net.minecraft.core.BlockPos.containing(team.respawnPos()), false);
        }
        if (dead.level() instanceof ServerLevel level) {
            var data = level.getRespawnData();
            return new RespawnSpot(data.dimension(), data.pos(), false);
        }
        return null;
    }

    /** 那个位置还是不是有效的重生方块（床 / 重生锚）。 */
    private boolean isRespawnBlockAlive(ResourceKey<Level> dim, net.minecraft.core.BlockPos pos) {
        if (dim == null || pos == null || server == null) {
            return false;
        }
        try {
            ServerLevel level = server.getLevel(dim);
            if (level == null) {
                return false;
            }
            var state = level.getBlockState(pos);
            return state.getBlock() instanceof net.minecraft.world.level.block.BedBlock
                    || state.getBlock() instanceof net.minecraft.world.level.block.RespawnAnchorBlock;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 原版的"没有有效重生点"落点：<b>主世界</b>的世界出生点
     * （{@code ServerPlayer#findRespawnPositionAndUseSpawnBlock} 在没有床时就是回这里）。
     */
    public RespawnSpot worldSpawnSpot() {
        if (server == null) {
            return null;
        }
        ServerLevel overworld = server.getLevel(Level.OVERWORLD);
        if (overworld == null) {
            return null;
        }
        var data = overworld.getRespawnData();
        return new RespawnSpot(data.dimension(), data.pos(), false);
    }

    /** 某个重生点到通关队接力者的距离（总距离，见 {@link TrackingSystem#totalDistanceTo}）。 */
    public double respawnDistanceForSpot(RespawnSpot spot, RelayRuntime clear) {
        ServerPlayer target = clear != null ? clear.currentRunner() : null;
        if (spot == null || target == null || spot.pos() == null) {
            return -1;
        }
        Vec3 anchor = new Vec3(spot.pos().getX() + 0.5, spot.pos().getY(), spot.pos().getZ() + 0.5);
        double distance = TrackingSystem.totalDistanceTo(anchor, spot.dim());
        if (distance >= 0) {
            return distance;
        }
        if (spot.dim() != null && spot.dim().equals(target.level().dimension())) {
            double dx = anchor.x - target.getX();
            double dz = anchor.z - target.getZ();
            return Math.sqrt(dx * dx + dz * dz);
        }
        return -1;
    }

    /**
     * 感染者的"重生点"到通关队接力者的距离（<b>跨维度用总距离</b>）。
     *
     * @return 距离（格）；{@code -1} = 无法估计
     */
    public double respawnDistanceToClear(ServerPlayer dead, RelayRuntime clear) {
        return respawnDistanceForSpot(resolveRespawnSpot(dead), clear);
    }

    /** 距离惩罚 x：距离 0 格 → 最大值；距离 ≥ 范围 → 0；中间线性插值。 */
    public int respawnBonus(double distance) {
        RelayConfig cfg = RelayConfig.get();
        int range = Math.max(1, cfg.infectionRespawnRangeBlocks);
        int max = Math.max(0, cfg.infectionRespawnMaxBonusSeconds);
        if (distance < 0 || distance >= range) {
            return 0;
        }
        double ratio = 1.0 - (distance / range);
        return (int) Math.round(max * ratio);
    }

    public List<RelayRuntime> runtimes() {
        return List.copyOf(runtimes);
    }

    /** 当前各队接力者的 UUID（开局/结束时用来"保留他们的物品栏"）。 */
    private java.util.Set<UUID> currentRunnerIds() {
        java.util.Set<UUID> ids = new java.util.LinkedHashSet<>();
        for (RelayRuntime rt : runtimes) {
            ServerPlayer runner = rt.currentRunner();
            if (runner != null) {
                ids.add(runner.getUUID());
            }
        }
        return ids;
    }

    /** 开新局前：把上一局的"旁观物品栏镜像"清干净（各队接力者本人的物品栏保留）。 */
    private void cleanupMirrorsBeforeStart() {
        SpectatorMirror.restoreAll(server, currentRunnerIds());
        SpectatorMirror.reset();
    }

    /** 主运行时（经典模式唯一那支；挑战赛用于指令默认作用对象）。 */
    public RelayRuntime primary() {
        return runtimes.isEmpty() ? null : runtimes.get(0);
    }

    /** 这名玩家属于哪支队伍（不在任何队伍返回 null）。 */
    public RelayRuntime runtimeOf(ServerPlayer player) {
        if (player == null) {
            return null;
        }
        for (RelayRuntime rt : runtimes) {
            if (rt.isInQueue(player)) {
                return rt;
            }
        }
        return null;
    }

    public boolean isRunning() {
        for (RelayRuntime rt : runtimes) {
            if (!rt.debugSandbox && rt.isRunning()) {
                return true;
            }
        }
        return startCountdownTicks > 0;
    }

    /** 正在跑"真正的对局"吗（调试沙盒不算）。 */
    public boolean hasRealGame() {
        return isRunning();
    }

    /** 当前的"任务调试"沙盒（没有则返回 null）。 */
    public RelayRuntime debugSandbox() {
        for (RelayRuntime rt : runtimes) {
            if (rt.debugSandbox) {
                return rt;
            }
        }
        return null;
    }

    /**
     * {@code /relay task <编号>}：<b>开局前也能用</b>。
     *
     * <ul>
     *   <li>正在跑正常对局 → 沿用原逻辑，把任务派发给"会发任务"的那支队伍（感染模式 = 通关队）；</li>
     *   <li>没在跑（或只有调试沙盒）→ 建/复用一个"任务调试"沙盒，把任务派给<b>执行指令的这名玩家</b>，
     *       让他一个人逐条试判定（不传送、不改模式、不计时、无突发任务）。</li>
     * </ul>
     */
    public boolean debugOrForceTask(ServerPlayer player, int id) {
        return debugOrForceTask(player, id, -1);
    }

    /**
     * 派发/调试一条任务。
     *
     * @param seconds &gt; 0 时用它作为限时（秒）——结算类任务会从"立即判定"改为"时间到后判定"
     */
    public boolean debugOrForceTask(ServerPlayer player, int id, int seconds) {
        TaskDefinition def = RelayTasks.byId(id);
        if (def == null || server == null) {
            return false;
        }
        if (hasRealGame()) {
            return forceTask(id, seconds);
        }
        if (player == null) {
            return false;   // 开局前的调试必须由玩家执行（要指定"谁来试这条任务"）
        }
        RelayRuntime dbg = debugSandbox();
        if (dbg == null) {
            dbg = new RelayRuntime(this, 0, "任务调试", Level.OVERWORLD, Level.NETHER, Level.END);
            dbg.debugSandbox = true;
            dbg.attachServer(server);
            runtimes.add(dbg);
        }
        dbg.startDebugTask(player, def, seconds);
        for (String line : dbg.evaluateReport()) {
            player.sendSystemMessage(Component.literal(line).withStyle(ChatFormatting.GRAY));
        }
        player.sendSystemMessage(Component.literal(
                        "调试沙盒：随时用 /relay task <编号> 换下一条，/relay debug eval 看判定，/relay stop 结束调试")
                .withStyle(ChatFormatting.DARK_GRAY));
        return true;
    }

    /** 兼容旧接口：经典模式的阶段（挑战赛返回任意一支运行中的队伍阶段）。 */
    public RelayRuntime.Phase phase() {
        RelayRuntime rt = primary();
        return rt != null ? rt.phase() : RelayRuntime.Phase.IDLE;
    }

    public ServerPlayer currentRunner() {
        RelayRuntime rt = primary();
        if (rt != null && rt.currentRunner() != null) {
            return rt.currentRunner();
        }
        for (RelayRuntime other : runtimes) {
            if (other.currentRunner() != null) {
                return other.currentRunner();
            }
        }
        return null;
    }

    public UUID currentRunnerId() {
        RelayRuntime rt = primary();
        return rt != null ? rt.currentRunnerId() : null;
    }

    public boolean isRunner(ServerPlayer player) {
        RelayRuntime rt = runtimeOf(player);
        return rt != null && rt.isRunner(player);
    }

    public int remainingSeconds() {
        RelayRuntime rt = primary();
        return rt != null ? rt.remainingSeconds() : 0;
    }

    public int round() {
        RelayRuntime rt = primary();
        return rt != null ? rt.round() : 0;
    }

    public int turnNumber() {
        RelayRuntime rt = primary();
        return rt != null ? rt.turnNumber() : 0;
    }

    public boolean isInQueue(ServerPlayer player) {
        return runtimeOf(player) != null;
    }

    public int[] queueAheadFor(ServerPlayer player) {
        RelayRuntime rt = runtimeOf(player);
        return rt != null ? rt.queueAheadFor(player) : new int[]{-1, -1};
    }

    public boolean isStartCountdown() {
        return startCountdownTicks > 0;
    }

    public boolean isWaiting() {
        for (RelayRuntime rt : runtimes) {
            if (rt.isWaiting()) {
                return true;
            }
        }
        return false;
    }

    /** 该玩家是否是"该接棒的人"（HUD 倒计时只发给他和当前接力者）。 */
    public boolean isHandoverCueTarget(ServerPlayer player) {
        for (RelayRuntime rt : runtimes) {
            if (rt.isHandoverCueTarget(player)) {
                return true;
            }
        }
        return false;
    }

    public Map<UUID, PlayerStats> stats() {
        Map<UUID, PlayerStats> all = new LinkedHashMap<>();
        for (RelayRuntime rt : runtimes) {
            all.putAll(rt.stats());
        }
        return all;
    }

    /** 当前仍在各队队列 {@code order} 中的玩家名列表（不含已被 {@code /relay remove} 移出的人）。 */
    public List<String> queuedPlayerNames() {
        List<String> names = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (RelayRuntime rt : runtimes) {
            Map<UUID, PlayerStats> rtStats = rt.stats();
            for (UUID id : rt.order()) {
                String name = null;
                PlayerStats st = rtStats.get(id);
                if (st != null && st.name != null && !st.name.isBlank()) {
                    name = st.name;
                } else if (server != null) {
                    ServerPlayer online = server.getPlayerList().getPlayer(id);
                    if (online != null) {
                        name = online.getName().getString();
                    }
                }
                if (name != null && seen.add(name.toLowerCase(java.util.Locale.ROOT))) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    // ================================================================= 生命周期

    public void attachServer(MinecraftServer server) {
        this.server = server;
        for (RelayRuntime rt : runtimes) {
            rt.attachServer(server);
        }
    }

    public void onServerStopped() {
        SpectatorMirror.reset();    // 关服：只清状态（玩家数据在掉线时已还原）
        for (RelayRuntime rt : runtimes) {
            rt.onServerStopped();
        }
        runtimes.clear();
        startCountdownTicks = 0;
        winningTeam = -1;
        this.server = null;
    }

    /** 经典模式：所有在线玩家一队，随机抽签决定首位。 */
    public void beginGame(List<ServerPlayer> players, int baseSecondsOverride) {
        if (server == null || players == null || players.isEmpty()) {
            return;
        }
        players = participantsOf(players);
        if (players.isEmpty()) {
            broadcast(Component.literal("没有可参与接力的玩家（灰队成员只当旁观者）")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        cleanupMirrorsBeforeStart();
        runtimes.clear();
        mode = Mode.CLASSIC;
        winningTeam = -1;
        setImmediateRespawn(true);      // 普通模式：立即重生
        RelayRuntime rt = new RelayRuntime(this, 0, "接力队",
                Level.OVERWORLD, Level.NETHER, Level.END);
        rt.attachServer(server);
        runtimes.add(rt);
        applyStartConditions(players);
        // v1.46.0：/relay kit（此前只作用于感染模式通关队）现在也发给普通模式的接力者
        KitManager.applyToClearTeam(players);
        rt.prepareTeam(players, baseSecondsOverride);
        broadcast(Component.literal("=== 接力生存开始 ===").withStyle(ChatFormatting.GOLD)
                .append(Component.literal(" 目标：击败末影龙！").withStyle(ChatFormatting.YELLOW)));
        beginGlobalCountdown(baseSecondsHint());
    }

    /**
     * 挑战赛模式：把玩家平均分给 {@code teamCount} 支队伍，各自一套维度，同时开始。
     *
     * @param teamCount 2–4（超出会被夹到该范围）
     */
    public void beginChallenge(List<ServerPlayer> players, int teamCount, int baseSecondsOverride) {
        if (server == null || players == null || players.isEmpty()) {
            return;
        }
        players = participantsOf(players);
        if (players.isEmpty()) {
            broadcast(Component.literal("没有可参与接力的玩家（灰队成员只当旁观者）")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        int teams = Math.max(2, Math.min(4, teamCount));
        cleanupMirrorsBeforeStart();
        runtimes.clear();
        mode = Mode.CHALLENGE;
        winningTeam = -1;
        setImmediateRespawn(true);      // 竞速模式：立即重生

        // 轮流分配（蛇形），保证人数尽量平均；<b>先尊重原版计分板队伍</b>（兼容 /team join）
        List<List<ServerPlayer>> buckets = new ArrayList<>();
        for (int i = 0; i < teams; i++) {
            buckets.add(new ArrayList<>());
        }
        List<ServerPlayer> unassigned = new ArrayList<>();
        for (ServerPlayer p : players) {
            int byScoreboard = teamIndexOfScoreboardTeam(scoreboardTeamOf(p));
            if (byScoreboard >= 0 && byScoreboard < teams) {
                buckets.get(byScoreboard).add(p);
            } else {
                unassigned.add(p);
            }
        }
        for (ServerPlayer p : unassigned) {
            int smallest = 0;
            for (int i = 1; i < teams; i++) {
                if (buckets.get(i).size() < buckets.get(smallest).size()) {
                    smallest = i;
                }
            }
            buckets.get(smallest).add(p);
        }

        String[] colors = {"红队", "蓝队", "绿队", "黄队"};
        applyStartConditions(players);
        for (int i = 0; i < teams; i++) {
            ResourceKey<Level> ow = i == 0 ? Level.OVERWORLD
                    : ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("relay_survival", "team" + (i + 1) + "_overworld"));
            ResourceKey<Level> nether = i == 0 ? Level.NETHER
                    : ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("relay_survival", "team" + (i + 1) + "_the_nether"));
            ResourceKey<Level> end = i == 0 ? Level.END
                    : ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("relay_survival", "team" + (i + 1) + "_the_end"));
            RelayRuntime rt = new RelayRuntime(this, i, colors[i], ow, nether, end);
            rt.attachServer(server);
            // v1.46.0：挑战赛的每个接力队也发放 /relay kit 保存的初始装备（必须在 prepareTeam 之前）
            KitManager.applyToClearTeam(buckets.get(i));
            rt.prepareTeam(buckets.get(i), baseSecondsOverride);
            runtimes.add(rt);
        }

        broadcast(Component.literal("=== 接力挑战赛开始（" + teams + " 队竞速）===").withStyle(ChatFormatting.GOLD));
        for (RelayRuntime rt : runtimes) {
            StringBuilder members = new StringBuilder();
            for (UUID id : rt.order()) {
                PlayerStats st = rt.stats().get(id);
                members.append(st != null ? st.name : "?").append(' ');
            }
            // 队伍详情只发本队 + 无队伍旁观者
            broadcastToTeam(rt, Component.literal("【" + rt.teamName() + "】").withStyle(rt.teamColor())
                    .append(Component.literal(members.toString().trim()).withStyle(ChatFormatting.WHITE))
                    .append(Component.literal(" ｜ 维度 " + rt.overworldDim().identifier()
                            + " / " + rt.netherDim().identifier() + " / " + rt.endDim().identifier())
                            .withStyle(ChatFormatting.DARK_GRAY)));
        }
        broadcast(Component.literal("先把本队末影龙打死的队伍获胜；另一队仍可继续打到通关。")
                .withStyle(ChatFormatting.YELLOW));
        beginGlobalCountdown(baseSecondsHint());
    }

    // ================================================================= Bingo 竞速模式（v1.42.0）

    /** Bingo 模式：获胜队伍的 Bingo 队伍 id（null = 还没决出）。 */
    private String bingoWinnerId;
    /** Bingo 模式：是否已经收尾（防止重复结算）。 */
    private boolean bingoFinished;
    /** Bingo 开局请求已发出后，还要等多少 tick 才判定"没开起来"（v1.42.3）。 */
    private int bingoStartWatchTicks;
    /** 已经因为"Bingo 没进入 PLAYING"警告过几次（最多 2 次，别刷屏）。 */
    private int bingoStartWarnings;
    /** 本局是否**真的**进过 PLAYING（v1.42.4：没有它就会被上一局的残留状态误判）。 */
    private boolean bingoSawPlaying;
    /** 已等待 Bingo 进入 PLAYING 的秒数（看门狗用）。 */
    private int bingoWatchdogSeconds;
    /** 还要给假人补多少 tick 的"移动包"（v1.42.6，0 = 不再补）。 */
    private int bingoMotionTicks;

    /**
     * 开始 Bingo 对局（v1.42.3）：走**官方指令** {@code /bingo start ignore_warnings}。
     *
     * <p>以前直接调 {@code IBingoGame#changeState(GameAction.START)}，只切了状态机，
     * Bingo 自己的"建卡 / 分配出生点 / 通知客户端"那套流程没跑，结果就是玩家进了队伍、
     * **收物品却不涨进度**。改走指令后由 Bingo 自己完成整套开局。
     */
    private void startBingoGame() {
        String summary = com.jhjack.relay.bingo.BingoAdapter.startGameCommand(server);
        boolean playing = com.jhjack.relay.bingo.BingoAdapter.isPlaying();
        broadcast(Component.literal("已请求开始 Bingo 对局（" + summary + "）"
                        + (playing ? "" : "；进入 PLAYING 前收集物品不会计进度"))
                .withStyle(playing ? ChatFormatting.AQUA : ChatFormatting.YELLOW));
        bingoStartWatchTicks = playing ? 0 : 100;      // 5 秒后开始复查
        bingoStartWarnings = 0;
        bingoWatchdogSeconds = 0;
    }

    /**
     * Bingo 开局看门狗（每 20 tick，v1.42.4）：
     * <ul>
     *   <li>5 秒还没 PLAYING → 重发一次 {@code /bingo start}；</li>
     *   <li>累计 {@code bingoAbortIfNotStartedSeconds}（默认 60 秒，0 = 不取消）仍未 PLAYING →
     *       <b>取消 relay 启动</b>并说明原因（假人/客户端未加载会让 Bingo 卡在 loading）。</li>
     * </ul>
     */
    private void tickBingoStartWatch() {
        if (!isBingo()) {
            return;
        }
        if (com.jhjack.relay.bingo.BingoAdapter.isPlaying()) {
            if (!bingoSawPlaying) {
                bingoSawPlaying = true;
                broadcast(Component.literal("Bingo 对局已进入 PLAYING，Bingo 卡开始计进度")
                        .withStyle(ChatFormatting.GREEN));
                RelayMod.LOGGER.info("[RelaySurvival] Bingo 已进入 PLAYING（开始计进度）");
            }
            bingoStartWatchTicks = 0;
            bingoWatchdogSeconds = 0;
            return;
        }
        if (bingoStartWatchTicks <= 0) {
            return;
        }
        bingoStartWatchTicks -= 20;
        bingoWatchdogSeconds++;
        if (bingoStartWatchTicks > 0) {
            return;
        }
        String status = com.jhjack.relay.bingo.BingoAdapter.statusName();

        // v1.43.2 **硬保证**：relay 开始后 Bingo 必须直接开始，绝不停在 loading。
        // Bingo 的 LOADING→PLAYING 依赖"每名队员都发过移动包"（40 秒窗口），假人/半加载的客户端都会让它卡死。
        // 超过 bingoForceStartSeconds 仍未 PLAYING → 直接强制置 PLAYING（卡已在 PREGAME 生成，计分照常）。
        int forceAfter = RelayConfig.get().bingoForceStartSeconds;
        if (forceAfter > 0 && bingoWatchdogSeconds >= forceAfter) {
            boolean forced = com.jhjack.relay.bingo.BingoAdapter.setGameState("PLAYING");
            if (forced) {
                bingoSawPlaying = true;
                bingoStartWatchTicks = 0;
                bingoStartWarnings = 0;
                com.jhjack.relay.bingo.BingoAdapter.refreshCardDisplay();
                broadcast(Component.literal("Bingo 在 " + bingoWatchdogSeconds + " 秒内没有进入 PLAYING（" + status
                                + "），已**强制开始**：卡片与计分照常，不会再卡 loading")
                        .withStyle(ChatFormatting.YELLOW));
                RelayMod.LOGGER.warn("[RelaySurvival] Bingo 卡在 {}，已强制置 PLAYING（第 {} 秒）",
                        status, bingoWatchdogSeconds);
                bingoWatchdogSeconds = 0;
                return;
            }
            RelayMod.LOGGER.error("[RelaySurvival] 强制 PLAYING 失败（Bingo 状态 {}）", status);
        }

        int abortAfter = RelayConfig.get().bingoAbortIfNotStartedSeconds;
        if (bingoStartWarnings == 0) {
            bingoStartWarnings = 1;
            broadcast(Component.literal("⚠ Bingo 还没有进入 PLAYING（当前 " + status
                            + "）：Bingo 卡不会计进度，正在再执行一次 /bingo start…")
                    .withStyle(ChatFormatting.RED));
            com.jhjack.relay.bingo.BingoAdapter.executeCommand(server, "bingo start");
            bingoStartWatchTicks = 100;
            return;
        }
        if (abortAfter <= 0 || bingoWatchdogSeconds < abortAfter) {
            // 继续等（只提示一次，避免刷屏）
            if (bingoWatchdogSeconds == 15) {
                broadcast(Component.literal("⚠ Bingo 仍在 " + status + "（已等 " + bingoWatchdogSeconds
                                + " 秒）：常见原因是**服务器里有 Carpet 假人**或客户端没加载完 —— "
                                + "假人不发移动包，Bingo 会一直停在 loading")
                        .withStyle(ChatFormatting.YELLOW));
            }
            bingoStartWatchTicks = 20;
            return;
        }
        // 超时：取消 relay 启动（按用户预期，别留一个"永远不开局"的对局）
        broadcast(Component.literal("❌ Bingo 在 " + abortAfter + " 秒内没有进入 PLAYING（当前 " + status
                        + "），已取消 relay 启动。请先 /bingo end（必要时 /bingo reset），"
                        + "确认没有假人卡在 loading，再重新 /relay start")
                .withStyle(ChatFormatting.RED));
        RelayMod.LOGGER.warn("[RelaySurvival] Bingo 在 {} 秒内没有进入 PLAYING（{}），取消 relay 启动",
                abortAfter, status);
        bingoStartWatchTicks = 0;
        stopGame("Bingo 未能在 " + abortAfter + " 秒内开局");
    }

    /**
     * 给假人补"移动包"（v1.42.6，每 20 tick 一次）。
     *
     * <p>Bingo 的 LOADING→PLAYING 判定要求**每名在队玩家**都在「进入 LOADING + 40ms」之后发过移动包，
     * 且必须 40 秒内全部满足；假人没有客户端永远不发 → 全服卡 loading。
     * 这里直接调用 Bingo 自己的 {@code ServerPlayNetworkHandlerMixinHandler#onPlayerMove}，
     * 等价于"假人发了一次移动包"，让假人能正常进入对局参与测试。
     */
    private void tickBingoFakeMotion() {
        if (bingoMotionTicks <= 0 || !isBingo()) {
            return;
        }
        if (!RelayConfig.get().bingoFakeMotionPump) {
            bingoMotionTicks = 0;
            return;
        }
        int fed = BingoFakeMotion.feed(server);
        if (fed > 0 && bingoMotionTicks % 100 == 0) {
            RelayMod.LOGGER.info("[RelaySurvival] 已为 {} 个假人补移动包（Bingo 状态 {}，剩余 {} 秒）",
                    fed, com.jhjack.relay.bingo.BingoAdapter.statusName(), bingoMotionTicks / 20);
        }
        bingoMotionTicks -= 20;
        if (bingoMotionTicks <= 0) {
            bingoMotionTicks = 0;
            RelayMod.LOGGER.info("[RelaySurvival] 假人补移动包结束（Bingo 状态 {}）",
                    com.jhjack.relay.bingo.BingoAdapter.statusName());
        }
    }

    /** {@code /relay debug bingo}：把 Bingo 侧的完整状态打出来（排查"不进进度"用）。 */
    public List<String> debugBingo() {
        List<String> out = new ArrayList<>();
        out.add("Bingo 状态=" + com.jhjack.relay.bingo.BingoAdapter.statusName()
                + " ｜ 状态机=" + com.jhjack.relay.bingo.BingoAdapter.stateName()
                + " ｜ relay 模式=" + mode);
        List<com.jhjack.relay.bingo.BingoTeamView> teams = com.jhjack.relay.bingo.BingoAdapter.teams();
        out.add("Bingo 队伍 " + teams.size() + " 支：");
        for (com.jhjack.relay.bingo.BingoTeamView team : teams) {
            StringBuilder members = new StringBuilder();
            for (UUID id : team.players()) {
                ServerPlayer p = server == null ? null : server.getPlayerList().getPlayer(id);
                if (members.length() > 0) {
                    members.append('、');
                }
                members.append(p != null ? p.getName().getString() : id.toString().substring(0, 8));
            }
            out.add("  " + team.label() + "（" + team.id() + "）：" + team.cards() + "卡 / " + team.lines()
                    + "线 / " + team.items() + "物 ｜ 成员 " + (members.length() == 0 ? "（空）" : members));
        }
        for (RelayRuntime rt : runtimes) {
            out.add("  relay 队 " + rt.teamName() + " → Bingo " + (rt.bingoTeamId() == null ? "（未关联）" : rt.bingoTeamId())
                    + " ｜ 队内 " + rt.order().size() + " 人 ｜ 当前接力者 "
                    + (rt.currentRunner() != null ? rt.currentRunner().getName().getString() : "无"));
        }
        out.add("  开局看门狗：" + (bingoStartWatchTicks > 0
                ? bingoStartWatchTicks / 20 + " 秒后复查（已等 " + bingoWatchdogSeconds + " 秒）"
                : "未启用") + " ｜ 本局进过 PLAYING=" + bingoSawPlaying);
        int fakeOnline = 0;
        if (server != null) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (FakePlayers.isFake(p)) {
                    fakeOnline++;
                }
            }
        }
        out.add("  Bingo 卡组：" + com.jhjack.relay.bingo.BingoAdapter.cardSignature()
);
        out.add("  假人补移动包：" + (bingoMotionTicks > 0
                ? "运行中（剩余 " + bingoMotionTicks / 20 + " 秒）" : "未启用")
                + " ｜ 反射可用=" + BingoFakeMotion.available() + " ｜ 在线假人 " + fakeOnline + " 个");
        out.add("  轮换补给：" + bingoSupplyState());
        if (server != null) {
            List<String> watchers = new ArrayList<>();
            for (ServerPlayer p : onlineSpectatorTeamPlayers()) {
                boolean inBingo = false;
                String bingoTeamId = null;
                for (com.jhjack.relay.bingo.BingoTeamView team : teams) {
                    if (team.players().contains(p.getUUID())) {
                        inBingo = true;
                        bingoTeamId = team.id();
                        break;
                    }
                }
                watchers.add(p.getName().getString() + "[队伍=" + scoreboardTeamOf(p)
                        + ", 模式=" + p.gameMode()
                        + (inBingo ? ", ⚠仍在Bingo队=" + bingoTeamId : ", 不在Bingo队") + "]");
            }
            out.add("  灰队旁观者 " + watchers.size() + " 人："
                    + (watchers.isEmpty() ? "（无）" : String.join("  ", watchers)));
        }
        return out;
    }

    /**
     * 开始 Bingo 竞速：<b>队伍 / 颜色 / 胜负全部交给 Bingo</b>，relay 只负责"每队轮换接力"。
     *
     * <p>和挑战赛的区别：
     * <ul>
     *   <li>所有队伍在**同一个世界**（Bingo 是共享世界的找物品对局），不再一队一个维度；</li>
     *   <li>队伍来自 Bingo（{@code IBingoTeams}），颜色沿用 Bingo 预设，relay **不建自己的计分板队伍**；</li>
     *   <li>结束条件由"末影龙死亡"改成"**某队率先完成 Bingo 卡**"（或 Bingo 自己判定结束）。</li>
     * </ul>
     */
    public void beginBingo(List<ServerPlayer> players, int baseSecondsOverride) {
        beginBingo(players, baseSecondsOverride, 0);
    }

    /**
     * @param forceTeams &gt; 0 时强制自动分成这么多队（{@code /relay bingo [队伍数]}）；0 = 自动推断
     */
    public void beginBingo(List<ServerPlayer> players, int baseSecondsOverride, int forceTeams) {
        if (server == null || players == null || players.isEmpty()) {
            return;
        }
        if (!com.jhjack.relay.bingo.BingoAdapter.available()) {
            broadcast(Component.literal("没有检测到 Yet Another Minecraft BINGO（yet-another-minecraft-bingo），无法开始 Bingo 模式")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        players = participantsOf(players);
        if (players.isEmpty()) {
            broadcast(Component.literal("没有可参与接力的玩家（灰队成员只当旁观者）")
                    .withStyle(ChatFormatting.RED));
            return;
        }

        // 0a) 假人**照常参与**（v1.42.6）：Bingo 的 loading 判定要求"每名队员都发过移动包"，
        //     假人不会发 —— relay 会用 BingoFakeMotion 定期调用 Bingo 自己的 onPlayerMove 补上，
        //     这里不做任何排除（测试双队接力必须能让假人进队）。

        // 0c) 先把 Bingo 归位到 PREGAME（v1.42.4，**必须在做任何分队/旁观同步之前**）：
        //    POSTGAME/STARTING 时 teams() 可能是空的；而且 Bingo 的 TeamController 进入 PREGAME 时
        //    会执行 teamService.clearTeams() 并 state.playersSpectatingIds.clear()，
        //    若先同步队伍/旁观状态再归位，刚写进去的内容会被清掉。
        com.jhjack.relay.bingo.BingoAdapter.normalizeToPregame(server);

        // 0d) 灰队（relay_gray / SPECTATOR_TEAM）彻底旁观化（**归位之后**）：
        //     beginBingo 不能只看传入的 players —— startWithConfiguredMode 已把灰队过滤掉，
        //     这里从在线玩家中重新找出所有 relay_gray 成员，逐个移出 Bingo 队伍
        //     （内部走 TeamService.joinSpectators，UUID 进入 playersSpectatingIds，shuffleTeams 会自动跳过），
        //     并保持原版计分板 relay_gray 与旁观模式。
        List<ServerPlayer> spectators = onlineSpectatorTeamPlayers();
        enforceBingoSpectators(spectators);

        // 0e) 兜底剔除：若直接调用 beginBingo 且传入了灰队成员，这里再剔一次（灰队只当旁观者）。
        List<ServerPlayer> participantList = new ArrayList<>(players.size());
        for (ServerPlayer p : players) {
            if (p != null && !spectators.contains(p) && !isSpectatorTeamName(scoreboardTeamOf(p))) {
                participantList.add(p);
            }
        }
        players = participantList;
        if (players.isEmpty()) {
            broadcast(Component.literal("没有可参与接力的玩家（灰队成员只当旁观者）")
                    .withStyle(ChatFormatting.RED));
            return;
        }

        // 1) 决定 Bingo 队伍。优先级：
        //    (a) 复用玩家原有的 relay/原版分队（≥2 支有人的队伍，或 1 支队伍 + 未分队玩家可补成第 2 队）；
        //    (b) 复用 Bingo 当前已分好的 ≥2 支含参与者的队伍；
        //    (c) 才回退到 /bingo shuffleteams 随机分队（此时灰队已进 playersSpectatingIds，不会被拉入）。
        List<com.jhjack.relay.bingo.BingoTeamView> bingoTeams = com.jhjack.relay.bingo.BingoAdapter.teams();
        Map<String, List<ServerPlayer>> vanillaGroups = buildVanillaGroups(players);
        List<ServerPlayer> unassignedPlayers = collectUnassignedPlayers(players, vanillaGroups);
        List<BingoTeamPlan<ServerPlayer>> reusePlan = planVanillaTeamReuse(vanillaGroups, unassignedPlayers);
        boolean relayWroteTeams = false;
        if (reusePlan != null && !reusePlan.isEmpty()) {
            int wanted = 0;
            for (BingoTeamPlan<ServerPlayer> plan : reusePlan) {
                wanted += plan.players().size();
            }
            int assigned = applyBingoTeamPlan(reusePlan);
            relayWroteTeams = assigned > 0;
            if (relayWroteTeams) {
                StringBuilder detail = new StringBuilder();
                for (BingoTeamPlan<ServerPlayer> plan : reusePlan) {
                    if (detail.length() > 0) {
                        detail.append("，");
                    }
                    detail.append(plan.bingoTeamId()).append('(').append(plan.players().size()).append("人)");
                }
                broadcast(Component.literal("复用玩家原有分队 → Bingo 队伍：" + detail
                                + "（已按原班人马写入，不再随机打乱）").withStyle(ChatFormatting.GREEN));
                RelayMod.LOGGER.info("[RelaySurvival] Bingo 复用原有分队：{}（写入 {}/{} 人）",
                        detail, assigned, wanted);
            } else {
                RelayMod.LOGGER.warn("[RelaySurvival] Bingo 复用原有分队失败（setPlayerTeam 全部失败），回退自动分队");
            }
        }
        if (!relayWroteTeams) {
            if (countTeamsWithPlayers(players, bingoTeams) >= 2) {
                broadcast(Component.literal("沿用 Bingo 当前已有的队伍分组（" + bingoTeams.size() + " 支）")
                        .withStyle(ChatFormatting.YELLOW));
                RelayMod.LOGGER.info("[RelaySurvival] Bingo 沿用当前队伍：{} 支、其中 {} 支有人",
                        bingoTeams.size(), countTeamsWithPlayers(players, bingoTeams));
            } else {
                int teams = desiredBingoTeamCount(players, forceTeams);
                broadcast(Component.literal("检测到玩家还没分到 Bingo 队伍：正在用 /bingo shuffleteams " + teams
                                + " 自动分队…").withStyle(ChatFormatting.YELLOW));
                if (com.jhjack.relay.bingo.BingoAdapter.shuffleTeams(server, teams)) {
                    bingoTeams = com.jhjack.relay.bingo.BingoAdapter.teams();
                }
                RelayMod.LOGGER.info("[RelaySurvival] Bingo 自动分队：请求 {} 队 → 现在读到 {} 支队伍、其中 {} 支有人",
                        teams, bingoTeams.size(), countTeamsWithPlayers(players, bingoTeams));
            }
        }

        // 1a) 分队动作（复用 / 沿用 / shuffleTeams）之后统一重读一次，确保后续分桶基于真实成员表。
        bingoTeams = com.jhjack.relay.bingo.BingoAdapter.teams();

        // 1b2) 假人补移动包（v1.42.6）：Bingo 进入 LOADING 后要求"每名队员都发过移动包"，
        //      假人不会发 → 从开局起持续补一段时间（覆盖 PRELOADING + LOADING 的 40 秒窗口）。
        int motionSeconds = RelayConfig.get().bingoFakeMotionSeconds;
        bingoMotionTicks = RelayConfig.get().bingoFakeMotionPump
                ? (motionSeconds <= 0 ? Integer.MAX_VALUE : motionSeconds * 20)
                : 0;

        // 1c) **现在**才真正开一局 Bingo（v1.42.4）：队伍已在 PREGAME 分好，
        //     开局后再读一次权威成员表 —— Bingo 开局时可能重新按预设调整队伍，
        //     先建 relay 队会导致"relay 队 ↔ Bingo 队伍"映射错位（进度不计入）。
        if (RelayConfig.get().bingoAutoStart && !com.jhjack.relay.bingo.BingoAdapter.isPlaying()) {
            // relay 已完成分队时，先关掉 Bingo 的团队自动洗牌，避免 GameService.start 再次 shuffleTeams 打乱队伍。
            boolean prevAutoShuffle = relayWroteTeams
                    && com.jhjack.relay.bingo.BingoAdapter.getTeamAutoShuffle();
            if (relayWroteTeams) {
                com.jhjack.relay.bingo.BingoAdapter.setTeamAutoShuffle(false);
            }
            startBingoGame();
            if (relayWroteTeams) {
                com.jhjack.relay.bingo.BingoAdapter.setTeamAutoShuffle(prevAutoShuffle);
            }
            bingoTeams = com.jhjack.relay.bingo.BingoAdapter.teams();
            // 开局后兜底：Bingo 若在 start 时把灰队重新拉进来，这里再剔一次并保持旁观。
            enforceBingoSpectators(spectators);
            RelayMod.LOGGER.info("[RelaySurvival] Bingo 开局后重读队伍：{} 支（其中 {} 支有人）",
                    bingoTeams.size(), countTeamsWithPlayers(players, bingoTeams));
        }

        // 2) 分桶：先按 Bingo 队伍分；分不进去的人**也一定要有队伍**（v1.42.2 修"玩家没进任何队伍"）
        List<com.jhjack.relay.bingo.BingoTeamView> usedTeams = new ArrayList<>();
        List<List<ServerPlayer>> buckets = new ArrayList<>();
        for (com.jhjack.relay.bingo.BingoTeamView team : bingoTeams) {
            List<ServerPlayer> members = new ArrayList<>();
            for (ServerPlayer p : players) {
                if (team.players().contains(p.getUUID())) {
                    members.add(p);
                }
            }
            if (!members.isEmpty()) {
                usedTeams.add(team);
                buckets.add(members);
            }
        }
        List<ServerPlayer> leftovers = new ArrayList<>();
        for (ServerPlayer p : players) {
            boolean inBucket = false;
            for (List<ServerPlayer> bucket : buckets) {
                if (bucket.contains(p)) {
                    inBucket = true;
                    break;
                }
            }
            if (!inBucket) {
                leftovers.add(p);
            }
        }

        // 2a) 完全没有 Bingo 队伍：按原版 /team join 的队伍分组兜底（Bingo 卡进度仍然需要 Bingo 队伍）
        boolean bingoLinked = !buckets.isEmpty();
        if (!bingoLinked) {
            broadcast(Component.literal("Bingo 里还没有任何队伍：本局按【原版队伍分组】开始；"
                            + "要让 Bingo 卡计入成绩，请让玩家 /bingo book 选队或执行 /bingo shuffleteams "
                            + desiredBingoTeamCount(players, forceTeams) + " 后重新 /relay bingo")
                    .withStyle(ChatFormatting.YELLOW));
            RelayMod.LOGGER.warn("[RelaySurvival] Bingo 队伍为空：改用原版队伍分组兜底");
            List<List<ServerPlayer>> fallback = bucketByVanillaTeams(players, desiredBingoTeamCount(players, forceTeams));
            for (List<ServerPlayer> bucket : fallback) {
                if (!bucket.isEmpty()) {
                    usedTeams.add(null);        // 没有对应的 Bingo 队伍
                    buckets.add(bucket);
                }
            }
        } else if (!leftovers.isEmpty()) {
            // 2b) 有人在 Bingo 队伍里、有人不在：把"没队的人"补进人最少的组（他们照样能接力，只是不计 Bingo 进度）
            List<String> names = new ArrayList<>();
            for (ServerPlayer p : leftovers) {
                int smallest = 0;
                for (int i = 1; i < buckets.size(); i++) {
                    if (buckets.get(i).size() < buckets.get(smallest).size()) {
                        smallest = i;
                    }
                }
                buckets.get(smallest).add(p);
                names.add(p.getName().getString());
            }
            broadcast(Component.literal("⚠ 这些玩家不在任何 Bingo 队伍里，已补进人数最少的队：" + String.join("、", names)
                            + "（他们不会给队伍累计 Bingo 进度；用 /bingo book 选队可加入）")
                    .withStyle(ChatFormatting.YELLOW));
            leftovers.clear();
        }

        cleanupMirrorsBeforeStart();
        runtimes.clear();
        mode = Mode.BINGO;
        winningTeam = -1;
        bingoWinnerId = null;
        bingoFinished = false;
        bingoSawPlaying = false;
        // 注意：bingoStartWatchTicks / bingoWatchdogSeconds 由 startBingoGame() 设置，
        // **不能**在这里再清零 —— 那会让"强制开局"看门狗失效（v1.43.2 修）。
        setImmediateRespawn(true);      // 竞速类模式：立即重生
        // v1.46.0：Bingo 不走 applyStartConditions（它自己管背包/装备），但 keep_inventory 必须设，
        // 否则"通关者掉 50%"永远不会生效（原版会把东西全掉光）。
        applyKeepInventoryRule();

        int index = 0;
        for (int i = 0; i < buckets.size(); i++) {
            List<ServerPlayer> members = buckets.get(i);
            if (members.isEmpty()) {
                continue;
            }
            com.jhjack.relay.bingo.BingoTeamView team = usedTeams.get(i);
            String label = team != null ? team.label() : defaultTeamLabel(i);
            // 所有队伍共用同一套维度：Bingo 是"同一个世界里的找物品竞速"
            RelayRuntime rt = new RelayRuntime(this, index, label,
                    Level.OVERWORLD, Level.NETHER, Level.END);
            if (team != null) {
                rt.setColorOverride(team.color(), teamColorOf(team.color()));
                rt.setBingoTeamId(team.id());
            }
            rt.attachServer(server);
            // v1.46.0：Bingo 的接力队同样发放 /relay kit 保存的初始装备。
            // **只在保存过 kit 时才碰背包** —— Bingo 模式不清空背包，它自己的出生装备不能抹掉。
            if (KitManager.hasKit()) {
                KitManager.applyToClearTeam(members);
            }
            rt.prepareTeam(members, baseSecondsOverride);
            runtimes.add(rt);
            index++;
        }
        if (runtimes.isEmpty()) {
            mode = Mode.CLASSIC;
            broadcast(Component.literal("没有可用的接力队伍，Bingo 模式未开始")
                    .withStyle(ChatFormatting.RED));
            return;
        }

        broadcast(Component.literal("=== 接力 Bingo 开始（" + runtimes.size() + " 队竞速）===")
                .withStyle(ChatFormatting.GOLD));
        for (RelayRuntime rt : runtimes) {
            StringBuilder members = new StringBuilder();
            for (UUID id : rt.order()) {
                PlayerStats st = rt.stats().get(id);
                members.append(st != null ? st.name : "?").append(' ');
            }
            broadcastToTeam(rt, Component.literal("【" + rt.teamName() + "】").withStyle(rt.teamColor())
                    .append(Component.literal(members.toString().trim()).withStyle(ChatFormatting.WHITE))
                    .append(Component.literal(" ｜ Bingo 队伍 " + rt.bingoTeamId()).withStyle(ChatFormatting.DARK_GRAY)));
        }
        broadcast(Component.literal("先完成 Bingo 卡（按 Bingo 的胜利条件）的队伍获胜；击杀末影龙不再结束对局。")
                .withStyle(ChatFormatting.YELLOW));

        // 3) 让 Bingo 按"第一支获胜的队伍出现即结束"，需要时替玩家开局
        if (RelayConfig.get().bingoEndWhenFirstWin && !com.jhjack.relay.bingo.BingoAdapter.setEndWhenFirstWin()) {
            RelayMod.LOGGER.warn("[RelaySurvival] 未能把 Bingo 结束条件改成 FirstWin（继续按 Bingo 自己的设置）");
        }
        RelayMod.LOGGER.info("[RelaySurvival] Bingo 模式开始：{} 队 ｜ Bingo 状态={} ｜ 队伍={}",
                runtimes.size(), com.jhjack.relay.bingo.BingoAdapter.statusName(), bingoTeams.size());
        beginGlobalCountdown(baseSecondsHint());
    }

    /** ChatFormatting → 0xAARRGGBB（26.3 的 ChatFormatting 没有取色方法，这里手写一份）。 */
    private static int argbOf(ChatFormatting color) {
        if (color == null) {
            return 0xFFFFC94D;
        }
        return switch (color) {
            case BLACK -> 0xFF000000;
            case DARK_BLUE -> 0xFF0000AA;
            case DARK_GREEN -> 0xFF00AA00;
            case DARK_AQUA -> 0xFF00AAAA;
            case DARK_RED -> 0xFFAA0000;
            case DARK_PURPLE -> 0xFFAA00AA;
            case GOLD -> 0xFFFFAA00;
            case GRAY -> 0xFFAAAAAA;
            case DARK_GRAY -> 0xFF555555;
            case BLUE -> 0xFF5555FF;
            case GREEN -> 0xFF55FF55;
            case AQUA -> 0xFF55FFFF;
            case RED -> 0xFFFF5555;
            case LIGHT_PURPLE -> 0xFFFF55FF;
            case YELLOW -> 0xFFFFFF55;
            case WHITE -> 0xFFFFFFFF;
            default -> 0xFFFFC94D;
        };
    }

    /** ChatFormatting → 计分板 TeamColor（Bingo 队伍颜色对齐用）。 */
    private static net.minecraft.world.scores.TeamColor teamColorOf(ChatFormatting color) {
        if (color == null) {
            return net.minecraft.world.scores.TeamColor.WHITE;
        }
        return switch (color) {
            case RED -> net.minecraft.world.scores.TeamColor.RED;
            case BLUE -> net.minecraft.world.scores.TeamColor.BLUE;
            case GREEN -> net.minecraft.world.scores.TeamColor.GREEN;
            case YELLOW -> net.minecraft.world.scores.TeamColor.YELLOW;
            case AQUA -> net.minecraft.world.scores.TeamColor.AQUA;
            case GOLD -> net.minecraft.world.scores.TeamColor.GOLD;
            case LIGHT_PURPLE -> net.minecraft.world.scores.TeamColor.LIGHT_PURPLE;
            case GRAY -> net.minecraft.world.scores.TeamColor.GRAY;
            case DARK_GRAY -> net.minecraft.world.scores.TeamColor.DARK_GRAY;
            case DARK_PURPLE -> net.minecraft.world.scores.TeamColor.DARK_PURPLE;
            case BLACK -> net.minecraft.world.scores.TeamColor.BLACK;
            default -> net.minecraft.world.scores.TeamColor.WHITE;
        };
    }

    // ------------------------------------------------------------ Bingo 分队复用（纯逻辑，便于单元测试）

    /** 一组"复用原有分队"的 Bingo 分配：把 {@code players} 原班人马写进 {@code bingoTeamId}。 */
    public record BingoTeamPlan<T>(String bingoTeamId, List<T> players) {
    }

    /** Bingo 预设队优先级（避开 {@code bingo_gray}，以免与 relay 灰队旁观混淆）。 */
    public static final List<String> BINGO_PRESET_POOL = List.of(
            "bingo_red", "bingo_blue", "bingo_green", "bingo_yellow",
            "bingo_aqua", "bingo_orange", "bingo_pink");

    /** 是否是 relay 灰队（旁观队）名字（{@code relay_gray} / {@code SPECTATOR_TEAM}）。 */
    public static boolean isSpectatorTeamName(String team) {
        return team != null && SPECTATOR_TEAM.equalsIgnoreCase(team.trim());
    }

    /**
     * 纯映射：把一支原版队伍名映射到对应 Bingo 队伍 id。
     *
     * <ul>
     *   <li>{@code relay_red/blue/green/yellow} → {@code bingo_red/blue/green/yellow}；</li>
     *   <li>其它自定义队伍从 {@link #BINGO_PRESET_POOL} 里按顺序取空位（避开 {@code bingo_gray}）；</li>
     *   <li>已经是 {@code bingo_*} 的原版队伍直接沿用（视为已映射）。</li>
     * </ul>
     *
     * @param used 已被占用的 Bingo 队伍 id（只读，不在此处修改；调用方负责记录）
     * @return 映射到的 Bingo 队伍 id；无法映射（池耗尽 / 空输入）返回 {@code null}
     */
    public static String mapVanillaGroupToBingoTeam(String vanillaTeam, java.util.Collection<String> used) {
        if (vanillaTeam == null) {
            return null;
        }
        String key = vanillaTeam.trim().toLowerCase(java.util.Locale.ROOT);
        String preferred = switch (key) {
            case "relay_red" -> "bingo_red";
            case "relay_blue" -> "bingo_blue";
            case "relay_green" -> "bingo_green";
            case "relay_yellow" -> "bingo_yellow";
            default -> {
                if (key.startsWith("bingo_") && !key.equals("bingo_gray") && !key.equals("bingo_grey")) {
                    yield "bingo_" + key.substring("bingo_".length());
                }
                yield null;
            }
        };
        if (preferred != null && (used == null || !used.contains(preferred))) {
            return preferred;
        }
        for (String candidate : BINGO_PRESET_POOL) {
            if (used == null || !used.contains(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /** 确定性的队伍遍历顺序：relay_red/blue/green/yellow 优先，其余自定义队伍按名字排序。 */
    private static List<String> orderVanillaGroups(java.util.Collection<String> keys) {
        List<String> ordered = new ArrayList<>();
        for (String relay : List.of("relay_red", "relay_blue", "relay_green", "relay_yellow")) {
            for (String key : keys) {
                if (key != null && key.trim().equalsIgnoreCase(relay) && !ordered.contains(key)) {
                    ordered.add(key);
                    break;
                }
            }
        }
        List<String> others = new ArrayList<>();
        for (String key : keys) {
            if (key != null && !ordered.contains(key)) {
                others.add(key);
            }
        }
        others.sort(String.CASE_INSENSITIVE_ORDER);
        ordered.addAll(others);
        return ordered;
    }

    /**
     * 纯分桶：根据"玩家原有 relay/原版分队"规划 Bingo 队伍复用（不启动 MC 服务端即可测试）。
     *
     * <p>规则：
     * <ul>
     *   <li>≥2 支有人的原版队伍 → 各队原班人马分别写入对应 {@code bingo_*}；零散未入队者补进人数最少的组；</li>
     *   <li>恰好 1 支有人的原版队伍 + 有未分队玩家 → 原队保留，未分队玩家补成第 2 队（不拆散原队）；</li>
     *   <li>否则返回 {@code null}（调用方回退 Bingo 现有队伍或 shuffleteams）。</li>
     * </ul>
     *
     * @param groups     原版队伍名 → 成员列表（灰队应已被调用方剔除）
     * @param unassigned 不属于任何原版队伍的参与者
     * @return 有序的 Bingo 队伍分配；无法/无需复用时 {@code null}
     */
    public static <T> List<BingoTeamPlan<T>> planVanillaTeamReuse(
            Map<String, ? extends List<T>> groups, List<T> unassigned) {
        Map<String, List<T>> active = new LinkedHashMap<>();
        if (groups != null) {
            for (Map.Entry<String, ? extends List<T>> e : groups.entrySet()) {
                if (e.getKey() == null || isSpectatorTeamName(e.getKey())) {
                    continue;
                }
                List<T> members = e.getValue();
                if (members == null || members.isEmpty()) {
                    continue;
                }
                active.put(e.getKey(), new ArrayList<>(members));
            }
        }
        if (active.isEmpty() || active.size() > BINGO_PRESET_POOL.size()) {
            return null;
        }
        List<T> extras = unassigned == null ? new ArrayList<>() : new ArrayList<>(unassigned);
        java.util.Set<String> used = new java.util.LinkedHashSet<>();
        List<BingoTeamPlan<T>> plans = new ArrayList<>();

        if (active.size() >= 2) {
            for (String key : orderVanillaGroups(active.keySet())) {
                String id = mapVanillaGroupToBingoTeam(key, used);
                if (id == null) {
                    return null;
                }
                used.add(id);
                plans.add(new BingoTeamPlan<>(id, new ArrayList<>(active.get(key))));
            }
            for (T extra : extras) {
                plans.get(smallestPlanIndex(plans)).players().add(extra);
            }
            return plans;
        }

        // active.size() == 1：只有 1 支原版队伍 + 有未分队玩家，才能在不拆散原队的前提下补成第 2 队。
        if (extras.isEmpty()) {
            return null;
        }
        String key = active.keySet().iterator().next();
        String first = mapVanillaGroupToBingoTeam(key, used);
        if (first == null) {
            return null;
        }
        used.add(first);
        String second = null;
        for (String candidate : BINGO_PRESET_POOL) {
            if (!used.contains(candidate)) {
                second = candidate;
                break;
            }
        }
        if (second == null) {
            return null;
        }
        plans.add(new BingoTeamPlan<>(first, new ArrayList<>(active.get(key))));
        plans.add(new BingoTeamPlan<>(second, new ArrayList<>(extras)));
        return plans;
    }

    private static <T> int smallestPlanIndex(List<BingoTeamPlan<T>> plans) {
        int idx = 0;
        for (int i = 1; i < plans.size(); i++) {
            if (plans.get(i).players().size() < plans.get(idx).players().size()) {
                idx = i;
            }
        }
        return idx;
    }

    // ------------------------------------------------------------ Bingo 灰队旁观 / 分组（依赖服务端）

    /** 从在线玩家中收集所有属于 relay 灰队（relay_gray）的旁观者（不依赖传入的 players 列表）。 */
    private List<ServerPlayer> onlineSpectatorTeamPlayers() {
        List<ServerPlayer> out = new ArrayList<>();
        if (server == null) {
            return out;
        }
        try {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (p != null && isSpectatorTeamName(scoreboardTeamOf(p))) {
                    out.add(p);
                }
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 读取在线灰队成员失败", t);
        }
        return out;
    }

    /** 确保玩家的原版计分板队伍是 relay_gray（不存在就创建，灰色）。 */
    private void ensureSpectatorTeamMembership(ServerPlayer player) {
        if (server == null || player == null) {
            return;
        }
        try {
            var scoreboard = server.getScoreboard();
            var team = scoreboard.getPlayerTeam(SPECTATOR_TEAM);
            if (team == null) {
                team = scoreboard.addPlayerTeam(SPECTATOR_TEAM);
                team.setColor(java.util.Optional.of(net.minecraft.world.scores.TeamColor.GRAY));
                team.setDisplayName(Component.literal("灰队（旁观·不参与接力）"));
            }
            if (!team.equals(scoreboard.getPlayersTeam(player.getScoreboardName()))) {
                scoreboard.addPlayerToTeam(player.getScoreboardName(), team);
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 保持灰队计分板失败", t);
        }
    }

    /**
     * 把灰队成员彻底旁观化（<b>必须在 Bingo 归位到 PREGAME 之后调用</b>）：
     * <ul>
     *   <li>{@code removePlayerFromTeams} → Bingo {@code TeamService.joinSpectators}，
     *       UUID 进入 {@code playersSpectatingIds}，{@code shuffleTeams} 会自动跳过，{@code GameService.start} 也认可其已选旁观；</li>
     *   <li>原版计分板保持 {@code relay_gray}；</li>
     *   <li>配置开启旁观强制时切 {@code SPECTATOR}。</li>
     * </ul>
     */
    private void enforceBingoSpectators(List<ServerPlayer> watchers) {
        if (watchers == null || watchers.isEmpty()) {
            return;
        }
        StringBuilder names = new StringBuilder();
        for (ServerPlayer p : watchers) {
            if (p == null) {
                continue;
            }
            try {
                com.jhjack.relay.bingo.BingoAdapter.removePlayerFromTeams(p.getUUID());
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 灰队成员移出 Bingo 队伍失败：{}",
                        p.getName().getString(), t);
            }
            ensureSpectatorTeamMembership(p);
            if (RelayConfig.get().forceSpectatorForOthers) {
                try {
                    if (p.gameMode() != GameType.SPECTATOR) {
                        p.setGameMode(GameType.SPECTATOR);
                    }
                } catch (Throwable t) {
                    RelayMod.LOGGER.warn("[RelaySurvival] 灰队成员切旁观失败", t);
                }
            }
            if (names.length() > 0) {
                names.append(' ');
            }
            names.append(p.getName().getString());
        }
        RelayMod.LOGGER.info("[RelaySurvival] Bingo 灰队旁观已锁定：{}", names);
    }

    /** 参与者在原版计分板上已有的队伍分组（灰队与无队者不计入）。 */
    private Map<String, List<ServerPlayer>> buildVanillaGroups(List<ServerPlayer> players) {
        Map<String, List<ServerPlayer>> groups = new LinkedHashMap<>();
        for (ServerPlayer p : players) {
            if (p == null) {
                continue;
            }
            String team = null;
            try {
                team = scoreboardTeamOf(p);
            } catch (Throwable ignored) {
                // 读不到就当没队
            }
            if (team == null || team.isBlank() || isSpectatorTeamName(team)) {
                continue;
            }
            groups.computeIfAbsent(team, k -> new ArrayList<>()).add(p);
        }
        return groups;
    }

    /** 不属于任何原版队伍分组的参与者（用于补位 / 补成第 2 队）。 */
    private List<ServerPlayer> collectUnassignedPlayers(List<ServerPlayer> players,
                                                         Map<String, List<ServerPlayer>> groups) {
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer p : players) {
            boolean grouped = false;
            for (List<ServerPlayer> group : groups.values()) {
                if (group.contains(p)) {
                    grouped = true;
                    break;
                }
            }
            if (!grouped) {
                out.add(p);
            }
        }
        return out;
    }

    /** 按复用计划逐个 setPlayerTeam；返回成功写入的人数。 */
    private int applyBingoTeamPlan(List<BingoTeamPlan<ServerPlayer>> plan) {
        int assigned = 0;
        for (BingoTeamPlan<ServerPlayer> target : plan) {
            for (ServerPlayer p : target.players()) {
                boolean ok = false;
                try {
                    ok = com.jhjack.relay.bingo.BingoAdapter.setPlayerTeam(
                            p.getUUID(), p.getName().getString(), target.bingoTeamId());
                } catch (Throwable t) {
                    RelayMod.LOGGER.warn("[RelaySurvival] 写入 Bingo 队伍失败：{} → {}",
                            p.getName().getString(), target.bingoTeamId(), t);
                }
                if (ok) {
                    assigned++;
                }
            }
        }
        return assigned;
    }

    /** 没有 Bingo 队伍时按"原版计分板队伍"分组（灰队/无队的人按人数最少补位）。 */
    private List<List<ServerPlayer>> bucketByVanillaTeams(List<ServerPlayer> players, int teams) {
        int n = Math.max(2, Math.min(8, teams));
        List<List<ServerPlayer>> buckets = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            buckets.add(new ArrayList<>());
        }
        java.util.Map<String, List<ServerPlayer>> byTeam = new java.util.LinkedHashMap<>();
        List<ServerPlayer> noTeam = new ArrayList<>();
        for (ServerPlayer p : players) {
            String team = null;
            try {
                team = scoreboardTeamOf(p);
            } catch (Throwable ignored) {
                // 读不到就当没队
            }
            if (team == null || team.isBlank() || SPECTATOR_TEAM.equals(team)) {
                noTeam.add(p);
            } else {
                byTeam.computeIfAbsent(team, k -> new ArrayList<>()).add(p);
            }
        }
        int i = 0;
        for (List<ServerPlayer> group : byTeam.values()) {
            buckets.get(i % n).addAll(group);
            i++;
        }
        for (ServerPlayer p : noTeam) {
            int smallest = 0;
            for (int k = 1; k < n; k++) {
                if (buckets.get(k).size() < buckets.get(smallest).size()) {
                    smallest = k;
                }
            }
            buckets.get(smallest).add(p);
        }
        return buckets;
    }

    /** 没有 Bingo 队伍时的默认队名（按序号，最多 8 支）。 */
    private static String defaultTeamLabel(int index) {
        String[] labels = {"红队", "蓝队", "绿队", "黄队", "青队", "橙队", "粉队", "灰队"};
        return labels[Math.max(0, Math.min(labels.length - 1, index))];
    }

    /** 参与者里是否已经有人进了 Bingo 队伍。 */
    private boolean anyParticipantAssigned(List<ServerPlayer> players,
                                           List<com.jhjack.relay.bingo.BingoTeamView> teams) {
        for (ServerPlayer p : players) {
            for (com.jhjack.relay.bingo.BingoTeamView team : teams) {
                if (team.players().contains(p.getUUID())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 这些参与者分布在多少支 Bingo 队伍里（用于判断"够不够分成两队"）。 */
    private int countTeamsWithPlayers(List<ServerPlayer> players,
                                      List<com.jhjack.relay.bingo.BingoTeamView> teams) {
        int count = 0;
        for (com.jhjack.relay.bingo.BingoTeamView team : teams) {
            for (ServerPlayer p : players) {
                if (team.players().contains(p.getUUID())) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    /**
     * 自动分队时想要几支 Bingo 队伍（v1.42.2）。
     *
     * <p>优先按"玩家原本用原版 {@code /team join} 分好的队伍数"，其次用设置里的挑战赛队伍数，
     * 最后夹在 Bingo 常见预设数量（2–8）之间。
     */
    private int desiredBingoTeamCount(List<ServerPlayer> players, int forceTeams) {
        if (forceTeams >= 2) {
            return Math.max(2, Math.min(8, Math.min(forceTeams, Math.max(2, players.size()))));
        }
        java.util.Set<String> vanillaTeams = new java.util.LinkedHashSet<>();
        try {
            for (ServerPlayer p : players) {
                String team = scoreboardTeamOf(p);
                if (team != null && !team.isBlank() && !SPECTATOR_TEAM.equals(team)) {
                    vanillaTeams.add(team);
                }
            }
        } catch (Throwable ignored) {
            // 读不到原版队伍就退回配置值
        }
        int wanted = vanillaTeams.size() >= 2
                ? vanillaTeams.size()
                : Math.max(2, RelayConfig.get().challengeTeams);
        // 每队至少要有 1 人
        wanted = Math.min(wanted, Math.max(2, players.size()));
        return Math.max(2, Math.min(8, wanted));
    }

    /**
     * Bingo 轮换补给（v1.47.0，每 20 tick 检查一次）。
     *
     * <p>规则：某队已经完成 {@code bingoSupplyAfterRounds} 轮接力者轮换、**且还没通关**时，
     * 给该队当前接力者发放一次补给（默认：无法破坏的鞘翅 + 无限烟花，与感染模式 800 格奖励同一件物品）。
     * 每位接力者在同一"轮"只发一次（用 {@code supplyGranted} 记账），换人/换轮后会再发。
     *
     * <p>补给清单由 {@code /relay supply save} 决定；保存成空清单 = 不发放（功能关闭）。
     */
    private void tickBingoSupply() {
        if (!isBingo() || runtimes.isEmpty() || bingoFinished) {
            return;
        }
        if (!SupplyManager.enabled()) {
            return;
        }
        int rounds = RelayConfig.get().bingoSupplyAfterRounds;
        for (RelayRuntime rt : runtimes) {
            if (rt.round() < rounds) {
                continue;
            }
            ServerPlayer runner = rt.currentRunner();
            if (runner == null) {
                continue;
            }
            String key = runner.getUUID() + "@" + rt.round();
            if (supplyGranted.contains(key)) {
                continue;
            }
            supplyGranted.add(key);
            int given = SupplyManager.giveTo(runner);
            if (given <= 0) {
                continue;
            }
            broadcast(Component.literal("🎁 " + runner.getName().getString() + "（" + rt.teamName() + "）已轮换 "
                            + rt.round() + " 轮，获得轮换补给 " + given + " 件")
                    .withStyle(ChatFormatting.AQUA));
            RelayMod.LOGGER.info("[RelaySurvival] Bingo 轮换补给：{}（{}）第 {} 轮 → {} 件",
                    runner.getName().getString(), rt.teamName(), rt.round(), given);
        }
    }

    /**
     * Bingo 模式某队是否已轮到"该发补给"（{@code /relay debug bingo} 用）。
     */
    public String bingoSupplyState() {
        return "轮数=" + RelayConfig.get().bingoSupplyAfterRounds + " ｜ " + SupplyManager.describe()
                + " ｜ 已发放记录 " + supplyGranted.size() + " 条";
    }

    /**
     * Bingo 模式的胜负检查（每 20 tick）：某队完成 1 张 Bingo 卡 → 该队获胜并结束整局。
     *
     * <p>同时兜住"Bingo 自己判定对局结束"（例如时间到）：那种情况下按当前成绩取最高的一队。
     */
    private void tickBingoMode() {
        if (!isBingo() || runtimes.isEmpty() || bingoFinished) {
            return;
        }
        // v1.42.4：只有**本局真的进过 PLAYING** 才判胜负/结束。
        // 否则玩家之前手动 /bingo end 留下的粘性标记会让 relay 刚开局就误判"Bingo 已经结束"并自杀。
        if (!bingoSawPlaying) {
            if (com.jhjack.relay.bingo.BingoAdapter.isPlaying()) {
                bingoSawPlaying = true;
                // 新一局真正进入 PLAYING 后，把新卡片重新推给客户端（否则客户端还显示上一局的牌）
                com.jhjack.relay.bingo.BingoAdapter.refreshCardDisplay();
            } else {
                return;
            }
        }
        try {
            java.util.Optional<com.jhjack.relay.bingo.BingoTeamView> winner =
                    com.jhjack.relay.bingo.BingoAdapter.winner();
            if (winner.isPresent()) {
                finishBingo(winner.get());
                return;
            }
            if (com.jhjack.relay.bingo.BingoAdapter.hasEnded()) {
                // Bingo 已经结束但对局没有赢家（超时/平局）：按成绩取领先队
                com.jhjack.relay.bingo.BingoTeamView best = null;
                for (com.jhjack.relay.bingo.BingoTeamView team : com.jhjack.relay.bingo.BingoAdapter.teams()) {
                    if (best == null
                            || team.cards() > best.cards()
                            || (team.cards() == best.cards() && team.lines() > best.lines())
                            || (team.cards() == best.cards() && team.lines() == best.lines()
                                && team.items() > best.items())) {
                        best = team;
                    }
                }
                bingoFinished = true;
                if (best != null) {
                    broadcast(Component.literal("Bingo 对局已结束：成绩领先的是 " + best.label()
                            + "（" + best.cards() + "卡 / " + best.lines() + "线 / " + best.items() + "物）")
                            .withStyle(ChatFormatting.GOLD));
                }
                // 把 Bingo 侧也收干净（POSTGAME → PREGAME），下次 /relay start 才能重新开局
                com.jhjack.relay.bingo.BingoAdapter.endGame();
                com.jhjack.relay.bingo.BingoAdapter.executeCommand(server, "bingo reset");
                com.jhjack.relay.bingo.BingoAdapter.clearEndedFlag();
                stopGame("Bingo 对局结束");
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] Bingo 胜负检查失败", t);
        }
    }

    /** 某支 Bingo 队伍获胜：播报 + 标题 + 结束整局。 */
    private void finishBingo(com.jhjack.relay.bingo.BingoTeamView winner) {
        if (bingoFinished) {
            return;
        }
        bingoFinished = true;
        bingoWinnerId = winner.id();
        RelayRuntime rt = runtimeOfBingoTeam(winner.id());
        if (rt != null) {
            winningTeam = rt.teamIndex();
        }
        String detail = winner.cards() + " 卡 / " + winner.lines() + " 线 / " + winner.items() + " 物";
        for (ServerPlayer p : onlinePlayers()) {
            try {
                RelaySupport.title(p, Component.literal(winner.label() + " Bingo 获胜！")
                                .withStyle(winner.color(), ChatFormatting.BOLD),
                        Component.literal(detail), 10, 100, 20);
                RelaySupport.playSound(p, net.minecraft.sounds.SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 播放 Bingo 胜负动画失败", t);
            }
        }
        broadcast(Component.literal("★★★ " + winner.label() + " 率先完成 Bingo（" + detail + "），赢得本局！ ★★★")
                .withStyle(winner.color(), ChatFormatting.BOLD));
        RelayMod.LOGGER.info("[RelaySurvival] Bingo 胜负：{} 获胜（{}）", winner.label(), detail);
        // 先让 Bingo 收掉自己的对局（showdown/统计），再结束 relay；
        // 顺序反了的话 stopGame 里的 shutdown 会把 bridge 清掉，endGame 就变成空操作了。
        com.jhjack.relay.bingo.BingoAdapter.endGame();
        stopGame("Bingo：" + winner.label() + " 率先完成 Bingo");
    }

    /** 按 Bingo 队伍 id 找对应的 relay 队伍。 */
    private RelayRuntime runtimeOfBingoTeam(String bingoTeamId) {
        if (bingoTeamId == null) {
            return null;
        }
        for (RelayRuntime rt : runtimes) {
            if (bingoTeamId.equals(rt.bingoTeamId())) {
                return rt;
            }
        }
        return null;
    }

    private int baseSecondsHint() {
        RelayRuntime rt = primary();
        return rt != null ? Math.max(1, rt.turnTotalSeconds()) : 0;
    }

    private void beginGlobalCountdown(int baseSeconds) {
        // 全员都是"单人队"（没有轮换）：不做 5 秒倒计时，只给一次简单提示音后立刻开始
        boolean allSolo = !runtimes.isEmpty();
        for (RelayRuntime rt : runtimes) {
            if (rt.order().size() > 1) {
                allSolo = false;
                break;
            }
        }
        if (allSolo) {
            for (ServerPlayer p : onlinePlayers()) {
                RelaySupport.playSound(p, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING, 0.9f, 1.1f);
                CountdownCue.playGameStartSound(p);
            }
            for (RelayRuntime rt : runtimes) {
                rt.startFirstTurn();
            }
            RelayNetworking.broadcastHud();
            return;
        }
        startCountdownTicks = Math.max(1, RelayConfig.get().handoverCountdownSeconds * 20);
        startCountdownLastSecond = -1;
        broadcast(Component.literal("⏳ " + RelayConfig.get().handoverCountdownSeconds + " 秒后开始")
                .withStyle(ChatFormatting.YELLOW));
        for (RelayRuntime rt : runtimes) {
            for (ServerPlayer p : rt.onlineMembers()) {
                p.sendSystemMessage(Component.literal("⏳ " + RelayConfig.get().handoverCountdownSeconds
                        + " 秒后开始（" + rt.teamName() + "，回合 " + RelayRuntime.formatTime(baseSeconds) + "）")
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
        RelayNetworking.broadcastHud();
    }

    private void tickGlobalCountdown() {
        int secondsLeft = (startCountdownTicks + 19) / 20;
        if (secondsLeft != startCountdownLastSecond && secondsLeft > 0) {
            startCountdownLastSecond = secondsLeft;
            for (ServerPlayer p : onlinePlayers()) {
                CountdownCue.play(p, secondsLeft, "开局");
                CountdownCue.showStartTitle(p, secondsLeft);
            }
            RelayNetworking.broadcastHud();
        }
        if (--startCountdownTicks > 0) {
            return;
        }
        for (ServerPlayer p : onlinePlayers()) {
            RelaySupport.playSound(p, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL, 1.0f, 1.2f);
            CountdownCue.playGameStartSound(p);
        }
        for (RelayRuntime rt : runtimes) {
            rt.startFirstTurn();
        }
        RelayNetworking.broadcastHud();
    }

    public void stopGame(String reason) {
        broadcast(Component.literal("接力结束：" + reason).withStyle(ChatFormatting.RED));
        // v1.42.9：Bingo 自带的结算界面会挡住操作且无法自动关闭，所以 relay 自己播一个结束标题；
        // 左上角 5×5 方格已由 GameResetPacket 清掉。
        for (ServerPlayer p : onlinePlayers()) {
            RelaySupport.title(p, Component.literal("接力结束").withStyle(ChatFormatting.RED),
                    Component.literal(reason).withStyle(ChatFormatting.GRAY), 10, 60, 20);
            RelaySupport.playSound(p, net.minecraft.sounds.SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 0.8f);
        }
        setFrozen(false);
        clearGrace();       // 轮换无敌不能留到下一局
        // 旁观者物品栏镜像：接力者本人的物品栏保留，其余人的还原回自己进镜像前的内容
        SpectatorMirror.restoreAll(server, currentRunnerIds());
        for (RelayRuntime rt : runtimes) {
            rt.stopTeam();
        }
        runtimes.clear();
        startCountdownTicks = 0;
        boolean wasBingo = mode == Mode.BINGO;
        mode = Mode.CLASSIC;
        winningTeam = -1;
        bingoWinnerId = null;
        bingoFinished = false;
        bingoSawPlaying = false;
        bingoStartWatchTicks = 0;
        bingoStartWarnings = 0;
        bingoWatchdogSeconds = 0;
        bingoMotionTicks = 0;
        clearDropTick.clear();      // 通关者不完全掉落的去重表（v1.44.0）
        supplyGranted.clear();      // Bingo 轮换补给发放记录（v1.47.0）
        // Bingo 模式收尾：**先把 Bingo 对局也停掉**（/bingo stop 的等价操作），否则它的界会一直挂在玩家 GUI 上；
        // 再解除事件监听（下一次 /relay bingo 会重新初始化）。
        if (wasBingo) {
            try {
                // v1.42.9：/relay stop 走 Bingo **自己的 GameService.end**：
                // 写 gameOverInfo → 发 GameOverPacket（客户端结算动画）→ 状态 POSTGAME。
                // 只调 changeState(END) 不发这个包，客户端就没有结算动画（v1.42.7 的问题）。
                boolean cleared = com.jhjack.relay.bingo.BingoAdapter.endGameWithReason("relay stop");
                if (!cleared) {
                    RelayMod.LOGGER.warn("[RelaySurvival] 结束 Bingo 对局/清 HUD 失败（继续 relay 收尾）");
                }
                com.jhjack.relay.bingo.BingoAdapter.clearEndedFlag();
                RelayMod.LOGGER.info("[RelaySurvival] 已结束 Bingo 对局（{}），保留 POSTGAME 让客户端播结算",
                        com.jhjack.relay.bingo.BingoAdapter.statusName());
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 结束 Bingo 对局失败（忽略）", t);
            }
            com.jhjack.relay.bingo.BingoAdapter.shutdown();
        }
        RewardSystem.reset();
        TrackingSystem.reset();
        RespawnControl.reset();
        for (ServerPlayer p : onlinePlayers()) {
            p.setGameMode(GameType.SURVIVAL);
        }
        RelayNetworking.broadcastHud();
    }

    /**
     * 胜负动画：
     * <ul>
     *   <li>通关者获胜 → 蓝色粗体 title「通关者获胜」+ 所有人听「挑战完成」音效；</li>
     *   <li>感染者获胜 → 红色粗体 title「💀感染者获胜💀」+ 所有人听凋灵死亡音效。</li>
     * </ul>
     */
    public void announceWinner(boolean clearWin) {
        Component title = clearWin
                ? Component.literal("通关者获胜").withStyle(ChatFormatting.BLUE, ChatFormatting.BOLD)
                : Component.literal("💀感染者获胜💀").withStyle(ChatFormatting.RED, ChatFormatting.BOLD);
        var sound = clearWin
                ? net.minecraft.sounds.SoundEvents.UI_TOAST_CHALLENGE_COMPLETE
                : net.minecraft.sounds.SoundEvents.WITHER_DEATH;
        for (ServerPlayer p : onlinePlayers()) {
            try {
                RelaySupport.title(p, title, Component.empty(), 10, 100, 20);
                RelaySupport.playSound(p, sound, 1.0f, 1.0f);
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 播放胜负动画失败", t);
            }
        }
        RelayMod.LOGGER.info("[RelaySurvival] 胜负动画：{}", clearWin ? "通关者获胜" : "感染者获胜");
    }

    /** 设置立即重生（普通/竞速模式开，感染模式关）。 */
    private void setImmediateRespawn(boolean value) {
        if (server == null) {
            return;
        }
        try {
            server.getGameRules().set(
                    net.minecraft.world.level.gamerules.GameRules.IMMEDIATE_RESPAWN, value, server);
            RelayMod.LOGGER.info("[RelaySurvival] immediateRespawn={}（{}）", value,
                    value ? "普通/竞速模式" : "感染模式");
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 设置 immediateRespawn 失败", t);
        }
    }

    public void pause() {
        if (runtimes.isEmpty()) {
            broadcast(Component.literal("当前没有进行中的接力（服务器重启后不会保留上一局），请用 /relay start 开局")
                    .withStyle(ChatFormatting.YELLOW));
            return;
        }
        for (RelayRuntime rt : runtimes) {
            rt.pause();
        }
    }

    public void resume() {
        if (runtimes.isEmpty()) {
            broadcast(Component.literal("当前没有进行中的接力（服务器重启后不会保留上一局），请用 /relay start 开局")
                    .withStyle(ChatFormatting.YELLOW));
            return;
        }
        for (RelayRuntime rt : runtimes) {
            rt.resume();
        }
    }

    /** 跳过当前回合：经典模式跳过唯一那队；挑战赛跳过所有队（各自交给下一位）。 */
    public void skipTurn() {
        if (runtimes.isEmpty()) {
            broadcast(Component.literal("当前没有进行中的接力（服务器重启后不会保留上一局），请用 /relay start 开局")
                    .withStyle(ChatFormatting.YELLOW));
            return;
        }
        if (isWaiting()) {
            skipWait();
            return;
        }
        for (RelayRuntime rt : runtimes) {
            rt.skipTurn();
        }
    }

    public void skipWait() {
        for (RelayRuntime rt : runtimes) {
            if (rt.isWaiting()) {
                rt.skipWait();
            }
        }
    }

    public void setRemainingSeconds(int seconds) {
        RelayRuntime rt = primary();
        if (rt != null) {
            rt.setRemainingSeconds(seconds);
        }
    }

    /**
     * {@code /relay time} 该改**哪一支**队伍的时间（v1.41.8 修）。
     *
     * <p>以前直接取 {@code primary()}——感染模式下那是**感染队**（runtimes[0]），
     * 所以通关者敲 {@code /relay time 6} 改到的是感染队的表，自己那支没动。
     *
     * <p>现在的顺序：① 执行者所在队伍 → ② 感染模式下改**通关队**（和任务/奖励口径一致）
     * → ③ 都没有就用主队。
     */
    public RelayRuntime timeTarget(ServerPlayer sender) {
        RelayRuntime mine = sender == null ? null : runtimeOf(sender);
        if (mine != null) {
            return mine;
        }
        RelayRuntime clear = clearTeam();
        if (clear != null) {
            return clear;
        }
        return primary();
    }

    /**
     * 给"该改的那支队伍"设置本回合剩余时间。
     *
     * @return 给玩家的提示文字；没有进行中的回合返回 {@code null}
     */
    public String setRemainingSecondsFor(ServerPlayer sender, int seconds) {
        RelayRuntime target = timeTarget(sender);
        if (target == null || !target.isRunning()) {
            return null;
        }
        target.setRemainingSeconds(seconds);
        RelayNetworking.broadcastHud();
        RelayMod.LOGGER.info("[RelaySurvival] {} 把 {} 的剩余时间设为 {}s", sender == null ? "控制台"
                : sender.getName().getString(), target.teamName(), seconds);
        return target.teamName() + " 当前回合剩余时间设为 " + seconds + " 秒";
    }

    /**
     * 设置界面改了「任务系统」开关后立刻生效（不用重开一局）。
     *
     * <p>禁用时会清掉已排上的主线 / 突发 / 结算任务，HUD 的任务板块随之隐藏；
     * 感染队本来就不发任务，这里会把它的标志继续保持为"不发任务"。
     */
    public void applyTasksSetting() {
        boolean want = RelayConfig.get().tasksEnabled;
        boolean changed = false;
        for (RelayRuntime rt : runtimes) {
            changed |= rt.refreshTasksEnabled();
        }
        RelayNetworking.broadcastHud();
        if (!changed) {
            RelayMod.LOGGER.info("[RelaySurvival] 任务系统保持 {}（无需刷新）", want ? "启用" : "禁用");
            return;
        }
        broadcast(Component.literal("任务系统已" + (want ? "启用" : "禁用")
                        + (want ? "：每回合会照常派发主线/突发任务" : "：不再派发任何任务（HUD 任务板块隐藏）"))
                .withStyle(want ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        RelayMod.LOGGER.info("[RelaySurvival] 任务系统 → {}（{} 支队伍已刷新）",
                want ? "启用" : "禁用", runtimes.size());
    }

    /** 管理员强制派发任务：优先发给"会发任务"的那支队伍（感染模式 = 通关队）。 */
    public boolean forceTask(int id) {
        return forceTask(id, -1);
    }

    /** 强制派发一条任务；seconds &gt; 0 时用它作为限时（结算类任务会改为"到点判定"）。 */
    public boolean forceTask(int id, int seconds) {
        RelayRuntime preferred = clearTeam();
        if (preferred != null && preferred.tasksEnabled && preferred.isRunning()) {
            return preferred.forceTask(id, seconds);
        }
        for (RelayRuntime rt : runtimes) {
            if (rt.tasksEnabled && rt.isRunning()) {
                return rt.forceTask(id, seconds);
            }
        }
        RelayRuntime rt = primary();
        return rt != null && rt.forceTask(id, seconds);
    }

    public void debugBeginWait(int seconds) {
        RelayRuntime rt = primary();
        if (rt != null) {
            rt.debugBeginWait(seconds);
        }
    }

    public boolean debugInsertOfflineNext(String name) {
        RelayRuntime rt = primary();
        return rt != null && rt.debugInsertOfflineNext(name);
    }

    // ================================================================= Tick

    public void onServerTick(MinecraftServer server) {
        this.server = server;
        com.jhjack.relay.minigame.UndercoverGame.get().tick(server);
        com.jhjack.relay.minigame.GomokuManager.get().tick(server);
        tickGrace();                 // 轮换无敌倒计时（谁都不在场时也要走，别让无敌卡住）
        // 旁观者第二态：**局外也刷新**（方便单机测试碰撞），所以放在 runtimes 判空之前
        if (server.getTickCount() % 10 == 0) {
            updateSolidSpectators();
            rescueStuckSolidSpectators();   // 卡在方块里 → 送到最近的非旁观玩家身边
        }
        if (startCountdownTicks > 0) {
            for (RelayRuntime rt : runtimes) {
                rt.attachServer(server);
                // 5 秒开局倒计时期间也要"失明 + 拉回出生点"，与 60 秒等待期保持一致
                rt.tickMovementLockOnly();
            }
            tickGlobalCountdown();
            return;
        }
        if (runtimes.isEmpty()) {
            return;
        }
        for (RelayRuntime rt : new ArrayList<>(runtimes)) {
            rt.attachServer(server);
            rt.onServerTick(server);
        }
        TrackingSystem.tick();          // 感染队：追踪指南针 + 距离档位
        RespawnControl.tick(server);    // 感染模式：感染者重生冷却
        SpectatorMirror.tick(server);   // 旁观的物品栏镜像成接力者的物品栏
        handleGlobalWaitTransitions();
        tickWaitRestore();              // 解冻后延迟 2 tick 把大家拉回等待前的位置
        tickClearDynamicHealth();       // 通关者动态血量上限（p + (n-1)q）
        if (server.getTickCount() % 20 == 0) {
            enforceSpectatorLeash();
            tickHealthObjective();          // ❤ 血量计分板（名字下方显示）
            tickBingoMode();                // Bingo 模式：某队完成 Bingo 卡就结束整局
            tickBingoSupply();              // Bingo 模式：轮换 N 轮后给接力者发补给（v1.47.0）
            tickBingoStartWatch();          // Bingo 模式：开局后确认真的进入 PLAYING
            tickBingoFakeMotion();          // Bingo 模式：给假人补"移动包"，否则它们过不了 loading 判定
            if (!isWaiting() && server.getTickCount() % 100 == 0) {
                sweepWaitMarkers();         // 兜底：区块一加载就把残留替身清掉
            }
        }
        if (server.getTickCount() % 10 == 0) {
            // 旁观者第二态的刷新已经挪到 onServerTick 开头（局外也生效），这里不再重复
        }
        applyGlobalFreeze();
    }

    // ================================================================= 血量计分板（❤ · belowname）

    /**
     * 通关者「动态血量上限」（v1.30.0）：
     * {@code x} 格内同时有 {@code n} 名感染者时，上限 = {@code p + (n-1)q}；每新增一名立刻回 {@code q} 点；
     * 失去感染者只降上限（当前血量被压到新上限，不会额外扣血）。
     * {@code q = 0} 或 {@code x = 0} → 只保证上限为 {@code p}。
     */
    private void tickClearDynamicHealth() {
        if (!isInfection() || runtimes.size() < 2) {
            return;
        }
        try {
            RelayConfig cfg = RelayConfig.get();
            RelayRuntime clear = runtimes.get(1);
            RelayRuntime infection = runtimes.get(0);
            ServerPlayer runner = clear.currentRunner();
            if (runner == null) {
                return;
            }
            float p = Math.max(1.0f, cfg.clearBaseMaxHealth);
            float q = Math.max(0.0f, cfg.clearBonusMaxHealthPerInfector);
            double range = Math.max(0.0, cfg.clearHealthRange);
            int n = 0;
            if (q > 0 && range > 0) {
                for (ServerPlayer inf : infection.onlineMembers()) {
                    if (inf.isSpectator() || inf.isDeadOrDying()) {
                        continue;
                    }
                    if (!inf.level().dimension().equals(runner.level().dimension())) {
                        continue;
                    }
                    if (inf.position().distanceTo(runner.position()) <= range) {
                        n++;
                    }
                }
            }
            float target = n > 0 ? p + (n - 1) * q : p;
            var attribute = runner.getAttribute(
                    net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
            if (attribute == null) {
                return;
            }
            float before = (float) attribute.getBaseValue();
            if (Math.abs(before - target) < 0.01f) {
                return;
            }
            attribute.setBaseValue(target);
            if (target > before) {
                // 上限增加：立刻回复增加的那部分（先加上限再回血）
                runner.setHealth(Math.min(target, runner.getHealth() + (target - before)));
            } else {
                // 上限降低：只压上限，不额外扣血
                runner.setHealth(Math.min(runner.getHealth(), target));
            }
            RelayMod.LOGGER.info("[RelaySurvival] 通关者动态血量：范围内感染者 {} 名 → 上限 {}（当前 {}）",
                    n, target, runner.getHealth());
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 动态血量上限计算失败", t);
        }
    }

    /** 血量计分板的 objective 名。 */
    public static final String HEALTH_OBJECTIVE = "relay_health";

    /** 创建 / 维护"❤"计分板，并挂到 belowname 显示槽。 */
    public void ensureHealthObjective() {
        if (server == null) {
            return;
        }
        try {
            var scoreboard = server.getScoreboard();
            var objective = scoreboard.getObjective(HEALTH_OBJECTIVE);
            if (objective == null) {
                objective = scoreboard.addObjective(HEALTH_OBJECTIVE,
                        net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY,
                        Component.literal("❤"),
                        net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.HEARTS,
                        false, null);
                RelayMod.LOGGER.info("[RelaySurvival] 已创建血量计分板（❤ · belowname）");
            }
            scoreboard.setDisplayObjective(net.minecraft.world.scores.DisplaySlot.BELOW_NAME, objective);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 创建血量计分板失败", t);
        }
    }

    /** 每秒把在线玩家血量写进"❤"计分板（RenderType.HEARTS：20 血 = 10 颗心）。 */
    public void tickHealthObjective() {
        if (server == null) {
            return;
        }
        try {
            var scoreboard = server.getScoreboard();
            var objective = scoreboard.getObjective(HEALTH_OBJECTIVE);
            if (objective == null) {
                ensureHealthObjective();
                objective = scoreboard.getObjective(HEALTH_OBJECTIVE);
                if (objective == null) {
                    return;
                }
            }
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                int health = (int) Math.ceil(p.getHealth());
                scoreboard.getOrCreatePlayerScore(
                                net.minecraft.world.scores.ScoreHolder.forNameOnly(p.getScoreboardName()),
                                objective)
                        .set(health);
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.debug("[RelaySurvival] 刷新血量计分板失败", t);
        }
    }

    /**
     * 全局等待期切换：任何一队进入等待（有人掉线 → 世界冻结）时，
     * <b>所有队伍的接力者都切成旁观</b>（避免冻结期间还能操作）；等待结束后各自恢复。
     */
    private void handleGlobalWaitTransitions() {
        boolean waiting = isWaiting();
        if (waiting == lastGlobalWaiting) {
            return;
        }
        lastGlobalWaiting = waiting;
        if (waiting) {
            // 必须在切旁观**之前**记位置：旁观状态下人人能飞，飞进岩浆上方就是这来的（v1.41.0）
            captureWaitPositions();
        }
        for (RelayRuntime rt : runtimes) {
            if (waiting) {
                // 先记录"当前接力者"（在线的那位），在他位置放替身，再统一切成旁观。
                // 注意：只有接力者会得到替身，旁观者不会（替身位置绝不落在旁观者身上）。
                rt.markRunnerAsWaiting();
                rt.forceAllSpectator();
            } else {
                rt.clearWaitMarkers();      // 等待结束：撤掉替身
                rt.applyGameModes();
            }
        }
        if (waiting) {
            RelayMod.LOGGER.info("[RelaySurvival] 进入全局等待期：所有队伍已切换为旁观");
        } else {
            // 延迟 2 tick 再传送：客户端要先处理完"变回生存"，否则会把自己飞到的位置又拽回来
            waitRestoreDelayTicks = 2;
            RelayMod.LOGGER.info("[RelaySurvival] 等待期结束：各队已恢复（接力者回到生存模式）");
        }
    }

    // ================================================================= 等待期的位置回滚（v1.41.0）
    /** 进入全局等待期时每名玩家站的位置（解冻后拉回，防止"旁观飞进岩浆"）。 */
    private final java.util.Map<UUID, Vec3> waitPositions = new java.util.HashMap<>();
    private final java.util.Map<UUID, ResourceKey<Level>> waitDimensions = new java.util.HashMap<>();
    /** 解冻后还要等几 tick 再传送（0 = 没有待执行的传送）。 */
    private int waitRestoreDelayTicks;

    private void captureWaitPositions() {
        waitPositions.clear();
        waitDimensions.clear();
        for (ServerPlayer p : onlinePlayers()) {
            waitPositions.put(p.getUUID(), p.position());
            waitDimensions.put(p.getUUID(), p.level().dimension());
        }
        RelayMod.LOGGER.info("[RelaySurvival] 全局等待期：已记录 {} 名玩家的位置（解冻后拉回）", waitPositions.size());
    }

    private void tickWaitRestore() {
        if (waitRestoreDelayTicks <= 0 || --waitRestoreDelayTicks > 0) {
            return;
        }
        if (waitPositions.isEmpty() || server == null) {
            waitPositions.clear();
            waitDimensions.clear();
            return;
        }
        int moved = 0;
        for (ServerPlayer p : onlinePlayers()) {
            Vec3 pos = waitPositions.get(p.getUUID());
            ResourceKey<Level> dim = waitDimensions.get(p.getUUID());
            if (pos == null || dim == null) {
                continue;
            }
            ServerLevel level = server.getLevel(dim);
            if (level == null) {
                continue;
            }
            try {
                RelaySupport.teleport(p, level, pos);
                moved++;
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 解冻后拉回原位失败", t);
            }
        }
        waitPositions.clear();
        waitDimensions.clear();
        if (moved > 0) {
            RelayMod.LOGGER.info("[RelaySurvival] 解冻：已把 {} 名玩家拉回等待前的位置", moved);
        }
    }

    // ================================================================= 旁观者跟随

    /**
     * 这名玩家是不是"任何一队的接力者 / 感染者躯体驾驶员"（v1.41.1）。
     *
     * <p>用途：接力者不小心切成旁观时，**不要**把他当普通旁观者牵引传送到别人身边。
     */
    public boolean isActiveRunner(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        for (RelayRuntime rt : runtimes) {
            if (rt.isRunner(player)) {
                return true;
            }
            if (rt.bodyFor(player) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Bingo 模式的旁观牵引（v1.45.0 改为「最近的生存玩家，不分队伍」）。
     *
     * <ul>
     *   <li>旁观者所在维度 {@code radius} 格以内有**任何**非旁观、未死亡的玩家 → 不干预；</li>
     *   <li>否则传送到**离他最近的生存玩家**：同维度优先按坐标距离，本维度没有生存玩家就跨维度兜底；</li>
     *   <li>正在等重生 / 开局移动锁定 / 本身是接力者 → 不动；</li>
     *   <li>目标区块没加载（{@code hasChunkAt} 失败）→ 这次不传送。</li>
     * </ul>
     *
     * <p>与旧行为（v1.42.0–v1.44.0）的区别：以前按"本队接力者"拴，导致旁观者待在其他队接力者旁边
     * 也会被拉回本队；现在**不以队伍为判断依据**。
     */
    private void bingoLeash(int radius) {
        // 生存玩家池：非旁观 + 未死亡
        List<ServerPlayer> survivors = new ArrayList<>();
        for (ServerPlayer p : onlinePlayers()) {
            if (!p.isSpectator() && !p.isDeadOrDying()) {
                survivors.add(p);
            }
        }
        if (survivors.isEmpty()) {
            return;
        }
        for (ServerPlayer spectator : onlinePlayers()) {
            if (!spectator.isSpectator()) {
                continue;
            }
            if (RespawnControl.isPending(spectator.getUUID()) || isSpectatorMovementLocked(spectator)) {
                continue;
            }
            if (isActiveRunner(spectator)) {
                continue;   // 接力者误入旁观：不牵拉
            }
            // 同维度 radius 格内有任何生存玩家 → 不干涉（不分队伍）
            boolean near = false;
            for (ServerPlayer s : survivors) {
                if (s.level().dimension().equals(spectator.level().dimension())
                        && s.position().distanceTo(spectator.position()) <= radius) {
                    near = true;
                    break;
                }
            }
            if (near) {
                continue;
            }
            ServerPlayer target = nearestSurvivor(spectator);
            if (target == null) {
                continue;
            }
            // 防御：目标区块没加载就别传送（避免把人扔进未加载区）
            if (!(target.level() instanceof ServerLevel targetLevel)
                    || !targetLevel.hasChunkAt(target.blockPosition())) {
                continue;
            }
            Vec3 safe = findSafeStand(targetLevel, target.blockPosition());
            try {
                RelaySupport.teleport(spectator, targetLevel, safe != null ? safe : target.position());
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] Bingo 旁观牵引失败", t);
            }
        }
    }

    /**
     * 感染模式的旁观牵引（规则由玩家指定）：
     * <ul>
     *   <li>{@code radius} 格（默认 32）以内<b>存在任何非旁观玩家</b> → <b>不传送</b>；</li>
     *   <li>否则 → 传送到<b>离该旁观玩家最近的非旁观玩家</b>处（同维度优先；本维度没有就跟任意一位）；</li>
     *   <li>正在等重生的旁观者不动（他们被 RespawnControl 钉在原地）。</li>
     * </ul>
     */
    private void infectionLeash(int radius) {
        List<ServerPlayer> survivors = new ArrayList<>();
        for (ServerPlayer p : onlinePlayers()) {
            if (!p.isSpectator() && !p.isDeadOrDying()) {
                survivors.add(p);
            }
        }
        if (survivors.isEmpty()) {
            return;
        }
        for (ServerPlayer spectator : onlinePlayers()) {
            if (!spectator.isSpectator()) {
                continue;
            }
            if (RespawnControl.isPending(spectator.getUUID())) {
                continue;   // 等重生中：位置由重生系统钉住
            }
            if (isSpectatorMovementLocked(spectator)) {
                continue;   // 开局 60 秒锁定中（感染者）：位置由锁定期钉住
            }
            if (isActiveRunner(spectator)) {
                continue;   // 接力者/驾驶员误入旁观：不牵拉（v1.41.1）
            }
            // 32 格内有非旁观玩家 → 不干涉
            boolean near = false;
            for (ServerPlayer s : survivors) {
                if (s.level().dimension().equals(spectator.level().dimension())
                        && s.position().distanceTo(spectator.position()) <= radius) {
                    near = true;
                    break;
                }
            }
            if (near) {
                continue;
            }
            // 传送到"离他最近的非旁观玩家"（同维度优先）
            ServerPlayer target = null;
            double best = Double.MAX_VALUE;
            for (ServerPlayer s : survivors) {
                if (!s.level().dimension().equals(spectator.level().dimension())) {
                    continue;
                }
                double d = s.position().distanceToSqr(spectator.position());
                if (d < best) {
                    best = d;
                    target = s;
                }
            }
            if (target == null) {
                target = survivors.get(0);   // 本维度没有非旁观玩家 → 跟任意一位
            }
            // 防御：目标区块没加载就别传送（避免把人扔进未加载区）
            if (!(target.level() instanceof ServerLevel targetLevel)
                    || !targetLevel.hasChunkAt(target.blockPosition())) {
                continue;
            }
            RelayMod.LOGGER.debug("[RelaySurvival] 旁观牵引：{} → {}", spectator.getName().getString(),
                    target.getName().getString());
            RelaySupport.teleport(spectator, target.level(), target.position());
        }
    }

    /**
     * 旁观者牵引（经典 / 挑战赛）：**按"世界"隔离**（世界 = 某支队伍的 主世界/下界/末地）。
     *
     * <ul>
     *   <li>先看旁观者**当前所在的世界**属于哪一队；</li>
     *   <li>32 格内有**该世界**的生存玩家 → 不干涉；</li>
     *   <li>否则传送到**该世界**里最近的生存玩家（同维度优先，其次该世界其它维度）——
     *       所以 team1 的人跑去 team2 世界观战时，team2 接力者下界/末地，他也会跟着走；</li>
     *   <li>该世界当前没有生存玩家（例如该队接力者掉线中）→ <b>什么都不做</b>，绝不跨世界；</li>
     *   <li>不在任何队伍世界里的旁观者（例如原版维度但没开局）→ 不牵引。</li>
     * </ul>
     */
    private void enforceSpectatorLeash() {
        RelayConfig cfg = RelayConfig.get();
        // v1.48.0：总开关（界面「旁观玩家牵引至生存玩家：是/否」）
        if (!cfg.spectatorLeashEnabled || server == null || !isRunning()) {
            return;
        }
        int radius = cfg.spectatorLeashRadius;
        // 256 = 界面最右侧 = 无上限：同维度只要有生存玩家就"永远算在范围内"
        boolean unlimited = radius >= RelayConfig.LEASH_RADIUS_UNLIMITED;
        if (radius <= 0 && !unlimited) {
            return;
        }
        int effectiveRadius = unlimited ? Integer.MAX_VALUE : radius;
        // 感染模式：两队共用一个世界，不能按"队伍世界"分区 → 用专门的规则（见 infectionLeash）
        if (isInfection()) {
            infectionLeash(effectiveRadius);
            return;
        }
        // Bingo 模式：所有队伍也在同一个世界，"按维度分区"不适用 →
        // v1.45.0 起改为「最近的生存玩家（不分队伍）」，可用 bingoLeashSpectators 整体关闭
        if (isBingo()) {
            if (RelayConfig.get().bingoLeashSpectators) {
                bingoLeash(effectiveRadius);
            }
            return;
        }
        for (ServerPlayer spectator : onlinePlayers()) {
            if (!spectator.isSpectator()) {
                continue;
            }
            if (isActiveRunner(spectator)) {
                continue;   // 接力者误入旁观：不牵拉（v1.41.1）
            }
            RelayRuntime world = worldOf(spectator.level().dimension());
            if (world == null) {
                continue;
            }
            // 该世界里的生存玩家
            List<ServerPlayer> survivors = new ArrayList<>();
            for (ServerPlayer p : world.onlineMembers()) {
                if (p.isSpectator()) {
                    continue;
                }
                if (world.containsDimension(p.level().dimension())) {
                    survivors.add(p);
                }
            }
            if (survivors.isEmpty()) {
                continue;   // 这个世界没有生存玩家：不传送（关键：不跨世界）
            }
            boolean near = false;
            for (ServerPlayer s : survivors) {
                if (s.level().dimension().equals(spectator.level().dimension())
                        && RelaySupport.horizontalDistance(spectator.position(), s.position()) <= radius
                        && Math.abs(spectator.getY() - s.getY()) <= radius) {
                    near = true;
                    break;
                }
            }
            if (near) {
                continue;
            }
            ServerPlayer target = null;
            double bestDist = Double.MAX_VALUE;
            for (ServerPlayer s : survivors) {
                if (!s.level().dimension().equals(spectator.level().dimension())) {
                    continue;
                }
                double d = s.position().distanceToSqr(spectator.position());
                if (d < bestDist) {
                    bestDist = d;
                    target = s;
                }
            }
            if (target == null) {
                for (ServerPlayer s : survivors) {
                    double d = s.position().distanceToSqr(spectator.position());
                    if (d < bestDist) {
                        bestDist = d;
                        target = s;
                    }
                }
            }
            if (target != null) {
                // 防御：不要把旁观者传送到"已经死亡"或"区块未加载"的位置
                // （否则会把人扔进虚空/未加载区，看起来就是"每秒被 TP 到一个没区块的固定点"）
                if (target.isDeadOrDying()) {
                    continue;
                }
                if (target.level() instanceof ServerLevel targetLevel
                        && !targetLevel.hasChunkAt(target.blockPosition())) {
                    continue;
                }
                RelaySupport.teleport(spectator, target.level(), target.position());
            }
        }
    }

    /** 这名旁观者是否属于"开局移动锁定"的队伍（感染队前 60 秒）。 */
    private boolean isSpectatorMovementLocked(ServerPlayer player) {
        for (RelayRuntime rt : runtimes) {
            if (rt.isMovementLocked() && rt.order().contains(player.getUUID())) {
                return true;
            }
        }
        return false;
    }

    /** 当前所有队伍（只读；调试/指令用）。 */
    public java.util.List<RelayRuntime> allTeams() {
        return java.util.Collections.unmodifiableList(runtimes);
    }

    // ================================================================= 旁观者第二态（无法穿墙，v1.40.0）
    /** 当前处于"无法穿墙"状态的旁观者。 */
    private final java.util.Set<UUID> solidSpectators = new java.util.HashSet<>();
    /** 手动覆盖（调试/热切换）：true=强制开，false=强制关；没有记录 = 自动按规则。 */
    private final java.util.Map<UUID, Boolean> solidSpectatorOverride = new java.util.HashMap<>();

    public boolean isSolidSpectator(UUID id) {
        return id != null && solidSpectators.contains(id);
    }

    /** 手动热切换某位旁观者的状态（{@code null} = 恢复自动规则）。 */
    public void setSolidSpectatorOverride(ServerPlayer player, Boolean value) {
        if (player == null) {
            return;
        }
        if (value == null) {
            solidSpectatorOverride.remove(player.getUUID());
        } else {
            solidSpectatorOverride.put(player.getUUID(), value);
        }
        updateSolidSpectators();
    }

    /** 真正应用状态：记入集合 + 日志 + 刷新该玩家 HUD（客户端据此决定 noPhysics）。 */
    private void applySolidSpectator(ServerPlayer player, boolean solid) {
        UUID id = player.getUUID();
        boolean was = solidSpectators.contains(id);
        if (solid == was) {
            return;
        }
        if (solid) {
            solidSpectators.add(id);
        } else {
            solidSpectators.remove(id);
        }
        RelayMod.LOGGER.info("[RelaySurvival] 旁观者 {} → {}", player.getName().getString(),
                solid ? "无法穿墙态" : "原版旁观态");
        RelayNetworking.sendHud(player);
    }

    /**
     * 旁观者第二态规则（每 10 tick 刷新一次）：
     * <ol>
     *   <li>有手动覆盖的按覆盖来（{@code /relay debug solid on|off|auto}）；</li>
     *   <li>非感染模式 → 一律原版旁观；</li>
     *   <li>两名接力者相距 ≤ 32 格 → 所有旁观者一律"无法穿墙"（近距离交战，谁都不许飘）；</li>
     *   <li>否则看**镜头锁着谁**（v1.41.1 起的硬规则）：
     *       锁着<b>本队</b>的人 → 可以穿墙；锁着<b>对面</b>的人（任何一位，包括另一具躯体）→ 无法穿墙；</li>
     *   <li>完全没锁镜头（自己在飞）→ 退回"离哪边更近"的近似判断。</li>
     * </ol>
     * 这只改"是否与方块碰撞"，不改游戏模式——所有旁观限制照旧。
     */
    private void updateSolidSpectators() {
        if (server == null) {
            return;
        }
        boolean enabled = RelayConfig.get().solidSpectatorEnabled;
        boolean infectionMode = isInfection() && runtimes.size() >= 2;
        RelayRuntime infection = infectionMode ? runtimes.get(0) : null;
        RelayRuntime clear = infectionMode ? runtimes.get(1) : null;
        ServerPlayer infectionRunner = infection == null ? null : infection.currentRunner();
        ServerPlayer clearRunner = clear == null ? null : clear.currentRunner();
        for (ServerPlayer p : onlinePlayers()) {
            if (!enabled || !p.isSpectator()) {
                if (solidSpectators.contains(p.getUUID())) {
                    applySolidSpectator(p, false);
                }
                continue;
            }
            Boolean override = solidSpectatorOverride.get(p.getUUID());
            if (override != null) {
                applySolidSpectator(p, override);
                continue;
            }
            if (!infectionMode) {
                applySolidSpectator(p, false);
                continue;
            }
            // "我在看谁"：只看**镜头锁着的那个人属于哪一队**（v1.41.1 起是硬规则，
            // 不再用"离谁更近"来猜——以前跟着对面的非接力者（另一具躯体）会算出"离本队更近"→ 能穿墙）
            RelayRuntime cameraTeam = teamOfCamera(p);
            // "我自己属于哪队"：没在队列里（灰队/纯旁观）→ 默认按感染队视角
            RelayRuntime myTeam = runtimeOf(p);
            boolean onClearSide = myTeam != null && myTeam == clear;
            ServerPlayer own = onClearSide ? clearRunner : infectionRunner;
            ServerPlayer enemy = onClearSide ? infectionRunner : clearRunner;
            RelayRuntime ownTeam = onClearSide ? clear : infection;
            if (own == null || enemy == null) {
                applySolidSpectator(p, false);
                continue;
            }
            int closeRadius = RelayConfig.get().solidSpectatorCloseRadius;
            boolean closeCombat = closeRadius > 0
                    && own.level().dimension().equals(enemy.level().dimension())
                    && own.position().distanceTo(enemy.position()) <= closeRadius;
            if (closeCombat) {
                applyAutoSolid(p, true);
                continue;
            }
            if (cameraTeam != null) {
                // 跟着本队的人 → 可以穿墙；跟着对面的人（任何一位，包括别的躯体）→ 无法穿墙
                applyAutoSolid(p, cameraTeam != ownTeam);
                continue;
            }
            // 没锁镜头（自己在飞）：退回"离哪边更近"的近似判断
            net.minecraft.world.entity.Entity camera = p.getCamera();
            boolean locked = camera != null && camera != p;
            Vec3 ref = locked ? camera.position() : p.position();
            ResourceKey<Level> refDim = locked ? camera.level().dimension() : p.level().dimension();
            double toEnemy = refDim.equals(enemy.level().dimension())
                    ? ref.distanceTo(enemy.position()) : Double.MAX_VALUE;
            double toOwn = refDim.equals(own.level().dimension())
                    ? ref.distanceTo(own.position()) : Double.MAX_VALUE;
            applyAutoSolid(p, toEnemy < toOwn);
        }
        // 保持客户端同步：每 10 tick 把 HUD 重发给**所有旁观者**（不只是撞墙的），
        // 这样即使某次状态包被客户端漏掉，也不会停在"有时能穿墙有时不能"的旧状态。
        java.util.Set<UUID> resend = new java.util.HashSet<>(solidSpectators);
        for (ServerPlayer p : onlinePlayers()) {
            if (p.isSpectator()) {
                resend.add(p.getUUID());
            }
        }
        for (UUID id : resend) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                RelayNetworking.sendHud(p);
            }
        }
    }

    /** 设置界面改了总开关后立刻重算（不必等下一局的 10 tick 轮询）。 */
    public void refreshSolidSpectators() {
        updateSolidSpectators();
    }

    // ================================================================= 轮换无敌（v1.41.4 / 改 tick 截止 v1.41.8）
    /**
     * 轮换无敌：玩家 UUID → 无敌**截止的世界 tick**（{@link MinecraftServer#getTickCount()}）。
     *
     * <p>v1.41.8 改成"记截止 tick"而不是"每 tick 减一"：不再依赖我们自己每个 tick 减一次，
     * 也就不会因为一 tick 内被调用多次而把无敌时间悄悄吃掉（之前出现过"设 10 秒却只无敌一两秒"）。
     *
     * <p>无敌期间：**免疫一切伤害**，同时**不能攻击其他玩家**（打生物照常）。
     */
    private final java.util.Map<UUID, Integer> graceUntilTick = new java.util.HashMap<>();

    private int gameTicks() {
        return server == null ? 0 : server.getTickCount();
    }

    /** 给这名玩家挂上 {@code seconds} 秒轮换无敌（0 = 不挂；已有更长的无敌则保留更长的那个）。 */
    public void grantGrace(ServerPlayer player, int seconds) {
        if (player == null || seconds <= 0) {
            return;
        }
        int until = gameTicks() + seconds * 20;
        Integer old = graceUntilTick.get(player.getUUID());
        int finalUntil = old == null ? until : Math.max(old, until);
        graceUntilTick.put(player.getUUID(), finalUntil);
        RelayMod.LOGGER.info("[RelaySurvival] 轮换无敌：{} {} 秒（tick {} → {}，当前 tick {}）",
                player.getName().getString(), seconds, gameTicks(), finalUntil, gameTicks());
    }

    /** 这名玩家是否处于轮换无敌中。 */
    public boolean isGraceProtected(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        Integer until = graceUntilTick.get(player.getUUID());
        return until != null && gameTicks() < until;
    }

    /** 轮换无敌剩余秒数（调试/提示用；没有则 0）。 */
    public int graceSecondsLeft(ServerPlayer player) {
        if (player == null) {
            return 0;
        }
        Integer until = graceUntilTick.get(player.getUUID());
        return until == null ? 0 : Math.max(0, (until - gameTicks() + 19) / 20);
    }

    /** 清掉全部轮换无敌（整局结束 / 重开时调用）。 */
    public void clearGrace() {
        graceUntilTick.clear();
    }

    private void tickGrace() {
        if (graceUntilTick.isEmpty()) {
            return;
        }
        int now = gameTicks();
        for (ServerPlayer p : onlinePlayers()) {
            Integer until = graceUntilTick.get(p.getUUID());
            if (until != null && now >= until) {
                graceUntilTick.remove(p.getUUID());
                RelayMod.LOGGER.info("[RelaySurvival] 轮换无敌结束：{}（tick {}）",
                        p.getName().getString(), now);
            }
        }
        graceUntilTick.entrySet().removeIf(e -> now >= e.getValue());
    }

    /**
     * 自动规则要不要撞墙（v1.41.2）：<b>此刻已经卡在完整方块里就先保持可穿墙</b>，等他脱身再开。
     *
     * <p>不这么做就会"开启 → 立刻卡住 → 每 3 秒被救出 → 又被开启"无限循环：
     * 10-24 正赛日志里 22 点这一小时出现了 <b>351 次</b>「卡在完整方块里」，同一个玩家每 3 秒被传送一次。
     */
    private void applyAutoSolid(ServerPlayer player, boolean solid) {
        if (solid && isPlayerInsideFullBlock(player)) {
            applySolidSpectator(player, false);
            return;
        }
        applySolidSpectator(player, solid);
    }

    /** 头 / 身体中段 / 脚任意一处落在完整方块里（与卡墙救出的判据一致）。 */
    private boolean isPlayerInsideFullBlock(ServerPlayer player) {
        try {
            if (!(player.level() instanceof ServerLevel level)) {
                return false;
            }
            return isInsideSolidBlock(level, player.position().add(0.0, 0.01, 0.0))
                    || isInsideSolidBlock(level, player.position().add(0.0, 0.9, 0.0))
                    || isInsideSolidBlock(level, player.getEyePosition());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 这名旁观者的**旁观镜头**锁在谁身上，就按谁所属的队伍算（v1.40.7）。
     *
     * <p>旁观模式"跟随实体"只改服务端相机（{@code ServerboundTeleportToEntityPacket} → {@code setCamera}），
     * <b>不移动玩家自己的身体</b>，所以判断"他在看哪一队"必须用 {@link ServerPlayer#getCamera()}，
     * 不能用他自己的坐标。没锁人（或锁的是非玩家实体）返回 {@code null}，调用方再退回队列归属。
     */
    private RelayRuntime teamOfCamera(ServerPlayer player) {
        try {
            net.minecraft.world.entity.Entity camera = player.getCamera();
            if (camera instanceof ServerPlayer watched && watched != player) {
                return runtimeOf(watched);
            }
        } catch (Throwable ignored) {
            // 相机异常不该影响主循环
        }
        return null;
    }

    /**
     * 自动规则的"人话解释"（{@code /relay debug solid} 用）：告诉玩家他现在**为什么**是这个状态。
     *
     * <p>输出形如：{@code 自动：镜头盯着 JHJack ｜ 本队=JHJack 距离 0.0 ／ 对面=Xxx 距离 61.2 ｜
     * 离本队更近 → 可穿墙（队伍按旁观镜头判断）}。
     */
    public String describeSolidRule(ServerPlayer player) {
        if (player == null) {
            return "自动：没有玩家";
        }
        if (!RelayConfig.get().solidSpectatorEnabled) {
            return "自动：总开关已关闭 → 一律原版旁观";
        }
        if (!player.isSpectator()) {
            return "自动：你现在不是旁观者（这条规则只作用于旁观者）";
        }
        Boolean override = solidSpectatorOverride.get(player.getUUID());
        if (override != null) {
            return "自动：已被手动覆盖成 " + (override ? "撞墙" : "可穿墙") + "（/relay debug solid auto 恢复自动）";
        }
        if (!(isInfection() && runtimes.size() >= 2)) {
            return "自动：当前不是两队感染模式 → 一律原版旁观（可穿墙）";
        }
        RelayRuntime infection = runtimes.get(0);
        RelayRuntime clear = runtimes.get(1);
        ServerPlayer infectionRunner = infection.currentRunner();
        ServerPlayer clearRunner = clear.currentRunner();
        RelayRuntime cameraTeam = teamOfCamera(player);
        RelayRuntime myTeam = runtimeOf(player);
        String source;
        if (cameraTeam != null) {
            source = "旁观镜头";
        } else {
            source = myTeam != null ? "队列归属" : "默认感染队视角";
        }
        boolean onClearSide = myTeam != null && myTeam == clear;
        RelayRuntime ownTeam = onClearSide ? clear : infection;
        ServerPlayer own = onClearSide ? clearRunner : infectionRunner;
        ServerPlayer enemy = onClearSide ? infectionRunner : clearRunner;
        if (own == null || enemy == null) {
            return "自动：缺少接力者（感染=" + nameOrDash(infectionRunner) + "，通关=" + nameOrDash(clearRunner)
                    + "）→ 原版旁观";
        }
        net.minecraft.world.entity.Entity camera = player.getCamera();
        boolean locked = camera != null && camera != player;
        Vec3 ref = locked ? camera.position() : player.position();
        ResourceKey<Level> refDim = locked ? camera.level().dimension() : player.level().dimension();
        double toEnemy = refDim.equals(enemy.level().dimension())
                ? ref.distanceTo(enemy.position()) : Double.MAX_VALUE;
        double toOwn = refDim.equals(own.level().dimension())
                ? ref.distanceTo(own.position()) : Double.MAX_VALUE;
        double between = own.level().dimension().equals(enemy.level().dimension())
                ? own.position().distanceTo(enemy.position()) : -1.0;
        StringBuilder sb = new StringBuilder("自动：");
        sb.append(locked ? "镜头盯着 " + camera.getName().getString() : "没锁镜头（按你自己的身体位置算）");
        sb.append(" ｜ 本队=").append(own.getName().getString()).append(" 距离 ").append(describeDistance(toOwn));
        sb.append(" ／ 对面=").append(enemy.getName().getString()).append(" 距离 ").append(describeDistance(toEnemy));
        int closeRadius = RelayConfig.get().solidSpectatorCloseRadius;
        if (closeRadius > 0 && between >= 0 && between <= closeRadius) {
            sb.append(" ｜ 两接力者相距 ").append(describeDistance(between))
                    .append(" 格 ≤").append(closeRadius).append(" → 强制撞墙");
        } else if (cameraTeam != null) {
            sb.append(" ｜ ").append(cameraTeam == ownTeam ? "跟着本队 → 可穿墙" : "跟着对面 → 撞墙");
        } else {
            sb.append(" ｜ ").append(toEnemy < toOwn ? "离对面更近 → 撞墙" : "离本队更近 → 可穿墙");
        }
        sb.append("（队伍按").append(source).append("判断）");
        return sb.toString();
    }

    private static String nameOrDash(ServerPlayer player) {
        return player == null ? "—" : player.getName().getString();
    }

    private static String describeDistance(double distance) {
        if (distance == Double.MAX_VALUE || distance < 0) {
            return "∞";
        }
        return String.format(java.util.Locale.ROOT, "%.1f", distance) + " 格";
    }

    /**
     * 「无法穿墙」的旁观者如果卡在方块里（主要是**头部卡墙**，也包括脚部），
     * 直接传送到**最近的非旁观玩家**旁边（同维度优先，落点用 findSafeStand 找可站立格）。
     *
     * <p>因为第二态是"有碰撞"的，一旦在开启瞬间或地形变化后卡进方块，玩家自己走不出来，
     * 这里做一次救出；每 10 tick 检查一次。
     */
    /** 近期救出记录：避免"碰撞没生效时每 10 tick 被反复传送"（每个玩家 3 秒最多救一次）。 */
    private final java.util.Map<UUID, Long> lastRescueAt = new java.util.HashMap<>();

    private void rescueStuckSolidSpectators() {
        if (server == null || solidSpectators.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (UUID id : new ArrayList<>(solidSpectators)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null || !p.isSpectator()) {
                continue;
            }
            if (!(p.level() instanceof ServerLevel level)) {
                continue;
            }
            // 取样点：脚（抬高 1cm，躲开"正好站在方块顶面"的浮点边界）、身体中段、眼睛
            boolean feetStuck = isInsideSolidBlock(level, p.position().add(0.0, 0.01, 0.0));
            boolean bodyStuck = isInsideSolidBlock(level, p.position().add(0.0, 0.9, 0.0));
            boolean headStuck = isInsideSolidBlock(level, p.getEyePosition());
            if (!headStuck && !feetStuck && !bodyStuck) {
                continue;
            }
            Long last = lastRescueAt.get(id);
            if (last != null && now - last < 3000L) {
                continue;   // 刚救过，别来回传送
            }
            ServerPlayer target = nearestSurvivor(p);
            if (target == null) {
                continue;
            }
            try {
                ServerLevel targetLevel = target.level() instanceof ServerLevel sl ? sl : level;
                Vec3 safe = findSafeStand(targetLevel, target.blockPosition());
                RelaySupport.teleport(p, targetLevel, safe != null ? safe : target.position());
                lastRescueAt.put(id, now);
                RelayMod.LOGGER.info("[RelaySurvival] 旁观者 {} 卡在完整方块里（头={} 身={} 脚={}），已传送到 {} 身边",
                        p.getName().getString(), headStuck, bodyStuck, feetStuck, target.getName().getString());
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 救出卡墙旁观者失败", t);
            }
        }
    }

    /**
     * 这个坐标是否位于**完整方块**内（用于「卡墙」判定）。
     *
     * <p>只认碰撞形状是完整立方体的方块（{@code isCollisionShapeFullBlock}）：
     * 台阶、楼梯、栅栏、栏杆、雪层、地毯、耕地、箱子、炼药锅等不完整方块里站着是正常的，
     * 绝不能判成卡墙——之前用"包围盒尺寸"判断，楼梯（1×1×1）和栅栏（1×1.5×1）会被误判。
     */
    private boolean isInsideSolidBlock(ServerLevel level, Vec3 pos) {
        try {
            net.minecraft.core.BlockPos blockPos = net.minecraft.core.BlockPos.containing(pos);
            return level.getBlockState(blockPos).isCollisionShapeFullBlock(level, blockPos);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 距离该玩家最近的非旁观、未死亡玩家。
     *
     * <p>同维度优先（按坐标距离）；**本维度没有任何生存玩家时跨维度兜底**取一位。
     *
     * <p>v1.45.0 修 bug：旧实现把跨维度距离记成 {@code Double.MAX_VALUE} 后与初始
     * {@code bestDistance = Double.MAX_VALUE} 比较，{@code MAX < MAX} 恒为 false，
     * 于是"本维度没有生存玩家"时永远返回 {@code null}（Bingo 牵引 / 卡墙救出都受影响）。
     */
    private ServerPlayer nearestSurvivor(ServerPlayer player) {
        if (player == null) {
            return null;
        }
        ServerPlayer bestSameDim = null;
        double bestDistance = Double.MAX_VALUE;
        ServerPlayer crossDimFallback = null;
        for (ServerPlayer other : onlinePlayers()) {
            if (other == player || other.isSpectator() || other.isDeadOrDying()) {
                continue;
            }
            if (other.level().dimension().equals(player.level().dimension())) {
                double distance = player.position().distanceToSqr(other.position());
                if (distance < bestDistance) {
                    bestDistance = distance;
                    bestSameDim = other;
                }
            } else if (crossDimFallback == null) {
                // 跨维度距离没有意义：只记一个兜底候选（第一个遇到的）
                crossDimFallback = other;
            }
        }
        return bestSameDim != null ? bestSameDim : crossDimFallback;
    }

    /** 这个维度属于哪支队伍的世界（找不到返回 null）。 */
    public RelayRuntime worldOf(ResourceKey<Level> dimension) {
        for (RelayRuntime rt : runtimes) {
            if (rt.containsDimension(dimension)) {
                return rt;
            }
        }
        return null;
    }

    // ================================================================= 传送门 / 重生维度映射

    /**
     * 重生回退维度的修正：本队玩家在床/重生锚失效时，回退目标要从"原版主世界"改到"本队主世界"。
     * 其他情况（有效床/重生锚等）原样返回。
     */
    public net.minecraft.world.level.portal.TeleportTransition remapRespawnDimension(
            ServerPlayer player, net.minecraft.world.level.portal.TeleportTransition original) {
        if (server == null || player == null || original == null) {
            return original;
        }
        RelayRuntime rt = runtimeOf(player);
        if (rt == null || rt.overworldDim().equals(Level.OVERWORLD)) {
            return original;   // 队伍 1 或不在队列：保持原版行为
        }
        ResourceKey<Level> target = original.newLevel().dimension();
        if (!target.equals(Level.OVERWORLD)) {
            return original;   // 目标已经是本队维度（例如本队的床/重生锚）
        }
        ServerLevel teamLevel = server.getLevel(rt.overworldDim());
        if (teamLevel == null) {
            return original;
        }
        RelayMod.LOGGER.info("[RelaySurvival] {} 的重生回退由原版主世界改到 {}",
                player.getName().getString(), rt.overworldDim().identifier());
        return new net.minecraft.world.level.portal.TeleportTransition(teamLevel,
                original.position(), original.deltaMovement(), original.yRot(), original.xRot(),
                original.postTeleportTransition());
    }

    /**
     * 队伍维度识别：{@code relay_survival:teamN_overworld / teamN_the_nether / teamN_the_end}。
     * 这个映射**不依赖游戏是否在运行**（重启后、经典模式下同样有效）。
     */
    private static final java.util.regex.Pattern TEAM_DIMENSION =
            java.util.regex.Pattern.compile("^team(\\d+)_(overworld|the_nether|the_end)$");

    private static final String TEAM_NAMESPACE = "relay_survival";

    /** 维度 ID 是否是队伍维度；是则返回 teamN 前缀（如 "team2"），否则 null。 */
    private static String teamPrefixOf(ResourceKey<Level> dim) {
        if (dim == null) {
            return null;
        }
        Identifier id = dim.identifier();
        if (!TEAM_NAMESPACE.equals(id.getNamespace())) {
            return null;
        }
        var matcher = TEAM_DIMENSION.matcher(id.getPath());
        return matcher.matches() ? "team" + matcher.group(1) : null;
    }

    /** 维度 ID 的类别：overworld / the_nether / the_end；不是队伍维度返回 null。 */
    private static String teamKindOf(ResourceKey<Level> dim) {
        if (dim == null) {
            return null;
        }
        Identifier id = dim.identifier();
        if (!TEAM_NAMESPACE.equals(id.getNamespace())) {
            return null;
        }
        var matcher = TEAM_DIMENSION.matcher(id.getPath());
        return matcher.matches() ? matcher.group(2) : null;
    }

    private static ResourceKey<Level> teamDimension(String prefix, String kind) {
        return ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                Identifier.fromNamespaceAndPath(TEAM_NAMESPACE, prefix + "_" + kind));
    }

    /**
     * 把传送门的目标维度映射到"来源维度所属队伍"的对应维度：
     * <pre>
     * 队伍N主世界 → 队伍N下界 / 队伍N末地
     * 队伍N下界   → 队伍N主世界
     * 队伍N末地   → 队伍N主世界
     * </pre>
     * 队伍 1（原版三维度）映射结果与原版一致。
     *
     * <p>优先用**运行中的队伍**（挑战赛的队伍可能不从 team2 开始），再退回
     * **按维度 ID 结构**映射 —— 没开局 / 已结束 / 重启后 / 经典模式下同样生效。
     */
    public ResourceKey<Level> mapPortalTarget(ResourceKey<Level> from, ResourceKey<Level> requested) {
        if (from == null || requested == null) {
            return requested;
        }
        for (RelayRuntime rt : runtimes) {
            if (from.equals(rt.overworldDim())) {
                if (requested.equals(Level.NETHER)) {
                    return rt.netherDim();
                }
                if (requested.equals(Level.END)) {
                    return rt.endDim();
                }
            } else if (from.equals(rt.netherDim()) || from.equals(rt.endDim())) {
                // 从本队下界/末地回来。注意：原版不认识自定义维度，会把"本队下界"当成主世界类维度，
                // 于是算出目标 = 下界（而不是主世界）；所以这里**任何**原版目标都回本队主世界。
                return rt.overworldDim();
            }
        }
        String prefix = teamPrefixOf(from);
        String kind = teamKindOf(from);
        if (prefix != null && kind != null) {
            if ("overworld".equals(kind)) {
                if (requested.equals(Level.NETHER)) {
                    return teamDimension(prefix, "the_nether");
                }
                if (requested.equals(Level.END)) {
                    return teamDimension(prefix, "the_end");
                }
            } else {
                return teamDimension(prefix, "overworld");
            }
        }
        return requested;
    }

    /**
     * 该维度是否属于某个队伍的主世界/下界（用于放行"点火成门"）。
     * 末地类维度返回 false —— 保持原版"末地不能点下界门"的行为。
     *
     * <p>不依赖游戏是否在进行：维度 ID 形如 {@code relay_survival:teamN_overworld|teamN_the_nether} 即放行。
     */
    public boolean isTeamPortalDimension(ResourceKey<Level> dim) {
        if (dim == null || dim.equals(Level.END)) {
            return false;
        }
        if (dim.equals(Level.OVERWORLD) || dim.equals(Level.NETHER)) {
            return true;
        }
        for (RelayRuntime rt : runtimes) {
            if (dim.equals(rt.endDim())) {
                return false;
            }
            if (dim.equals(rt.overworldDim()) || dim.equals(rt.netherDim())) {
                return true;
            }
        }
        String kind = teamKindOf(dim);
        return kind != null && !"the_end".equals(kind);
    }

    /**
     * 启动自检：确认传送门 Mixin 真的生效（反射调用原版私有的 {@code BaseFireBlock#inPortalDimension}）。
     * 原版对自定义维度返回 false；我们的 Mixin 会让它变成 true。
     */
    public void logPortalMixinSelfCheck() {
        if (server == null) {
            return;
        }
        try {
            var method = net.minecraft.world.level.block.BaseFireBlock.class
                    .getDeclaredMethod("inPortalDimension", Level.class);
            method.setAccessible(true);
            ResourceKey<Level> teamOverworld = teamDimension("team2", "overworld");
            ServerLevel teamLevel = server.getLevel(teamOverworld);
            if (teamLevel == null) {
                RelayMod.LOGGER.warn("[RelaySurvival] 传送门自检：维度 {} 未加载（数据包未生效？）", teamOverworld.identifier());
                return;
            }
            boolean allowed = (boolean) method.invoke(null, teamLevel);
            RelayMod.LOGGER.info("[RelaySurvival] 传送门自检：{} 点火放行={}（原版应为 false；true = Mixin 已生效）",
                    teamOverworld.identifier(), allowed);
            RelayMod.LOGGER.info("[RelaySurvival] 映射自检：{} + 下界门 → {}",
                    teamOverworld.identifier(),
                    mapPortalTarget(teamOverworld, Level.NETHER).identifier());
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 传送门自检失败", t);
        }
    }

    /**
     * 开服时初始化两条 gamerule：
     * <ul>
     *   <li>{@code spectatorsGenerateChunks} = false（旁观模式不加载区块）</li>
     *   <li>{@code immediateRespawn} = <b>false</b>（保留死亡界面：感染模式的重生冷却需要它，
     *       否则客户端会自动复活，玩家会卡在"假死"（原地不动、血量 0、看不到死亡界面））</li>
     * </ul>
     */
    public void applyServerGameRules() {
        if (server == null) {
            return;
        }
        try {
            var rules = server.getGameRules();
            var type = net.minecraft.world.level.gamerules.GameRules.SPECTATORS_GENERATE_CHUNKS;
            var respawn = net.minecraft.world.level.gamerules.GameRules.IMMEDIATE_RESPAWN;
            if (Boolean.TRUE.equals(rules.get(type))) {
                rules.set(type, false, server);
            }
            // 默认开立即重生（普通/竞速模式用；感染模式开局时会关掉）
            if (Boolean.FALSE.equals(rules.get(respawn))) {
                rules.set(respawn, true, server);
            }
            RelayMod.LOGGER.info("[RelaySurvival] gamerule 已初始化：spectatorsGenerateChunks={} immediateRespawn={}",
                    rules.get(type), rules.get(respawn));
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 设置 gamerule 失败", t);
        }
    }

    /** 启动自检：{@code minecraft:mannequin} 能否正常生成（等待期替身用）。 */
    public void logMannequinSelfCheck() {
        if (server == null) {
            return;
        }
        try {
            ServerLevel level = server.overworld();
            var mannequin = net.minecraft.world.entity.decoration.Mannequin.create(
                    net.minecraft.world.entity.EntityTypes.MANNEQUIN, level);
            if (mannequin == null) {
                RelayMod.LOGGER.warn("[RelaySurvival] 替身自检：Mannequin.create 返回 null（实体被禁用？）");
                return;
            }
            var pos = level.getRespawnData().pos();
            mannequin.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
            mannequin.addTag(com.jhjack.relay.game.RelayRuntime.WAIT_MARKER_TAG);
            level.addFreshEntity(mannequin);
            boolean spawned = !mannequin.isRemoved();
            mannequin.discard();
            RelayMod.LOGGER.info("[RelaySurvival] 替身自检：minecraft:mannequin 可正常生成={}", spawned);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 替身自检失败（等待期替身可能不可用）", t);
        }
    }

    /** 清理上次运行残留的"等待期替身"（防止服务器重启后留下孤儿假人）。 */
    public void cleanupStaleWaitMarkers() {
        int removed = sweepWaitMarkers();
        if (removed > 0) {
            broadcast(Component.literal("检测到上次残留的替身假人 " + removed
                            + " 个，已清理（上一局的接力状态不会跨重启保留，请用 /relay start 重新开局）")
                    .withStyle(ChatFormatting.YELLOW));
        }
    }

    /**
     * 扫一遍所有维度已加载的实体，删掉带"替身"标记的假人。
     *
     * @return 删掉的个数
     */
    public int sweepWaitMarkers() {
        if (server == null) {
            return 0;
        }
        int removed = 0;
        try {
            for (ServerLevel level : server.getAllLevels()) {
                for (net.minecraft.world.entity.Entity entity : level.getAllEntities()) {
                    if (entity.entityTags().contains(com.jhjack.relay.game.RelayRuntime.WAIT_MARKER_TAG)) {
                        entity.discard();
                        removed++;
                    }
                }
            }
            if (removed > 0) {
                RelayMod.LOGGER.info("[RelaySurvival] 已清理 {} 个残留的替身标记", removed);
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 清理替身标记失败", t);
        }
        return removed;
    }

    /** 任意一支队伍在等待（掉线）→ 整个世界 tick freeze。 */
    private void applyGlobalFreeze() {        boolean shouldFreeze = isWaiting();
        setFrozen(shouldFreeze);
    }

    private void setFrozen(boolean frozen) {
        if (server == null) {
            return;
        }
        try {
            if (server.tickRateManager().isFrozen() != frozen) {
                server.tickRateManager().setFrozen(frozen);
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] tick freeze 切换失败", t);
        }
    }

    public List<ServerPlayer> onlinePlayers() {
        return server == null ? List.of() : server.getPlayerList().getPlayers();
    }

    // ================================================================= 事件路由

    public void onBlockBroken(ServerPlayer player) {
        RelayRuntime rt = runtimeOf(player);
        if (rt != null) {
            rt.onBlockBroken(player);
        }
    }

    public void onUseBlockItem(ServerPlayer player, net.minecraft.core.BlockPos clicked,
                               net.minecraft.core.Direction face) {
        RelayRuntime rt = runtimeOf(player);
        if (rt != null) {
            rt.onUseBlockItem(player, clicked, face);
        }
    }

    /**
     * 攻击了某个实体（{@code "不准攻击任何生物"} 任务用）。
     *
     * <p>只对**生物**（LivingEntity）生效：船、矿车、盔甲架之外的普通实体可以随便打。
     */
    public void onAttack(ServerPlayer player, net.minecraft.world.entity.Entity target) {
        RelayRuntime rt = runtimeOf(player);
        if (rt != null) {
            rt.onAttack(player, target);
        }
    }

    public void onDamaged(ServerPlayer player) {
        RelayRuntime rt = runtimeOf(player);
        if (rt != null) {
            rt.onDamaged(player);
        }
    }

    public void onItemDropped(ServerPlayer player) {
        RelayRuntime rt = runtimeOf(player);
        if (rt != null) {
            rt.onItemDropped(player);
        }
    }

    /** 与猪灵完成一次交易（任务 #46 计数）。 */
    public void onPiglinTrade(ServerPlayer player) {
        RelayRuntime rt = runtimeOf(player);
        if (rt != null) {
            rt.onPiglinTrade(player);
        }
    }

    public void onKill(net.minecraft.world.entity.Entity killer,
                       net.minecraft.world.entity.LivingEntity killed) {
        if (killer instanceof ServerPlayer player) {
            RelayRuntime rt = runtimeOf(player);
            if (rt != null) {
                rt.onKill(killer, killed);
            }
        }
    }

    public void onPlayerChangedLevel(ServerPlayer player) {
        RelayRuntime rt = runtimeOf(player);
        if (rt != null) {
            rt.onPlayerChangedLevel(player);
        }
        RelayNetworking.sendHud(player);
    }

    /** 末影龙死亡：判定是哪支队伍的末影龙，记录胜负。 */
    public void onDragonKilled(ServerLevel level) {
        if (level == null) {
            return;
        }
        // Bingo 模式：结束条件是"某队完成 Bingo"，击杀末影龙只当中立事件，不影响胜负（v1.42.0）
        if (isBingo()) {
            broadcast(Component.literal("🐉 末影龙被击败（Bingo 模式仍以完成 Bingo 卡为胜利条件）")
                    .withStyle(ChatFormatting.GRAY));
            return;
        }
        for (RelayRuntime rt : runtimes) {
            if (level.dimension().equals(rt.endDim())) {
                if (winningTeam < 0) {
                    winningTeam = rt.teamIndex();
                    broadcast(Component.literal("★★★ " + rt.teamName()
                            + " 率先击败了末影龙，赢得挑战赛！ ★★★").withStyle(ChatFormatting.GOLD));
                } else {
                    broadcast(Component.literal(rt.teamName() + " 也击败了自己的末影龙")
                            .withStyle(ChatFormatting.GOLD));
                }
                rt.onTeamDragonKilled();
                if (isInfection()) {
                    // 感染模式：通关队击杀末影龙 = 通关者获胜（蓝字 + 挑战完成音效）
                    announceWinner(true);
                }
                if (!isChallenge()) {
                    // 经典模式 / 感染模式：杀龙即整局结束
                    stopGame("末影龙已被击败");
                }
                return;
            }
        }
    }

    // ================================================================= 玩家进出

    public void onPlayerJoin(ServerPlayer player) {
        if (player == null) {
            return;
        }
        // 同样是线程保险：进服事件正常在主线程，若不在就转过去（HUD/传送/切模式都不能跨线程）
        if (server != null && !server.isSameThread()) {
            server.execute(() -> onPlayerJoin(player));
            return;
        }
        // HUD/提示都是装饰性的：任何异常都不允许打断进服流程
        try {
            handlePlayerJoin(player);
        } catch (Throwable t) {
            RelayMod.LOGGER.error("[RelaySurvival] 处理 {} 进服时出错（已忽略，不影响进服）",
                    player != null ? player.getName().getString() : "?", t);
        }
    }

    private void handlePlayerJoin(ServerPlayer player) {
        RelayRuntime rt = runtimeOf(player);
        if (rt != null) {
            rt.onPlayerJoin(player);
            return;
        }
        // 不在任何队伍：旁观 + 点击加入按钮
        if (!isRunning()) {
            return;
        }
        if (RelayConfig.get().forceSpectatorForOthers) {
            player.setGameMode(GameType.SPECTATOR);
        }
        Component message = Component.literal("你现在是旁观者。").withStyle(ChatFormatting.GRAY);
        if (isChallenge()) {
            message = message.copy().append(Component.literal(" 选择要加入的队伍：").withStyle(ChatFormatting.GRAY));
            for (RelayRuntime team : runtimes) {
                message = message.copy().append(teamJoinButton(team));
            }
        } else {
            message = message.copy().append(RelayRuntime.joinQueueButton());
        }
        player.sendSystemMessage(message);
        RelayNetworking.sendHud(player);
    }

    /** "[加入红队]" 按钮：点击执行 /relayjoin &lt;队伍序号&gt;。 */
    public static Component teamJoinButton(RelayRuntime team) {
        return Component.literal(" [加入" + team.teamName() + "]")
                .withStyle(net.minecraft.network.chat.Style.EMPTY
                        .withColor(team.teamColor())
                        .withBold(true)
                        .withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand(
                                "/relayjoin " + (team.teamIndex() + 1)))
                        .withHoverEvent(new net.minecraft.network.chat.HoverEvent.ShowText(
                                Component.literal("加入" + team.teamName() + "队尾"))));
    }

    /**
     * 玩家掉线。
     *
     * <p><b>注意线程</b>：Fabric 的 {@code ServerPlayConnectionEvents.DISCONNECT} 是在 <b>Netty 线程</b>
     * 触发的，而这里要做的事（生成替身实体、冻结 tick、播报、切游戏模式）全都必须回主线程。
     * 之前直接在 Netty 线程里改世界，会把服务器搞成"实体不 tick / 区块不加载 / 谁都进不来"的状态。
     */
    public void onPlayerDisconnect(ServerPlayer player) {
        if (player == null) {
            return;
        }
        final String name = player.getName().getString();
        if (server != null && !server.isSameThread()) {
            // 离线前先把"旁观镜像"的物品栏写回去（纯内存写，不能再发包）
            SpectatorMirror.restoreSilently(player);
            RelayMod.LOGGER.info("[RelaySurvival] 掉线事件在非主线程（{}），已转到主线程处理：{}",
                    Thread.currentThread().getName(), name);
            server.execute(() -> handlePlayerDisconnect(player));
            return;
        }
        handlePlayerDisconnect(player);
    }

    /** 主线程上的掉线处理。 */
    private void handlePlayerDisconnect(ServerPlayer player) {
        try {
            SpectatorMirror.restore(player);
            RelayRuntime rt = runtimeOf(player);
            if (rt != null) {
                rt.onPlayerDisconnect(player);
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.error("[RelaySurvival] 处理 {} 掉线时出错（已忽略）",
                    player != null ? player.getName().getString() : "?", t);
        }
    }

    // ================================================================= 队列

    /**
     * 确保 4 个计分板队伍存在（{@code relay_red/blue/green/yellow}，带颜色与队名）。
     * 世界加载后就调用，这样管理员可以**开局前**用原版 {@code /team join} 先分好队，
     * {@code /relay challenge} 会直接沿用。
     */
    public void ensureScoreboardTeams() {
        if (server == null) {
            return;
        }
        try {
            var scoreboard = server.getScoreboard();
            String[] names = {"relay_red", "relay_blue", "relay_green", "relay_yellow", SPECTATOR_TEAM};
            String[] labels = {"红队", "蓝队", "绿队", "黄队", "灰队（旁观·不参与接力）"};
            net.minecraft.world.scores.TeamColor[] colors = {
                    net.minecraft.world.scores.TeamColor.RED,
                    net.minecraft.world.scores.TeamColor.BLUE,
                    net.minecraft.world.scores.TeamColor.GREEN,
                    net.minecraft.world.scores.TeamColor.YELLOW,
                    net.minecraft.world.scores.TeamColor.GRAY
            };
            int created = 0;
            for (int i = 0; i < names.length; i++) {
                var team = scoreboard.getPlayerTeam(names[i]);
                if (team == null) {
                    team = scoreboard.addPlayerTeam(names[i]);
                    created++;
                }
                team.setColor(java.util.Optional.of(colors[i]));
                team.setDisplayName(Component.literal(labels[i]));
            }
            if (created > 0) {
                RelayMod.LOGGER.info("[RelaySurvival] 已创建 {} 个计分板队伍"
                                + "（relay_red/blue/green/yellow + relay_gray），"
                                + "可用 /team join relay_red <玩家> 预先分队；"
                                + "灰队成员在 /relay start 时不参与接力", created);
            }
            var gray = scoreboard.getPlayerTeam(SPECTATOR_TEAM);
            RelayMod.LOGGER.info("[RelaySurvival] 灰队自检：存在={} 颜色={} 成员={} ｜ /relay start 时不参与接力",
                    gray != null,
                    gray != null && gray.getColor().isPresent() ? gray.getColor().get() : "-",
                    gray != null ? gray.getPlayers().size() : 0);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 创建计分板队伍失败", t);
        }
    }

    /** 灰队（旁观队）：成员在开局时<b>不参与接力</b>，只当旁观者；颜色为灰色。 */
    public static final String SPECTATOR_TEAM = "relay_gray";
    /** 命令参数解析里代表“灰队/旁观”的特殊序号（避免和 5+ 队 Bingo 的第 5 队冲突）。 */
    public static final int SPECTATOR_TEAM_INDEX = Integer.MAX_VALUE;

    /**
     * 过滤掉"不参与接力"的灰队成员，并把他们切成旁观。
     * 开局（{@code /relay start}、设置界面、/relay challenge）都会先过这一层。
     */
    public List<ServerPlayer> participantsOf(List<ServerPlayer> players) {
        List<ServerPlayer> out = new ArrayList<>();
        List<ServerPlayer> watchers = new ArrayList<>();
        for (ServerPlayer p : players) {
            if (p != null && SPECTATOR_TEAM.equals(scoreboardTeamOf(p))) {
                watchers.add(p);
            } else if (p != null) {
                out.add(p);
            }
        }
        if (!watchers.isEmpty() && RelayConfig.get().forceSpectatorForOthers) {
            for (ServerPlayer p : watchers) {
                try {
                    if (p.gameMode() != GameType.SPECTATOR) {
                        p.setGameMode(GameType.SPECTATOR);
                    }
                } catch (Throwable t) {
                    RelayMod.LOGGER.warn("[RelaySurvival] 灰队成员切旁观失败", t);
                }
            }
        }
        if (!watchers.isEmpty()) {
            StringBuilder names = new StringBuilder();
            for (ServerPlayer p : watchers) {
                if (names.length() > 0) {
                    names.append(' ');
                }
                names.append(p.getName().getString());
            }
            broadcast(Component.literal("灰队成员不参与接力，作为旁观者：" + names)
                    .withStyle(ChatFormatting.GRAY));
        }
        return out;
    }

    /** 把玩家放进灰队（= 退出接力，只当旁观者）：{@code /relayjoin 5}、{@code /relay team <玩家> 灰}。 */
    public boolean moveToSpectatorTeam(ServerPlayer player) {
        if (server == null || player == null) {
            return false;
        }
        boolean wasInQueue = removeFromQueue(player.getName().getString());
        if (isBingo() && !wasInQueue) {
            com.jhjack.relay.bingo.BingoAdapter.removePlayerFromTeams(player.getUUID());
        }
        try {
            var scoreboard = server.getScoreboard();
            var team = scoreboard.getPlayerTeam(SPECTATOR_TEAM);
            if (team == null) {
                team = scoreboard.addPlayerTeam(SPECTATOR_TEAM);
                team.setColor(java.util.Optional.of(net.minecraft.world.scores.TeamColor.GRAY));
                team.setDisplayName(Component.literal("灰队（旁观·不参与接力）"));
            }
            scoreboard.addPlayerToTeam(player.getScoreboardName(), team);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 加入灰队失败", t);
            return false;
        }
        if (isRunning() && RelayConfig.get().forceSpectatorForOthers) {
            player.setGameMode(GameType.SPECTATOR);
        }
        broadcast(Component.literal(player.getName().getString() + " 加入灰队：本局只当旁观者，不参与接力")
                .withStyle(ChatFormatting.GRAY));
        RelayNetworking.broadcastHud();
        return true;
    }

    /** 加入队尾；挑战赛加入人数最少的一队。 */
    public boolean addToQueue(ServerPlayer player) {
        return addToQueue(player, -1);
    }

    /**
     * 加入队尾。
     *
     * @param teamIndex 指定队伍序号（0–N-1）；-1 = 自动（挑战赛挑人最少的队，其余模式进默认队）
     */
    public boolean addToQueue(ServerPlayer player, int teamIndex) {
        if (teamIndex == SPECTATOR_TEAM_INDEX) {
            return moveToSpectatorTeam(player);
        }
        if (runtimes.isEmpty() || player == null || isInQueue(player)) {
            return false;
        }
        // 显式指定了队伍序号时必须落在当前队伍范围内，不能静默回退到别的队
        if (teamIndex >= runtimes.size()) {
            return false;
        }
        RelayRuntime target = teamIndex >= 0
                ? runtimes.get(teamIndex)
                : (isChallenge() ? smallestTeam() : primary());
        boolean ok = target.addToQueue(player);
        if (ok && isBingo()) {
            syncBingoTeam(player, target);
        }
        return ok;
    }

    /**
     * Bingo 模式：把玩家同步到该 relay 队对应的 Bingo 队伍（v1.42.3）。
     *
     * <p>Bingo 2.15.1 没有 {@code /bingo join}，只能反射改队伍成员；失败时明确提示没有同步过去。
     */
    private void syncBingoTeam(ServerPlayer player, RelayRuntime target) {
        String bingoTeamId = target == null ? null : target.bingoTeamId();
        if (bingoTeamId == null) {
            player.sendSystemMessage(Component.literal("这支 relay 队伍没有关联 Bingo 队伍，只加入到接力队列")
                    .withStyle(ChatFormatting.GRAY));
            return;
        }
        boolean ok = com.jhjack.relay.bingo.BingoAdapter.setPlayerTeam(
                player.getUUID(), player.getName().getString(), bingoTeamId);
        if (ok) {
            player.sendSystemMessage(Component.literal("Bingo 队伍已同步为 " + target.teamName()
                            + "（" + bingoTeamId + "）")
                    .withStyle(ChatFormatting.GREEN));
            RelayMod.LOGGER.info("[RelaySurvival] Bingo 队伍同步：{} → {}（授权成功）",
                    player.getName().getString(), bingoTeamId);
        } else {
            player.sendSystemMessage(Component.literal("⚠ 没能改 Bingo 队伍（当前版本没有可脚本化的入队接口）："
                            + "接力队列已加入，但 Bingo 卡进度可能不计入 " + target.teamName()
                            + "；需要玩家自己用 /bingo book 选队")
                    .withStyle(ChatFormatting.YELLOW));
            RelayMod.LOGGER.warn("[RelaySurvival] Bingo 队伍同步失败：{} → {}", player.getName().getString(), bingoTeamId);
        }
    }

    private RelayRuntime smallestTeam() {
        RelayRuntime smallest = runtimes.get(0);
        for (RelayRuntime rt : runtimes) {
            if (rt.order().size() < smallest.order().size()) {
                smallest = rt;
            }
        }
        return smallest;
    }

    /**
     * 跳过当前回合。
     *
     * @param teamIndex ≥0 时只跳这一支队伍（-1 = 所有队伍）
     */
    public void skipTurn(int teamIndex) {
        if (runtimes.isEmpty()) {
            broadcast(Component.literal("当前没有进行中的接力（服务器重启后不会保留上一局），请用 /relay start 开局")
                    .withStyle(ChatFormatting.YELLOW));
            return;
        }
        if (isWaiting()) {
            skipWait();
            return;
        }
        if (teamIndex >= 0) {
            if (teamIndex >= runtimes.size()) {
                broadcast(Component.literal("没有第 " + (teamIndex + 1) + " 支队伍").withStyle(ChatFormatting.RED));
                return;
            }
            runtimes.get(teamIndex).skipTurn();
            return;
        }
        for (RelayRuntime rt : runtimes) {
            rt.skipTurn();
        }
    }

    /** 换回上一位接力者；teamIndex ≥0 时只处理该队（-1 = 所有队伍）。 */
    public void switchToPreviousRunner(int teamIndex) {
        if (runtimes.isEmpty()) {
            broadcast(Component.literal("当前没有进行中的接力，请用 /relay start 开局")
                    .withStyle(ChatFormatting.YELLOW));
            return;
        }
        if (teamIndex >= 0) {
            if (teamIndex >= runtimes.size()) {
                broadcast(Component.literal("没有第 " + (teamIndex + 1) + " 支队伍").withStyle(ChatFormatting.RED));
                return;
            }
            if (!runtimes.get(teamIndex).switchToPreviousRunner("换回上一位接力者")) {
                broadcast(Component.literal("换回失败：没有上一位在线的接力者").withStyle(ChatFormatting.RED));
            }
            return;
        }
        boolean any = false;
        for (RelayRuntime rt : runtimes) {
            if (rt.switchToPreviousRunner("换回上一位接力者")) {
                any = true;
            }
        }
        if (!any) {
            broadcast(Component.literal("换回失败：没有上一位在线的接力者").withStyle(ChatFormatting.RED));
        }
    }

    /** 换回上一位接力者（所有队伍）。 */
    public void switchToPreviousRunner() {
        switchToPreviousRunner(-1);
    }

    /** 把某位玩家在队列里向前/向后挪一位（{@code delta=-1} 向前，{@code +1} 向后）。 */
    public boolean moveInQueue(String name, int delta) {
        for (RelayRuntime rt : runtimes) {
            for (PlayerStats st : rt.stats().values()) {
                if (st.name.equalsIgnoreCase(name)) {
                    return rt.moveInQueue(name, delta);
                }
            }
        }
        return false;
    }

    public boolean removeFromQueue(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        for (RelayRuntime rt : runtimes) {
            // 先记下这名玩家 UUID（大小写不敏感，且离线玩家也要同步移出 Bingo），再交给 runtime 删除
            UUID removedId = null;
            ServerPlayer online = server == null ? null : server.getPlayerList().getPlayerByName(name);
            if (online != null && rt.isInQueue(online)) {
                removedId = online.getUUID();
            } else {
                for (var entry : rt.stats().entrySet()) {
                    if (name.equalsIgnoreCase(entry.getValue().name)) {
                        removedId = entry.getKey();
                        break;
                    }
                }
            }
            if (rt.removeFromQueue(name)) {
                if (isBingo() && removedId != null) {
                    // 从接力队列移除 → 同时从所有 Bingo 队伍里移除，避免"人不在接力里还能给队伍攒进度"
                    boolean ok = com.jhjack.relay.bingo.BingoAdapter.removePlayerFromTeams(removedId);
                    broadcast(Component.literal(name + " 已移出接力队列"
                                    + (ok ? "，并从 Bingo 队伍移除" : "（Bingo 队伍未能移除，需在 Bingo 里手动处理）"))
                            .withStyle(ok ? ChatFormatting.GRAY : ChatFormatting.YELLOW));
                }
                return true;
            }
        }
        return false;
    }

    /** 把玩家挪到指定队伍（/relay team）。{@code SPECTATOR_TEAM_INDEX} 或 ≤4 队时的 {@code 4} = 灰队（退出接力）。 */
    public boolean movePlayerToTeam(ServerPlayer player, int teamIndex) {
        if (player == null) {
            return false;
        }
        if (teamIndex == SPECTATOR_TEAM_INDEX || (teamIndex == 4 && runtimes.size() <= 4)) {
            return moveToSpectatorTeam(player);
        }
        if (runtimes.isEmpty() || teamIndex < 0 || teamIndex >= runtimes.size()) {
            return false;
        }
        RelayRuntime target = runtimes.get(teamIndex);
        if (target.isInQueue(player)) {
            return false;
        }
        for (RelayRuntime rt : runtimes) {
            if (rt.isInQueue(player)) {
                rt.removeFromQueue(player.getName().getString());
            }
        }
        target.addToQueue(player);
        target.syncScoreboardTeam();
        if (isBingo()) {
            syncBingoTeam(player, target);      // /relay team 换队时同步 Bingo 队伍（v1.42.3）
        }
        RelayNetworking.broadcastHud();
        return true;
    }

    /** 队伍名列表（用于指令提示）。 */
    public String teamListDescription() {
        StringBuilder sb = new StringBuilder();
        if (runtimes.isEmpty()) {
            sb.append("（未开始）");
        } else {
            for (RelayRuntime rt : runtimes) {
                if (sb.length() > 0) {
                    sb.append(" ｜ ");
                }
                String sbId = isBingo() && rt.bingoTeamId() != null ? rt.bingoTeamId() : rt.scoreboardTeamName();
                sb.append('[').append(rt.teamIndex() + 1).append(']').append(rt.teamName())
                        .append("(").append(sbId).append(')');
            }
        }
        sb.append(" ｜ [灰]灰队(").append(SPECTATOR_TEAM).append("·不参与接力)");
        return sb.toString();
    }

    public String queueDescription() {
        if (runtimes.isEmpty()) {
            return "（空）";
        }
        if (!isChallenge()) {
            return primary().queueDescription();
        }
        StringBuilder sb = new StringBuilder();
        for (RelayRuntime rt : runtimes) {
            sb.append('【').append(rt.teamName()).append("】").append(rt.queueDescription()).append("  ");
        }
        return sb.toString().trim();
    }

    public Vec3 handoverPos() {
        RelayRuntime rt = primary();
        return rt != null ? rt.handoverPos() : null;
    }

    public ResourceKey<Level> handoverDim() {
        RelayRuntime rt = primary();
        return rt != null ? rt.handoverDim() : Level.OVERWORLD;
    }

    // ================================================================= 展示 / 聊天

    public void broadcast(Component message) {
        if (server != null) {
            server.getPlayerList().broadcastSystemMessage(message, false);
        }
        RelayMod.LOGGER.info("[RelaySurvival] {}", message.getString());
    }

    /** 队内消息：只发给该队成员 + 没有队伍的旁观者（其他队伍看不到细节）。 */
    public void broadcastToTeam(RelayRuntime team, Component message) {
        if (server == null) {
            return;
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            RelayRuntime rt = runtimeOf(p);
            if (rt == null || rt == team) {
                p.sendSystemMessage(message);
            }
        }
        RelayMod.LOGGER.info("[RelaySurvival][{}] {}", team.teamName(), message.getString());
    }

    /** 跨队精简提示：只说明"某队从谁交接到了谁"，用该队颜色。 */
    public void broadcastToOthers(RelayRuntime team, Component message) {
        if (server == null) {
            return;
        }
        boolean any = false;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            RelayRuntime rt = runtimeOf(p);
            if (rt != null && rt != team) {
                p.sendSystemMessage(message);
                any = true;
            }
        }
        if (any) {
            RelayMod.LOGGER.info("[RelaySurvival][跨队] {}", message.getString());
        }
    }

    /** 该玩家所在的计分板队伍名（原版 /team 用）。 */
    public String scoreboardTeamOf(ServerPlayer player) {
        if (server == null || player == null) {
            return null;
        }
        var team = server.getScoreboard().getPlayersTeam(player.getScoreboardName());
        return team != null ? team.getName() : null;
    }

    /** 用于队伍名称解析的轻量描述符（解耦 Minecraft 静态初始化，便于纯单元测试）。 */
    public record TeamDescriptor(String bingoTeamId, String scoreboardTeamName, String teamName) {
    }

    /**
     * 把原版计分板队伍名或颜色关键字解析成接力队伍序号（兼容 {@code /team join}、Bingo {@code bingo_<color>}）：
     * 支持 {@code bingo_pink} / {@code pink} / {@code relay_red} / {@code red} / {@code 粉队} / {@code 红队} 等写法。找不到返回 -1。
     */
    public int teamIndexOfScoreboardTeam(String scoreboardTeamName) {
        return resolveTeamIndex(scoreboardTeamName, runtimes, isBingo());
    }

    public static int resolveTeamIndex(String teamInput, List<RelayRuntime> activeRuntimes, boolean bingoMode) {
        List<TeamDescriptor> descriptors = null;
        if (activeRuntimes != null && !activeRuntimes.isEmpty()) {
            descriptors = new ArrayList<>(activeRuntimes.size());
            for (RelayRuntime rt : activeRuntimes) {
                if (rt != null) {
                    descriptors.add(new TeamDescriptor(rt.bingoTeamId(), rt.scoreboardTeamName(), rt.teamName()));
                }
            }
        }
        return resolveTeamDescriptorIndex(teamInput, descriptors, bingoMode);
    }

    /**
     * 纯匹配逻辑（便于单元测试与开局/运行时共享）：
     * <ul>
     *   <li>若当前已有运行中队伍，优先按真实队伍的 {@code bingoTeamId} / {@code scoreboardTeamName} / {@code teamName} / 颜色关键字匹配；</li>
     *   <li>Bingo 模式下若当前队伍里没有匹配项，直接返回 -1（避免把不存在的 {@code red} 误配到 0 号粉队）；</li>
     *   <li>非 Bingo 且未匹配到运行中队伍（含开局前读取原版计分板分队）时，回退默认 4 色映射。</li>
     * </ul>
     */
    public static int resolveTeamDescriptorIndex(String teamInput, List<TeamDescriptor> activeTeams, boolean bingoMode) {
        if (teamInput == null || teamInput.isBlank()) {
            return -1;
        }
        String raw = teamInput.trim().toLowerCase(java.util.Locale.ROOT);
        String norm = canonicalColorKey(raw);
        if (activeTeams != null && !activeTeams.isEmpty()) {
            for (int i = 0; i < activeTeams.size(); i++) {
                if (matchesTeamDescriptor(raw, norm, activeTeams.get(i))) {
                    return i;
                }
            }
            if (bingoMode) {
                return -1;
            }
        }
        return switch (norm) {
            case "red" -> 0;
            case "blue" -> 1;
            case "green" -> 2;
            case "yellow" -> 3;
            default -> {
                if (raw.contains("red") || raw.contains("红")) {
                    yield 0;
                }
                if (raw.contains("blue") || raw.contains("蓝")) {
                    yield 1;
                }
                if (raw.contains("green") || raw.contains("绿")) {
                    yield 2;
                }
                if (raw.contains("yellow") || raw.contains("黄")) {
                    yield 3;
                }
                yield -1;
            }
        };
    }

    private static boolean matchesTeamDescriptor(String raw, String norm, TeamDescriptor rt) {
        if (rt == null) {
            return false;
        }
        String bingoId = rt.bingoTeamId();
        boolean hasBingoTeam = bingoId != null && !bingoId.isBlank();
        if (hasBingoTeam) {
            String lowerBingo = bingoId.trim().toLowerCase(java.util.Locale.ROOT);
            if (raw.equals(lowerBingo) || (!norm.isEmpty() && norm.equals(canonicalColorKey(lowerBingo)))) {
                return true;
            }
        } else {
            String sbName = rt.scoreboardTeamName();
            if (sbName != null && !sbName.isBlank()) {
                String lowerSb = sbName.trim().toLowerCase(java.util.Locale.ROOT);
                if (raw.equals(lowerSb) || (!norm.isEmpty() && norm.equals(canonicalColorKey(lowerSb)))) {
                    return true;
                }
            }
        }
        String display = rt.teamName();
        if (display != null && !display.isBlank()) {
            String lowerDisplay = display.trim().toLowerCase(java.util.Locale.ROOT);
            String strippedDisplay = lowerDisplay.endsWith("队")
                    ? lowerDisplay.substring(0, lowerDisplay.length() - 1)
                    : lowerDisplay;
            String strippedRaw = raw.endsWith("队") ? raw.substring(0, raw.length() - 1) : raw;
            if (raw.equals(lowerDisplay) || strippedRaw.equals(strippedDisplay)
                    || (!norm.isEmpty() && norm.equals(canonicalColorKey(lowerDisplay)))) {
                return true;
            }
        }
        return false;
    }

    /** 把 {@code bingo:bingo_pink} / {@code bingo_pink} / {@code relay_red} / {@code 粉队} / {@code grey} 统一成标准色键。 */
    public static String canonicalColorKey(String input) {
        if (input == null) {
            return "";
        }
        String key = input.trim().toLowerCase(java.util.Locale.ROOT);
        int colon = key.indexOf(':');
        if (colon >= 0) {
            key = key.substring(colon + 1);
        }
        if (key.startsWith("bingo_")) {
            key = key.substring("bingo_".length());
        } else if (key.startsWith("relay_")) {
            key = key.substring("relay_".length());
        }
        if (key.endsWith("队") && key.length() > 1) {
            key = key.substring(0, key.length() - 1);
        }
        return switch (key) {
            case "红" -> "red";
            case "蓝" -> "blue";
            case "绿" -> "green";
            case "黄" -> "yellow";
            case "青", "cyan" -> "aqua";
            case "橙", "gold" -> "orange";
            case "粉", "light_purple" -> "pink";
            case "灰", "grey" -> "gray";
            case "白" -> "white";
            case "黑" -> "black";
            case "紫", "dark_purple" -> "purple";
            default -> key;
        };
    }

    /**
     * Dream 皮肤的**目标玩家 UUID**（v1.40.9）：永远只有「通关队当前接力者」。
     *
     * <p>以前客户端拿 HUD 里的 {@code runnerUuid} 推断，而那是"本队接力者"：
     * 感染队驾驶员的 HUD 里 runner 就是他自己（或队友），于是他们把自己看成了 Dream。
     */
    public String dreamSkinTargetId() {
        try {
            RelayRuntime clear = isInfection() ? clearTeam() : null;
            ServerPlayer runner = clear == null ? null : clear.currentRunner();
            return RelayConfig.get().clearRunnerDreamSkin && runner != null
                    ? runner.getUUID().toString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private void applySharedCountdowns(HudData data) {
        data.globalStartSeconds = CountdownClock.seconds(startCountdownTicks);
        RelayRuntime infection = isInfection() ? infectionTeam() : null;
        data.infectionDepartureSeconds = infection == null ? 0 : CountdownClock.seconds(infection.moveLockTicks);
    }

    /** 给某名玩家生成 HUD（含本队数据 + 对手概况 + 排队信息）。 */
    public HudData buildHudDataFor(ServerPlayer player) {
        RelayRuntime rt = runtimeOf(player);
        if (rt == null) {
            // 不在任何接力队列里（被 /relay remove 掉 / 灰队 / 纯旁观）：
            // 只给"旁观者"HUD，**绝不能回退到 primary()**——否则被移出感染队的人
            // 还会继续看到感染队的计时器、接力者等信息。
            HudData idle = new HudData();
            idle.active = isRunning();
            idle.hideTimer = true;
            applySharedCountdowns(idle);
            idle.idleHint = isRunning() ? "你是旁观者（不在任何接力队列里）"
                    : "等待 /relay start 或 /relay challenge 开始";
            // 局外也能测：即使没有对局，也把"无法穿墙"状态发给客户端
            idle.solidSpectator = RelayConfig.get().solidSpectatorEnabled
                    && isSolidSpectator(player.getUUID());
            idle.dreamSkinTarget = dreamSkinTargetId();
            RelayMod.LOGGER.debug("[RelaySurvival] {} 不在队列 → 旁观者 HUD", player.getName().getString());
            return idle;
        }
        HudData data = rt.buildHudData();
        applySharedCountdowns(data);
        // 旁观者第二态：告诉客户端"要不要把 noPhysics 保持为 false"
        data.solidSpectator = RelayConfig.get().solidSpectatorEnabled
                && isSolidSpectator(player.getUUID());
        data.hotbarPrefEditable = HotbarPreferenceManager.canEdit(player);
        // Dream 皮肤：只认"通关队当前接力者"（v1.40.9）
        data.dreamSkinTarget = dreamSkinTargetId();
        // 单人队没有接力轮转；仅 gameplay 正在提供切维时钟时占用原接力计时位。
        data.hideTimer = SoloHudPolicy.hideRelayTimer(rt.order().size(), data.soloDimensionTimer);
        if (isChallenge() || isInfection()) {
            data.teamName = rt.teamName();
            data.challenge = true;
            StringBuilder opponents = new StringBuilder();
            for (RelayRuntime other : runtimes) {
                if (other == rt) {
                    continue;
                }
                if (opponents.length() > 0) {
                    opponents.append(" ｜ ");
                }
                opponents.append(other.teamName()).append(' ')
                        .append(other.isFinished() ? "已击杀末影龙" : RelayRuntime.formatTime(other.remainingSeconds()));
                ServerPlayer opponentRunner = other.currentRunner();
                if (opponentRunner != null) {
                    data.opponentName = opponentRunner.getName().getString();
                    data.opponentUuid = opponentRunner.getUUID().toString();
                }
            }
            data.opponents = opponents.toString();
        }
        if (isInQueue(player)) {
            int[] ahead = queueAheadFor(player);
            data.queueAhead = ahead[0];
            data.queueEtaSeconds = ahead[1];
        }
        // 重生冷却（感染模式）：**本队只要有人在等重生**，全体成员的 HUD 都用重生倒计时
        // 替换掉接力计时（客户端把大数字与透明进度层改成红色）
        int[] teamRespawn = RespawnControl.teamRespawnHud(rt);
        if (teamRespawn != null) {
            data.respawnSeconds = teamRespawn[0];
            data.respawnTotalSeconds = Math.max(teamRespawn[0], teamRespawn[1]);
            data.respawnHint = "☠ 重生倒计时 " + teamRespawn[0] + " 秒";
        }
        return data;
    }

    public static String formatTime(int seconds) {
        return RelayRuntime.formatTime(seconds);
    }

    // ================================================================= 聊天隔离

    /**
     * 可见规则（<b>单向导通</b>）：
     * <ul>
     *   <li>生存模式玩家发言 → 所有人可见（含旁观者、含另一队的生存者）；</li>
     *   <li>旁观模式玩家发言 → 只有旁观者可见（两队旁观互通）。</li>
     * </ul>
     */
    /**
     * 聊天可见性（单向导通）：生存发言 → 人人可见；旁观发言 → 只有旁观可见。
     *
     * <p>v1.46.0：旁观发言这一层受 {@code isolateSpectatorChat} 控制 ——
     * 关掉后**接力者也能看到旁观模式玩家的消息**。
     */
    public static boolean chatVisible(boolean senderSpectator, boolean receiverSpectator) {
        if (!senderSpectator) {
            return true;        // 生存发言：人人可见
        }
        if (receiverSpectator) {
            return true;        // 旁观 → 旁观
        }
        return !RelayConfig.get().isolateSpectatorChat;   // 旁观 → 生存（受开关控制）
    }

    public boolean chatIsolationActive() {
        return isRunning() && RelayConfig.get().isolateChatByGameMode;
    }

    /** 接管聊天广播：取消原版广播，再按"单向导通"规则自己投递。 */
    public boolean redeliverChat(net.minecraft.network.chat.PlayerChatMessage message,
                                 ServerPlayer sender,
                                 net.minecraft.network.chat.ChatType.Bound bound) {
        if (server == null || sender == null) {
            return false;
        }
        net.minecraft.network.chat.OutgoingChatMessage outgoing =
                net.minecraft.network.chat.OutgoingChatMessage.create(message);
        boolean senderSpectator = sender.isSpectator();
        boolean trusted = message.hasSignature()
                && !message.hasExpiredServer(java.time.Instant.now());
        int delivered = 0;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (chatVisible(senderSpectator, p.isSpectator())) {
                p.sendChatMessage(outgoing, trusted, bound);
                delivered++;
            }
        }
        RelayMod.LOGGER.info("[RelaySurvival] 聊天隔离：{}（{}）的发言投递给 {} 人",
                sender.getName().getString(), senderSpectator ? "旁观" : "生存", delivered);
        return true;
    }

    public boolean allowChatDelivery(ServerPlayer receiver, UUID senderId) {
        if (!chatIsolationActive() || server == null || receiver == null || senderId == null) {
            return true;
        }
        ServerPlayer sender = server.getPlayerList().getPlayer(senderId);
        if (sender == null || sender.getUUID().equals(receiver.getUUID())) {
            return true;
        }
        boolean allowed = chatVisible(sender.isSpectator(), receiver.isSpectator());
        if (!allowed) {
            RelayMod.LOGGER.info("[RelaySurvival] 聊天隔离：拦截 {}（旁观）→ {}（生存）",
                    sender.getName().getString(), receiver.getName().getString());
        }
        return allowed;
    }

    public boolean allowChatDeliveryByName(ServerPlayer receiver, Component senderName) {
        if (!chatIsolationActive() || server == null || receiver == null || senderName == null) {
            return true;
        }
        String name = senderName.getString().trim();
        if (name.startsWith("<") && name.endsWith(">") && name.length() > 2) {
            name = name.substring(1, name.length() - 1).trim();
        }
        ServerPlayer sender = server.getPlayerList().getPlayer(name);
        return sender == null || allowChatDelivery(receiver, sender.getUUID());
    }

    /** 私聊（/msg、/tell、/w）隔离：从"XX 悄悄对你说"里解析发送者，套用同一条单向规则。 */
    public boolean allowPrivateMessage(ServerPlayer receiver, Component content) {
        if (!chatIsolationActive() || !RelayConfig.get().isolatePrivateMessages
                || server == null || receiver == null || content == null) {
            return true;
        }
        if (!(content.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc)) {
            return true;
        }
        if (!tc.getKey().startsWith("commands.message.display.")) {
            return true;
        }
        Object[] args = tc.getArgs();
        if (args.length == 0) {
            return true;
        }
        Component senderName = args[0] instanceof Component c
                ? c : Component.literal(String.valueOf(args[0]));
        boolean allowed = allowChatDeliveryByName(receiver, senderName);
        if (!allowed) {
            RelayMod.LOGGER.info("[RelaySurvival] 私聊隔离：拦截 {} 的私聊", senderName.getString());
        }
        return allowed;
    }

    /** 队伍名（用于指令输出）。 */
    public String teamNameOf(ServerPlayer player) {
        RelayRuntime rt = runtimeOf(player);
        return rt != null ? rt.teamName() : "（旁观）";
    }
}
