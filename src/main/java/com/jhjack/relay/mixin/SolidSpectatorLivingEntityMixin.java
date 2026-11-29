package com.jhjack.relay.mixin;

import com.jhjack.relay.RelayConfig;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 旁观者第二态（无法穿墙）配套：**旁观者不推挤任何实体**。
 *
 * <p>原版旁观者不推人，是因为 {@code noPhysics=true} 让 {@code Entity#push} 直接短路。
 * 我们把 {@code noPhysics} 改回 false 后 {@code LivingEntity#pushEntities} 会开始推开周围的玩家/生物，
 * 这会违反"不能阻挡或影响接力者"的要求，所以对旁观者直接取消。
 */
@Mixin(LivingEntity.class)
public abstract class SolidSpectatorLivingEntityMixin {

    @Inject(method = "pushEntities", at = @At("HEAD"), cancellable = true)
    private void relay$spectatorDoesNotPush(CallbackInfo callbackInfo) {
        try {
            if (!RelayConfig.get().solidSpectatorEnabled) {
                return;
            }
            LivingEntity self = (LivingEntity) (Object) this;
            if (self instanceof Player player && player.isSpectator()) {
                callbackInfo.cancel();
            }
        } catch (Throwable ignored) {
            // 忽略
        }
    }
}
