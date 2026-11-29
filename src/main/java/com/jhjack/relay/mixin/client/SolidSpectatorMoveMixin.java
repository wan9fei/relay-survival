package com.jhjack.relay.mixin.client;

import com.jhjack.relay.RelayMod;
import com.jhjack.relay.client.RelayClient;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 旁观者第二态（无法穿墙）的**最终保障**：在 {@code Entity#move} 执行期间临时把
 * 本地旁观玩家的 {@code noPhysics} 置为 false。
 *
 * <p>为什么还要这一层：主机制是 {@link SolidSpectatorPlayerMixin} 里对 {@code Player#tick} 的
 * {@code isSpectator()} 重定向（SolidSpectator 同款做法）。但如果客户端有别的 mod 也改了
 * 那一行（或重定向被替换/跳过），碰撞就会失效——这里在真正做移动的那个方法上兜底，
 * 不管 {@code Player#tick} 怎么写，只要"处于无法穿墙态"，本次移动一定参与方块碰撞。
 *
 * <p>移动结束后立刻恢复 {@code noPhysics}，其它逻辑（旁观者的交互限制、可见性、服务端同步）
 * 全部保持原版语义。
 */
@Mixin(Entity.class)
public abstract class SolidSpectatorMoveMixin {

    @Unique
    private boolean relay$restoreNoPhysics;

    @Inject(method = "move", at = @At("HEAD"))
    private void relay$beforeMove(MoverType type, Vec3 movement, CallbackInfo ci) {
        try {
            Entity self = (Entity) (Object) this;
            if (!(self instanceof LocalPlayer)) {
                return;
            }
            if (!RelayClient.solidSpectator()) {
                return;
            }
            if (self.noPhysics) {
                self.noPhysics = false;
                relay$restoreNoPhysics = true;
                RelayClient.logSolidCollisionOnce();
            }
        } catch (Throwable ignored) {
            // 忽略
        }
    }

    @Inject(method = "move", at = @At("RETURN"))
    private void relay$afterMove(MoverType type, Vec3 movement, CallbackInfo ci) {
        try {
            if (relay$restoreNoPhysics) {
                ((Entity) (Object) this).noPhysics = true;
                relay$restoreNoPhysics = false;
            }
        } catch (Throwable ignored) {
            // 忽略
        }
    }
}
