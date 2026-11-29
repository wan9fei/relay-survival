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
        RelaySupport.playSound(player, SoundEvents.NOTE_BLOCK_PLING, 0.9f, CountdownClock.pitch(seconds));
        if (label != null && !RelayNetworking.hasCountdownHud(player)) {
            player.sendSystemMessage(Component.literal(label + " · " + seconds + " 秒"), true);
        }
    }
}
