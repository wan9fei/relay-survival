package com.jhjack.relay.client;

import com.jhjack.relay.RelayMod;
import net.minecraft.client.Minecraft;

/**
 * 诊断用客户端自测：自动打开「接力设置」并一路滚动到底，用来复现
 * {@code IllegalArgumentException: Scissor ... out of bounds} 这类越界渲染崩溃。
 *
 * <p><b>默认完全不生效</b>：只有 JVM 参数 {@code -Drelay.test.scrollSettings=true} 时才会运行，
 * 并且只在游戏加载完成（主菜单）后跑一次。
 *
 * <p>配套开关 {@code -Drelay.test.noCull=true} 可临时关掉
 * {@link RelaySetupScreen} 里"滚出可视区就不渲染"的逻辑，用来对比修复前后。
 */
final class RelaySettingsScrollTest {

    private static final boolean ENABLED = Boolean.getBoolean("relay.test.scrollSettings");

    private static RelaySetupScreen screen;
    private static int stage;
    private static int scrollSteps;

    private RelaySettingsScrollTest() {
    }

    /** 由客户端 tick 调用。 */
    static void tick(Minecraft minecraft) {
        if (!ENABLED || minecraft == null) {
            return;
        }
        if (!minecraft.isGameLoadFinished()) {
            return;
        }
        switch (stage) {
            case 0 -> {
                screen = new RelaySetupScreen();
                minecraft.setScreenAndShow(screen);
                RelayMod.LOGGER.info("[scrollTest] 已打开接力设置界面");
                stage = 1;
            }
            case 1 -> {
                // 每 tick 滚 4 格，模拟玩家一路往下滚
                for (int i = 0; i < 4; i++) {
                    scrollSteps++;
                    screen.mouseScrolled(0, 0, 0, -1);
                }
                if (scrollSteps % 40 == 0) {
                    RelayMod.LOGGER.info("[scrollTest] 已滚动 {} 次", scrollSteps);
                }
                if (scrollSteps >= 240) {
                    RelayMod.LOGGER.info("[scrollTest] 滚动到底部仍然没有崩溃 → 通过（共 {} 次）", scrollSteps);
                    screen.onClose();
                    stage = 2;
                }
            }
            case 2 -> {
                // 保持界面关闭，后续帧继续渲染几分钟用来确认没有延迟崩溃
            }
            default -> {
            }
        }
    }
}
