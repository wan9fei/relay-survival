package com.jhjack.relay.client;

import com.jhjack.relay.RelayMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/**
 * 诊断用：定期截图（默认关闭，{@code -Drelay.test.shots=true}）。
 *
 * <p>用来肉眼确认 Bingo 的 HUD：左上角 5×5 方格是不是上一局的、结算界面有没有出现。
 * 截图存在 {@code run/client/screenshots/}。
 */
final class RelayHudShotTest {

    private static final boolean ENABLED = Boolean.getBoolean("relay.test.shots");
    private static final int INTERVAL_TICKS = 100;   // 5 秒
    private static final int MAX_SHOTS = 40;

    private static int ticks;
    private static int shots;

    private RelayHudShotTest() {
    }

    static void tick(Minecraft minecraft) {
        if (!ENABLED || minecraft == null || minecraft.level == null || minecraft.player == null) {
            return;
        }
        if (shots >= MAX_SHOTS) {
            return;
        }
        if (++ticks % INTERVAL_TICKS != 0) {
            return;
        }
        shots++;
        try {
            Screenshot.grab(minecraft, false);
            RelayMod.LOGGER.info("[shots] 第 {} 张截图（tick {}）", shots, ticks);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[shots] 截图失败", t);
        }
    }
}
