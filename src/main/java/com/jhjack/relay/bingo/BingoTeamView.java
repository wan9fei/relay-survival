package com.jhjack.relay.bingo;

import net.minecraft.ChatFormatting;

import java.util.List;
import java.util.UUID;

/**
 * 一支 Bingo 队伍的只读快照（数据来自 Bingo 官方 API：{@code IBingoTeam}）。
 *
 * <p>竞速（Bingo）模式里，**队伍由 Bingo 模组决定**，relay 只负责"每队轮换接力"，
 * 不再自己建计分板队伍、也不再给队伍分配颜色——颜色直接用 Bingo 那套，避免出现两套队伍系统。
 *
 * @param id       Bingo 队伍 id（形如 {@code bingo_red}）
 * @param label    显示名（红队 / 蓝队 / 青队…）
 * @param color    对应的聊天颜色（与 Bingo 队伍颜色一致）
 * @param players  该队成员（UUID）
 * @param items    已完成物品数
 * @param lines    已完成连线数
 * @param cards    已完成 Bingo 卡数（≥1 即"完成 Bingo"）
 */
public record BingoTeamView(
        String id,
        String label,
        ChatFormatting color,
        List<UUID> players,
        int items,
        int lines,
        int cards) {

    /** 是否已经完成 Bingo（完成 1 张卡 = 达成目标）。 */
    public boolean hasBingo() {
        return cards > 0;
    }

    /** HUD / 聊天栏里的进度文字，例如 {@code 红队 1卡/2线/17物}。 */
    public String progressText() {
        return label + " " + cards + "卡/" + lines + "线/" + items + "物";
    }
}
