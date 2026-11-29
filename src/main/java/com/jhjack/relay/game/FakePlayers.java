package com.jhjack.relay.game;

import net.minecraft.server.level.ServerPlayer;

/**
 * 假人（Carpet 机器人等）识别（v1.42.5）。
 *
 * <p>为什么 Bingo 模式必须排除它们：Bingo 的 {@code WaitUntilLoadedController} 在
 * {@code LOADING} 状态下要求**每一名"在 Bingo 队伍里"的玩家**都在 loading 开始 40 ms 之后
 * 发过一个移动包（{@code ServerboundMovePlayerPacket}），且必须在 40 秒内全部满足；
 * 假人没有真实客户端、永远不发移动包 → 只要有一个假人被分进队伍，全员就会永久卡在
 * {@code LOADING}（40 秒窗口过后即使补发也不会再推进）。
 */
public final class FakePlayers {

    private FakePlayers() {
    }

    /** 是不是假人（Carpet / 其它机器人模组）。 */
    public static boolean isFake(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        try {
            // Carpet: carpet.patches.EntityPlayerMPFake（各分支包名略有差异，统一按类名判断）
            String name = player.getClass().getName().toLowerCase(java.util.Locale.ROOT);
            if (name.contains("fake")) {
                return true;
            }
            // 没有真实连接对象的一律当假人（真实玩家的 connection 一定存在）
            return player.connection == null;
        } catch (Throwable t) {
            return false;
        }
    }
}
