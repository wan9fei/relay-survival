package com.jhjack.relay.mixin;

import com.jhjack.relay.RelayConfig;
import net.minecraft.network.protocol.game.ServerboundEditBookPacket;
import net.minecraft.network.protocol.game.ServerboundPickItemFromBlockPacket;
import net.minecraft.network.protocol.game.ServerboundPickItemFromEntityPacket;
import net.minecraft.network.protocol.game.ServerboundRenameItemPacket;
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket;
import net.minecraft.network.protocol.game.ServerboundSetBeaconPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 旁观者第二态（无法穿墙）配套：**堵住旁观者仍能改物品栏/世界状态的数据包**。
 *
 * <p>原版旁观者已经拦了破坏/放置/攻击/使用物品/丢东西/容器点击/配方放置/创造物品栏，
 * 但仍有一条数据包路径没有旁观判定：写书、信标、商人交易、铁砧改名、pick block（会重排物品栏）。
 * 这里统一取消，保证"不能改动物品栏、不能与世界交互"。
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class SolidSpectatorPacketMixin {

    private boolean relay$shouldBlock() {
        try {
            if (!RelayConfig.get().solidSpectatorEnabled) {
                return false;
            }
            ServerGamePacketListenerImpl self = (ServerGamePacketListenerImpl) (Object) this;
            return self.player != null && self.player.isSpectator();
        } catch (Throwable t) {
            return false;
        }
    }

    @Inject(method = "handleEditBook", at = @At("HEAD"), cancellable = true)
    private void relay$blockEditBook(ServerboundEditBookPacket packet, CallbackInfo ci) {
        if (relay$shouldBlock()) {
            ci.cancel();
        }
    }

    @Inject(method = "handleSetBeaconPacket", at = @At("HEAD"), cancellable = true)
    private void relay$blockSetBeacon(ServerboundSetBeaconPacket packet, CallbackInfo ci) {
        if (relay$shouldBlock()) {
            ci.cancel();
        }
    }

    @Inject(method = "handleSelectTrade", at = @At("HEAD"), cancellable = true)
    private void relay$blockSelectTrade(ServerboundSelectTradePacket packet, CallbackInfo ci) {
        if (relay$shouldBlock()) {
            ci.cancel();
        }
    }

    @Inject(method = "handleRenameItem", at = @At("HEAD"), cancellable = true)
    private void relay$blockRenameItem(ServerboundRenameItemPacket packet, CallbackInfo ci) {
        if (relay$shouldBlock()) {
            ci.cancel();
        }
    }

    @Inject(method = "handlePickItemFromBlock", at = @At("HEAD"), cancellable = true)
    private void relay$blockPickItemFromBlock(ServerboundPickItemFromBlockPacket packet, CallbackInfo ci) {
        if (relay$shouldBlock()) {
            ci.cancel();
        }
    }

    @Inject(method = "handlePickItemFromEntity", at = @At("HEAD"), cancellable = true)
    private void relay$blockPickItemFromEntity(ServerboundPickItemFromEntityPacket packet, CallbackInfo ci) {
        if (relay$shouldBlock()) {
            ci.cancel();
        }
    }
}
