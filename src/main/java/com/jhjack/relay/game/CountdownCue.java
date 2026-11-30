package com.jhjack.relay.game;

import com.jhjack.relay.net.RelayNetworking;
import com.jhjack.relay.util.RelaySupport;
import java.util.WeakHashMap;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;

/** Server tick thread only. Vanilla sound packets work without a client mod. */
final class CountdownCue {
    private static final WeakHashMap<ServerPlayer, Integer> LAST_TICK = new WeakHashMap<>();
    private CountdownCue() {}
    static void play(ServerPlayer player, int seconds, String label) {
        if (player == null || !CountdownClock.audible(seconds)) return;
        int tick = player.tickCount;
        Integer previous = LAST_TICK.put(player, tick);
        if (previous != null && previous == tick) return;
        RelaySupport.playSound(player, SoundEvents.AMETHYST_BLOCK_BREAK, 1.0f, 1.0f);
        if (label != null && !RelayNetworking.hasCountdownHud(player)) {
            player.sendSystemMessage(Component.literal(label + " · " + seconds + " 秒"), true);
        }
    }

    /** 构造开局倒计时加粗阿拉伯数字标题（5..1）。 */
    static net.minecraft.network.chat.MutableComponent startTitleComponent(int seconds) {
        net.minecraft.ChatFormatting color = seconds <= 1
                ? net.minecraft.ChatFormatting.RED
                : (seconds <= 3 ? net.minecraft.ChatFormatting.GOLD : net.minecraft.ChatFormatting.YELLOW);
        return Component.literal(String.valueOf(seconds))
                .withStyle(net.minecraft.ChatFormatting.BOLD, color);
    }

    /** 开局 5 秒倒计时在屏幕中央 Title 显示加粗阿拉伯数字（5..1）。 */
    static void showStartTitle(ServerPlayer player, int seconds) {
        if (player == null || seconds <= 0) {
            return;
        }
        RelaySupport.title(player, startTitleComponent(seconds), Component.empty(), 2, 16, 2);
    }

    /** 开始游戏时刻附带升高音调的「末地传送门：开启」音效。 */
    static void playGameStartSound(ServerPlayer player) {
        RelaySupport.playSound(player, SoundEvents.END_PORTAL_SPAWN, 0.85f, 1.35f);
    }
}
