package com.jhjack.relay.mixin.client;

import com.jhjack.relay.client.GomokuOverlay;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 把五子棋棋盘盖在容器界面（物品栏等）上，并接管棋盘范围内的点击。
 */
@Mixin(AbstractContainerScreen.class)
public class GomokuScreenMixin {

    @Inject(method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V",
            at = @At("TAIL"))
    private void relay$renderGomoku(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick,
                                    CallbackInfo ci) {
        GomokuOverlay.render(graphics);
    }

    @Inject(method = "mouseClicked(Lnet/minecraft/client/input/MouseButtonEvent;Z)Z",
            at = @At("HEAD"), cancellable = true)
    private void relay$clickGomoku(MouseButtonEvent event, boolean doubled,
                                   CallbackInfoReturnable<Boolean> cir) {
        if (event.button() == 0 && GomokuOverlay.click(event.x(), event.y())) {
            cir.setReturnValue(true);
        }
    }
}
