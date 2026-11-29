package com.jhjack.relay.bingo;

import java.util.List;

/**
 * Bingo 模组的桥接接口（**故意不引用任何 Bingo 类型**）。
 *
 * <p>这样即使服务器没装 Bingo，{@link BingoAdapter} 与 {@code RelayGame} 也不会因为类加载失败而崩：
 * 真正接触 Bingo API 的实现类 {@code com.jhjack.relay.bingo.api.BingoApiBridge}
 * 只有在确认模组存在时才会被反射加载。
 */
public interface BingoBridge {

    /** Bingo API 版本（日志/自检用）。 */
    String version();

    /** 当前对局状态名（{@code PREGAME}/{@code PLAYING}/{@code POSTGAME}…）。 */
    String statusName();

    /** 当前状态机标识（{@code pregame}/{@code playing}/{@code postgame}…）。 */
    String stateName();

    /** 是否正在进行 Bingo 对局。 */
    boolean isPlaying();

    /** 剩余时间（秒）；无限制返回 {@code -1}。 */
    long timeRemainingSeconds();

    /** 当前所有 Bingo 队伍（含成绩）。 */
    List<BingoTeamView> teams();

    /** 开始一局 Bingo（等价 {@code /bingo start}）。 */
    boolean startGame();

    /** 结束当前 Bingo 对局（等价 {@code /bingo end}）。 */
    boolean endGame();

    /** 把 Bingo 的结束条件设为"第一支获胜的队伍出现即结束"。 */
    boolean setEndWhenFirstWin();

    /** Bingo 自己是否已经判定对局结束（收到 GAME_ENDED）。 */
    boolean endedByBingo();

    /**
     * 清掉"已结束"标记（v1.42.4）。
     *
     * <p>{@code GAME_ENDED} 是**粘性**的：玩家手动 {@code /bingo end} 之后它一直是 true，
     * relay 下一次开局会在几秒内误判"Bingo 已经结束"并把自己停掉。
     */
    void clearEndedFlag();

    /** 临时切换 Bingo 的"lobby 模式"标记（{@code /bingo reset} 的 requires 依赖它）。 */
    boolean setLobbyFlag(boolean lobby);

    /**
     * 直接清掉上一局残留（v1.42.8）：卡组、每队成绩、已完成卡、结算信息。
     *
     * <p>官方 {@code /bingo reset} 受权限/lobby 限制，这里用反射做等价的最小清理，
     * 保证新一局不会在进 PLAYING 的瞬间用旧成绩判赢。
     */
    boolean clearStaleState();

    /** 读取当前的 lobby 标记（用于"改完再恢复"）。 */
    boolean isLobbyFlag();

    /** 当前 Bingo 卡组的签名（卡 id）；换了新卡就会变（用于排查"新开一局还是同一张卡"）。 */
    String cardSignature();

    /** 直接把 Bingo 状态机设到指定状态（例如收尾时强制回 PREGAME，让界面消失）。 */
    boolean setGameState(String stateName);

    /**
     * 走 Bingo **自己的结束流程**（{@code GameService.end}）：写结算信息、发 GameOverPacket
     * （客户端结算动画）、写统计，并把状态推到 POSTGAME。
     */
    boolean endGameWithReason(String reason);

    /**
     * 走 Bingo **自己的整局重置**（{@code ResetService.resetGame}）：清卡组/成绩/结算信息，
     * **给所有客户端发 GameResetPacket**（左上角方格随即消失），最后把状态切到指定值。
     */
    boolean resetRound(String newStateName);

    /** 手动补发结算包（GameService.end 因 Bingo 自身 bug 抛异常时用）。 */
    boolean broadcastGameOver(String reason);

    /** 给所有客户端发 GameResetPacket（清掉左上角 5×5 方格）。 */
    boolean sendResetPacket();

    /** POSTGAME → PREGAME（走事件，让 CardService 重发新卡）。 */
    boolean advanceToPregame();

    /** 清空所有客户端卡片显示（左上角 5×5）。 */
    boolean clearCardDisplay();

    /** 把所有队伍的卡片重新推送给客户端（新一局用）。 */
    boolean refreshCardDisplay();

    /** 诊断用：强制把"已结束"标记设成指定值（只在自测里用，模拟手动 /bingo end 的残留）。 */
    void debugSetEnded(boolean ended);

    /**
     * 把某位玩家挪到指定的 Bingo 队伍（v1.42.3）。
     *
     * <p>Bingo 2.15.1 没有 {@code /bingo join}，也没有公开的入队 API，只能反射
     * {@code BingoState.teams[..].addPlayer(PlayerProfile)} 来改队伍成员。
     *
     * @return true = 已经确认该玩家在该队里
     */
    boolean setPlayerTeam(java.util.UUID playerId, String playerName, String bingoTeamId);

    /** 把某位玩家从所有 Bingo 队伍里移除（{@code /relay remove} 用）。 */
    boolean removePlayerFromTeams(java.util.UUID playerId);

    /** 读取 Bingo 的团队自动洗牌选项（{@code BingoOptions.teamAutoShuffle}）。 */
    boolean getTeamAutoShuffle();

    /**
     * 设置 Bingo 的团队自动洗牌选项（{@code BingoOptions.teamAutoShuffle}）。
     *
     * <p>relay 已按原有 relay/原版分队把玩家写进 Bingo 队伍后，若该选项为 {@code true}，
     * Bingo 的 {@code GameService.start} 会在开赛时再调一次 {@code shuffleTeams} 把队伍打乱，
     * 因此开赛前需要通过这里把它关掉。
     */
    boolean setTeamAutoShuffle(boolean value);

    /** 解除注册的事件监听。 */
    void close();
}
