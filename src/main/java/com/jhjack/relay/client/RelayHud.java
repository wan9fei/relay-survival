package com.jhjack.relay.client;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.net.HudData;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.world.item.component.ResolvableProfile;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 右上角 HUD（板块化）：
 * <ol>
 *   <li><b>计时器板块</b>：半透明小头像 ▶ 大头像（当前接力者）▶ 半透明小头像 / 名字 / 大号剩余时间 /
 *       排队提示（仅非接力者）/ **底边沿**的计时进度条；</li>
 *   <li><b>主线任务板块</b>：整体覆盖一层"任务计时透明层"（随时间从右往左收缩）+ 底边沿的完成度条；</li>
 *   <li><b>突发任务板块</b>（黄色主题）：同上；任务结束后整块消失。</li>
 * </ol>
 */
public class RelayHud implements HudElement {

    private static final int COL_BG = 0xB0101010;
    private static final int COL_BORDER = 0xFF3A3A3A;
    private static final int COL_TITLE = 0xFFFFD24A;
    private static final int COL_TEXT = 0xFFFFFFFF;
    private static final int COL_DIM = 0xFFAAAAAA;
    private static final int COL_GOOD = 0xFF55FF55;
    private static final int COL_BAD = 0xFFFF5555;
    private static final int COL_WARN = 0xFFFFAA00;
    private static final int COL_SUDDEN = 0xFFFFE066;
    /** 通关队奖励板块的金色。 */
    private static final int COL_REWARD = 0xFFFFC24A;
    private static final int COL_BAR_BG = 0xFF2A2A2A;
    /** 单人队时只显示的 IGT 行颜色。 */
    private static final int COL_IGT = 0xFF9BE7FF;
    /** 计时器板块的透明计时层：绿色。 */
    private static final int COL_TIMER_LAYER = 0xFF44DD66;
    /** 重生冷却时，透明计时层换成红色。 */
    private static final int COL_RESPAWN_LAYER = 0xFFDD4444;
    private static final int COL_TIME_OK = 0xFF7CFF7C;
    private static final int COL_TIME_MID = 0xFFFFE066;
    private static final int COL_TIME_LOW = 0xFFFF5555;

    private static final int PAD = 4;
    private static final int LINE_H = 10;
    private static final int GAP = 3;
    private static final int FACE_BIG = 20;
    private static final int FACE_SMALL = 12;
    private static final int ARROW_W = 8;
    private static final int BAR_H = 3;
    private static final int PANEL_WIDTH = 168;

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        HudData data = RelayClient.hud;
        if (data == null) {
            return;
        }
        Font font = mc.font;
        RelayConfig config = RelayConfig.get();
        String me = mc.player.getName().getString();
        boolean iAmRunner = data.active && me != null && me.equals(data.runnerName);

        float scale = config.hudScale;
        int screenWidth = mc.getWindow().getGuiScaledWidth();
        float left = screenWidth - PANEL_WIDTH * scale - config.hudOffsetX;
        float top = config.hudOffsetY;

        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(left, top);
        pose.scale(scale, scale);

        // These timers can overlap. Stack them above both the compact and full HUD,
        // even while team runtimes have not entered RUNNING during global prestart.
        int countdownY = 0;
        countdownY = countdownRow(graphics, font, countdownY, "开局", data.globalStartSeconds, COL_WARN);
        if (data.countdown && (!data.countdownStart || data.globalStartSeconds == 0)) {
            countdownY = countdownRow(graphics, font, countdownY, data.countdownStart ? "开局" : "交接",
                    data.countdownSeconds, COL_WARN);
        }
        countdownY = countdownRow(graphics, font, countdownY, "感染者出发", data.infectionDepartureSeconds, COL_WARN);
        countdownY = countdownRow(graphics, font, countdownY, "重生", data.respawnSeconds, COL_BAD);
        countdownY = countdownRow(graphics, font, countdownY, "突发任务", data.suddenArrivalSeconds, COL_SUDDEN);
        if (data.bodyDeathNames != null && data.bodyDeathSeconds != null) {
            for (int i = 0; i < Math.min(data.bodyDeathNames.length, data.bodyDeathSeconds.length); i++) {
                countdownY = countdownRow(graphics, font, countdownY, data.bodyDeathNames[i] + " 重生",
                        data.bodyDeathSeconds[i], COL_BAD);
            }
        }
        pose.translate(0, countdownY);
        if (!data.active && countdownY > 0) { pose.popMatrix(); return; }
        if (!data.active) {
            drawPanel(graphics, 0, PAD * 2 + LINE_H * 2, COL_TITLE, -1f);
            graphics.text(font, "接力生存", PAD, PAD, COL_TITLE, true);
            graphics.text(font, clip(data.idleHint == null || data.idleHint.isEmpty()
                    ? "等待 /relay start 开始" : data.idleHint, 24), PAD, PAD + LINE_H, COL_DIM, true);
            pose.popMatrix();
            return;
        }

        if (data.hideTimer) {
            // 该队只有一个人（永远不会被轮换）：只留 IGT（总用时）；
            // 如果有对手（竞速/感染模式），再多留一行"对手 <名字>"。
            boolean hasOpponent = data.opponentUuid != null && !data.opponentUuid.isEmpty();
            int h = PAD * 2 + LINE_H;
            drawPanel(graphics, 0, h, COL_IGT, -1f);
            graphics.text(font, RelayClient.igtDisplayText(), PAD, PAD, COL_IGT, true);
            int y2 = h + GAP;
            if (hasOpponent) {
                int oh = PAD * 2 + FACE_SMALL;
                drawPanel(graphics, y2, oh, 0xFF66CCFF, -1f);
                drawFace(graphics, data.opponentUuid, PAD, y2 + PAD, FACE_SMALL, false);
                graphics.text(font, clip("对手 " + (data.opponentName == null || data.opponentName.isEmpty()
                        ? "?" : data.opponentName), 22), PAD + FACE_SMALL + 4, y2 + PAD + 2, 0xFF66CCFF, true);
                y2 += GAP + oh;
            }
            if (data.rewards != null && data.rewards.length > 0) {
                y2 = drawRewardPanel(graphics, font, y2, data.rewards) + GAP;
            }
            // 单人队本来不该有任务；但"任务调试"（/relay task 在开局前用）会给单人派任务，
            // 这时候照样把任务板块画出来，方便逐条核对判定。
            if (data.hasTask) {
                drawTaskPanel(graphics, font, y2, "主线", data.taskCode, data.taskName,
                        data.taskDesc, data.taskRemainingSeconds, data.taskTotalSeconds,
                        data.reward, data.penalty, data.taskCurrent, data.taskTarget, data.taskIsEnd,
                        COL_GOOD);
            }
            if (data.hasSudden) {
                drawTaskPanel(graphics, font, y2, "突发", data.suddenCode, data.suddenName,
                        data.suddenDesc, data.suddenRemainingSeconds, data.suddenTotalSeconds,
                        data.suddenReward, data.suddenPenalty, data.suddenCurrent, data.suddenTarget,
                        false, COL_SUDDEN);
            }
            pose.popMatrix();
            return;
        }

        int y = drawTimerPanel(graphics, font, data, 0, iAmRunner);

        if (data.waiting) {
            int h = PAD * 2 + LINE_H * 2;
            drawPanel(graphics, y + GAP, h, COL_BAD, -1f);
            int ty = y + GAP + PAD;
            graphics.text(font, "⚠ 等待中 " + format(data.waitingSeconds), PAD, ty, COL_BAD, true);
            graphics.text(font, clip(data.waitingForDroppedRunner
                    ? "接力者 " + data.waitingFor + " 掉线（世界已冻结）"
                    : "下一位 " + data.waitingFor + " 未上线", 26), PAD, ty + LINE_H, COL_WARN, true);
            y += GAP + h;

        }

        if (data.hasTask) {
            y = drawTaskPanel(graphics, font, y + GAP, "主线", data.taskCode, data.taskName,
                    data.taskDesc, data.taskRemainingSeconds, data.taskTotalSeconds,
                    data.reward, data.penalty, data.taskCurrent, data.taskTarget, data.taskIsEnd,
                    COL_GOOD);
        }

        if (data.hasSudden) {
            y = drawTaskPanel(graphics, font, y + GAP, "突发", data.suddenCode, data.suddenName,
                    data.suddenDesc, data.suddenRemainingSeconds, data.suddenTotalSeconds,
                    data.suddenReward, data.suddenPenalty, data.suddenCurrent, data.suddenTarget,
                    false, COL_SUDDEN);
        }

        if (data.endTasks != null && data.endTasks.length > 0) {
            int h = PAD * 2 + LINE_H * (data.endTasks.length + 1);
            drawPanel(graphics, y + GAP, h, COL_DIM, -1f);
            int ty = y + GAP + PAD;
            graphics.text(font, "回合结束结算", PAD, ty, COL_DIM, true);
            ty += LINE_H;
            for (String end : data.endTasks) {
                graphics.text(font, clip("· " + end, 28), PAD, ty, COL_DIM, true);
                ty += LINE_H;
            }
            y += GAP + h;
        }

        // 通关队奖励（感染模式）：只显示奖励名（冒号前的两个字），详情在聊天栏
        if (data.rewards != null && data.rewards.length > 0) {
            y = drawRewardPanel(graphics, font, y + GAP, data.rewards);
        }

        if (data.completedTasks > 0 || data.failedTasks > 0 || data.earnedSeconds != 0) {
            int h = PAD * 2 + LINE_H;
            drawPanel(graphics, y + GAP, h, COL_GOOD, -1f);
            graphics.text(font, "完成 " + data.completedTasks + " · 失败 " + data.failedTasks
                    + " · 净 " + (data.earnedSeconds >= 0 ? "+" : "") + data.earnedSeconds + "s",
                    PAD, y + GAP + PAD, COL_GOOD, true);
            y += GAP + h;
        }

        if (data.opponentUuid != null && !data.opponentUuid.isEmpty()) {
            int h = PAD * 2 + FACE_SMALL;
            drawPanel(graphics, y + GAP, h, 0xFF66CCFF, -1f);
            drawFace(graphics, data.opponentUuid, PAD, y + GAP + PAD, FACE_SMALL, true);
            graphics.text(font, clip("对手 " + data.opponentName, 22), PAD + FACE_SMALL + 4,
                    y + GAP + PAD + 2, 0xFF66CCFF, true);
            y += GAP + h;
        }

        // Bingo 进度由 Bingo 模组自带的 HUD 显示（v1.42.3 起 relay 不再重复画一块）

        // 重生冷却（感染模式）：计时器板块里已经用红色显示（全队成员都能看到），这里不再重复
        pose.popMatrix();
    }

    /** 重生倒计时板块（单人队分支用；多人时已并入计时器板块的红色大字）。 */
    private int countdownRow(GuiGraphicsExtractor graphics, Font font, int top, String label, int seconds, int color) {
        if (seconds <= 0) return top;
        int height = PAD * 2 + LINE_H;
        drawPanel(graphics, top, height, color, -1f);
        String value = seconds + " 秒";
        graphics.text(font, clip(label, 20), PAD, top + PAD, color, true);
        graphics.text(font, value, PANEL_WIDTH - PAD - font.width(value), top + PAD, color, true);
        return top + height + GAP;
    }

    /** 计时器板块：头像条 + 名字 + 大号时间 + 排队提示 + **底边沿**的计时进度条。 */
    private int drawTimerPanel(GuiGraphicsExtractor graphics, Font font, HudData data, int top,
                               boolean iAmRunner) {
        boolean showQueue = !iAmRunner && data.queueAhead > 0;
        int queueLines = showQueue ? LINE_H + 2 : 0;
        int height = PAD + FACE_BIG + 2 + LINE_H + 2 + 18 + LINE_H + queueLines + 2 + BAR_H;

        boolean respawning = data.respawnSeconds > 0;
        int total = Math.max(1, data.turnTotalSeconds);
        int shown = data.remainingSeconds;
        float ratio = Math.max(0f, Math.min(1f, (float) shown / total));
        int layerColor = COL_TIMER_LAYER;
        int timeColor = data.paused || respawning ? COL_WARN : shown > 300 ? COL_TIME_OK
                : shown > 120 ? COL_TIME_MID : COL_TIME_LOW;
        if (!respawning && shown <= 30 && !data.paused) {
            timeColor = (System.currentTimeMillis() / 400) % 2 == 0 ? COL_TIME_LOW : COL_WARN;
        }
        drawPanel(graphics, top, height, layerColor, ratio);

        int y = top + PAD;
        if (data.bodyAvatars != null && data.bodyAvatars.length > 1) {
            // 多躯体：半透明小(上一棒) → 大(躯体 n) → … → 大(躯体 1) → 半透明小(下一棒)
            int count = data.bodyAvatars.length;
            int rowWidth = ARROW_W * (count - 1);
            for (int i = 0; i < count; i++) {
                rowWidth += (i == 0 || i == count - 1) ? FACE_SMALL : FACE_BIG;
            }
            int x = PAD + Math.max(0, (PANEL_WIDTH - PAD * 2 - rowWidth) / 2);
            for (int i = 0; i < count; i++) {
                boolean small = i == 0 || i == count - 1;
                int size = small ? FACE_SMALL : FACE_BIG;
                String uuid = data.bodyAvatars[i];
                if (uuid != null && !uuid.isEmpty()) {
                    drawFace(graphics, uuid, x, y + (FACE_BIG - size) / 2, size, small);
                } else {
                    graphics.fill(x, y + (FACE_BIG - size) / 2, x + size, y + (FACE_BIG - size) / 2 + size,
                            0xFF303030);
                }
                x += size;
                if (i < count - 1) {
                    int arrowX = x + (ARROW_W - font.width("▶")) / 2;
                    graphics.text(font, "▶", arrowX, y + FACE_BIG / 2 - 4, COL_DIM, true);
                    x += ARROW_W;
                }
            }
            y += FACE_BIG + 2;
            // 名字只显示中间两个大头像（第二、第三个头像）的玩家名，避免过长
            String chain = "";
            if (data.bodyAvatarNames != null && data.bodyAvatarNames.length >= 3) {
                chain = data.bodyAvatarNames[1] + " · " + data.bodyAvatarNames[2];
            } else if (data.bodyAvatarNames != null && data.bodyAvatarNames.length > 0) {
                chain = String.join(" · ", data.bodyAvatarNames);
            }
            graphics.text(font, clip(respawning ? "☠ " + chain : chain, 34), PAD, y,
                    respawning ? COL_BAD : COL_TEXT, true);
            y += LINE_H;
        } else {
        int rowW = FACE_SMALL + ARROW_W + FACE_BIG + ARROW_W + FACE_SMALL;
        int x = PAD + Math.max(0, (PANEL_WIDTH - PAD * 2 - rowW) / 2);
        if (data.prevUuid != null && !data.prevUuid.isEmpty()) {
            drawFace(graphics, data.prevUuid, x, y + (FACE_BIG - FACE_SMALL) / 2, FACE_SMALL, true);
        }
        x += FACE_SMALL;
        graphics.text(font, "▶", x + (ARROW_W - font.width("▶")) / 2, y + FACE_BIG / 2 - 4, COL_DIM, true);
        x += ARROW_W;
        drawFace(graphics, data.runnerUuid, x, y, FACE_BIG, false);
        x += FACE_BIG;
        graphics.text(font, "▶", x + (ARROW_W - font.width("▶")) / 2, y + FACE_BIG / 2 - 4, COL_DIM, true);
        x += ARROW_W;
        if (data.nextUuid != null && !data.nextUuid.isEmpty()) {
            drawFace(graphics, data.nextUuid, x, y + (FACE_BIG - FACE_SMALL) / 2, FACE_SMALL, true);
        }
        y += FACE_BIG + 2;

        String name = data.runnerName == null || data.runnerName.isEmpty() ? "—" : data.runnerName;
        graphics.text(font, clip(respawning ? "☠ " + name + "（重生中）" : name, 24), PAD, y,
                respawning ? COL_BAD : COL_TEXT, true);
        y += LINE_H;
        }

        String time = format(shown);
        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(PAD, y);
        pose.scale(2.0f, 2.0f);
        graphics.text(font, time, 0, 0, timeColor, true);
        pose.popMatrix();
        if (data.soloDimensionTimer) {
            graphics.text(font, "维度切换", PAD + font.width(time) * 2 + 6, y + 6, COL_TEXT, true);
        } else if (respawning) {
            graphics.text(font, "重生中 · 暂停", PAD + font.width(time) * 2 + 6, y + 6, COL_BAD, true);
        } else if (data.paused) {
            graphics.text(font, "⏸ 已暂停", PAD + font.width(time) * 2 + 6, y + 6, COL_WARN, true);
        }
        y += 18;

        // 当前总用时（IGT），小字放在大计时数字下方
        graphics.text(font, RelayClient.igtDisplayText(), PAD, y, COL_DIM, true);
        y += LINE_H;

        if (showQueue) {
            int minutes = Math.max(1, (data.queueEtaSeconds + 59) / 60);
            graphics.text(font, clip("距离你接力还剩 " + data.queueAhead + " 名玩家（约 " + minutes + " 分钟）", 26),
                    PAD, y, COL_WARN, true);
        }
        return top + height;
    }

    /**
     * 任务板块：{@code [标签] 代号  剩余} / 名称 / 需求 / 奖惩 / **底边沿**的完成度条，
     * 并在**背景之上**盖一层随任务时间收缩的透明计时层。
     */
    private int drawTaskPanel(GuiGraphicsExtractor graphics, Font font, int top, String label,
                              String code, String name, String desc, int remaining, int totalSeconds,
                              String reward, String penalty, int current, int target,
                              boolean endTask, int accent) {
        int height = PAD + LINE_H * 4 + PAD + BAR_H;
        float timeRatio = -1f;
        if (!endTask && totalSeconds > 0 && remaining >= 0) {
            timeRatio = Math.max(0f, Math.min(1f, (float) remaining / Math.max(1, totalSeconds)));
        }
        drawPanel(graphics, top, height, accent, timeRatio);

        int y = top + PAD;
        graphics.text(font, label, PAD, y + 1, accent, true);
        graphics.text(font, code == null || code.isEmpty() ? "" : code, PAD + font.width(label) + 8, y + 1,
                COL_TEXT, true);
        String right = endTask ? "回合结束" : (remaining >= 0 ? format(remaining) : "");
        if (!right.isEmpty()) {
            graphics.text(font, right, PANEL_WIDTH - PAD - font.width(right), y + 1, accent, true);
        }
        y += LINE_H;

        graphics.text(font, clip(name, 26), PAD, y, COL_TEXT, true);
        y += LINE_H;
        graphics.text(font, clip(desc, 28), PAD, y, COL_DIM, true);
        y += LINE_H;
        // 感染模式没有惩罚：只显示"奖励 xxx"（避免出现"失败 "后面空着）
        String foot = (penalty == null || penalty.isEmpty())
                ? "奖励 " + reward
                : "奖励 " + reward + " · 失败 " + penalty;
        graphics.text(font, clip(foot, 30), PAD, y, COL_DIM, true);

        // 完成度：数值 + 位于底边沿的进度条
        int barY = top + height - BAR_H;
        if (target > 0 && current >= 0) {
            float ratio = Math.max(0f, Math.min(1f, (float) current / target));
            String numbers = current + " / " + target;
            graphics.fill(PAD, barY, PANEL_WIDTH - PAD, barY + BAR_H, COL_BAR_BG);
            int filled = (int) ((PANEL_WIDTH - PAD * 2) * ratio);
            if (filled > 0) {
                graphics.fill(PAD, barY, PAD + filled, barY + BAR_H, accent);
            }
            graphics.text(font, numbers, PANEL_WIDTH - PAD - font.width(numbers), barY - BAR_H - 6,
                    accent, true);
        }
        return top + height;
    }

    /**
     * 板块背景 + 边框；{@code ratio >= 0} 时在背景之上覆盖一层透明计时层（宽度 = 比例）。
     * 不绘制左侧色条。
     */
    private int drawPanel(GuiGraphicsExtractor graphics, int top, int height, int accent, float ratio) {
        graphics.fill(0, top, PANEL_WIDTH, top + height, COL_BG);
        if (ratio >= 0f) {
            int w = (int) (PANEL_WIDTH * Math.max(0f, Math.min(1f, ratio)));
            if (w > 0) {
                graphics.fill(0, top, w, top + height, (accent & 0x00FFFFFF) | 0x33000000);
            }
        }
        graphics.fill(0, top, PANEL_WIDTH, top + 1, COL_BORDER);
        graphics.fill(0, top + height - 1, PANEL_WIDTH, top + height, COL_BORDER);
        graphics.fill(0, top, 1, top + height, COL_BORDER);
        graphics.fill(PANEL_WIDTH - 1, top, PANEL_WIDTH, top + height, COL_BORDER);
        return height;
    }

    /**
     * 奖励板块：标题 + 奖励名（每行最多若干条），金色主题。
     *
     * @return 该板块底部的 y 坐标
     */
    private int drawRewardPanel(GuiGraphicsExtractor graphics, Font font, int top, String[] rewards) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String reward : rewards) {
            String piece = (line.length() == 0 ? "" : "  ") + reward;
            if (line.length() > 0 && line.length() + piece.length() > 24) {
                lines.add(line.toString());
                line.setLength(0);
                piece = reward;
            }
            line.append(piece);
        }
        if (line.length() > 0) {
            lines.add(line.toString());
        }
        int height = PAD * 2 + LINE_H * (lines.size() + 1);
        drawPanel(graphics, top, height, COL_REWARD, -1f);
        int y = top + PAD;
        graphics.text(font, "奖励 " + rewards.length + " 项", PAD, y, COL_REWARD, true);
        y += LINE_H;
        for (String text : lines) {
            graphics.text(font, text, PAD, y, COL_TEXT, true);
            y += LINE_H;
        }
        return top + height;
    }

    /** 头像：dim=true 时叠加一层半透明黑，做出"半透明"效果。 */
    private void drawFace(GuiGraphicsExtractor graphics, String uuid, int x, int y, int size, boolean dim) {
        ResolvableProfile profile = profileOf(uuid);
        if (profile == null) {
            graphics.fill(x, y, x + size, y + size, 0xFF303030);
        } else {
            try {
                PlayerFaceExtractor.extractRenderState(graphics, profile, x, y, size);
            } catch (Throwable t) {
                graphics.fill(x, y, x + size, y + size, 0xFF303030);
            }
        }
        if (dim) {
            graphics.fill(x, y, x + size, y + size, 0x88202020);
        }
    }

    /** 从 UUID 拿一个可用于渲染头像的 profile（优先玩家列表里的完整档案）。 */
    private static ResolvableProfile profileOf(String uuid) {
        if (uuid == null || uuid.isEmpty()) {
            return null;
        }
        try {
            UUID id = UUID.fromString(uuid);
            var connection = Minecraft.getInstance().getConnection();
            if (connection != null) {
                var info = connection.getPlayerInfo(id);
                if (info != null) {
                    return ResolvableProfile.createResolved(info.getProfile());
                }
            }
            return ResolvableProfile.createUnresolved(id);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String format(int seconds) {
        int s = Math.max(0, seconds);
        return String.format("%d:%02d", s / 60, s % 60);
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, Math.max(0, max - 1)) + "…";
    }
}
