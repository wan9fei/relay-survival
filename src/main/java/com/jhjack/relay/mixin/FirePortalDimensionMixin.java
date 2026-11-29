package com.jhjack.relay.mixin;

import com.jhjack.relay.game.RelayGame;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 允许在"队伍维度"里点火成门。
 *
 * <p>原版 {@code BaseFireBlock#inPortalDimension} 写死了
 * {@code dimension == OVERWORLD || dimension == NETHER}，所以挑战赛的
 * {@code teamN_overworld} / {@code teamN_the_nether} 里打火石点不着下界门。
 * 这里对这些维度返回 true（末地类维度保持 false，与原版一致）。
 */
@Mixin(BaseFireBlock.class)
public class FirePortalDimensionMixin {

    @Inject(method = "inPortalDimension", at = @At("HEAD"), cancellable = true)
    private static void relay$allowTeamPortal(Level level, CallbackInfoReturnable<Boolean> cir) {
        if (level != null && RelayGame.get().isTeamPortalDimension(level.dimension())) {
            cir.setReturnValue(true);
        }
    }
}
