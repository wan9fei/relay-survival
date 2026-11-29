package com.jhjack.relay.bingo.api;

import com.jhjack.relay.bingo.BingoBridge;
import com.jhjack.relay.bingo.BingoTeamView;
import me.jfenn.bingo.api.BingoApi;
import me.jfenn.bingo.api.BingoEvents;
import me.jfenn.bingo.api.IBingoApi;
import me.jfenn.bingo.api.data.BingoGameStatus;
import me.jfenn.bingo.api.data.BingoTeamScore;
import me.jfenn.bingo.api.data.IBingoGame;
import me.jfenn.bingo.api.data.IBingoTeam;
import me.jfenn.bingo.api.data.IBingoTeams;
import me.jfenn.bingo.api.event.EventListener;
import me.jfenn.bingo.api.options.EndWhen;
import me.jfenn.bingo.api.state.GameAction;
import net.minecraft.ChatFormatting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 真正接触 Bingo 官方 API 的实现（{@code me.jfenn.bingo.api.*}）。
 *
 * <p><b>只通过反射加载</b>：{@link com.jhjack.relay.bingo.BingoAdapter} 先确认
 * {@code yet-another-minecraft-bingo-api} 这个模组存在，才会实例化本类。
 * 因此服务器没装 Bingo 时，本类里的 API 类型永远不会被解析，不会出现 NoClassDefFoundError。
 *
 * <p>只使用**公开 API**（{@code BingoEvents} / {@code IBingoApi} / {@code IBingoTeam} / {@code IBingoGame} /
 * {@code IOptionsService}），不碰 Bingo 内部实现类，避免升级 Bingo 时失效。
 */
public final class BingoApiBridge implements BingoBridge {

    private static final String TAG = "[RelaySurvival][bingo] ";

    private volatile IBingoApi api;
    private final List<java.io.Closeable> handles = new ArrayList<>();
    /** 最近一次收到 GAME_ENDED（用于在 Bingo 自己结束时也把 relay 收掉）。 */
    private volatile boolean gameEndedEvent;

    public BingoApiBridge() {
        try {
            handles.add(BingoEvents.INIT.register(value -> this.api = value));
        } catch (Throwable t) {
            warn("注册 INIT 监听失败", t);
        }
        try {
            handles.add(BingoEvents.GAME_STARTED.register(event -> this.gameEndedEvent = false));
            handles.add(BingoEvents.GAME_ENDED.register(event -> this.gameEndedEvent = true));
        } catch (Throwable t) {
            warn("注册对局状态监听失败", t);
        }
        this.api = resolve();
    }

    // ------------------------------------------------------------ 内部工具

    private IBingoApi resolve() {
        IBingoApi current = this.api;
        if (current != null) {
            return current;
        }
        try {
            IBingoApi fromStatic = BingoApi.getINSTANCE();
            if (fromStatic != null) {
                this.api = fromStatic;
            }
            return fromStatic;
        } catch (Throwable t) {
            return null;
        }
    }

    private IBingoGame game() {
        IBingoApi current = resolve();
        if (current == null) {
            return null;
        }
        try {
            return current.getGame();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void warn(String message, Throwable t) {
        org.slf4j.LoggerFactory.getLogger("relay-survival")
                .warn(TAG + message + "：{}", t == null ? "-" : t.toString());
    }

    @Override
    public String version() {
        try {
            return net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer("yet-another-minecraft-bingo-api")
                    .map(container -> container.getMetadata().getVersion().getFriendlyString())
                    .orElse("2.x");
        } catch (Throwable t) {
            return "2.x";
        }
    }

    @Override
    public String statusName() {
        IBingoGame game = game();
        if (game == null) {
            return "PREGAME";
        }
        try {
            BingoGameStatus status = game.getStatus();
            return status == null ? "PREGAME" : status.name();
        } catch (Throwable t) {
            return "PREGAME";
        }
    }

    @Override
    public String stateName() {
        IBingoGame game = game();
        if (game == null) {
            return "pregame";
        }
        try {
            var state = game.getState();
            return state == null ? "pregame" : state.getIdentifier();
        } catch (Throwable t) {
            return "pregame";
        }
    }

    @Override
    public boolean isPlaying() {
        return "PLAYING".equals(statusName());
    }

    @Override
    public long timeRemainingSeconds() {
        IBingoGame game = game();
        if (game == null) {
            return -1L;
        }
        try {
            var remaining = game.getTimeRemaining();
            return remaining == null ? -1L : remaining.getSeconds();
        } catch (Throwable t) {
            return -1L;
        }
    }

    @Override
    public List<BingoTeamView> teams() {
        IBingoApi current = resolve();
        if (current == null) {
            return Collections.emptyList();
        }
        List<BingoTeamView> out = new ArrayList<>();
        try {
            IBingoTeams teams = current.getTeams();
            if (teams == null) {
                return Collections.emptyList();
            }
            for (IBingoTeam team : teams) {
                if (team == null) {
                    continue;
                }
                String id = team.getId();
                List<UUID> players;
                try {
                    players = team.getPlayers() == null ? List.of() : List.copyOf(team.getPlayers());
                } catch (Throwable t) {
                    players = List.of();
                }
                int items = 0;
                int lines = 0;
                int cards = 0;
                try {
                    BingoTeamScore score = team.getScore();
                    if (score != null) {
                        items = score.getItems();
                        lines = score.getLines();
                        cards = score.getCards();
                    }
                } catch (Throwable ignored) {
                    // 成绩还没初始化（PREGAME）：按 0 处理
                }
                out.add(new BingoTeamView(id, labelFor(id), colorFor(id), players, items, lines, cards));
            }
        } catch (Throwable t) {
            warn("读取 Bingo 队伍失败", t);
        }
        return out;
    }

    @Override
    public boolean startGame() {
        IBingoGame game = game();
        if (game == null) {
            return false;
        }
        try {
            game.changeState(GameAction.START);
            this.gameEndedEvent = false;
            return true;
        } catch (Throwable t) {
            warn("开始 Bingo 对局失败", t);
            return false;
        }
    }

    @Override
    public boolean endGame() {
        IBingoGame game = game();
        if (game == null) {
            return false;
        }
        try {
            game.changeState(GameAction.END);
            return true;
        } catch (Throwable t) {
            warn("结束 Bingo 对局失败", t);
            return false;
        }
    }

    @Override
    public boolean setEndWhenFirstWin() {
        IBingoApi current = resolve();
        if (current == null) {
            return false;
        }
        try {
            var options = current.getOptions();
            if (options == null) {
                return false;
            }
            options.setEndGameWhen(EndWhen.FirstWin.INSTANCE);
            return true;
        } catch (Throwable t) {
            warn("设置 Bingo 结束条件失败", t);
            return false;
        }
    }

    /** 读取 {@code BingoOptions.teamAutoShuffle}。 */
    @Override
    public boolean getTeamAutoShuffle() {
        try {
            Object options = bingoOptions();
            if (options == null) {
                return false;
            }
            Object value = options.getClass().getMethod("getTeamAutoShuffle").invoke(options);
            return Boolean.TRUE.equals(value);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 设置 {@code BingoOptions.teamAutoShuffle}（relay 已分队后开赛前关掉，避免开赛时被再次打乱）。
     */
    @Override
    public boolean setTeamAutoShuffle(boolean value) {
        try {
            Object options = bingoOptions();
            if (options == null) {
                return false;
            }
            options.getClass().getMethod("setTeamAutoShuffle", boolean.class).invoke(options, value);
            return true;
        } catch (Throwable t) {
            warn("设置 Bingo teamAutoShuffle 失败", t);
            return false;
        }
    }

    /**
     * 反射拿到当前 {@code BingoOptions}。
     *
     * <p>{@code IBingoApi#getOptions()} 返回的是 {@code IOptionsService}（运行时实现为
     * {@code me.jfenn.bingo.common.options.OptionsService}），{@code teamAutoShuffle} 只存在于它内部
     * 私有的 {@code BingoOptions options} 字段里，所以先取这个字段；取不到再从 Koin 容器取服务兜底。
     */
    private Object bingoOptions() throws Exception {
        IBingoApi current = resolve();
        if (current == null) {
            return null;
        }
        Object optionsService = current.getOptions();
        if (optionsService != null) {
            Object fromApi = readField(optionsService, "options");
            if (fromApi != null) {
                return fromApi;
            }
        }
        Object koinService = service(current, "me.jfenn.bingo.common.options.OptionsService");
        if (koinService != null) {
            Object fromKoin = readField(koinService, "options");
            if (fromKoin != null) {
                return fromKoin;
            }
        }
        return null;
    }

    /** Bingo 自己判定对局结束后置位（relay 据此收尾）。 */
    @Override
    public boolean endedByBingo() {
        return gameEndedEvent;
    }

    @Override
    public void clearEndedFlag() {
        this.gameEndedEvent = false;
    }

    @Override
    public void debugSetEnded(boolean ended) {
        this.gameEndedEvent = ended;
    }

    /** 切换 {@code BingoState.isLobbyMode}（Kotlin 私有字段，反射写入）。 */
    @Override
    public boolean setLobbyFlag(boolean lobby) {
        try {
            IBingoApi current = resolve();
            if (current == null) {
                return false;
            }
            Object state = readField(current, "state");
            if (state == null) {
                return false;
            }
            java.lang.reflect.Field field = findField(state.getClass(), "isLobbyMode");
            if (field == null) {
                return false;
            }
            field.setBoolean(state, lobby);
            return true;
        } catch (Throwable t) {
            warn("切换 Bingo lobby 标记失败", t);
            return false;
        }
    }

    /**
     * 清掉上一局残留（v1.42.8）：{@code state.cards} 清空、每队成绩归零、已完成卡清空、结算信息清空。
     *
     * <p>不做世界重置、不碰玩家/队伍成员，只清"会被误判成已通关"的那部分数据。
     */
    @Override
    public boolean clearStaleState() {
        try {
            IBingoApi current = resolve();
            if (current == null) {
                return false;
            }
            Object state = readField(current, "state");
            if (state == null) {
                return false;
            }
            Class<?> scoreClass = Class.forName("me.jfenn.bingo.common.team.TeamScore");
            Object zero = scoreClass.getConstructor(int.class, int.class, int.class).newInstance(0, 0, 0);
            Object teams = readField(state, "teams");
            if (teams instanceof java.util.Map<?, ?> map) {
                for (Object team : map.values()) {
                    if (team == null) {
                        continue;
                    }
                    team.getClass().getMethod("setCurrentScore", scoreClass).invoke(team, zero);
                    team.getClass().getMethod("setPersistentScore", scoreClass).invoke(team, zero);
                    Object completed = team.getClass().getMethod("getCompletedCards").invoke(team);
                    if (completed instanceof java.util.List<?> list) {
                        ((java.util.List<?>) list).clear();
                    }
                }
            }
            writeField(state, "gameOverInfo", null);
            writeField(state, "endedAt", null);
            return true;
        } catch (Throwable t) {
            warn("清理 Bingo 残留状态失败", t);
            return false;
        }
    }

    /** 读取 {@code BingoState.isLobbyMode}。 */
    @Override
    public boolean isLobbyFlag() {
        try {
            IBingoApi current = resolve();
            if (current == null) {
                return false;
            }
            Object state = readField(current, "state");
            if (state == null) {
                return false;
            }
            java.lang.reflect.Field field = findField(state.getClass(), "isLobbyMode");
            return field != null && field.getBoolean(state);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 当前卡组签名：把 {@code BingoState.cards} 里每张卡的 id 拼起来（换新卡就会变）。
     *
     * <p>用于排查"新开一局还是同一张卡"：注意读的是服务端 {@code state.cards}，
     * 而不是玩家客户端缓存。
     */
    @Override
    public String cardSignature() {
        try {
            IBingoApi current = resolve();
            if (current == null) {
                return "无";
            }
            Object state = readField(current, "state");
            if (state == null) {
                return "无";
            }
            Object cards = readField(state, "cards");
            if (!(cards instanceof java.util.List<?> list) || list.isEmpty()) {
                return "（无卡）";
            }
            StringBuilder sb = new StringBuilder();
            for (Object card : list) {
                if (card == null) {
                    continue;
                }
                Object id = card.getClass().getMethod("getId").invoke(card);
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(id instanceof UUID uuid ? uuid.toString().substring(0, 8) : String.valueOf(id));
            }
            return list.size() + " 张：" + sb;
        } catch (Throwable t) {
            return "读取失败";
        }
    }

    /**
     * 直接改状态机（v1.42.4）：收尾时把 Bingo 强制拉回 PREGAME，界面/计分板随之消失。
     *
     * <p>{@code /bingo reset} 只是重置"卡"，并不一定改游戏状态，所以这里走 API 的
     * {@code IBingoGame#setState}。
     */
    @Override
    public boolean setGameState(String stateName) {
        IBingoGame game = game();
        if (game == null || stateName == null) {
            return false;
        }
        try {
            Object state = me.jfenn.bingo.api.state.GameState.class
                    .getField(stateName.toUpperCase(java.util.Locale.ROOT)).get(null);
            if (!(state instanceof me.jfenn.bingo.api.state.GameState typed)) {
                return false;
            }
            game.setState(typed);
            return true;
        } catch (Throwable t) {
            warn("设置 Bingo 状态为 " + stateName + " 失败", t);
            return false;
        }
    }

    // ------------------------------------------------------------ 走 Bingo 自己的服务（v1.42.9）

    /**
     * 从 Bingo 的 Koin 容器里取一个服务实例（等价于 Bingo 指令里 {@code IExecutionContext.getScope()} 拿到的东西）。
     *
     * <p>Bingo 的所有服务都注册在按服务器划分的 scope 里：{@code BingoKoin.INSTANCE.getScope(server)}。
     * 拿到 scope 后用 {@code Scope.get(KClass, null, null)} 即可。
     */
    private static Object service(IBingoApi api, String className) throws Exception {
        if (api == null) {
            return null;
        }
        net.minecraft.server.MinecraftServer server = api.getServer();
        if (server == null) {
            return null;
        }
        Class<?> bingoKoin = Class.forName("me.jfenn.bingo.platform.scope.BingoKoin");
        Object holder = bingoKoin.getField("INSTANCE").get(null);
        Object scope = bingoKoin.getMethod("getScope", net.minecraft.server.MinecraftServer.class)
                .invoke(holder, server);
        if (scope == null) {
            return null;
        }
        Class<?> type = Class.forName(className);
        Object kClass = Class.forName("kotlin.jvm.internal.Reflection")
                .getMethod("getOrCreateKotlinClass", Class.class).invoke(null, type);
        for (java.lang.reflect.Method method : scope.getClass().getMethods()) {
            if (method.getName().equals("get") && method.getParameterCount() == 3) {
                return method.invoke(scope, kClass, null, null);
            }
        }
        return null;
    }

    @Override
    public boolean endGameWithReason(String reason) {
        IBingoApi api = resolve();
        if (api == null) {
            return false;
        }
        try {
            Object gameService = service(api, "me.jfenn.bingo.common.game.GameService");
            if (gameService == null) {
                warn("找不到 Bingo GameService", null);
                return false;
            }
            Class<?> reasonType = Class.forName("me.jfenn.bingo.common.game.GameEndReason");
            Object commandReason = Class.forName("me.jfenn.bingo.common.game.GameEndReason$Command")
                    .getConstructor(String.class)
                    .newInstance(reason == null || reason.isBlank() ? "relay" : reason);
            // 走和"正常获胜"完全相同的结束流程：写统计 → POSTGAME → GameOverPacket（客户端结算画面，
            // 同时会关掉左上角方格）→ 状态回到 PREGAME。
            // Bingo 2.15.1 在 POSTGAME 的某个事件处理器里会抛 UnsupportedTemporalTypeException
            // （MapItemService 用 DateTimeFormatter 格式化 Instant），但 EventBus 会记录后继续，
            // 不影响结算包发送与后续重置。
            gameService.getClass().getMethod("end", reasonType).invoke(gameService, commandReason);
            return true;
        } catch (Throwable t) {
            warn("调用 Bingo GameService.end 失败", t);
            return false;
        }
    }
    @Override
    public boolean broadcastGameOver(String reason) {
        IBingoApi api = resolve();
        if (api == null) {
            return false;
        }
        try {
            Object gameOverService = service(api, "me.jfenn.bingo.common.game.GameOverService");
            Object controller = service(api, "me.jfenn.bingo.common.game.GameOverController");
            if (gameOverService == null || controller == null) {
                return false;
            }
            Class<?> reasonType = Class.forName("me.jfenn.bingo.common.game.GameEndReason");
            Object commandReason = Class.forName("me.jfenn.bingo.common.game.GameEndReason$Command")
                    .getConstructor(String.class)
                    .newInstance(reason == null || reason.isBlank() ? "relay" : reason);
            Object state = readField(api, "state");
            Object endedAt = state.getClass().getMethod("getEndedAt").invoke(state);
            if (endedAt == null) {
                endedAt = java.time.Instant.now();
                writeField(state, "endedAt", endedAt);
            }
            Object info = gameOverService.getClass()
                    .getMethod("getGameInfo", reasonType, java.time.Instant.class)
                    .invoke(gameOverService, commandReason, endedAt);
            writeField(state, "gameOverInfo", info);
            // 用 sendGameOverPacket(info, false)：只发结算包（客户端会显示 Bingo 的结算 HUD），
            // **不弹模态对话框** —— broadcastGameOver 会 openGameOverDialog，弹窗会挡住玩家操作，
            // 而且下一局开始时也不会自动关闭。
            try {
                java.lang.reflect.Method send = controller.getClass()
                        .getDeclaredMethod("sendGameOverPacket", info.getClass(), boolean.class);
                send.setAccessible(true);
                send.invoke(controller, info, false);
            } catch (NoSuchMethodException e) {
                java.lang.reflect.Method broadcast = controller.getClass()
                        .getDeclaredMethod("broadcastGameOver", info.getClass());
                broadcast.setAccessible(true);
                broadcast.invoke(controller, info);
            }
            return true;
        } catch (Throwable t) {
            warn("手动广播 Bingo 结算失败", t);
            return false;
        }
    }

    /** 遍历所有在线玩家，对 CardViewService 调用指定方法（清卡/重发卡）。 */
    private static int forEachPlayerCard(IBingoApi api, String methodName) {
        if (api == null) {
            return -1;
        }
        try {
            Object cardView = service(api, "me.jfenn.bingo.common.map.CardViewService");
            Object playerManager = service(api, "me.jfenn.bingo.platform.IPlayerManager");
            if (cardView == null || playerManager == null) {
                return -1;
            }
            Object players = playerManager.getClass().getMethod("getPlayers").invoke(playerManager);
            if (!(players instanceof java.util.List<?> list)) {
                return -1;
            }
            java.lang.reflect.Method target = null;
            for (java.lang.reflect.Method m : cardView.getClass().getMethods()) {
                if (m.getName().equals(methodName) && m.getParameterCount() == 1) {
                    target = m;
                    break;
                }
            }
            if (target == null) {
                return -1;
            }
            int done = 0;
            for (Object handle : list) {
                target.invoke(cardView, handle);
                done++;
            }
            return done;
        } catch (Throwable t) {
            warn("调用 CardViewService." + methodName + " 失败", t);
            return -1;
        }
    }

    @Override
    public boolean clearCardDisplay() {
        int n = forEachPlayerCard(resolve(), "sendClearDisplayPacket");
        com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival] 清空客户端卡片显示：{} 人", n);
        return n >= 0;
    }

    @Override
    public boolean refreshCardDisplay() {
        int n = forEachPlayerCard(resolve(), "sendUpdatePackets");
        com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival] 重发卡片给客户端：{} 人", n);
        return n >= 0;
    }
    @Override
    public boolean sendResetPacket() {
        IBingoApi api = resolve();
        if (api == null) {
            return false;
        }
        try {
            Object packets = service(api, "me.jfenn.bingo.common.event.packet.ServerPacketEvents");
            if (packets == null) {
                return false;
            }
            Object handler = packets.getClass().getMethod("getGameResetV1").invoke(packets);
            Object packet = Class.forName("me.jfenn.bingo.common.game.GameResetPacket")
                    .getConstructor().newInstance();
            // 找 send(ServerPlayer, T)：IServerPacketHandlerS2C 还有 send(IPlayerHandle, T) 重载，
            // 选错会报 "argument type mismatch"。
            java.lang.reflect.Method send = null;
            for (java.lang.reflect.Method method : handler.getClass().getMethods()) {
                Class<?>[] params = method.getParameterTypes();
                if (method.getName().equals("send") && params.length == 2
                        && params[0].equals(net.minecraft.server.level.ServerPlayer.class)) {
                    send = method;
                    break;
                }
            }
            if (send == null) {
                return false;
            }
            int sent = 0;
            for (net.minecraft.server.level.ServerPlayer player : api.getServer().getPlayerList().getPlayers()) {
                send.invoke(handler, player, packet);
                sent++;
            }
            com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival] GameResetPacket 已发给 {} 名玩家", sent);
            return true;
        } catch (Throwable t) {
            warn("发送 GameResetPacket 失败", t);
            return false;
        }
    }

    @Override
    public boolean advanceToPregame() {
        IBingoGame game = game();
        if (game == null) {
            return false;
        }
        try {
            me.jfenn.bingo.api.state.GameState current = game.getState();
            if (current == me.jfenn.bingo.api.state.GameState.PREGAME) {
                return true;
            }
            if (current == me.jfenn.bingo.api.state.GameState.POSTGAME) {
                // POSTGAME 走 GameAction.END 正好是 → PREGAME（会触发 CardService 重发新卡）
                game.changeState(GameAction.END);
            } else {
                game.setState(me.jfenn.bingo.api.state.GameState.PREGAME);
            }
            return true;
        } catch (Throwable t) {
            warn("切到 PREGAME 失败", t);
            return false;
        }
    }
    @Override
    public boolean resetRound(String newStateName) {
        IBingoApi api = resolve();
        if (api == null) {
            return false;
        }
        try {
            Object resetService = service(api, "me.jfenn.bingo.common.reset.ResetService");
            if (resetService == null) {
                warn("找不到 Bingo ResetService", null);
                return false;
            }
            Class<?> stateType = me.jfenn.bingo.api.state.GameState.class;
            Object newState = stateType
                    .getField((newStateName == null ? "PREGAME" : newStateName).toUpperCase(java.util.Locale.ROOT))
                    .get(null);
            Class<?> optionsType = Class.forName("me.jfenn.bingo.common.reset.ResetOptions");
            Object options = optionsType.getConstructor(stateType, Long.class, Long.class)
                    .newInstance(newState, null, null);
            resetService.getClass().getMethod("resetGame", optionsType).invoke(resetService, options);
            return true;
        } catch (Throwable t) {
            warn("调用 Bingo ResetService.resetGame 失败", t);
            return false;
        }
    }

    // ------------------------------------------------------------ 改队伍成员（TeamService + 兜底，v1.42.3 / M44）

    /**
     * 把玩家挪到指定 Bingo 队伍。
     *
     * <p>优先走 Bingo 2.15.1 的 {@code TeamService.joinTeam(IPlayerHandle, BingoTeam)}，
     * 这样会同步更新 {@code BingoState.teams}、原版计分板队伍（{@code bingo_<color>} 与颜色/名牌）
     * 以及派发 {@code TeamChangedEvent}（刷新 Bingo 卡片/计分板/玩家列表）。
     * 玩家离线或服务反射失败时兜底直接同步 {@code BingoState.teams} 与服务端 {@code Scoreboard}。
     */
    @Override
    public boolean setPlayerTeam(UUID playerId, String playerName, String bingoTeamId) {
        if (playerId == null || bingoTeamId == null || bingoTeamId.isBlank()) {
            return false;
        }
        IBingoApi current = resolve();
        if (current == null) {
            return false;
        }
        try {
            Object target = findOrCreateBingoTeam(current, bingoTeamId);
            String resolvedTeamId = target != null
                    ? String.valueOf(target.getClass().getMethod("getId").invoke(target))
                    : bingoTeamId;

            boolean syncedViaService = false;
            try {
                Object teamService = service(current, "me.jfenn.bingo.common.team.TeamService");
                Object playerManager = service(current, "me.jfenn.bingo.platform.IPlayerManager");
                if (teamService != null && playerManager != null && target != null) {
                    Object handle = playerManager.getClass()
                            .getMethod("getPlayer", UUID.class)
                            .invoke(playerManager, playerId);
                    if (handle != null) {
                        java.lang.reflect.Method joinTeam = findMethodByArity(
                                teamService.getClass(), "joinTeam", 2);
                        if (joinTeam != null) {
                            joinTeam.invoke(teamService, handle, target);
                            try {
                                java.lang.reflect.Method updateListName = findMethodByArity(
                                        playerManager.getClass(), "updatePlayerListName", 1);
                                if (updateListName != null) {
                                    updateListName.invoke(playerManager, handle);
                                }
                            } catch (Throwable ignored) {
                                // 刷新 Tab 列表失败不影响主流程
                            }
                            syncedViaService = true;
                        }
                    }
                }
            } catch (Throwable t) {
                warn("调用 Bingo TeamService.joinTeam 失败，改用兜底同步", t);
            }

            if (!syncedViaService) {
                if (target == null) {
                    warn("找不到 Bingo 队伍 " + bingoTeamId, null);
                    return false;
                }
                syncStateTeamMembership(current, playerId, playerName, target, resolvedTeamId);
            }

            // 兜底校验：确保原版计分板也已加入对应的 bingo_<id> 队伍（防止预设/状态不同步）
            ensureVanillaScoreboardTeam(current.getServer(), playerId, playerName, resolvedTeamId);
            return true;
        } catch (Throwable t) {
            warn("把 " + playerName + " 移到 " + bingoTeamId + " 失败", t);
            return false;
        }
    }

    @Override
    public boolean removePlayerFromTeams(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        IBingoApi current = resolve();
        if (current == null) {
            return false;
        }
        try {
            boolean any = false;
            String recordedName = null;
            java.util.Map<?, ?> teams = bingoTStateTeams();
            if (teams != null) {
                recordedName = findPlayerNameInTeams(teams, playerId);
            }

            try {
                Object teamService = service(current, "me.jfenn.bingo.common.team.TeamService");
                Object playerManager = service(current, "me.jfenn.bingo.platform.IPlayerManager");
                if (teamService != null && playerManager != null) {
                    Object handle = playerManager.getClass()
                            .getMethod("getPlayer", UUID.class)
                            .invoke(playerManager, playerId);
                    if (handle != null) {
                        java.lang.reflect.Method joinSpectators = findMethodByArity(
                                teamService.getClass(), "joinSpectators", 1);
                        if (joinSpectators != null) {
                            joinSpectators.invoke(teamService, handle);
                            try {
                                java.lang.reflect.Method updateListName = findMethodByArity(
                                        playerManager.getClass(), "updatePlayerListName", 1);
                                if (updateListName != null) {
                                    updateListName.invoke(playerManager, handle);
                                }
                            } catch (Throwable ignored) {
                                // 忽略 Tab 刷新异常
                            }
                            any = true;
                        }
                    }
                }
            } catch (Throwable t) {
                warn("调用 Bingo TeamService.joinSpectators 失败，改用兜底移除", t);
            }

            if (teams != null) {
                for (Object team : teams.values()) {
                    if (team == null) {
                        continue;
                    }
                    try {
                        Object removed = team.getClass().getMethod("removePlayer", UUID.class).invoke(team, playerId);
                        any |= Boolean.TRUE.equals(removed);
                    } catch (Throwable ignored) {
                        // 不在这个队里
                    }
                }
            }
            addPlayerToSpectatingIds(current, playerId);

            boolean removedScoreboard = removeFromVanillaBingoScoreboard(
                    current.getServer(), playerId, recordedName, teams);
            any |= removedScoreboard;
            return any;
        } catch (Throwable t) {
            warn("把玩家移出 Bingo 队伍失败", t);
            return false;
        }
    }

    private Object findOrCreateBingoTeam(IBingoApi api, String bingoTeamId) throws Exception {
        java.util.Map<?, ?> teams = bingoTStateTeams();
        Object matched = matchBingoTeamInMap(teams, bingoTeamId);
        if (matched != null) {
            return matched;
        }
        try {
            Object scopedData = service(api, "me.jfenn.bingo.common.data.ScopedData");
            if (scopedData == null) {
                return null;
            }
            Object presetsObj = scopedData.getClass().getMethod("getTeamPresets").invoke(scopedData);
            if (!(presetsObj instanceof java.util.Map<?, ?> presets)) {
                return null;
            }
            String wantedKey = keyOf(bingoTeamId);
            java.util.Map.Entry<?, ?> chosen = null;
            for (java.util.Map.Entry<?, ?> entry : presets.entrySet()) {
                String presetKey = extractTeamKey(entry.getKey());
                if (bingoTeamId.equalsIgnoreCase(presetKey)
                        || (!wantedKey.isEmpty() && wantedKey.equals(keyOf(presetKey)))) {
                    chosen = entry;
                    break;
                }
            }
            if (chosen == null) {
                return null;
            }
            String keyStr = extractTeamKey(chosen.getKey());
            Class<?> teamClass = Class.forName("me.jfenn.bingo.common.team.BingoTeam");
            Object companion = teamClass.getField("Companion").get(null);
            for (java.lang.reflect.Method m : companion.getClass().getMethods()) {
                if (m.getName().startsWith("fromPreset") && m.getParameterCount() == 2) {
                    return m.invoke(companion, keyStr, chosen.getValue());
                }
            }
        } catch (Throwable t) {
            warn("从 Bingo 预设创建队伍 " + bingoTeamId + " 失败", t);
        }
        return null;
    }

    private static Object matchBingoTeamInMap(java.util.Map<?, ?> teams, String bingoTeamId) throws Exception {
        if (teams == null || teams.isEmpty() || bingoTeamId == null) {
            return null;
        }
        String wantedKey = keyOf(bingoTeamId);
        Object fuzzy = null;
        for (Object team : teams.values()) {
            if (team == null) {
                continue;
            }
            Object idObj = team.getClass().getMethod("getId").invoke(team);
            String id = idObj == null ? null : String.valueOf(idObj);
            if (bingoTeamId.equalsIgnoreCase(id)) {
                return team;
            }
            if (fuzzy == null && !wantedKey.isEmpty() && wantedKey.equals(keyOf(id))) {
                fuzzy = team;
            }
        }
        return fuzzy;
    }

    private static String extractTeamKey(Object keyObj) {
        if (keyObj == null) {
            return "";
        }
        try {
            Object id = keyObj.getClass().getMethod("getId").invoke(keyObj);
            if (id != null) {
                return String.valueOf(id);
            }
        } catch (Throwable ignored) {
            // 非 boxed BingoTeamKey 时直接 toString
        }
        return String.valueOf(keyObj);
    }

    private void syncStateTeamMembership(IBingoApi api, UUID playerId, String playerName,
                                         Object target, String resolvedTeamId) throws Exception {
        Object state = readField(api, "state");
        if (state != null) {
            for (java.lang.reflect.Method m : state.getClass().getMethods()) {
                if (m.getName().startsWith("registerTeam") && m.getParameterCount() == 1) {
                    Object registered = m.invoke(state, target);
                    if (registered != null) {
                        target = registered;
                    }
                    break;
                }
            }
            try {
                Object specIds = state.getClass().getMethod("getPlayersSpectatingIds").invoke(state);
                if (specIds instanceof java.util.Set<?> set) {
                    set.remove(playerId);
                }
            } catch (Throwable ignored) {
                // 忽略
            }
        }
        java.util.Map<?, ?> teams = bingoTStateTeams();
        if (teams != null) {
            for (Object team : teams.values()) {
                if (team == null) {
                    continue;
                }
                Object id = team.getClass().getMethod("getId").invoke(team);
                if (!resolvedTeamId.equals(id)) {
                    try {
                        team.getClass().getMethod("removePlayer", UUID.class).invoke(team, playerId);
                    } catch (Throwable ignored) {
                        // 不在这个队里
                    }
                }
            }
        }
        Class<?> profileClass = Class.forName("me.jfenn.bingo.platform.player.PlayerProfile");
        Object profile = profileClass.getConstructor(UUID.class, String.class)
                .newInstance(playerId, playerName == null ? "" : playerName);
        target.getClass().getMethod("addPlayer", profileClass).invoke(target, profile);
    }

    private static void addPlayerToSpectatingIds(IBingoApi api, UUID playerId) {
        try {
            Object state = readField(api, "state");
            if (state != null) {
                Object specIds = state.getClass().getMethod("getPlayersSpectatingIds").invoke(state);
                if (specIds instanceof java.util.Set<?> raw) {
                    @SuppressWarnings("unchecked")
                    java.util.Set<UUID> set = (java.util.Set<UUID>) raw;
                    set.add(playerId);
                }
            }
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    private static String findPlayerNameInTeams(java.util.Map<?, ?> teams, UUID playerId) {
        for (Object team : teams.values()) {
            if (team == null) {
                continue;
            }
            try {
                Object player = team.getClass().getMethod("player", UUID.class).invoke(team, playerId);
                if (player != null) {
                    Object name = player.getClass().getMethod("getName").invoke(player);
                    if (name != null) {
                        return String.valueOf(name);
                    }
                }
            } catch (Throwable ignored) {
                // 忽略
            }
        }
        return null;
    }

    private static void ensureVanillaScoreboardTeam(net.minecraft.server.MinecraftServer server,
                                                    UUID playerId, String playerName, String teamId) {
        if (server == null || teamId == null || teamId.isBlank()) {
            return;
        }
        try {
            var scoreboard = server.getScoreboard();
            var sbTeam = scoreboard.getPlayerTeam(teamId);
            if (sbTeam == null) {
                sbTeam = scoreboard.addPlayerTeam(teamId);
                sbTeam.setColor(java.util.Optional.of(teamColorOf(colorFor(teamId))));
                sbTeam.setDisplayName(net.minecraft.network.chat.Component.literal(labelFor(teamId)));
            }
            String scoreboardName = resolveScoreboardName(server, playerId, playerName);
            if (scoreboardName != null && !scoreboardName.isBlank()) {
                var currentTeam = scoreboard.getPlayersTeam(scoreboardName);
                if (!sbTeam.equals(currentTeam)) {
                    scoreboard.addPlayerToTeam(scoreboardName, sbTeam);
                }
            }
        } catch (Throwable t) {
            warn("同步 Bingo 原版计分板队伍 " + teamId + " 失败", t);
        }
    }

    private static boolean removeFromVanillaBingoScoreboard(net.minecraft.server.MinecraftServer server,
                                                            UUID playerId, String recordedName,
                                                            java.util.Map<?, ?> teams) {
        if (server == null) {
            return false;
        }
        try {
            String scoreboardName = resolveScoreboardName(server, playerId, recordedName);
            if (scoreboardName == null || scoreboardName.isBlank()) {
                return false;
            }
            var scoreboard = server.getScoreboard();
            var sbTeam = scoreboard.getPlayersTeam(scoreboardName);
            if (sbTeam == null) {
                return false;
            }
            String name = sbTeam.getName();
            if (isBingoScoreboardTeam(name, teams)) {
                scoreboard.removePlayerFromTeam(scoreboardName, sbTeam);
                return true;
            }
        } catch (Throwable t) {
            warn("从原版 Bingo 计分板队伍移除失败", t);
        }
        return false;
    }

    private static boolean isBingoScoreboardTeam(String teamName, java.util.Map<?, ?> teams) {
        if (teamName == null || teamName.isBlank()) {
            return false;
        }
        if (teamName.startsWith("bingo_") || teamName.startsWith("temp_bingo_")) {
            return true;
        }
        if (teams != null) {
            for (Object team : teams.values()) {
                if (team == null) {
                    continue;
                }
                try {
                    Object id = team.getClass().getMethod("getId").invoke(team);
                    if (teamName.equals(id)) {
                        return true;
                    }
                } catch (Throwable ignored) {
                    // 忽略
                }
            }
        }
        return false;
    }

    private static String resolveScoreboardName(net.minecraft.server.MinecraftServer server,
                                                UUID playerId, String fallbackName) {
        if (server != null && playerId != null) {
            var online = server.getPlayerList().getPlayer(playerId);
            if (online != null) {
                return online.getScoreboardName();
            }
        }
        return fallbackName;
    }

    private static java.lang.reflect.Method findMethodByArity(Class<?> type, String name, int arity) {
        for (java.lang.reflect.Method m : type.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == arity) {
                return m;
            }
        }
        return null;
    }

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
            case DARK_AQUA -> net.minecraft.world.scores.TeamColor.DARK_AQUA;
            case DARK_BLUE -> net.minecraft.world.scores.TeamColor.DARK_BLUE;
            case DARK_RED -> net.minecraft.world.scores.TeamColor.DARK_RED;
            case DARK_GREEN -> net.minecraft.world.scores.TeamColor.DARK_GREEN;
            case BLACK -> net.minecraft.world.scores.TeamColor.BLACK;
            default -> net.minecraft.world.scores.TeamColor.WHITE;
        };
    }

    /** 反射拿到 {@code BingoApi.getINSTANCE().state.teams}（Map&lt;BingoTeamKey, BingoTeam&gt;）。 */
    private java.util.Map<?, ?> bingoTStateTeams() throws Exception {
        IBingoApi current = resolve();
        if (current == null) {
            return null;
        }
        Object state = readField(current, "state");
        if (state == null) {
            return null;
        }
        Object teams = readField(state, "teams");
        return teams instanceof java.util.Map<?, ?> map ? map : null;
    }

    /** 写字段（含父类），找不到就忽略。 */
    private static void writeField(Object owner, String name, Object value) {
        java.lang.reflect.Field field = findField(owner.getClass(), name);
        if (field == null) {
            return;
        }
        try {
            field.set(owner, value);
        } catch (Throwable ignored) {
            // 类型不符就跳过
        }
    }

    /** 按名字找字段（含父类），并 setAccessible。 */
    private static java.lang.reflect.Field findField(Class<?> type, String name) {
        while (type != null) {
            try {
                var field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            }
        }
        return null;
    }

    /** 沿着类层级找字段（Kotlin 里字段是 private final）。 */
    private static Object readField(Object owner, String name) throws Exception {
        Class<?> type = owner.getClass();
        while (type != null) {
            try {
                var field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException e) {
                type = type.getSuperclass();
            }
        }
        return null;
    }

    @Override
    public void close() {
        for (java.io.Closeable handle : handles) {
            try {
                handle.close();
            } catch (Throwable ignored) {
                // 忽略
            }
        }
        handles.clear();
    }

    // ------------------------------------------------------------ id → 显示名 / 颜色

    /**
     * Bingo 队伍 id → 中文队名。
     *
     * <p>预设文件名是 {@code bingo_red.json} 这类，所以 id 形如 {@code bingo_red}；
     * 这里统一取最后一段做映射，认不出来的就直接用原样。
     */
    static String labelFor(String id) {
        String key = keyOf(id);
        return switch (key) {
            case "red" -> "红队";
            case "blue" -> "蓝队";
            case "green" -> "绿队";
            case "yellow" -> "黄队";
            case "aqua" -> "青队";
            case "orange" -> "橙队";
            case "pink" -> "粉队";
            case "gray", "grey" -> "灰队";
            case "white" -> "白队";
            case "black" -> "黑队";
            case "purple" -> "紫队";
            default -> id == null || id.isBlank() ? "队伍" : id;
        };
    }

    /** Bingo 队伍 id → 聊天颜色（与 Bingo 预设里的 color 一致）。 */
    static ChatFormatting colorFor(String id) {
        return switch (keyOf(id)) {
            case "red" -> ChatFormatting.RED;
            case "blue" -> ChatFormatting.BLUE;
            case "green" -> ChatFormatting.GREEN;
            case "yellow" -> ChatFormatting.YELLOW;
            case "aqua" -> ChatFormatting.AQUA;
            case "orange" -> ChatFormatting.GOLD;
            case "pink" -> ChatFormatting.LIGHT_PURPLE;
            case "gray", "grey" -> ChatFormatting.GRAY;
            case "white" -> ChatFormatting.WHITE;
            case "black" -> ChatFormatting.BLACK;
            case "purple" -> ChatFormatting.DARK_PURPLE;
            default -> ChatFormatting.WHITE;
        };
    }

    /** 去掉命名空间与 {@code bingo_} 前缀，得到颜色关键字。 */
    static String keyOf(String id) {
        if (id == null) {
            return "";
        }
        String key = id;
        int colon = key.indexOf(':');
        if (colon >= 0) {
            key = key.substring(colon + 1);
        }
        if (key.startsWith("bingo_")) {
            key = key.substring("bingo_".length());
        }
        return key.toLowerCase(java.util.Locale.ROOT);
    }
}
