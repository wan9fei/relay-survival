package com.jhjack.relay.task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.jhjack.relay.task.DimFilter.ANY;
import static com.jhjack.relay.task.DimFilter.END_ONLY;
import static com.jhjack.relay.task.DimFilter.NETHER_ONLY;
import static com.jhjack.relay.task.DimFilter.NOT_END;
import static com.jhjack.relay.task.DimFilter.OVERWORLD_AND_END;
import static com.jhjack.relay.task.DimFilter.OVERWORLD_ONLY;
import static com.jhjack.relay.task.ReqType.*;

/**
 * 全部任务注册表 —— 与 docs/任务列表.md 一一对应。
 *
 * <p><b>编号规则（v1.19.2 起）</b>：编号 = 列表里的序号，<b>连续无跳号（1–38）</b>。
 * 历史沿革：
 * <ul>
 *   <li>v1.1 删除 26 / 31 / 33 / 34 / 37 / 38 与 42 / 45（当时留了空号）；</li>
 *   <li>v1.1 新增下界 40 / 41 / 43 与末地 44；#12 时限 2min → 4min；</li>
 *   <li>v1.19.0 新增「与猪灵完成 3 次交易」；</li>
 *   <li><b>v1.19.2 把空号全部消掉、重新密排 1–38</b>（旧 27/28/29/30/32/35/36/39/40/41/43/44/46
 *       → 新 26/27/28/29/30/31/32/33/34/35/36/38/37，见 docs/任务列表.md 的对照表）；
 *       编号只用于 {@code /relay task <编号>}、{@code /relay debug taskinfo <编号>} 与日志，
 *       不写进存档，因此重排不影响老世界。</li>
 * </ul>
 */
public final class RelayTasks {

    private static final List<TaskDefinition> ALL = new ArrayList<>();

    private RelayTasks() {
    }

    static {
        // ------------------------------------------------------------ 主世界 / 通用
        // 1（水桶需要铁+水：下界与末地都不出现）
        normal(1, "获得水桶", 300, OVERWORLD_ONLY,
                Requirement.of(ITEM_COUNT, 1, "minecraft:water_bucket"),
                Reward.time(90), Reward.time(-60));
        // 2（结算）
        end(2, "回合结束时至少有 {n} 个食物", ANY,
                Requirement.of(FOOD_COUNT, 8),
                Reward.nextTime(60), Reward.effectNext("hunger", 60));
        // 3
        normal(3, "击杀 {n} 个敌对生物", 240, ANY,
                Requirement.of(KILL_CATEGORY, 5, "monster"),
                Reward.time(90), Reward.effectSelf("weakness", 60));
        // 4（在下界里"进入下界"无意义；末地无法直达下界）
        normal(4, "进入下界", 480, OVERWORLD_ONLY,
                Requirement.of(DIMENSION, 0, "minecraft:the_nether"),
                Reward.time(180), Reward.time(-120));
        // 5（下界天花板 y=127，做不成；主世界与末地都可以）
        normal(5, "到达 y=140 或更高", 240, OVERWORLD_AND_END,
                Requirement.of(Y_AT_LEAST, 140),
                Reward.time(90), Reward.effectSelf("slowness", 45));
        // 6（突发）
        sudden(6, "距离触发点至少 {n} 格", 90, ANY,
                Requirement.of(DISTANCE_FROM_START, 80),
                Reward.time(45), Reward.effectSelf("slowness", 45));
        // 7
        normal(7, "离开任务开始点至少 {n} 格", 240, ANY,
                Requirement.of(DISTANCE_FROM_START, 300),
                Reward.time(60), Reward.time(-60));
        // 8（突发）
        sudden(8, "不准燃烧", 90, ANY,
                Requirement.simple(NO_FIRE),
                Reward.time(90), Reward.effectSelf("weakness", 60));
        // 9（结算）
        end(9, "回合结束时饥饿值至少为 18", ANY,
                Requirement.of(FOOD_LEVEL, 18),
                Reward.nextTime(60), Reward.effectNext("hunger", 60));
        // 10（突发）
        sudden(10, "不准丢东西", 120, ANY,
                Requirement.simple(NO_DROP),
                Reward.time(45), Reward.DROP_ITEMS);
        // 11（僵尸/尸壳只在主世界）
        normal(11, "击杀 {n} 个僵尸或尸壳", 180, OVERWORLD_ONLY,
                Requirement.of(KILL_ENTITY, 4, "minecraft:zombie", "minecraft:husk"),
                Reward.time(60), Reward.effectSelf("hunger", 45));
        // 12（时限 2min → 4min；下界/末地没有船）
        normal(12, "自行获得船并移动 {n} 格", 240, OVERWORLD_ONLY,
                Requirement.of(BOAT_TRAVEL, 280, "#minecraft:boats"),
                Reward.time(60), Reward.effectSelf("hunger", 45));
        // 13（下界 y 下限为 0、末地没有深层洞穴）
        normal(13, "到达 y=0 或更低", 300, OVERWORLD_ONLY,
                Requirement.of(Y_AT_MOST, 0),
                Reward.time(120), Reward.effectSelf("weakness", 90));
        // 14（突发）
        sudden(14, "不准游泳", 90, ANY,
                Requirement.simple(NO_SWIM),
                Reward.time(45), Reward.effectSelf("slowness", 45));
        // 15（突发）
        sudden(15, "不准疾跑", 90, ANY,
                Requirement.simple(NO_SPRINT),
                Reward.time(45), Reward.effectSelf("slowness", 45));
        // 16
        normal(16, "获得 {n} 个铁锭", 300, OVERWORLD_ONLY,
                Requirement.of(ITEM_COUNT, 3, "minecraft:iron_ingot"),
                Reward.time(90), Reward.time(-60));
        // 17
        normal(17, "获得 {n} 个煤炭", 240, OVERWORLD_ONLY,
                Requirement.of(ITEM_COUNT, 10, "minecraft:coal"),
                Reward.time(60), Reward.time(-45));
        // 18
        normal(18, "收集 {n} 个任意原木", 180, OVERWORLD_ONLY,
                Requirement.of(ITEM_COUNT, 16, "#minecraft:logs"),
                Reward.time(45), Reward.time(-30));
        // 19
        normal(19, "破坏 {n} 个方块", 180, ANY,
                Requirement.of(BREAK_COUNT, 64),
                Reward.time(60), Reward.time(-30));
        // 20
        normal(20, "放置 {n} 个方块", 240, ANY,
                Requirement.of(PLACE_COUNT, 64),
                Reward.time(60), Reward.time(-30));
        // 21（苦力怕只在主世界）
        normal(21, "击杀 {n} 只苦力怕", 180, OVERWORLD_ONLY,
                Requirement.of(KILL_ENTITY, 1, "minecraft:creeper"),
                Reward.time(60), Reward.effectSelf("hunger", 45));
        // 22
        normal(22, "击杀 {n} 只末影人", 240, ANY,
                Requirement.of(KILL_ENTITY, 1, "minecraft:enderman"),
                Reward.time(90), Reward.effectSelf("weakness", 60));
        // 23（末地没有骷髅）
        normal(23, "击杀 {n} 只骷髅", 240, NOT_END,
                Requirement.of(KILL_ENTITY, 3, "minecraft:skeleton", "minecraft:stray", "minecraft:bogged"),
                Reward.time(60), Reward.effectSelf("slowness", 45));
        // 24
        normal(24, "驯服 {n} 只狼或猫", 240, OVERWORLD_ONLY,
                Requirement.of(TAME_ENTITY, 1, "minecraft:wolf", "minecraft:cat"),
                Reward.time(60), Reward.time(-30));
        // 25
        normal(25, "发现村庄（{n} 格内出现村民）", 360, OVERWORLD_ONLY,
                Requirement.of(NEAR_ENTITY, 24, "minecraft:villager"),
                Reward.time(120), Reward.time(-90));
        // 26（原 27）
        normal(26, "获得 {n} 颗钻石", 480, OVERWORLD_ONLY,
                Requirement.of(ITEM_COUNT, 1, "minecraft:diamond"),
                Reward.time(180), Reward.time(-120));
        // 27（原 28 · 仅末地）
        normal(27, "获得 {n} 个末影珍珠", 480, END_ONLY,
                Requirement.of(ITEM_COUNT, 4, "minecraft:ender_pearl"),
                Reward.time(180), Reward.time(-120));
        // 28（原 29 · 仅下界）
        normal(28, "获得 {n} 根烈焰棒", 480, NETHER_ONLY,
                Requirement.of(ITEM_COUNT, 1, "minecraft:blaze_rod"),
                Reward.time(180), Reward.time(-120));
        // 29（原 30）
        normal(29, "用弓射出 {n} 支箭", 240, ANY,
                Requirement.of(ARROW_SHOTS, 10),
                Reward.time(60), Reward.effectSelf("hunger", 45));
        // 30（原 32 · 结算）
        end(30, "在交接点旁放一个装有 {n} 件物品的箱子", ANY,
                Requirement.of(CHEST_NEAR_HANDOVER, 8),
                Reward.nextTime(90), Reward.effectNext("weakness", 30));
        // 31（原 35 · 突发）
        sudden(31, "不准攻击任何生物", 90, ANY,
                Requirement.simple(NO_ATTACK),
                Reward.time(45), Reward.effectSelf("slowness", 45));
        // 32（原 36 · 突发）
        sudden(32, "不准受到任何伤害", 120, ANY,
                Requirement.simple(NO_DAMAGE),
                Reward.time(90), Reward.time(-60));
        // 33（原 39 · 突发）
        sudden(33, "不准静止（每 10 秒至少移动一次）", 180, ANY,
                Requirement.simple(STAY_MOVING),
                Reward.time(60), Reward.effectSelf("slowness", 45));

        // ------------------------------------------------------------ 下界专属
        // 34（原 40）
        normal(34, "采集 {n} 个下界石英", 180, NETHER_ONLY,
                Requirement.of(ITEM_COUNT, 16, "minecraft:quartz"),
                Reward.time(60), Reward.effectSelf("hunger", 45));
        // 35（原 41）
        normal(35, "采集 {n} 个荧石粉", 180, NETHER_ONLY,
                Requirement.of(ITEM_COUNT, 8, "minecraft:glowstone_dust"),
                Reward.time(60), Reward.effectSelf("slowness", 45));
        // 36（原 43）
        normal(36, "放置 {n} 个金块", 180, NETHER_ONLY,
                Requirement.of(PLACE_SPECIFIC, 1, "minecraft:gold_block"),
                Reward.time(60), Reward.time(-45));
        // 37（v1.19 新增 · 仅下界：手持金锭右键猪灵完成交易）
        normal(37, "与猪灵完成 {n} 次交易", 300, NETHER_ONLY,
                Requirement.of(PIGLIN_TRADE, 3),
                Reward.time(90), Reward.time(-60));

        // ------------------------------------------------------------ 末地专属
        // 38（原 44）
        normal(38, "击杀 {n} 个末影人", 240, END_ONLY,
                Requirement.of(KILL_ENTITY, 10, "minecraft:enderman"),
                Reward.time(120), Reward.effectSelf("weakness", 60));
    }

    private static void normal(int id, String name, int seconds, DimFilter dim,
                               Requirement req, Reward reward, Reward penalty) {
        ALL.add(new TaskDefinition(id, name, TaskKind.NORMAL, seconds * 20, req, reward, penalty, dim));
    }

    private static void sudden(int id, String name, int seconds, DimFilter dim,
                               Requirement req, Reward reward, Reward penalty) {
        ALL.add(new TaskDefinition(id, name, TaskKind.SUDDEN, seconds * 20, req, reward, penalty, dim));
    }

    private static void end(int id, String name, DimFilter dim, Requirement req, Reward reward, Reward penalty) {
        ALL.add(new TaskDefinition(id, name, TaskKind.END, -1, req, reward, penalty, dim));
    }

    /** 全部任务（不可变）。 */
    public static List<TaskDefinition> all() {
        return Collections.unmodifiableList(ALL);
    }

    public static List<TaskDefinition> byKind(TaskKind kind) {
        List<TaskDefinition> out = new ArrayList<>();
        for (TaskDefinition def : ALL) {
            if (def.kind() == kind) {
                out.add(def);
            }
        }
        return out;
    }

    public static TaskDefinition byId(int id) {
        for (TaskDefinition def : ALL) {
            if (def.id() == id) {
                return def;
            }
        }
        return null;
    }

    public static int count() {
        return ALL.size();
    }

    /**
     * 自检：编号必须<b>连续、无跳号、无重复</b>（正好是 1…总数），否则 {@code /relay task <编号>} 会踩空。
     *
     * @return 一行说明（正常时形如"编号连续 1–38，无跳号无重复"）
     */
    public static String validateNumbering() {
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (TaskDefinition def : ALL) {
            if (!seen.add(def.id())) {
                return "编号重复：#" + def.id() + " 出现了两次";
            }
        }
        List<Integer> sorted = new ArrayList<>(seen);
        Collections.sort(sorted);
        for (int i = 0; i < sorted.size(); i++) {
            if (sorted.get(i) != i + 1) {
                return "编号有跳号：第 " + (i + 1) + " 个编号是 #" + sorted.get(i) + "（应为 #" + (i + 1) + "）";
            }
        }
        return "编号连续 1–" + sorted.size() + "，无跳号无重复";
    }
}
