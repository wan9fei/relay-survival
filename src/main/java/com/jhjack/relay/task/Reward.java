package com.jhjack.relay.task;

/**
 * 一条奖励或惩罚。value 对 TIME_* 是秒数，对 EFFECT_* 是效果持续秒数，对 DROP_ITEMS 无意义。
 * id 对 EFFECT_* 是状态效果 id，其余为 null。
 */
public record Reward(RewardKind kind, int value, String id) {

    public static final Reward NONE = new Reward(RewardKind.NONE, 0, null);

    public static Reward time(int seconds) {
        return new Reward(RewardKind.TIME_SELF, seconds, null);
    }

    public static Reward nextTime(int seconds) {
        return new Reward(RewardKind.TIME_NEXT, seconds, null);
    }

    public static Reward effectSelf(String effectId, int seconds) {
        return new Reward(RewardKind.EFFECT_SELF, seconds, effectId);
    }

    public static Reward effectNext(String effectId, int seconds) {
        return new Reward(RewardKind.EFFECT_NEXT, seconds, effectId);
    }

    public static final Reward DROP_ITEMS = new Reward(RewardKind.DROP_ITEMS, 0, null);

    public boolean isNone() {
        return kind == RewardKind.NONE;
    }

    /** 按系数缩放时间/效果时长（DROP_ITEMS / NONE 不受影响）。 */
    public Reward scaled(double factor) {
        if (factor == 1.0 || isNone() || kind == RewardKind.DROP_ITEMS) {
            return this;
        }
        int scaled = (int) Math.round(value * factor);
        if (value != 0 && scaled == 0) {
            scaled = value > 0 ? 1 : -1;   // 别把加减时间缩成 0
        }
        return new Reward(kind, scaled, id);
    }

    /** 人类可读描述，用于 HUD 与聊天提示。 */
    public String describe() {
        return switch (kind) {
            case TIME_SELF -> (value >= 0 ? "+" : "") + value + "s";
            case TIME_NEXT -> "下一位+" + value + "s";
            case EFFECT_SELF -> value + "s " + effectName(id);
            case EFFECT_NEXT -> "下一位 " + value + "s " + effectName(id);
            case DROP_ITEMS -> "随机丢弃低价值物品";
            case NONE -> "无";
        };
    }

    private static String effectName(String id) {
        if (id == null) {
            return "效果";
        }
        return switch (id) {
            case "weakness" -> "虚弱";
            case "slowness" -> "缓慢";
            case "hunger" -> "饥饿";
            default -> id;
        };
    }
}
