package com.jhjack.relay.bingo;

import net.fabricmc.loader.api.FabricLoader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Bingo 模组适配器（relay 侧唯一入口）。
 *
 * <p>竞速（Bingo）模式需要的所有 Bingo 交互都走这里：
 * <ul>
 *   <li><b>可用性</b>：没装 Bingo 时 {@link #available()} 为 false，其余方法全部安全降级；</li>
 *   <li><b>队伍</b>：直接读 Bingo 的队伍与成绩，relay **不再自己建队伍/分配颜色**；</li>
 *   <li><b>胜负</b>：某队完成 1 张 Bingo 卡（{@code cards >= 1}）即获胜，或由 Bingo 自己判定结束。</li>
 * </ul>
 *
 * <p>实现类 {@code com.jhjack.relay.bingo.api.BingoApiBridge} 只在确认模组存在后**反射加载**，
 * 所以本类（以及 RelayGame）里不出现任何 Bingo 类型，没装模组也不会类加载失败。
 */
public final class BingoAdapter {

    /** Bingo 官方 API 的模组 id（嵌套 jar，随 bingo 一起加载）。 */
    private static final String API_MOD_ID = "yet-another-minecraft-bingo-api";
    /** Bingo 本体模组 id。 */
    private static final String MAIN_MOD_ID = "yet-another-minecraft-bingo";
    /** 桥接实现类（只有它引用 Bingo API 类型）。 */
    private static final String BRIDGE_CLASS = "com.jhjack.relay.bingo.api.BingoApiBridge";

    private static BingoBridge bridge;
    private static boolean initTried;

    private BingoAdapter() {
    }

    /** 服务器上是否装了 Bingo（含它的 API 子模组）。 */
    public static boolean available() {
        try {
            FabricLoader loader = FabricLoader.getInstance();
            return loader.isModLoaded(API_MOD_ID) || loader.isModLoaded(MAIN_MOD_ID);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 取桥接实现（不可用时返回 null，且只尝试一次）。 */
    public static BingoBridge bridge() {
        if (bridge != null) {
            return bridge;
        }
        if (initTried || !available()) {
            return null;
        }
        initTried = true;
        try {
            Class<?> clazz = Class.forName(BRIDGE_CLASS);
            bridge = (BingoBridge) clazz.getDeclaredConstructor().newInstance();
            com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival] Bingo 适配已就绪（API {}）", bridge.version());
            return bridge;
        } catch (Throwable t) {
            com.jhjack.relay.RelayMod.LOGGER.warn("[RelaySurvival] Bingo 适配初始化失败（将按未安装处理）", t);
            return null;
        }
    }

    // ------------------------------------------------------------ 查询

    public static boolean isPlaying() {
        BingoBridge b = bridge();
        return b != null && b.isPlaying();
    }

    public static String statusName() {
        BingoBridge b = bridge();
        return b == null ? "未安装" : b.statusName();
    }

    public static String stateName() {
        BingoBridge b = bridge();
        return b == null ? "未安装" : b.stateName();
    }

    /** 当前所有 Bingo 队伍（未安装 / 读不到时返回空表）。 */
    public static List<BingoTeamView> teams() {
        BingoBridge b = bridge();
        if (b == null) {
            return Collections.emptyList();
        }
        try {
            List<BingoTeamView> teams = b.teams();
            return teams == null ? Collections.emptyList() : teams;
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    /** 这名玩家所在的 Bingo 队伍（不在任何队伍返回 empty）。 */
    public static Optional<BingoTeamView> teamOf(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        for (BingoTeamView team : teams()) {
            if (team.players().contains(playerId)) {
                return Optional.of(team);
            }
        }
        return Optional.empty();
    }

    /** 已经完成 Bingo 的队伍（{@code cards >= 1}）；没有则 empty。 */
    public static Optional<BingoTeamView> winner() {
        BingoTeamView best = null;
        for (BingoTeamView team : teams()) {
            if (!team.hasBingo()) {
                continue;
            }
            // 同时有多队完成时取"卡 > 线 > 物"最高的那支
            if (best == null || beats(team, best)) {
                best = team;
            }
        }
        return Optional.ofNullable(best);
    }

    /** 按 Bingo 队伍 id 取队伍（找不到返回 empty）。 */
    public static Optional<BingoTeamView> teamById(String bingoTeamId) {
        if (bingoTeamId == null) {
            return Optional.empty();
        }
        for (BingoTeamView team : teams()) {
            if (bingoTeamId.equals(team.id())) {
                return Optional.of(team);
            }
        }
        return Optional.empty();
    }

    /** Bingo 自己是否已经判定对局结束。 */
    public static boolean hasEnded() {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.endedByBingo();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 清掉上一局残留（v1.42.8）：把每队成绩归零、已完成卡清空、结算信息清空。
     *
     * <p>必须在 POSTGAME→PREGAME **之前**做：那次切换 Bingo 自己会重新发卡
     * （日志 {@code [CardService] Generating initial cards}），但**不会**清队伍成绩；
     * 不清的话新一局一进 PLAYING 就会拿旧成绩立刻判"完成卡"。
     */
    /** 手动补发结算包（GameService.end 因 Bingo 自身 bug 抛异常时用）。 */
    public static boolean broadcastGameOver(String reason) {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.broadcastGameOver(reason);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 给所有客户端发 GameResetPacket（清掉左上角 5×5 方格）。 */
    public static boolean sendResetPacket() {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.sendResetPacket();
        } catch (Throwable t) {
            return false;
        }
    }

    /** POSTGAME → PREGAME（走事件，让 CardService 重发新卡）。 */
    public static boolean advanceToPregame() {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.advanceToPregame();
        } catch (Throwable t) {
            return false;
        }
    }
    /**
     * 每局换一个**新卡种子**（v1.43.1）。
     *
     * <p>Bingo 的牌面完全由 `options.cardSeed` 决定；日志里 `[CardService] Using random BINGO card seed: X`
     * 如果每局都是同一个 X，那么牌面逐格完全相同（只有 card id 会变）。relay 之前只切状态、没换种子，
     * 所以"第二局还是第一局的牌"。
     *
     * <p>用官方指令 `/bingo card seed <long>`（PREGAME 可用）设置新种子，随后的 `createInitialCards` 就会用它。
     */
    public static long randomizeCardSeed(net.minecraft.server.MinecraftServer server) {
        long seed = new java.util.Random().nextLong();
        String result = executeCommand(server, "bingo card seed " + seed);
        com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival] Bingo 换卡种子：{} → {}", seed, result);
        return seed;
    }
    /** 清空所有客户端卡片显示（左上角 5×5）。 */
    public static boolean clearCardDisplay() {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.clearCardDisplay();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 把所有队伍的卡片重新推送给客户端（新一局用）。 */
    public static boolean refreshCardDisplay() {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.refreshCardDisplay();
        } catch (Throwable t) {
            return false;
        }
    }
    public static boolean sanitizePreviousRound() {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            boolean cleared = b.clearStaleState();
            com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival] Bingo 清理上一局成绩={} ｜ 卡组={}",
                    cleared, cardSignature());
            return cleared;
        } catch (Throwable t) {
            com.jhjack.relay.RelayMod.LOGGER.warn("[RelaySurvival] Bingo 清理上一局成绩失败（忽略）", t);
            return false;
        }
    }

    /**
     * 走 Bingo 自己的结束流程（结算信息 + GameOverPacket + 统计）。
     * 这样客户端才会播**结算动画**（直接改状态机不会发这个包）。
     */
    public static boolean endGameWithReason(String reason) {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.endGameWithReason(reason);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 走 Bingo 自己的整局重置（清卡组/成绩 + **给客户端发 GameResetPacket**）。
     */
    public static boolean resetRound(String newStateName) {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.resetRound(newStateName);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 当前卡组签名（卡 id），换新卡就会变。 */
    public static String cardSignature() {
        BingoBridge b = bridge();
        if (b == null) {
            return "无";
        }
        try {
            return b.cardSignature();
        } catch (Throwable t) {
            return "读取失败";
        }
    }

    /** 直接把 Bingo 状态机设到指定状态（收尾时强制回 PREGAME 用）。 */
    public static boolean setGameState(String stateName) {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.setGameState(stateName);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 诊断用：强制设置"已结束"标记（自测里模拟手动 /bingo end 的残留）。 */
    public static void debugSetEnded(boolean ended) {
        BingoBridge b = bridge();
        if (b == null) {
            return;
        }
        try {
            b.debugSetEnded(ended);
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    /** 清掉粘性的"已结束"标记（手动 {@code /bingo end} 之后必须清，否则下一次开局会被误判结束）。 */
    public static void clearEndedFlag() {
        BingoBridge b = bridge();
        if (b == null) {
            return;
        }
        try {
            b.clearEndedFlag();
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    /**
     * 开局前的"归位"（v1.42.4）：把 Bingo 从 STARTING / LOADING / POSTGAME 拉回 PREGAME。
     *
     * <p><b>必须在读队伍之前调用</b>：POSTGAME 状态下 {@code teams()} 可能是空的，
     * 先读会把 relay 队标成"没有对应 Bingo 队伍"，后面就算开局成功也拿不到进度。
     */
    public static boolean normalizeToPregame(net.minecraft.server.MinecraftServer server) {
        clearEndedFlag();
        if (isPlaying()) {
            return false;       // 已经在玩：不打断
        }
        String before = statusName();
        // v1.42.9：POSTGAME/STARTING/LOADING 一律走这条统一清理：
        // 1) 清旧成绩（否则新局一进 PLAYING 就被 ScoredItemCheck 判"完成卡"）
        // 2) POSTGAME → PREGAME（走事件，CardService 重发新卡）
        // 3) 给客户端发 GameResetPacket（左上角 5×5 立即消失；换新卡后再显示新卡）
        BingoBridge b = bridge();
        boolean cleared = b != null && b.clearStaleState();
        boolean advanced = advanceToPregame();
        if (!"PREGAME".equals(statusName())) {
            setGameState("PREGAME");
        }
        // 换一个全新的卡种子，否则牌面与上一局逐格相同（Bingo 的牌面由种子决定）
        randomizeCardSeed(server);
        boolean resetPacket = clearCardDisplay();
        com.jhjack.relay.RelayMod.LOGGER.info(
                "[RelaySurvival] Bingo 归位：{} → 清成绩={} 切PREGAME={} 清空客户端卡片={} → {} ｜ 卡组={}",
                before, cleared, advanced, resetPacket, statusName(), cardSignature());
        return true;
    }

    /** 用官方指令开始一局 Bingo（队伍已在 PREGAME 阶段分好）。 */
    public static String startGameCommand(net.minecraft.server.MinecraftServer server) {
        clearEndedFlag();
        String before = statusName();
        if (isPlaying()) {
            return "Bingo 已经在 PLAYING，直接接管";
        }
        String first = executeCommand(server, "bingo start ignore_warnings");
        if (!isPlaying() && "PREGAME".equals(statusName())) {
            String second = executeCommand(server, "bingo start");
            com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival] Bingo 开局（重试）→ {}", second);
        }
        com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival] Bingo 开局：状态 {} → {}（start {}）",
                before, statusName(), first);
        return "Bingo 状态 " + before + " → " + statusName();
    }

    /**
     * 开局前的"归位 + 开一局"（v1.42.4，兼容旧调用）。
     *
     * @return 给玩家看的一句话说明
     */
    public static String prepareAndStart(net.minecraft.server.MinecraftServer server) {
        normalizeToPregame(server);
        return startGameCommand(server);
    }

    /** 成绩比较：先比卡，再比线，最后比物品。 */
    private static boolean beats(BingoTeamView a, BingoTeamView b) {
        if (a.cards() != b.cards()) {
            return a.cards() > b.cards();
        }
        if (a.lines() != b.lines()) {
            return a.lines() > b.lines();
        }
        return a.items() > b.items();
    }

    // ------------------------------------------------------------ 改队伍成员（v1.42.3）

    /**
     * 把玩家挪到指定的 Bingo 队伍（{@code /relay add 玩家 队伍} 用）。
     *
     * <p>底层是桥接类的反射实现（Bingo 没有公开入队 API/指令）；失败时返回 false，
     * 调用方应提示"Bingo 队伍没变，需要玩家自己 /bingo book 选队"。
     */
    public static boolean setPlayerTeam(UUID playerId, String playerName, String bingoTeamId) {
        BingoBridge b = bridge();
        if (b == null || bingoTeamId == null) {
            return false;
        }
        try {
            return b.setPlayerTeam(playerId, playerName, bingoTeamId);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 把玩家从所有 Bingo 队伍里移除（{@code /relay remove} 用）。 */
    public static boolean removePlayerFromTeams(UUID playerId) {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.removePlayerFromTeams(playerId);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读取 Bingo 的团队自动洗牌选项（不可用 / 读不到时 false）。 */
    public static boolean getTeamAutoShuffle() {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.getTeamAutoShuffle();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 设置 Bingo 的团队自动洗牌选项。
     *
     * <p>relay 已经按玩家原有的 relay/原版分队把成员写进 Bingo 队伍后，开赛前必须保证它为 false，
     * 否则 Bingo 的 {@code GameService.start} 会在开赛时再 {@code shuffleTeams} 把队伍打散。
     */
    public static boolean setTeamAutoShuffle(boolean value) {
        BingoBridge b = bridge();
        if (b == null) {
            return false;
        }
        try {
            return b.setTeamAutoShuffle(value);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 各队进度的单行汇总（HUD / 聊天栏用）。 */
    public static String progressSummary() {
        List<BingoTeamView> teams = teams();
        if (teams.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (BingoTeamView team : teams) {
            parts.add(team.progressText());
        }
        return String.join(" ｜ ", parts);
    }

    // ------------------------------------------------------------ 操作

    public static boolean startGame() {
        BingoBridge b = bridge();
        return b != null && b.startGame();
    }

    public static boolean endGame() {
        BingoBridge b = bridge();
        return b != null && b.endGame();
    }

    /** 让 Bingo 把自己按"第一支获胜的队伍"结束。 */
    public static boolean setEndWhenFirstWin() {
        BingoBridge b = bridge();
        return b != null && b.setEndWhenFirstWin();
    }

    /**
     * 用 Bingo 官方指令 {@code /bingo shuffleteams <n>} 自动分队（v1.42.2）。
     *
     * <p>2.15.1 的 {@code /bingo} 没有 {@code join} 子指令，官方给玩家分队的途径就是
     * {@code shuffleteams}（随机）或游戏内的 {@code /bingo book} 选队界面；
     * 这里用前者让"没分队也能直接开局"，随机结果随后会从 API 读回来。
     */
    public static boolean shuffleTeams(net.minecraft.server.MinecraftServer server, int teams) {
        String result = executeCommand(server, "bingo shuffleteams " + Math.max(2, Math.min(8, teams)));
        com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival] /bingo shuffleteams {} → {}",
                teams, result);
        return !result.startsWith("失败");
    }

    /**
     * 直接走 Brigadier 解析 + 执行一条服务端指令，返回结果或错误文字。
     *
     * <p>比 {@code performPrefixedCommand} 好的地方：**指令不存在/参数不对会抛出可读的异常**，
     * 我们能把它写进日志，而不是被静默吞掉。
     */
    public static String executeCommand(net.minecraft.server.MinecraftServer server, String command) {
        if (server == null || command == null || command.isBlank()) {
            return "失败：空指令";
        }
        try {
            var source = server.createCommandSourceStack()
                    .withSuppressedOutput()
                    .withPermission(net.minecraft.server.permissions.PermissionSet.ALL_PERMISSIONS);
            var dispatcher = server.getCommands().getDispatcher();
            var parsed = dispatcher.parse(command, source);
            int result = dispatcher.execute(parsed);
            return "成功（返回值 " + result + "）";
        } catch (Throwable t) {
            return "失败：" + t.getClass().getSimpleName() + " " + t.getMessage();
        }
    }

    /**
     * 用服务端最高权限执行一条指令（静默输出）。
     *
     * <p>玩家在客户端敲不出 {@code /bingo}（没权限时指令是隐藏的）时，relay 仍然能从服务端调用。
     */
    public static boolean runCommand(net.minecraft.server.MinecraftServer server, String command) {
        return !executeCommand(server, command).startsWith("失败");
    }

    /**
     * 把服务器上 {@code /bingo} 真实注册的子指令列出来（自检日志用）。
     *
     * <p>不同版本 / 权限配置下 {@code join} 可能被隐藏或改名，玩家在客户端敲不出命令时，
     * 这一行能直接说明"服务端到底有没有这条命令"。
     */
    public static String describeCommands(net.minecraft.server.MinecraftServer server) {
        if (server == null) {
            return "无服务器实例";
        }
        try {
            var root = server.getCommands().getDispatcher().getRoot();
            var bingo = root.getChild("bingo");
            if (bingo == null) {
                return "服务端没有注册 /bingo 根指令";
            }
            List<String> names = new ArrayList<>();
            for (var child : bingo.getChildren()) {
                names.add(child.getName());
            }
            Collections.sort(names);
            String joinInfo = "";
            var join = bingo.getChild("join");
            if (join != null) {
                List<String> joinChildren = new ArrayList<>();
                for (var child : join.getChildren()) {
                    joinChildren.add(child.getName());
                }
                Collections.sort(joinChildren);
                joinInfo = " ｜ /bingo join 的参数节点=[" + String.join(", ", joinChildren) + "]";
            }
            // 再往下挖一层：world / reset 这类指令的子指令决定了"怎么重置卡组"
            StringBuilder deep = new StringBuilder();
            for (String name : List.of("world", "reset", "card", "options")) {
                var node = bingo.getChild(name);
                if (node == null) {
                    continue;
                }
                List<String> kids = new ArrayList<>();
                for (var child : node.getChildren()) {
                    kids.add(child.getName());
                }
                Collections.sort(kids);
                deep.append(" ｜ /bingo ").append(name).append(" → [").append(String.join(", ", kids)).append(']');
            }
            return "/bingo 子指令 " + names.size() + " 个：" + String.join(", ", names) + joinInfo + deep;
        } catch (Throwable t) {
            return "读取指令树失败：" + t;
        }
    }

    /** 整局结束时解除事件监听。 */
    public static void shutdown() {        BingoBridge b = bridge;
        if (b != null) {
            try {
                b.close();
            } catch (Throwable ignored) {
                // 忽略
            }
        }
        bridge = null;
        initTried = false;
    }
}
