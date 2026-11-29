package com.jhjack.relay.client;

import com.jhjack.relay.RelayMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;

/**
 * 诊断用：dev 客户端自动连接本地服务器，配合服务端 {@code -Drelay.test.bingoFlow=true}
 * 做"分队列 + 开局"的端到端自测。
 *
 * <p><b>默认关闭</b>：只有 {@code -Drelay.test.connect=127.0.0.1:25599} 时才执行一次。
 */
final class RelayDevConnectTest {

    private static final String ADDRESS = System.getProperty("relay.test.connect", "");

    private static boolean started;

    private RelayDevConnectTest() {
    }

    static void tick(Minecraft minecraft) {
        if (started || ADDRESS.isBlank() || minecraft == null || !minecraft.isGameLoadFinished()) {
            return;
        }
        started = true;
        try {
            ServerAddress address = ServerAddress.parseString(ADDRESS);
            ServerData data = new ServerData("relay-dev", ADDRESS, ServerData.Type.OTHER);
            RelayMod.LOGGER.info("[connectTest] 正在连接 {}", ADDRESS);
            ConnectScreen.startConnecting(new TitleScreen(), minecraft, address, data, false, null);
        } catch (Throwable t) {
            RelayMod.LOGGER.error("[connectTest] 自动连接失败", t);
        }
    }
}
