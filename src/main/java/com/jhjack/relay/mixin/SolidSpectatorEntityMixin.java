package com.jhjack.relay.mixin;

import com.jhjack.relay.RelayConfig;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 旁观者第二态（无法穿墙）配套：**不让旁观者触发方块效果**。
 *
 * <p>原版旁观者 {@code noPhysics=true} 时 {@code Entity#isAffectedByBlocks()} 返回 false，
 * 所以踩蜘蛛网/甜浆果/细雪都不会有反应。我们在客户端把 {@code noPhysics} 改回 false 之后，
 * 这个分支会被重新打开，因此这里对旁观者显式关闭，保持"只与方块碰撞、不触发方块效果"的旁观语义。
 *
 * <p>不影响方块碰撞本身（碰撞走 {@code Entity#collide}），也不影响右键传送门。
 */
@Mixin(Entity.class)
public abstract class SolidSpectatorEntityMixin {

    @Inject(method = "isAffectedByBlocks", at = @At("HEAD"), cancellable = true)
    private void relay$spectatorNotAffectedByBlocks(CallbackInfoReturnable<Boolean> callbackInfo) {
        try {
            if (!RelayConfig.get().solidSpectatorEnabled) {
                return;
            }
            Entity self = (Entity) (Object) this;
            if (self instanceof Player player && player.isSpectator()) {
                callbackInfo.setReturnValue(false);
            }
        } catch (Throwable ignored) {
            // 任何异常都不影响原版行为
        }
    }
}
