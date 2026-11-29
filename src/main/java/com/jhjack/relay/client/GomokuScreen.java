package com.jhjack.relay.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * 独立的五子棋棋盘界面：不依赖物品栏界面，避免与其它改造了物品栏的模组冲突。
 * 用按键 G（默认）或 {@code /relaygomoku board} 打开。
 */
public class GomokuScreen extends Screen {

    public GomokuScreen() {
        super(Component.literal("五子棋"));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        GomokuOverlay.render(graphics);
        graphics.centeredText(this.font, Component.literal("按 ESC 关闭（棋盘也会显示在物品栏界面上）"),
                this.width / 2, this.height - 20, 0xFF909090);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (event.button() == 0 && GomokuOverlay.click(event.x(), event.y())) {
            return true;
        }
        return super.mouseClicked(event, doubled);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
