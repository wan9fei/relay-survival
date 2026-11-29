package com.jhjack.relay.mixin;

import com.jhjack.relay.game.RelayGame;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.OutgoingChatMessage;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 第二层聊天隔离：直接拦在"把聊天消息投递给某个玩家"的那一步
 * （{@code PlayerList} 广播循环里逐人调用的 {@link ServerPlayer#sendChatMessage}）。
 *
 * <p>无论上层走的是哪条广播路径、过滤谓词有没有生效，只要跨组就取消投递。
 */
@Mixin(ServerPlayer.class)
public class ServerPlayerChatMixin {

    @Inject(method = "sendChatMessage(Lnet/minecraft/network/chat/OutgoingChatMessage;ZLnet/minecraft/network/chat/ChatType$Bound;)V",
            at = @At("HEAD"), cancellable = true)
    private void relay$blockCrossGroupChat(OutgoingChatMessage message, boolean trusted,
                                            ChatType.Bound bound, CallbackInfo ci) {
        if (!(message instanceof OutgoingChatMessage.Player playerMessage)) {
            return;
        }
        ServerPlayer self = (ServerPlayer) (Object) this;
        if (!RelayGame.get().allowChatDelivery(self, playerMessage.message().sender())) {
            ci.cancel();
        }
    }
}
