package com.jhjack.relay.mixin;

import com.jhjack.relay.game.HotbarPreferenceManager;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 允许「下一个接力者（旁观模式）」按 E 打开物品栏并合法调整自己的镜像槽位，
 * 同时阻止丢弃物品、合成格操作和关闭物品栏时掉落光标物品。
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class SpectatorInventoryClickMixin {

    @Shadow
    public ServerPlayer player;

    @Unique
    private boolean relay$allowedSpectatorClick;

    @Redirect(
            method = "handleContainerClick",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerPlayer;isSpectator()Z"))
    private boolean relay$allowNextRunnerInventoryEdit(
            ServerPlayer target,
            ServerboundContainerClickPacket packet) {
        this.relay$allowedSpectatorClick = false;
        if (!target.isSpectator()) {
            return false;
        }
        if (HotbarPreferenceManager.allowSpectatorContainerClick(target, packet)) {
            this.relay$allowedSpectatorClick = true;
            return false;
        }
        return true;
    }

    @Inject(
            method = "handleContainerClick",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;resumeRemoteUpdates()V",
                    shift = At.Shift.AFTER))
    private void relay$afterNextRunnerInventoryEdit(
            ServerboundContainerClickPacket packet,
            CallbackInfo ci) {
        if (this.relay$allowedSpectatorClick) {
            this.relay$allowedSpectatorClick = false;
            HotbarPreferenceManager.afterAllowedContainerClick(this.player);
        }
    }

    @Inject(
            method = "handleContainerClose",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerPlayer;doCloseContainer()V"))
    private void relay$sanitizeCloseCarried(
            ServerboundContainerClosePacket packet,
            CallbackInfo ci) {
        HotbarPreferenceManager.sanitizeOnContainerClose(this.player);
    }
}
