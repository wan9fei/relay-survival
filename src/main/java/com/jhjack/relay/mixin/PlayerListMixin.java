package com.jhjack.relay.mixin;

import com.jhjack.relay.game.RelayGame;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.function.Predicate;

/**
 * 按游戏模式隔离玩家聊天：<b>旁观模式玩家与生存模式玩家互相收不到对方的消息</b>。
 *
 * <p>挂在 PlayerList 真正广播聊天的私有方法上，只替换收件人过滤器：
 * 同组（都是旁观 / 都是生存）照常交流，跨组消息互不可见；系统消息与服务器播报不受影响。
 */
@Mixin(PlayerList.class)
public class PlayerListMixin {

    @ModifyVariable(
            method = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Ljava/util/function/Predicate;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V",
            at = @At("HEAD"),
            argsOnly = true)
    private Predicate<ServerPlayer> relay$isolateChatByGameMode(Predicate<ServerPlayer> original,
                                                                PlayerChatMessage message,
                                                                Predicate<ServerPlayer> predicate,
                                                                ServerPlayer sender,
                                                                ChatType.Bound bound) {
        RelayGame game = RelayGame.get();
        if (sender == null || !game.chatIsolationActive()) {
            return original;
        }
        final boolean senderSpectator = sender.isSpectator();
        return receiver -> original.test(receiver) && receiver != null
                && RelayGame.chatVisible(senderSpectator, receiver.isSpectator());
    }
}
