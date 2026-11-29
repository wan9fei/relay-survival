package com.jhjack.relay.mixin;

import com.jhjack.relay.game.RelayRuntime;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 等待期的替身假人（带 {@code relay_wait_marker} 标签的 mannequin）不允许被推动 ——
 * 26.3 没有公开的"设置可推动"接口，这里直接在 {@code isPushable} 上放行判定。
 */
@Mixin(Entity.class)
public class WaitMarkerPushMixin {

    @Inject(method = "isPushable", at = @At("HEAD"), cancellable = true)
    private void relay$noPushForMarker(CallbackInfoReturnable<Boolean> cir) {
        Entity self = (Entity) (Object) this;
        if (self instanceof net.minecraft.world.entity.decoration.Mannequin
                && self.entityTags().contains(RelayRuntime.WAIT_MARKER_TAG)) {
            cir.setReturnValue(false);
        }
    }
}
