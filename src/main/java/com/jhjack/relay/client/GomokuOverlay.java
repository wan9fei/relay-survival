package com.jhjack.relay.client;

import com.jhjack.relay.net.RelayGomokuActionPayload;
import com.jhjack.relay.net.RelayGomokuMovePayload;
import com.jhjack.relay.net.RelayGomokuPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/**
 * 五子棋棋盘：**只在旁观模式下**、覆盖在物品栏界面（按 E 打开）上。
 *
 * <p>点空格子落子；底部有按钮可以直接<b>认输 / 离开 / 结束这桌</b>，不用打指令。
 */
public final class GomokuOverlay {

    private static final int SIZE = 15;
    private static final int CELL = 9;
    private static final int BOARD = SIZE * CELL;
    private static final int BTN_HEIGHT = 12;

    /** 最近一次收到的棋盘（null = 没有对局）。 */
    public static volatile RelayGomokuPayload state;

    private GomokuOverlay() {
    }

    /** 只有在旁观模式下才显示棋盘（接力者/生存模式不显示）。 */
    public static boolean visible() {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.player == null || !client.player.isSpectator()) {
            return false;
        }
        RelayGomokuPayload data = state;
        return data != null && data.board() != null && data.board().length() >= SIZE * SIZE;
    }

    private static int originX(Minecraft client) {
        return (client.getWindow().getGuiScaledWidth() - BOARD) / 2;
    }

    private static int originY(Minecraft client) {
        return (client.getWindow().getGuiScaledHeight() - BOARD) / 2 - 10;
    }

    private static int buttonRowY(int oy) {
        return oy + BOARD + 20;
    }

    /** 在容器界面上画棋盘（含背景板、网格、棋子、状态与按钮）。 */
    public static void render(GuiGraphicsExtractor graphics) {
        if (!visible()) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        RelayGomokuPayload data = state;
        int ox = originX(client);
        int oy = originY(client);

        // 背景板
        graphics.fill(ox - 8, oy - 26, ox + BOARD + 8, buttonRowY(oy) + BTN_HEIGHT + 4, 0xF0101010);
        graphics.fill(ox - 2, oy - 2, ox + BOARD + 2, oy + BOARD + 2, 0xFFD9B382);
        // 网格
        for (int i = 0; i < SIZE; i++) {
            int x = ox + i * CELL + CELL / 2;
            int y = oy + i * CELL + CELL / 2;
            graphics.fill(ox + CELL / 2, y, ox + BOARD - CELL / 2, y + 1, 0xFF8A6A42);
            graphics.fill(x, oy + CELL / 2, x + 1, oy + BOARD - CELL / 2, 0xFF8A6A42);
        }
        // 星位
        for (int[] star : new int[][]{{3, 3}, {3, 11}, {11, 3}, {11, 11}, {7, 7}}) {
            int x = ox + star[1] * CELL + CELL / 2;
            int y = oy + star[0] * CELL + CELL / 2;
            graphics.fill(x - 1, y - 1, x + 2, y + 2, 0xFF5A4426);
        }
        // 棋子
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                char ch = data.board().charAt(r * SIZE + c);
                if (ch == '0') {
                    continue;
                }
                int x = ox + c * CELL + CELL / 2;
                int y = oy + r * CELL + CELL / 2;
                graphics.fill(x - 3, y - 3, x + 4, y + 4, ch == '1' ? 0xFF101010 : 0xFFF2F2F2);
            }
        }
        // 最后一手高亮
        if (data.lastRow() >= 0 && data.lastCol() >= 0) {
            int x = ox + data.lastCol() * CELL + CELL / 2;
            int y = oy + data.lastRow() * CELL + CELL / 2;
            graphics.fill(x - 4, y - 4, x - 3, y + 5, 0xFFFF4040);
            graphics.fill(x + 4, y - 4, x + 5, y + 5, 0xFFFF4040);
            graphics.fill(x - 4, y - 4, x + 5, y - 3, 0xFFFF4040);
            graphics.fill(x - 4, y + 4, x + 5, y + 5, 0xFFFF4040);
        }

        var font = client.font;
        String title = "五子棋 · 第 " + data.id() + " 桌   "
                + (data.blackName().isEmpty() ? "?" : data.blackName()) + "(黑) vs "
                + (data.whiteName().isEmpty() ? "?" : data.whiteName()) + "(白)";
        graphics.centeredText(font, Component.literal(title), ox + BOARD / 2, oy - 22, 0xFFE8D9A0);
        int color = data.finished() ? 0xFFFFC040
                : (data.myColor() != 0 && data.myColor() == data.turn() ? 0xFF80FF80 : 0xFFBFBFBF);
        graphics.centeredText(font, Component.literal(data.status()), ox + BOARD / 2, oy + BOARD + 6, color);

        // 按钮：认输 / 结束这桌 / 离开（点一下即可，不用打指令）
        int by = buttonRowY(oy);
        drawButton(graphics, font, ox, by, 58, data.myColor() == 0 ? "离开" : "认输", 0xFFFF8080);
        if (data.myColor() != 0) {
            drawButton(graphics, font, ox + 64, by, 76, "结束这桌", 0xFFFFC040);
        }
        drawButton(graphics, font, ox + BOARD - 58, by, 58, "离开", 0xFFA0C0FF);
    }

    private static void drawButton(GuiGraphicsExtractor graphics, net.minecraft.client.gui.Font font,
                                   int x, int y, int width, String label, int color) {
        graphics.fill(x, y, x + width, y + BTN_HEIGHT, 0xC0303030);
        graphics.fill(x, y, x + width, y + 1, color);
        graphics.centeredText(font, Component.literal(label), x + width / 2, y + 2, color);
    }

    /** 处理点击：先看按钮，再看棋盘。返回 true 表示这次点击已被棋盘 UI 吃掉。 */
    public static boolean click(double mouseX, double mouseY) {
        if (!visible()) {
            return false;
        }
        Minecraft client = Minecraft.getInstance();
        RelayGomokuPayload data = state;
        int ox = originX(client);
        int oy = originY(client);
        int by = buttonRowY(oy);

        // 按钮命中
        if (mouseY >= by && mouseY <= by + BTN_HEIGHT) {
            if (mouseX >= ox && mouseX <= ox + 58) {
                ClientPlayNetworking.send(new RelayGomokuActionPayload(data.id(),
                        data.myColor() == 0 ? 1 : 0));   // 观战=离开，对局者=认输
                return true;
            }
            if (data.myColor() != 0 && mouseX >= ox + 64 && mouseX <= ox + 140) {
                ClientPlayNetworking.send(new RelayGomokuActionPayload(data.id(), 2));   // 结束这桌
                return true;
            }
            if (mouseX >= ox + BOARD - 58 && mouseX <= ox + BOARD) {
                ClientPlayNetworking.send(new RelayGomokuActionPayload(data.id(), 1));   // 离开
                return true;
            }
        }

        if (mouseX < ox || mouseY < oy || mouseX >= ox + BOARD || mouseY >= oy + BOARD) {
            return false;
        }
        int col = (int) ((mouseX - ox) / CELL);
        int row = (int) ((mouseY - oy) / CELL);
        if (row < 0 || row >= SIZE || col < 0 || col >= SIZE) {
            return false;
        }
        if (data.finished() || data.myColor() == 0 || data.myColor() != data.turn()) {
            return true;   // 吃掉点击，避免误触物品栏
        }
        if (data.board().charAt(row * SIZE + col) != '0') {
            return true;
        }
        ClientPlayNetworking.send(new RelayGomokuMovePayload(data.id(), row, col));
        return true;
    }
}
