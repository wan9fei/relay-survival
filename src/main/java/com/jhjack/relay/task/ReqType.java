package com.jhjack.relay.task;

/**
 * 任务达成条件的种类。判定逻辑在 {@code TaskEvaluator} 中实现。
 *
 * <p>约定：{@code number} 与 {@code params} 的含义随类型而定，见各枚举常量注释。
 */
public enum ReqType {
    /** params[0] = 物品 id 或 #标签；number = 需要数量。 */
    ITEM_COUNT(false),
    /** number = 需要数量；统计背包中带 FOOD 组件的物品。 */
    FOOD_COUNT(false),
    /** number = 最低饥饿值（结算型）。 */
    FOOD_LEVEL(false),
    /** params[0] = 类别（monster / animal）；number = 需要击杀数。 */
    KILL_CATEGORY(false),
    /** params = 实体 id 列表；number = 需要击杀数。 */
    KILL_ENTITY(false),
    /** params[0] = 维度 id。 */
    DIMENSION(false),
    /** number = 最低 y（脚部）。 */
    Y_AT_LEAST(false),
    /** number = 最高 y（脚部）。 */
    Y_AT_MOST(false),
    /** number = 相对任务开始点的水平距离（格）。 */
    DISTANCE_FROM_START(false),
    /** number = 需要破坏的方块数。 */
    BREAK_COUNT(false),
    /** number = 需要放置的方块数。 */
    PLACE_COUNT(false),
    /** params[0] = 方块 id；number = 需要放置的数量（例如"放置 1 个金块"）。 */
    PLACE_SPECIFIC(false),
    /** number = 需要射出的箭数。 */
    ARROW_SHOTS(false),
    /** params = 可驯服实体 id 列表；number = 需要数量。 */
    TAME_ENTITY(false),
    /** params = 实体 id 列表；number = 触发半径（格）。 */
    NEAR_ENTITY(false),
    /** params = 生物群系标签列表。 */
    BIOME_TAG(false),
    /** params[0] = 船类物品标签；number = 需要乘坐移动的格数。 */
    BOAT_TRAVEL(false),
    /** number = 交接点附近箱子内需要的物品总数（结算型）。 */
    CHEST_NEAR_HANDOVER(false),
    /** 全程不 burning。 */
    NO_FIRE(true),
    /** 全程不进入游泳姿态、头部不没入水中。 */
    NO_SWIM(true),
    /** 全程不疾跑。 */
    NO_SPRINT(true),
    /** 全程不丢出物品。 */
    NO_DROP(true),
    /** 全程不主动起跳。 */
    NO_JUMP(true),
    /** 全程不攻击任何实体。 */
    NO_ATTACK(true),
    /** 全程不受任何伤害。 */
    NO_DAMAGE(true),
    /** 全程不破坏方块。 */
    NO_BREAK(true),
    /** 全程不放置方块。 */
    NO_PLACE(true),
    /** 每 10 秒内至少移动 1.5 格。 */
    STAY_MOVING(true),
    /** number = 需要与猪灵完成的交易次数（手持金锭右键猪灵，仅下界）。 */
    PIGLIN_TRADE(false);

    private final boolean continuous;

    ReqType(boolean continuous) {
        this.continuous = continuous;
    }

    /** true = 约束型（必须全程保持，一旦违反立刻失败）；false = 达成型（任意时刻满足即成功）。 */
    public boolean isContinuous() {
        return continuous;
    }
}
