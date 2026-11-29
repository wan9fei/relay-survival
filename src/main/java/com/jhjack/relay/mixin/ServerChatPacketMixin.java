package com.jhjack.relay.mixin;

import com.jhjack.relay.game.RelayGame;
import com.mojang.authlib.GameProfile;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundDisguisedChatPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 第三层（兜底）聊天隔离：拦在<b>所有出站数据包</b>的唯一出口
 * （{@code ServerCommonPacketListenerImpl#send}），把跨组的聊天包直接丢掉。
 *
 * <p>这是最可靠的一层：不论聊天走的是哪种广播方式、有没有被别的 mod 改写，
 * 只要最终要发给"另一个模式组"的玩家，就在发包前撤销。
 * 同时覆盖两种聊天包：签名聊天（PlayerChat）与未签名/伪装聊天（DisguisedChat）。
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ServerChatPacketMixin {

    @Shadow
    @Final
    protected MinecraftServer server;

    @Shadow
    protected abstract GameProfile playerProfile();

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), cancellable = true)
    private void relay$filterChatPacket(Packet<?> packet, CallbackInfo ci) {
        // 这里是"所有出站包"的唯一出口：任何异常都不允许发生，否则整条连接会断（表现为重进超时）
        try {
            RelayGame game = RelayGame.get();
            if (!game.chatIsolationActive()) {
                return;
            }
            ServerPlayer receiver = server.getPlayerList().getPlayer(playerProfile().id());
            if (receiver == null) {
                return;
            }
            boolean allowed = true;
            if (packet instanceof ClientboundPlayerChatPacket chat) {
                allowed = game.allowChatDelivery(receiver, chat.sender());
            } else if (packet instanceof ClientboundDisguisedChatPacket disguised) {
                allowed = game.allowChatDeliveryByName(receiver, disguised.chatType().name());
            } else if (packet instanceof ClientboundSystemChatPacket system) {
                // 私聊（/msg、/tell）走系统消息，这里按发送者再过滤一次
                allowed = game.allowPrivateMessage(receiver, system.content());
            }
            if (!allowed) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            // 出错就放行（fail-open），绝不影响连接与登录
        }
    }
}
