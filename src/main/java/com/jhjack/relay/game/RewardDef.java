package com.jhjack.relay.game;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * 通关队奖励定义（规格见 {@code docs/感染模式奖励.md}）。
 *
 * <p>权重越大越容易被抽到；{@link Scope} 表示"只能在哪个维度被抽到"。
 */
public enum RewardDef {

    /** 1 · 避火 */
    FIRE_WARD("避火", 3, Scope.NETHER,
            "首次着火 → 15 秒抗火；若在熔岩中着火 → 30 秒抗火"),
    /** 2 · 顽强 */
    STURDY("顽强", 1, Scope.ANY,
            "感染者距离 ≤10 格或攻击了你 → 30 秒抗性提升 I"),
    /** 3 · 洞察 */
    INSIGHT("洞察", 1, Scope.ANY,
            "感染者距离 ≤50 格 → 该感染者获得 3 分钟发光"),
    /** 4 · 反转 */
    REVERSAL("反转", 1, Scope.ANY,
            "免疫 1 次中毒/凋零，并换成 15 秒生命恢复 I"),
    /** 5 · 腾云 */
    CLOUD_STEP("腾云", 2, Scope.ANY,
            "坠落超过 13 格受到摔落伤害时 → 免除本次摔落伤害"),
    /** 6 · 疾速 */
    SWIFT("疾速", 1, Scope.ANY,
            "感染者距离 ≤10 格或攻击了你 → 30 秒迅捷 I"),
    /** 7 · 饱腹 */
    SATIETY("饱腹", 1, Scope.ANY,
            "感染者距离 ≤10 格或攻击了你 → 饱食度回满，饱和度至少 13"),
    /** 8 · 扭曲 */
    WARP("扭曲", 3, Scope.END,
            "前 3 次看向末影人头部不会激怒它；若感染者在 20 格内，则首次看头把怒气转给感染者"),
    /** 9 · 铁壁 */
    IRON_WALL("铁壁", 1, Scope.ANY,
            "感染者距离 ≤10 格或攻击了你 → 额外 4 点击退抗性，持续 60 秒"),
    /** 10 · 浸血 */
    BLOOD_SOAKED("浸血", 1, Scope.ANY,
            "首次击打感染者 → 10 秒力量 I"),
    /** 11 · 金苹果（v1.41.5，即时生效） */
    GOLDEN_APPLE("金苹果", 1, Scope.ANY,
            "获得 2 个金苹果（背包放不下时会在有空位后补发）"),
    /** 12 · 牛排（v1.41.5，即时生效） */
    STEAK("牛排", 1, Scope.ANY,
            "获得 6 个牛排（背包放不下时会在有空位后补发）"),
    /** 13 · 修复装备（v1.41.5，即时生效） */
    ARMOR_REPAIR("装备修复", 1, Scope.ANY,
            "物品栏内所有盔甲与盾牌恢复 20% 总耐久（按最大耐久算，不是当前耐久）"),
    /** 14 · 蓄力（v1.41.5）：进 HUD 待触发，共 2 发；等价于「力量附魔 +5 级」（v1.41.7） */
    CHARGED_ARROW("蓄力", 1, Scope.ANY,
            "下 2 发命中感染者的暴击箭视为「力量附魔 +5 级」（比原弓多 +2.5 基础伤害，再按箭速结算）"),
    /** 15 · 末影珍珠（v1.41.5，即时生效） */
    ENDER_PEARL("末影珍珠", 1, Scope.ANY,
            "获得 2 个末影珍珠（背包放不下时会在有空位后补发）"),
    /** 16 · 箭矢（v1.41.5，即时生效） */
    ARROWS("箭矢", 1, Scope.ANY,
            "获得 32 支箭（背包放不下时会在有空位后补发）");

    /** 奖励可被抽到的维度范围。 */
    public enum Scope {
        /** 任意维度。 */
        ANY,
        /** 仅下界。 */
        NETHER,
        /** 仅末地。 */
        END
    }

    private final String display;
    private final int weight;
    private final Scope scope;
    private final String detail;

    RewardDef(String display, int weight, Scope scope, String detail) {
        this.display = display;
        this.weight = weight;
        this.scope = scope;
        this.detail = detail;
    }

    public String display() {
        return display;
    }

    public int weight() {
        return weight;
    }

    public Scope scope() {
        return scope;
    }

    /** 聊天栏里的完整说明。 */
    public String detail() {
        return detail;
    }

    /** HUD 上的短名（取冒号前的两个字）。 */
    public String shortName() {
        return display.length() <= 2 ? display : display.substring(0, 2);
    }

    /** 一条奖励可以触发几次（扭曲可以扛 3 次看头，蓄力可以打 2 发暴击箭）。 */
    public int maxUses() {
        return switch (this) {
            case WARP -> 3;
            case CHARGED_ARROW -> 2;
            default -> 1;
        };
    }

    /**
     * 是不是"立刻生效"的奖励（v1.41.5）：给物品 / 修装备这类拿到就直接用掉，
     * 不进"待触发列表"，也不显示在 HUD 上。
     *
     * <p>注意：{@link #CHARGED_ARROW 蓄力}**不算**即时——它要挂在 HUD 上等着打暴击箭（v1.41.6 修正）。
     */
    public boolean isInstant() {
        return switch (this) {
            case GOLDEN_APPLE, STEAK, ARMOR_REPAIR, ENDER_PEARL, ARROWS -> true;
            default -> false;
        };
    }

    /** 当前维度能不能抽到这条奖励。 */
    public boolean allowedIn(ResourceKey<Level> dimension) {
        if (dimension == null) {
            return true;
        }
        return switch (scope) {
            case ANY -> true;
            case NETHER -> Level.NETHER.equals(dimension);
            case END -> Level.END.equals(dimension);
        };
    }
}
