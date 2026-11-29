package com.jhjack.relay.mixin;

import com.jhjack.relay.game.RelayGame;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.NetherPortalBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 下界传送门：把目标维度重定向到"来源维度所属队伍"的下界/主世界。
 *
 * <p>原版 {@code getPortalDestination} 里只有一句 {@code level.getServer().getLevel(目标维度)}，
 * 我们在这里把 key 换成队伍对应的维度：{{@code teamN_overworld ↔ teamN_the_nether}}。
 * 这样在额外维度里点门就会去到**同一个队伍的**下界，而不是原版下界。
 */
@Mixin(NetherPortalBlock.class)
public class NetherPortalMixin {

    @Redirect(
            method = "getPortalDestination(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/portal/TeleportTransition;",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/MinecraftServer;getLevel(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;"))
    private ServerLevel relay$teamNetherDestination(MinecraftServer server, ResourceKey<Level> requested,
                                                    ServerLevel fromLevel, Entity entity, BlockPos pos) {
        ResourceKey<Level> mapped = RelayGame.get().mapPortalTarget(fromLevel.dimension(), requested);
        return server.getLevel(mapped);
    }
}
