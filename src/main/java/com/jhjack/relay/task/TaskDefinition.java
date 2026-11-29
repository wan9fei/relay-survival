package com.jhjack.relay.task;

/**
 * 一条任务的定义（不可变数据）。
 *
 * @param id            序号，与 docs/任务列表.md 一致
 * @param name          任务名（HUD 显示）
 * @param kind          类型：常规 / 突发 / 结算
 * @param durationTicks 时限（tick）；-1 表示无独立倒计时（结算型）
 * @param requirement   达成条件
 * @param reward        奖励
 * @param penalty       惩罚
 * @param dimension     允许出现的维度
 */
public record TaskDefinition(int id,
                             String name,
                             TaskKind kind,
                             int durationTicks,
                             Requirement requirement,
                             Reward reward,
                             Reward penalty,
                             DimFilter dimension) {

    public boolean hasTimer() {
        return durationTicks > 0;
    }

    public int durationSeconds() {
        return durationTicks / 20;
    }

    /**
     * 显示用任务名：名字里的 {@code {n}} 会替换成（已按回合时长缩放的）目标数量，
     * 这样"用弓射出 10 支箭"在 1 分钟回合里会显示成"用弓射出 1 支箭"。
     */
    public String displayName() {
        if (name.indexOf('{') < 0) {
            return name;
        }
        int n = requirement.isScalable()
                ? (int) Math.max(1, Math.round(requirement.number()))
                : (int) Math.round(requirement.number());
        return name.replace("{n}", String.valueOf(n));
    }

    /**
     * 按"回合时长 / 基准时长(默认 10min)"缩放任务：数量、时限、加时、惩罚一起乘系数。
     *
     * @param turnSeconds 本回合的基础秒数
     * @param referenceSeconds 基准秒数（默认 600）
     * @return 缩放后的任务；若缩放后数量 ≤ 0.5（做不成）则返回 null 表示该任务本轮不出现
     */
    public TaskDefinition scaledFor(int turnSeconds, int referenceSeconds) {
        if (referenceSeconds <= 0 || turnSeconds <= 0 || turnSeconds == referenceSeconds) {
            return this;
        }
        double factor = (double) turnSeconds / (double) referenceSeconds;

        Requirement scaledReq = requirement.scaled(factor);
        if (requirement.isScalable() && scaledReq.number() <= 0.5) {
            return null;    // 例：1 个末影人 × 0.5 = 0.5 → 不出现
        }
        if (scaledReq.isScalable()) {
            // 数量必须为整数：四舍五入，至少 1
            double rounded = Math.max(1.0, Math.round(scaledReq.number()));
            scaledReq = scaledReq.withNumber(rounded);
        }
        int scaledTicks = durationTicks > 0
                ? Math.max(200, (int) Math.round(durationTicks * factor))   // 至少 10 秒
                : durationTicks;
        return new TaskDefinition(id, name, kind, scaledTicks, scaledReq,
                reward.scaled(factor), penalty.scaled(factor), dimension);
    }
}
