package com.jhjack.relay.game;

import com.jhjack.relay.RelayMod;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Method;

/**
 * 给假人"补移动包"（v1.42.6）：让 Carpet 机器人能真正参与 Bingo 对局。
 *
 * <p>为什么需要：Bingo 的 {@code WaitUntilLoadedController} 在 {@code LOADING} 状态下要求
 * **每一名在 Bingo 队伍里的玩家**都在「进入 LOADING + 40ms」之后发过一个
 * {@code ServerboundMovePlayerPacket}，并且要在 40 秒内全部满足；否则它直接放弃、永久卡在 LOADING。
 * 假人没有真实客户端，永远不发这个包。
 *
 * <p>做法不是伪造私有状态，而是**调用 Bingo 自己的处理入口**：
 * {@code ServerPlayNetworkHandlerMixinHandler#onPlayerMove(ServerPlayer)} —— 这正是它的 mixin 在收到
 * 移动包时调用的方法，所以后续行为（记录时间戳、触发事件）与真人完全一致。
 *
 * <p>只在 relay 的 Bingo 局开始后的一段时间内、每 5 tick 对假人调用一次；失败一次就永久停用（不刷屏）。
 */
public final class BingoFakeMotion {

    /** Bingo 记录移动时间的处理类（2.15.x）。 */
    private static final String HANDLER_CLASS = "me.jfenn.bingo.mixinhandler.ServerPlayNetworkHandlerMixinHandler";

    private static Object handler;
    private static Method onPlayerMove;
    private static boolean unavailable;

    private BingoFakeMotion() {
    }

    /**
     * 给所有在线假人补一次"移动"。
     *
     * @return 本次补了多少个假人
     */
    public static int feed(MinecraftServer server) {
        if (unavailable || server == null) {
            return 0;
        }
        try {
            if (handler == null) {
                Class<?> type = Class.forName(HANDLER_CLASS);
                handler = type.getField("INSTANCE").get(null);
                onPlayerMove = type.getMethod("onPlayerMove", ServerPlayer.class);
            }
            int fed = 0;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (!FakePlayers.isFake(player)) {
                    continue;
                }
                try {
                    onPlayerMove.invoke(handler, player);
                    fed++;
                } catch (Throwable inner) {
                    // 单个失败不影响其它假人
                }
            }
            return fed;
        } catch (Throwable t) {
            unavailable = true;
            RelayMod.LOGGER.warn("[RelaySurvival] 无法调用 Bingo 的移动处理（假人将无法通过 loading 判定）", t);
            return 0;
        }
    }

    /** 给单个玩家补一次（诊断指令 {@code /relay debug bingomotion} 用，真人也能用来看反射是否通）。 */
    public static boolean feedFor(ServerPlayer player) {
        if (unavailable || player == null) {
            return false;
        }
        try {
            if (handler == null) {
                Class<?> type = Class.forName(HANDLER_CLASS);
                handler = type.getField("INSTANCE").get(null);
                onPlayerMove = type.getMethod("onPlayerMove", ServerPlayer.class);
            }
            onPlayerMove.invoke(handler, player);
            return true;
        } catch (Throwable t) {
            unavailable = true;
            RelayMod.LOGGER.warn("[RelaySurvival] 调用 Bingo onPlayerMove 失败", t);
            return false;
        }
    }

    /** 诊断：读回 Bingo 记录的"最后一次移动时间"（null = 还没记录，正是假人卡 loading 的原因）。 */
    public static Object lastMovementFor(ServerPlayer player) {
        if (player == null) {
            return null;
        }
        try {
            if (handler == null) {
                Class<?> type = Class.forName(HANDLER_CLASS);
                handler = type.getField("INSTANCE").get(null);
                onPlayerMove = type.getMethod("onPlayerMove", ServerPlayer.class);
            }
            Method getter = handler.getClass().getMethod("getLastPlayerMovement", ServerPlayer.class);
            return getter.invoke(handler, player);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 是否还能用（用于 /relay debug bingo）。 */
    public static boolean available() {
        return !unavailable;
    }
}
