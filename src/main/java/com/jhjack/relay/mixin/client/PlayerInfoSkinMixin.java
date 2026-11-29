package com.jhjack.relay.mixin.client;

import com.jhjack.relay.client.RelayClient;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.core.ClientAsset;
import net.minecraft.world.entity.player.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * 通关队接力者的皮肤替换成 mod 内置的 Dream 皮肤（v1.38.0）。
 *
 * <p>原版皮肤必须由 Mojang 签名，服务端无法伪造，所以只能在<b>客户端</b>把渲染用的
 * {@link PlayerSkin} 换掉：{@code PlayerInfo#getSkin()} 是渲染链上游（玩家模型、Tab 列表头像都走它），
 * 命中"当前接力者 UUID"时把 body 贴图替换为 {@code relay_survival:textures/skin/dream.png}，
 * 披风/鞘翅/模型类型保持原样。
 *
 * <p>服务端通过 HUD 包里的 {@code dreamSkin} + {@code runnerUuid} 告诉客户端"要不要换、换谁"。
 */
@Mixin(PlayerInfo.class)
public class PlayerInfoSkinMixin {

    @Inject(method = "getSkin", at = @At("RETURN"), cancellable = true)
    private void relay$dreamSkin(CallbackInfoReturnable<PlayerSkin> cir) {
        try {
            PlayerSkin original = cir.getReturnValue();
            if (original == null) {
                return;
            }
            PlayerInfo self = (PlayerInfo) (Object) this;
            if (!RelayClient.isDreamSkinTarget(self.getProfile().id())) {
                return;
            }
            ClientAsset.ResourceTexture body = new ClientAsset.ResourceTexture(
                    RelayClient.DREAM_SKIN_TEXTURE, RelayClient.DREAM_SKIN_TEXTURE);
            cir.setReturnValue(original.with(new PlayerSkin.Patch(
                    Optional.of(body), Optional.empty(), Optional.empty(), Optional.empty())));
        } catch (Throwable ignored) {
            // 皮肤替换失败不影响游戏
        }
    }
}
