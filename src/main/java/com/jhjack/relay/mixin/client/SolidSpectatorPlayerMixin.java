package com.jhjack.relay.mixin.client;

import com.jhjack.relay.client.RelayClient;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 旁观者第二态（无法穿墙）的**核心**：让本地旁观玩家的 {@code noPhysics} 保持 false。
 *
 * <p>26.3 的 {@code Player#tick()} 开头会执行：</p>
 * <pre>{@code
 * this.noPhysics = this.isSpectator();
 * if (this.isSpectator() || this.isPassenger()) {
 *     this.setOnGround(false);
 * }
 * }</pre>
 *
 * <p>只要把这两处 {@code isSpectator()} 调用在"本地玩家 + 处于无法穿墙态"时改成 false：</p>
 * <ul>
 *   <li>{@code noPhysics=false} → {@code Entity#move} 走 {@code Entity#collide} 分支，正常与方块碰撞；</li>
 *   <li>不再每 tick 强制 {@code onGround=false}；本地玩家每 tick 由 {@code move()} 重新计算 onGround。</li>
 * </ul>
 *
 * <p>而其它所有 {@code isSpectator()} 判定（不能破坏/放置/攻击/交互、不受伤、不显示、不能改物品栏）
 * 全部保持原版——这就是"像隐身的创造模式玩家，但保留旁观限制"。</p>
 *
 * <p>只对 {@link LocalPlayer} 生效：{@code RemotePlayer} 的 noPhysics 在构造器里固定为 true，
 * 服务端 {@code ServerPlayer} 也不做移动模拟（客户端碰撞后的坐标由服务端直接接受）。</p>
 */
@Mixin(Player.class)
public abstract class SolidSpectatorPlayerMixin {

    @Redirect(
            method = "tick",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/player/Player;isSpectator()Z"
            )
    )
    private boolean relay$solidSpectator(Player player) {
        try {
            if (player instanceof LocalPlayer
                    && RelayClient.solidSpectator()
                    && player.isSpectator()) {
                return false;   // 让 noPhysics 保持 false → 正常方块碰撞
            }
        } catch (Throwable ignored) {
            // 回退到原版行为
        }
        return player.isSpectator();
    }
}
