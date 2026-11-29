package com.jhjack.relay.task;

/**
 * 奖惩的种类。
 */
public enum RewardKind {
    /** 给当前玩家自己加减时间（value = 秒，正数加、负数扣）。 */
    TIME_SELF,
    /** 给下一位玩家的回合加时（value = 秒，可叠加但有上限）。 */
    TIME_NEXT,
    /** 给当前玩家施加状态效果（id = 效果 id，value = 秒）。 */
    EFFECT_SELF,
    /** 给下一位玩家施加状态效果（id = 效果 id，value = 秒）。 */
    EFFECT_NEXT,
    /** 随机丢弃低价值物品（value 忽略）。 */
    DROP_ITEMS,
    /** 无奖励/无惩罚。 */
    NONE
}
