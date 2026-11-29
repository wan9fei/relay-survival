package com.jhjack.relay.mixin;

import com.jhjack.relay.game.RelayGame;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 重生点回退：本队玩家的"世界出生点回退"必须落在本队主世界。
 *
 * <p>原版在床/重生锚失效（例如被拆掉）时会回退到 {@code server.overworld()} 的世界出生点，
 * 对挑战赛里的 team2/3/4 来说那会是**原版主世界**。这里把返回的传送目标按队伍重映射到本队主世界
 * （坐标沿用世界出生点，因为额外维度与主世界同种子，出生点位置一致）。
 */
@Mixin(ServerPlayer.class)
public class RespawnDimensionMixin {

    @Inject(
            method = "findRespawnPositionAndUseSpawnBlock(ZLnet/minecraft/world/level/portal/TeleportTransition$PostTeleportTransition;)Lnet/minecraft/world/level/portal/TeleportTransition;",
            at = @At("RETURN"),
            cancellable = true)
    private void relay$teamWorldSpawn(boolean bl, TeleportTransition.PostTeleportTransition post,
                                      CallbackInfoReturnable<TeleportTransition> cir) {
        TeleportTransition original = cir.getReturnValue();
        if (original == null) {
            return;
        }
        ServerPlayer self = (ServerPlayer) (Object) this;
        TeleportTransition mapped = RelayGame.get().remapRespawnDimension(self, original);
        if (mapped != original) {
            cir.setReturnValue(mapped);
        }
    }
}
