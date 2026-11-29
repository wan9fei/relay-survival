package com.jhjack.relay.task;

import java.util.List;

/**
 * 一条任务的达成条件（数据部分，判定在 TaskEvaluator）。
 */
public final class Requirement {
    private final ReqType type;
    private final double number;
    private final List<String> params;

    private Requirement(ReqType type, double number, List<String> params) {
        this.type = type;
        this.number = number;
        this.params = List.copyOf(params);
    }

    public static Requirement of(ReqType type, double number, String... params) {
        return new Requirement(type, number, List.of(params));
    }

    public static Requirement simple(ReqType type) {
        return new Requirement(type, 0, List.of());
    }

    public ReqType type() {
        return type;
    }

    /** 该类型的 number 是否是"可随回合时长缩放的量"（数量 / 距离 / 半径）。 */
    public boolean isScalable() {
        return switch (type) {
            case ITEM_COUNT, FOOD_COUNT, KILL_CATEGORY, KILL_ENTITY, DISTANCE_FROM_START,
                 BREAK_COUNT, PLACE_COUNT, PLACE_SPECIFIC, ARROW_SHOTS, TAME_ENTITY,
                 NEAR_ENTITY, BOAT_TRAVEL, CHEST_NEAR_HANDOVER -> true;
            // y 阈值、饥饿值等是绝对标准，不缩放
            default -> false;
        };
    }

    /** 按系数缩放（仅影响可缩放的量）。 */
    public Requirement scaled(double factor) {
        if (!isScalable() || factor == 1.0) {
            return this;
        }
        return new Requirement(type, number * factor, params);
    }

    /** 替换 number（缩放后取整用）。 */
    public Requirement withNumber(double newNumber) {
        return new Requirement(type, newNumber, params);
    }

    public double number() {
        return number;
    }

    public int intNumber() {
        return (int) number;
    }

    public List<String> params() {
        return params;
    }

    public String param(int index) {
        return index < params.size() ? params.get(index) : null;
    }

    /** 人类可读的目标描述（HUD 第二行用）。 */
    public String describe() {
        return switch (type) {
            case ITEM_COUNT -> "获得 " + intNumber() + " 个 " + cnItem(param(0));
            case FOOD_COUNT -> "拥有 " + intNumber() + " 个食物";
            case FOOD_LEVEL -> "饥饿值 ≥ " + intNumber();
            case KILL_CATEGORY -> "击杀 " + intNumber() + " 个" + ("animal".equals(param(0)) ? "动物" : "敌对生物");
            case KILL_ENTITY -> "击杀 " + intNumber() + " 个 " + cnEntity(param(0));
            case DIMENSION -> "进入" + ("minecraft:the_nether".equals(param(0)) ? "下界" : "末地");
            case Y_AT_LEAST -> "到达 y ≥ " + intNumber();
            case Y_AT_MOST -> "到达 y ≤ " + intNumber();
            case DISTANCE_FROM_START -> "距离起点 ≥ " + intNumber() + " 格";
            case BREAK_COUNT -> "破坏 " + intNumber() + " 个方块";
            case PLACE_COUNT -> "放置 " + intNumber() + " 个方块";
            case PLACE_SPECIFIC -> "放置 " + intNumber() + " 个 " + cnItem(param(0));
            case ARROW_SHOTS -> "射出 " + intNumber() + " 支箭";
            case TAME_ENTITY -> "驯服 " + intNumber() + " 只" + cnEntity(param(0));
            case NEAR_ENTITY -> intNumber() + " 格内出现" + cnEntity(param(0));
            case BIOME_TAG -> "进入指定生物群系";
            case BOAT_TRAVEL -> "乘船移动 " + intNumber() + " 格";
            case CHEST_NEAR_HANDOVER -> "交接点旁放一个装有 " + intNumber() + " 件物品的箱子";
            case NO_FIRE -> "全程不燃烧";
            case NO_SWIM -> "全程不游泳";
            case NO_SPRINT -> "全程不疾跑";
            case NO_DROP -> "全程不丢东西";
            case NO_JUMP -> "全程不跳跃";
            case NO_ATTACK -> "全程不攻击生物";
            case NO_DAMAGE -> "全程不受伤";
            case NO_BREAK -> "全程不破坏方块";
            case NO_PLACE -> "全程不放置方块";
            case STAY_MOVING -> "每 10 秒至少移动一次";
            case PIGLIN_TRADE -> "与猪灵完成 " + intNumber() + " 次交易";
        };
    }

    private static String cnItem(String id) {
        if (id == null) {
            return "物品";
        }
        String key = id.startsWith("#") ? id.substring(1) : id;
        int idx = key.indexOf(':');
        if (idx >= 0) {
            key = key.substring(idx + 1);
        }
        return switch (key) {
            case "bucket" -> "水桶";
            case "iron_ingot" -> "铁锭";
            case "coal" -> "煤炭";
            case "logs" -> "原木";
            case "diamond" -> "钻石";
            case "ender_pearl" -> "末影珍珠";
            case "blaze_rod" -> "烈焰棒";
            case "quartz" -> "下界石英";
            case "glowstone_dust" -> "荧石粉";
            case "raw_gold" -> "粗金";
            case "gold_block" -> "金块";
            default -> key;
        };
    }

    private static String cnEntity(String id) {
        if (id == null) {
            return "生物";
        }
        String key = id;
        int idx = key.indexOf(':');
        if (idx >= 0) {
            key = key.substring(idx + 1);
        }
        return switch (key) {
            case "zombie" -> "僵尸";
            case "husk" -> "尸壳";
            case "creeper" -> "苦力怕";
            case "enderman" -> "末影人";
            case "skeleton" -> "骷髅";
            case "stray" -> "流浪者";
            case "bogged" -> "沼骸";
            case "villager" -> "村民";
            case "wolf" -> "狼";
            case "cat" -> "猫";
            case "blaze" -> "烈焰人";
            default -> key;
        };
    }
}
