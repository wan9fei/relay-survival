package com.jhjack.relay.mixin;

import com.jhjack.relay.game.RelayGame;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.EndPortalBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 末地传送门：把目标维度重定向到"来源维度所属队伍"的末地/主世界。
 *
 * <p>主世界点末地门 → 本队末地；从本队末地回来 → 本队主世界。
 */
@Mixin(EndPortalBlock.class)
public class EndPortalMixin {

    @Redirect(
            method = "getPortalDestination(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/portal/TeleportTransition;",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/MinecraftServer;getLevel(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;"))
    private ServerLevel relay$teamEndDestination(MinecraftServer server, ResourceKey<Level> requested,
                                                 ServerLevel fromLevel, Entity entity, BlockPos pos) {
        ResourceKey<Level> mapped = RelayGame.get().mapPortalTarget(fromLevel.dimension(), requested);
        return server.getLevel(mapped);
    }
}
