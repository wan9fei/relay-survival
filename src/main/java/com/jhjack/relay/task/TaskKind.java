package com.jhjack.relay.task;

/**
 * 任务出现方式。
 */
public enum TaskKind {
    /** 常规任务：回合中始终保留 1 个，达成即发奖，超时即惩罚。 */
    NORMAL("常规"),
    /** 突发任务：每回合至多触发 1 个，期间违反即失败。 */
    SUDDEN("突发"),
    /** 结算任务：回合结束的那一刻判定，奖惩通常交给下一位。 */
    END("结算");

    private final String label;

    TaskKind(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
