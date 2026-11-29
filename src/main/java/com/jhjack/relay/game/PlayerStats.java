package com.jhjack.relay.game;

import java.util.UUID;

/**
 * 每位玩家的接力统计。
 */
public final class PlayerStats {
    public final UUID uuid;
    public String name = "?";
    public int turnsPlayed;
    public int tasksCompleted;
    public int tasksFailed;
    public int suddenCompleted;
    public int suddenFailed;
    public int secondsEarned;
    public int secondsLost;
    public int totalSecondsPlayed;
    public boolean survivedToEnd;

    public PlayerStats(UUID uuid) {
        this.uuid = uuid;
    }

    public String summary() {
        return name + "：回合 " + turnsPlayed
                + " · 完成 " + tasksCompleted + " · 失败 " + tasksFailed
                + " · 时间 " + (secondsEarned >= secondsLost ? "+" : "") + (secondsEarned - secondsLost) + "s"
                + " · 操作 " + (totalSecondsPlayed / 60) + "m" + (totalSecondsPlayed % 60) + "s";
    }
}
