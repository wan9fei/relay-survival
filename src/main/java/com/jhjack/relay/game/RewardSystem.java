package com.jhjack.relay.game;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.RelayMod;
import com.jhjack.relay.net.RelayNetworking;
import com.jhjack.relay.util.RelaySupport;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Enderman;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;

/**
 * 通关队奖励系统（感染模式）。
 *
 * <p>规格见 {@code docs/感染模式奖励.md}：
 * <ul>
 *   <li>通关队完成随机任务 → x% 增加自己的操作时长、y% 获得一个随机奖励（二者必有其一）；</li>
 *   <li>击杀感染者 → 额外获得一个随机奖励（冷却 x/2 分钟）；</li>
 *   <li>奖励用掉即消失，发放后 x 分钟未使用也消失；</li>
 *   <li>发放时不与"该玩家身上已有的奖励"重复。</li>
 * </ul>
 *
 * <p>所有状态都以"玩家"为单位（换人后各人保留自己的奖励），只有<strong>当前通关队接力者</strong>
 * 身上的奖励会被触发（其他人是旁观者，本来就碰不到东西）。
 */
public final class RewardSystem {

    /** 玩家 → 当前持有的奖励。 */
    private static final Map<UUID, List<ActiveReward>> ACTIVE = new LinkedHashMap<>();
    /** 玩家 → 铁壁（击退抗性）到期时刻。 */
    private static final Map<UUID, Long> IRON_WALL_UNTIL = new HashMap<>();
    /** 玩家 → 击杀感染者奖励的冷却到期时刻。 */
    private static final Map<UUID, Long> KILL_COOLDOWN_UNTIL = new HashMap<>();

    private static final Random RANDOM = new Random();
    private static final Identifier KNOCKBACK_MODIFIER =
            Identifier.fromNamespaceAndPath("relay_survival", "reward_iron_wall");

    /** 近距离触发（≤10 格）的判定半径。 */
    private static final double CLOSE_RANGE = 10.0;
    /** 洞察的判定半径。 */
    private static final double INSIGHT_RANGE = 50.0;
    /** 扭曲把怒气转给感染者的判定半径。 */
    private static final double WARP_TRANSFER_RANGE = 20.0;
    /** 末影人看头的检查半径。 */
    private static final double STARE_RANGE = 24.0;

    private static int phase;

    private RewardSystem() {
    }

    // ================================================================= 生命周期

    /** 整局开始/结束时清空。 */
    public static void reset() {
        ACTIVE.clear();
        IRON_WALL_UNTIL.clear();
        KILL_COOLDOWN_UNTIL.clear();
        WARP_MARKED.clear();
        PENDING.clear();
    }

    /**
     * 接力交接：把上一位接力者身上的奖励（含有次数、到期时间、铁壁、击杀冷却）整套交给下一位。
     *
     * <p>奖励属于"通关者/接力角色"而不是某个人：所以换人后「饱腹」这类奖励应当继续存在，
     * 直到被消耗或过期。
     */
    public static void transferAll(ServerPlayer from, ServerPlayer to) {
        if (from == null || to == null || from.getUUID().equals(to.getUUID())) {
            return;
        }
        try {
            List<ActiveReward> list = ACTIVE.remove(from.getUUID());
            if (list != null && !list.isEmpty()) {
                ACTIVE.computeIfAbsent(to.getUUID(), k -> new ArrayList<>()).addAll(list);
                RelayMod.LOGGER.info("[RelaySurvival] 奖励随角色转移：{} → {}（{} 条）",
                        from.getName().getString(), to.getName().getString(), list.size());
            }
            Long iron = IRON_WALL_UNTIL.remove(from.getUUID());
            if (iron != null) {
                IRON_WALL_UNTIL.put(to.getUUID(), iron);
                removeIronWall(from);
                applyIronWall(to);
            }
            Long cooldown = KILL_COOLDOWN_UNTIL.remove(from.getUUID());
            if (cooldown != null) {
                KILL_COOLDOWN_UNTIL.put(to.getUUID(), cooldown);
            }
            // 被"扭曲"标记过的末影人也随角色走
            java.util.Set<UUID> marks = WARP_MARKED.remove(from.getUUID());
            if (marks != null && !marks.isEmpty()) {
                WARP_MARKED.computeIfAbsent(to.getUUID(), k -> new java.util.LinkedHashSet<>())
                        .addAll(marks);
            }
            // 还没发出去的物品奖励（背包满而挂起）也随接力角色走
            List<PendingItems> pending = PENDING.remove(from.getUUID());
            if (pending != null && !pending.isEmpty()) {
                PENDING.computeIfAbsent(to.getUUID(), k -> new ArrayList<>()).addAll(pending);
            }
            RelayNetworking.broadcastHud();
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 奖励转移失败", t);
        }
    }

    /** 这名玩家离开了通关队（阵亡加入感染队 / 被移出）：他身上的奖励全部作废。 */
    public static void onLeaveClearTeam(ServerPlayer player) {
        if (player == null) {
            return;
        }
        ACTIVE.remove(player.getUUID());
        IRON_WALL_UNTIL.remove(player.getUUID());
        KILL_COOLDOWN_UNTIL.remove(player.getUUID());
        removeIronWall(player);
        RelayNetworking.broadcastHud();
    }

    // ================================================================= 发放

    /**
     * 通关队完成一个随机任务：先按概率结算"时长奖励"，再按概率结算"物品奖励"。
     * 两者必有其一（都未命中时补一个随机奖励）。
     */
    public static void onTaskCompleted(ServerPlayer player) {
        if (player == null) {
            return;
        }
        RelayConfig config = RelayConfig.get();
        int x = clampChance(config.rewardTimeChance);
        int y = clampChance(config.rewardItemChance);
        if (x + y <= 0) {
            return;     // 两个概率都被设成 0 = 关闭任务奖励
        }
        boolean time = RANDOM.nextInt(100) < x;
        boolean item = RANDOM.nextInt(100) < y;
        if (!time && !item) {
            item = true;    // 规格：二者必有其一
        }
        if (time) {
            int want = Math.max(5, config.rewardTimeBonusSeconds);
            int gain = RelayGame.get().addTimeToClearTeam(want);
            RelayRuntime rt = clearRuntime();
            if (rt != null) {
                rt.broadcastTeam(gain > 0
                        ? Component.literal("⏱ " + player.getName().getString() + " 的操作时长 +" + gain + " 秒")
                        .withStyle(ChatFormatting.GREEN)
                        : Component.literal("⏱ 时长奖励已达本回合上限（" + want + " 秒未能生效）")
                        .withStyle(ChatFormatting.GRAY));
            }
        }
        if (item) {
            grantRandom(player, "完成任务");
        }
    }

    /** 击杀一名感染者 → 获得一个随机奖励（受冷却限制）。 */
    public static void onInfectorKilled(ServerPlayer killer) {
        if (killer == null) {
            return;
        }
        RelayConfig config = RelayConfig.get();
        long now = System.currentTimeMillis();
        Long until = KILL_COOLDOWN_UNTIL.get(killer.getUUID());
        if (until != null && now < until) {
            int left = (int) Math.max(1, (until - now + 59_999L) / 60_000L);
            killer.sendSystemMessage(Component.literal("击杀奖励冷却中，还需 " + left + " 分钟")
                    .withStyle(ChatFormatting.GRAY));
            return;
        }
        KILL_COOLDOWN_UNTIL.put(killer.getUUID(),
                now + Math.max(0, config.rewardKillCooldownMinutes) * 60_000L);
        grantRandom(killer, "击杀感染者");
    }

    /** 抽 1 ~ {@code rewardGrantsMax} 个随机奖励发给这名玩家（v1.41.4：单次可以给好几个）。 */
    public static void grantRandom(ServerPlayer player, String reason) {
        if (player == null) {
            return;
        }
        RelayConfig config = RelayConfig.get();
        int max = Math.max(1, Math.min(3, config.rewardGrantsMax));
        int count = max <= 1 ? 1 : 1 + RANDOM.nextInt(max);     // 1..max
        for (int i = 0; i < count; i++) {
            grantOne(player, reason, i + 1, count);
        }
    }

    /** 抽一个随机奖励发给这名玩家（不与已有奖励重复、受维度限制）。 */
    private static void grantOne(ServerPlayer player, String reason, int index, int total) {
        if (player == null) {
            return;
        }
        RelayConfig config = RelayConfig.get();
        long now = System.currentTimeMillis();
        List<ActiveReward> list = ACTIVE.computeIfAbsent(player.getUUID(), k -> new ArrayList<>());
        pruneExpired(player, list, now);

        List<RewardDef> pool = new ArrayList<>();
        for (RewardDef def : RewardDef.values()) {
            if (!def.allowedIn(player.level().dimension()) || contains(list, def, now)) {
                continue;
            }
            pool.add(def);
        }
        if (pool.isEmpty()) {
            // 身上的奖励已经覆盖了本维度能抽到的所有条目 → 允许重复，避免"抽不出来"
            for (RewardDef def : RewardDef.values()) {
                if (def.allowedIn(player.level().dimension())) {
                    pool.add(def);
                }
            }
        }
        if (pool.isEmpty()) {
            return;
        }
        int sumWeights = 0;
        for (RewardDef def : pool) {
            sumWeights += def.weight();
        }
        int roll = RANDOM.nextInt(Math.max(1, sumWeights));
        RewardDef pick = pool.get(pool.size() - 1);
        for (RewardDef def : pool) {
            roll -= def.weight();
            if (roll < 0) {
                pick = def;
                break;
            }
        }
        RelayRuntime rt = clearRuntime();
        String head = total > 1
                ? "🎁 " + player.getName().getString() + " 获得奖励（" + index + "/" + total + "）："
                : "🎁 " + player.getName().getString() + " 获得奖励：";

        // v1.41.5：给物品 / 修盔甲这类"拿到就生效"的奖励，直接发放，不进待触发列表
        if (pick.isInstant()) {
            String note = applyInstant(player, pick);
            if (rt != null) {
                rt.broadcastTeam(Component.literal(head)
                        .withStyle(ChatFormatting.GOLD)
                        .append(Component.literal(pick.display()).withStyle(ChatFormatting.YELLOW))
                        .append(Component.literal("（" + reason + "，立刻生效）").withStyle(ChatFormatting.GRAY))
                        .append(Component.literal(note == null || note.isEmpty() ? "" : " ｜ " + note)
                                .withStyle(ChatFormatting.GRAY)));
            }
            RelayNetworking.broadcastHud();
            return;
        }

        // v1.41.4：过期滑块拉到最右侧 = 永久（一直保留到被消耗）
        long expire = config.rewardIsPermanent() ? Long.MAX_VALUE
                : now + Math.max(1, config.rewardExpireMinutes) * 60_000L;
        list.add(new ActiveReward(pick, expire));

        if (rt != null) {
            String expireText = config.rewardIsPermanent() ? "永久有效（用掉才消失）"
                    : config.rewardExpireMinutes + " 分钟内未使用会消失";
            rt.broadcastTeam(Component.literal(head)
                    .withStyle(ChatFormatting.GOLD)
                    .append(Component.literal(pick.display()).withStyle(ChatFormatting.YELLOW))
                    .append(Component.literal("（" + reason + "）" + pick.detail()
                            + " ｜ " + expireText)
                            .withStyle(ChatFormatting.GRAY)));
        }
        RelayNetworking.broadcastHud();
    }

    // ================================================================= 即时奖励（v1.41.5）

    /** 背包里还没发放的"实质物品"：奖励袋子放不下时先存这里，等有空位再发。 */
    private record PendingItems(net.minecraft.world.item.Item item, int count, String label) {
    }

    /** 玩家 → 尚未发放的物品奖励。 */
    private static final Map<UUID, List<PendingItems>> PENDING = new LinkedHashMap<>();

    /** 立刻生效的奖励：返回给聊天栏的补充说明（可为空）。 */
    private static String applyInstant(ServerPlayer player, RewardDef def) {
        return switch (def) {
            case GOLDEN_APPLE -> giveItems(player, net.minecraft.world.item.Items.GOLDEN_APPLE, 2, "金苹果");
            case STEAK -> giveItems(player, net.minecraft.world.item.Items.COOKED_BEEF, 6, "牛排");
            case ENDER_PEARL -> giveItems(player, net.minecraft.world.item.Items.ENDER_PEARL, 2, "末影珍珠");
            case ARROWS -> giveItems(player, net.minecraft.world.item.Items.ARROW, 32, "箭");
            case ARMOR_REPAIR -> repairArmorAndShield(player);
            default -> "";
        };
    }

    /**
     * 把 {@code count} 个物品塞进背包；塞不下的部分挂起，玩家一有空位就自动补发
     * （聊天栏当场提示"奖励将在背包有空间后发放"）。
     */
    private static String giveItems(ServerPlayer player,
                                    net.minecraft.world.item.Item item, int count, String label) {
        int left = giveToInventory(player, item, count);
        player.containerMenu.broadcastChanges();
        if (left <= 0) {
            return "已放入背包";
        }
        PENDING.computeIfAbsent(player.getUUID(), k -> new ArrayList<>())
                .add(new PendingItems(item, left, label));
        player.sendSystemMessage(Component.literal("奖励将在背包有空间后发放（" + label
                + " ×" + left + " 暂时放不下）").withStyle(ChatFormatting.YELLOW));
        RelayMod.LOGGER.info("[RelaySurvival] {} 背包放不下，挂起待发：{} ×{}",
                player.getName().getString(), label, left);
        return "背包已满，" + label + " ×" + left + " 将在有空间后发放";
    }

    /** 尽量塞进背包，返回**没塞进去**的数量。 */
    private static int giveToInventory(ServerPlayer player,
                                       net.minecraft.world.item.Item item, int count) {
        int left = count;
        while (left > 0) {
            int n = Math.min(left, Math.max(1, item.getDefaultMaxStackSize()));
            net.minecraft.world.item.ItemStack stack = new net.minecraft.world.item.ItemStack(item, n);
            try {
                player.getInventory().add(stack);
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 发放物品失败", t);
                break;
            }
            int added = n - stack.getCount();     // 原版会把没装进去的部分留在 stack 里
            left -= added;
            if (added <= 0) {
                break;
            }
        }
        return left;
    }

    /** 每隔一小会儿试一次补发（由 {@link #tick} 每 tick 调用，队列空时几乎没有开销）。 */
    private static void deliverPending(ServerPlayer player) {
        List<PendingItems> list = PENDING.get(player.getUUID());
        if (list == null || list.isEmpty()) {
            return;
        }
        boolean delivered = false;
        for (PendingItems pending : new ArrayList<>(list)) {
            int left = giveToInventory(player, pending.item(), pending.count());
            if (left <= 0) {
                list.remove(pending);
                delivered = true;
                player.sendSystemMessage(Component.literal("奖励已发放：" + pending.label()
                        + " ×" + pending.count()).withStyle(ChatFormatting.GREEN));
                RelayMod.LOGGER.info("[RelaySurvival] 补发奖励：{} ×{}", pending.label(), pending.count());
            } else if (left < pending.count()) {
                list.remove(pending);
                list.add(new PendingItems(pending.item(), left, pending.label()));
                delivered = true;
            }
        }
        if (list.isEmpty()) {
            PENDING.remove(player.getUUID());
        }
        if (delivered) {
            player.containerMenu.broadcastChanges();
        }
    }

    /** 装备修复：物品栏里所有盔甲 + 盾牌，按**最大耐久**的 20% 回复。 */
    private static String repairArmorAndShield(ServerPlayer player) {
        int repaired = 0;
        long points = 0;
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            net.minecraft.world.item.ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty() || !stack.isDamageableItem()) {
                continue;
            }
            boolean armor = isArmor(stack);
            boolean shield = stack.is(net.minecraft.world.item.Items.SHIELD);
            if (!armor && !shield) {
                continue;
            }
            int max = stack.getMaxDamage();
            int restore = (int) Math.round(max * 0.20);
            int damage = stack.getDamageValue();
            int fix = Math.min(damage, restore);
            if (fix <= 0) {
                continue;
            }
            stack.setDamageValue(damage - fix);
            repaired++;
            points += fix;
        }
        player.containerMenu.broadcastChanges();
        if (repaired == 0) {
            return "身上没有需要修的盔甲/盾牌";
        }
        return "修好了 " + repaired + " 件装备（共回复 " + points + " 点耐久）";
    }

    /** 是不是盔甲（按"可装备到头的护甲槽"判断，兼容所有模组盔甲）。 */
    private static boolean isArmor(net.minecraft.world.item.ItemStack stack) {
        try {
            var equippable = stack.get(net.minecraft.core.component.DataComponents.EQUIPPABLE);
            if (equippable == null) {
                return false;
            }
            net.minecraft.world.entity.EquipmentSlot slot = equippable.slot();
            return slot == net.minecraft.world.entity.EquipmentSlot.HEAD
                    || slot == net.minecraft.world.entity.EquipmentSlot.CHEST
                    || slot == net.minecraft.world.entity.EquipmentSlot.LEGS
                    || slot == net.minecraft.world.entity.EquipmentSlot.FEET;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 蓄力：暴击箭命中感染者时结算（由 {@code AFTER_DAMAGE} 调用）。
     *
     * <p><b>语义</b>（v1.41.7）：不是"固定 +5 伤害"，而是**等效于力量附魔 +5 级**。
     * 原版力量每级给箭矢 {@code +0.5} 基础伤害（另有一次性的 {@code +0.5}，与等级无关），
     * 所以 "+5 级" 相当于 **基础伤害 +2.5**；而箭的最终伤害 ≈ {@code 箭速 × 基础伤害}（见
     * {@code AbstractArrow#onHitEntity}），所以这里按"本次伤害 / 原基础伤害"的比例把 2.5 点基础伤害
     * 折算成实际伤害补上去——这样力量 n 的弓打出来就等价于力量 n+5 的弓。
     *
     * @param baseAmount 这一箭结算前的原始伤害（Fabric {@code AFTER_DAMAGE} 的第三个参数）
     * @return true = 消耗了一次蓄力（调用方据此不再重复处理）
     */
    public static boolean onChargedArrowHit(ServerPlayer victim,
                                            net.minecraft.world.damagesource.DamageSource source,
                                            float baseAmount) {
        if (victim == null || source == null || applyingBonusDamage || baseAmount <= 0f) {
            return false;
        }
        try {
            if (!(source.getDirectEntity()
                    instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow arrow)) {
                return false;
            }
            if (!arrow.isCritArrow()) {
                return false;                       // 只算暴击箭
            }
            if (!(arrow.getOwner() instanceof ServerPlayer shooter) || shooter == victim) {
                return false;
            }
            if (!isInfector(victim)) {
                return false;
            }
            List<ActiveReward> list = ACTIVE.get(shooter.getUUID());
            if (list == null || list.isEmpty()) {
                return false;
            }
            if (!has(list, RewardDef.CHARGED_ARROW, System.currentTimeMillis())) {
                return false;
            }
            // 原版力量每级 = 基础伤害 +0.5 → "+5 级" = 基础伤害 +2.5；
            // 箭的最终伤害 ≈ 箭速 × 基础伤害（AbstractArrow#onHitEntity），所以额外伤害 = 箭速 × 2.5。
            // 此时箭还没被判定结束，getDeltaMovement() 仍是命中瞬间的速度。
            double speed = arrow.getDeltaMovement().length();
            float extra = (float) (POWER_BASE_PER_LEVEL * 5.0 * speed);
            extra = Math.min(extra, 40f);       // 防御性上限，避免极端数值
            if (extra <= 0f) {
                return false;
            }
            if (!consume(null, shooter, RewardDef.CHARGED_ARROW,
                    "暴击箭命中感染者，力量 +5 级（额外 " + String.format(java.util.Locale.ROOT, "%.1f", extra) + " 伤害）")) {
                return false;
            }
            applyingBonusDamage = true;
            try {
                victim.hurt(source, extra);
            } finally {
                applyingBonusDamage = false;
            }
            return true;
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 蓄力奖励结算失败", t);
            return false;
        }
    }

    /** 力量附魔每级提供的基础伤害（原版 {@code BowItem}：等级 × 0.5 + 0.5）。 */
    private static final double POWER_BASE_PER_LEVEL = 0.5;

    /** 结算额外伤害时防止递归触发。 */
    private static boolean applyingBonusDamage;

    // ================================================================= 每 tick 触发

    /** 通关队接力者的每 tick 检查（只有他能碰到世界里的东西）。 */
    public static void tick(RelayRuntime rt, ServerPlayer runner) {
        if (runner == null || rt == null) {
            return;
        }
        deliverPending(runner);      // 背包有空位就把挂起的物品奖励补发掉
        long now = System.currentTimeMillis();
        List<ActiveReward> list = ACTIVE.get(runner.getUUID());
        if (list != null) {
            pruneExpired(runner, list, now);
        }
        tickIronWall(runner, now);
        if (list == null || list.isEmpty() || !runner.isAlive()) {
            return;
        }
        // 避火：首次着火（在熔岩里烧起来给 30 秒）
        if (has(list, RewardDef.FIRE_WARD, now)
                && (runner.isOnFire() || runner.getRemainingFireTicks() > 0)) {
            boolean lava = runner.isInLava();
            if (consume(rt, runner, RewardDef.FIRE_WARD, lava ? "在熔岩中着火" : "着火")) {
                apply(runner, MobEffects.FIRE_RESISTANCE, lava ? 30 : 15, 0);
            }
        }
        // 反转：把 1 次中毒/凋零换成生命恢复
        if (has(list, RewardDef.REVERSAL, now)
                && (runner.hasEffect(MobEffects.POISON) || runner.hasEffect(MobEffects.WITHER))) {
            boolean poison = runner.hasEffect(MobEffects.POISON);
            if (consume(rt, runner, RewardDef.REVERSAL, "免疫了" + (poison ? "中毒" : "凋零"))) {
                runner.removeEffect(MobEffects.POISON);
                runner.removeEffect(MobEffects.WITHER);
                apply(runner, MobEffects.REGENERATION, 15, 0);
            }
        }
        // 扭曲：每次 tick 都查（末影人激怒只差一个 tick 就可能打人）
        // 扭曲：即使奖励已经用完，被标记过的末影人也必须继续"不仇恨接力者"
        keepWarpCalm(runner);
        if (has(list, RewardDef.WARP, now)) {
            tickWarp(rt, runner);
        }

        phase++;
        if (phase % 5 != 0) {
            return;
        }
        // 近身（≤10 格）：顽强 / 疾速 / 饱腹 / 铁壁
        ServerPlayer close = nearestInfector(runner, CLOSE_RANGE);
        if (close != null) {
            triggerCloseRange(rt, runner, "感染者 " + close.getName().getString() + " 逼近 10 格内");
        }
        // 洞察：≤50 格 → 感染者发光
        if (has(list, RewardDef.INSIGHT, now)) {
            ServerPlayer near = nearestInfector(runner, INSIGHT_RANGE);
            if (near != null && consume(rt, runner, RewardDef.INSIGHT, "感染者进入 50 格内")) {
                apply(near, MobEffects.GLOWING, 180, 0);
            }
        }
    }

    /** 感染者打了通关队接力者：近身类奖励一样触发。 */
    public static void onInfectorAttackedPlayer(ServerPlayer infector, ServerPlayer victim) {
        if (infector == null || victim == null || !isInfector(infector)) {
            return;
        }
        RelayRuntime rt = clearRuntime();
        if (rt == null || !rt.isRunner(victim)) {
            return;
        }
        triggerCloseRange(rt, victim, "被感染者 " + infector.getName().getString() + " 攻击");
    }

    /** 通关队接力者打了感染者：浸血（首次击打 → 力量 I）。 */
    public static void onRunnerAttackedInfector(ServerPlayer attacker, Entity target) {
        if (attacker == null || !(target instanceof ServerPlayer victim) || !isInfector(victim)) {
            return;
        }
        RelayRuntime rt = clearRuntime();
        if (rt == null || !rt.isRunner(attacker)) {
            return;
        }
        if (consume(rt, attacker, RewardDef.BLOOD_SOAKED, "首次击打感染者")) {
            apply(attacker, MobEffects.STRENGTH, 10, 0);
        }
    }

    /**
     * 通关队接力者即将受到伤害。
     *
     * @return true = 取消这次伤害
     */
    public static boolean onIncomingDamage(ServerPlayer victim, DamageSource source, float amount) {
        if (victim == null || source == null) {
            return false;
        }
        if (source.is(DamageTypes.FALL)) {
            // 腾云：坠落超过 13 格，**或者这次摔落伤害会致命** → 免除本次摔落伤害
            boolean longFall = victim.fallDistance > 13.0;
            boolean lethalFall = amount >= victim.getHealth();
            if (longFall || lethalFall) {
                RelayRuntime rt = clearRuntime();
                if (rt != null && rt.isRunner(victim)
                        && consume(rt, victim, RewardDef.CLOUD_STEP,
                        (longFall ? "坠落 " + (int) victim.fallDistance + " 格"
                                : "致命坠落（" + (int) amount + " 点伤害）"))) {
                    return true;
                }
            }
            // 追踪指南针最高档：拿到鞘翅后的摔落免疫（接触水/地面后失效）
            if (TrackingSystem.consumeFallImmunity(victim)) {
                return true;
            }
        }
        Entity attacker = source.getEntity();
        if (attacker instanceof ServerPlayer infector && isInfector(infector)) {
            onInfectorAttackedPlayer(infector, victim);
        }
        return false;
    }

    // ================================================================= 内部实现

    /** 近身类奖励：顽强 / 疾速 / 饱腹 / 铁壁。 */
    private static void triggerCloseRange(RelayRuntime rt, ServerPlayer runner, String reason) {
        if (consume(rt, runner, RewardDef.STURDY, reason)) {
            apply(runner, MobEffects.RESISTANCE, 30, 0);
        }
        if (consume(rt, runner, RewardDef.SWIFT, reason)) {
            apply(runner, MobEffects.SPEED, 30, 0);
        }
        if (consume(rt, runner, RewardDef.SATIETY, reason)) {
            var food = runner.getFoodData();
            food.setFoodLevel(20);
            food.setSaturation(Math.max(food.getSaturationLevel(), 13.0f));
        }
        if (consume(rt, runner, RewardDef.IRON_WALL, reason)) {
            IRON_WALL_UNTIL.put(runner.getUUID(), System.currentTimeMillis() + 60_000L);
            applyIronWall(runner);
        }
    }

    /** 玩家 → 已被「扭曲」安抚过并做过标记的末影人（标记后不会再因为被看而激怒）。 */
    private static final Map<UUID, java.util.Set<UUID>> WARP_MARKED = new java.util.LinkedHashMap<>();

    /**
     * 扭曲：看向末影人时安抚它（前 3 个），并做标记防止再因为"看向"而激怒；
     * 若 20 格内有感染者，则把怒气**转移**给那名感染者。
     */
    private static void tickWarp(RelayRuntime rt, ServerPlayer runner) {
        // 末影人在主世界也会生成：不再限制维度，免得"在末地以外测试时完全没反应"
        List<Enderman> endermen = runner.level().getEntitiesOfClass(Enderman.class,
                runner.getBoundingBox().inflate(STARE_RANGE));
        if (endermen.isEmpty()) {
            return;
        }
        java.util.Set<UUID> marked = WARP_MARKED.computeIfAbsent(
                runner.getUUID(), k -> new java.util.LinkedHashSet<>());
        // 每 5 秒打一条调试日志，便于确认判定是否生效
        long gameTime = runner.level().getGameTime();
        if (gameTime % 100 == 0) {
            int staring = 0;
            for (Enderman e : endermen) {
                if (isStaringAtHead(runner, e)) {
                    staring++;
                }
            }
            RelayMod.LOGGER.info("[RelaySurvival][扭曲] 附近末影人 {} 只（{} 格内），正在注视 {} 只，已标记 {} 只",
                    endermen.size(), (int) STARE_RANGE, staring, marked.size());
        }
        List<ActiveReward> list = ACTIVE.get(runner.getUUID());
        long now = System.currentTimeMillis();
        for (Enderman enderman : endermen) {
            if (enderman.isRemoved() || !isStaringAtHead(runner, enderman)) {
                continue;   // 只处理"正被看着"的末影人
            }
            if (marked.contains(enderman.getUUID())) {
                continue;   // 这只已经处理过
            }
            if (list == null || !has(list, RewardDef.WARP, now)) {
                return;     // 奖励已经用完（转移会把整条清掉）
            }
            ServerPlayer infector = nearestInfector(runner, WARP_TRANSFER_RANGE);
            if (infector != null) {
                // 20 格内有感染者：把怒气转移过去，**整条奖励立刻消失**
                consumeAll(rt, runner, RewardDef.WARP,
                        "把末影人的怒气转移给了 " + infector.getName().getString());
            } else if (!consume(rt, runner, RewardDef.WARP, "安抚了末影人")) {
                return;     // 次数用完
            }
            marked.add(enderman.getUUID());
        }
    }

    /**
     * 被「扭曲」标记过的末影人：任何时候只要把接力者当作目标，就立刻解除；
     * 20 格内有感染者时继续保持"怒气在感染者身上"。
     *
     * <p>这样即使奖励已经被消耗/转移掉，被标记的末影人也不会再因为"看向"而仇恨接力者。
     */
    private static void keepWarpCalm(ServerPlayer runner) {
        java.util.Set<UUID> marked = WARP_MARKED.get(runner.getUUID());
        if (marked == null || marked.isEmpty()) {
            return;
        }
        List<Enderman> endermen = runner.level().getEntitiesOfClass(Enderman.class,
                runner.getBoundingBox().inflate(48.0));
        ServerPlayer infector = null;
        boolean infectorResolved = false;
        for (Enderman enderman : endermen) {
            if (enderman.isRemoved() || !marked.contains(enderman.getUUID())) {
                continue;
            }
            boolean targetsRunner = enderman.getTarget() == runner;
            var persistent = enderman.getPersistentAngerTarget();
            boolean persistentRunner = persistent != null && persistent.getUUID() != null
                    && persistent.getUUID().equals(runner.getUUID());
            if (!targetsRunner && !persistentRunner) {
                continue;
            }
            if (!infectorResolved) {
                infector = nearestInfector(runner, WARP_TRANSFER_RANGE);
                infectorResolved = true;
            }
            if (infector != null) {
                enderman.setTarget(infector);
                enderman.setPersistentAngerTarget(
                        EntityReference.<net.minecraft.world.entity.LivingEntity>of(infector));
                enderman.startPersistentAngerTimer();
            } else {
                enderman.setTarget(null);
                enderman.setPersistentAngerTarget(null);
                enderman.setPersistentAngerEndTime(0L);
            }
        }
    }

    /** 玩家是否正看着末影人的头部（视线到头部（眼部）的垂距 ≤ 0.9 格）。 */
    private static boolean isStaringAtHead(ServerPlayer player, Enderman enderman) {
        Vec3 eye = player.getEyePosition();
        Vec3 head = enderman.getEyePosition();      // 末影人的眼睛位置（约 y+2.55）
        Vec3 toHead = head.subtract(eye);
        double dist = toHead.length();
        if (dist < 0.5 || dist > STARE_RANGE) {
            return false;
        }
        Vec3 look = player.getViewVector(1.0f);
        double along = toHead.dot(look);
        if (along <= 0) {
            return false;   // 在身后
        }
        Vec3 perpendicular = toHead.subtract(look.scale(along));
        return perpendicular.length() <= 0.9;
    }

    // ------------------------------------------------------------ 铁壁（击退抗性）

    private static void applyIronWall(ServerPlayer player) {
        AttributeInstance instance = player.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
        if (instance == null) {
            return;
        }
        // 换算：游戏内每 0.1 点击退抗性 = 面板显示 +1 点（下界合金盔甲同款），
        // 所以这里加 0.4（聊天/HUD 里一律说"+4 点击退抗性"）。
        instance.addOrUpdateTransientModifier(new AttributeModifier(
                KNOCKBACK_MODIFIER, 0.4, AttributeModifier.Operation.ADD_VALUE));
    }

    private static void removeIronWall(ServerPlayer player) {
        AttributeInstance instance = player.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
        if (instance != null && instance.hasModifier(KNOCKBACK_MODIFIER)) {
            instance.removeModifier(KNOCKBACK_MODIFIER);
        }
    }

    private static void tickIronWall(ServerPlayer player, long now) {
        Long until = IRON_WALL_UNTIL.get(player.getUUID());
        if (until == null) {
            return;
        }
        if (now >= until) {
            IRON_WALL_UNTIL.remove(player.getUUID());
            removeIronWall(player);
            RelayRuntime rt = clearRuntime();
            if (rt != null && rt.isRunner(player)) {
                rt.broadcastTeam(Component.literal("🛡 铁壁结束：+4 点击退抗性已消失（持续 60 秒）")
                        .withStyle(ChatFormatting.GRAY));
            }
        }
    }

    // ------------------------------------------------------------ 列表维护

    private static boolean has(List<ActiveReward> list, RewardDef def, long now) {
        for (ActiveReward reward : list) {
            if (reward.def == def && reward.uses > 0 && !reward.expired(now)) {
                return true;
            }
        }
        return false;
    }

    private static boolean contains(List<ActiveReward> list, RewardDef def, long now) {
        return has(list, def, now);
    }

    private static boolean consume(RelayRuntime rt, ServerPlayer player, RewardDef def, String note) {
        List<ActiveReward> list = ACTIVE.get(player.getUUID());
        if (list == null || list.isEmpty()) {
            return false;
        }
        long now = System.currentTimeMillis();
        for (ActiveReward reward : new ArrayList<>(list)) {
            if (reward.def != def || reward.uses <= 0 || reward.expired(now)) {
                continue;
            }
            reward.uses--;
            if (reward.uses <= 0) {
                list.remove(reward);
            }
            RelayRuntime target = rt != null ? rt : clearRuntime();
            if (target != null) {
                Component line = Component.literal("✨ " + player.getName().getString() + " 触发奖励 ")
                        .withStyle(ChatFormatting.AQUA)
                        .append(Component.literal(def.display()).withStyle(ChatFormatting.YELLOW))
                        .append(Component.literal("（" + note + "）").withStyle(ChatFormatting.GRAY));
                if (reward.uses > 0) {
                    line = line.copy().append(Component.literal(" 还剩 " + reward.uses + " 次")
                            .withStyle(ChatFormatting.GRAY));
                }
                target.broadcastTeam(line);
            }
            RelayNetworking.broadcastHud();
            return true;
        }
        return false;
    }

    /** 一次性把某个奖励全部用掉（扭曲的"怒气转移"分支）。 */
    private static void consumeAll(RelayRuntime rt, ServerPlayer player, RewardDef def, String note) {
        List<ActiveReward> list = ACTIVE.get(player.getUUID());
        if (list == null) {
            return;
        }
        boolean any = false;
        for (ActiveReward reward : new ArrayList<>(list)) {
            if (reward.def == def) {
                list.remove(reward);
                any = true;
            }
        }
        if (!any) {
            return;
        }
        RelayRuntime target = rt != null ? rt : clearRuntime();
        if (target != null) {
            target.broadcastTeam(Component.literal("✨ " + player.getName().getString() + " 触发奖励 ")
                    .withStyle(ChatFormatting.AQUA)
                    .append(Component.literal(def.display()).withStyle(ChatFormatting.YELLOW))
                    .append(Component.literal("（" + note + "，奖励已用尽）").withStyle(ChatFormatting.GRAY)));
        }
        RelayNetworking.broadcastHud();
    }

    private static void pruneExpired(ServerPlayer player, List<ActiveReward> list, long now) {
        RelayRuntime rt = clearRuntime();
        for (ActiveReward reward : new ArrayList<>(list)) {
            if (!reward.expired(now)) {
                continue;
            }
            list.remove(reward);
            if (rt != null) {
                rt.broadcastTeam(Component.literal("⌛ " + player.getName().getString() + " 的奖励 ")
                        .withStyle(ChatFormatting.DARK_GRAY)
                        .append(Component.literal(reward.def.display()).withStyle(ChatFormatting.GRAY))
                        .append(Component.literal(" 超时消失（未使用）").withStyle(ChatFormatting.DARK_GRAY)));
            }
        }
    }

    // ------------------------------------------------------------ HUD

    /** 当前接力者身上的奖励（HUD 用，冒号前的两个字）。 */
    public static List<String> hudNames(ServerPlayer player) {
        List<String> out = new ArrayList<>();
        if (player == null) {
            return out;
        }
        long now = System.currentTimeMillis();
        List<ActiveReward> list = ACTIVE.get(player.getUUID());
        if (list == null) {
            return out;
        }
        for (ActiveReward reward : list) {
            if (!reward.expired(now) && reward.uses > 0) {
                out.add(reward.hudText());
            }
        }
        return out;
    }

    // ------------------------------------------------------------ 工具

    private static RelayRuntime clearRuntime() {
        return RelayGame.get().clearTeam();
    }

    /** 最近的感染队玩家（同维度、在半径内）。 */
    private static ServerPlayer nearestInfector(ServerPlayer runner, double radius) {
        RelayGame game = RelayGame.get();
        RelayRuntime infection = game.infectionTeam();
        if (infection == null || runner == null) {
            return null;
        }
        ServerPlayer best = null;
        double bestDistance = radius;
        for (ServerPlayer candidate : infection.onlineMembers()) {
            // 只算**真正在场上的感染者**：已阵亡/等重生/看戏的（旁观）感染者贴过来，
            // 不该消耗通关者的随机奖励（v1.41.1 修"观战感染者靠近也触发"）
            if (candidate.isSpectator() || candidate.isDeadOrDying()) {
                continue;
            }
            if (!candidate.level().dimension().equals(runner.level().dimension())) {
                continue;
            }
            double distance = candidate.position().distanceTo(runner.position());
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

    private static boolean isInfector(ServerPlayer player) {
        RelayRuntime infection = RelayGame.get().infectionTeam();
        return infection != null && player != null && infection.isInQueue(player);
    }

    private static void apply(ServerPlayer player, Holder<MobEffect> effect, int seconds, int amplifier) {
        try {
            player.addEffect(new MobEffectInstance(effect, seconds * 20, amplifier, false, true, true));
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 施加奖励效果失败", t);
        }
    }

    private static int clampChance(int value) {
        return Math.max(0, Math.min(100, value));
    }

    /** 调试用：直接发一条奖励（按英文名 / 中文名）。 */
    public static boolean debugGrant(ServerPlayer player, String name) {
        for (RewardDef def : RewardDef.values()) {
            if (def.name().equalsIgnoreCase(name) || def.display().equals(name)) {
                return debugGrant(player, def);
            }
        }
        return false;
    }

    /** 调试用：按编号发一条奖励（1-based，顺序与 {@code /relay debug rewards} 的列表一致）。 */
    public static boolean debugGrant(ServerPlayer player, int index) {
        RewardDef[] all = RewardDef.values();
        if (index < 1 || index > all.length) {
            return false;
        }
        return debugGrant(player, all[index - 1]);
    }

    private static boolean debugGrant(ServerPlayer player, RewardDef def) {
        if (player == null || def == null) {
            return false;
        }
        // 即时类奖励（给物品 / 装备修复）没有"待触发"状态，调试发放时也要立刻生效
        if (def.isInstant()) {
            String note = applyInstant(player, def);
            player.sendSystemMessage(Component.literal("已发放奖励：" + def.display()
                    + (note == null || note.isEmpty() ? "" : "（" + note + "）"))
                    .withStyle(ChatFormatting.GOLD));
            RelayNetworking.broadcastHud();
            return true;
        }
        List<ActiveReward> list = ACTIVE.computeIfAbsent(player.getUUID(), k -> new ArrayList<>());
        RelayConfig cfg = RelayConfig.get();
        list.add(new ActiveReward(def, cfg.rewardIsPermanent() ? Long.MAX_VALUE
                : System.currentTimeMillis() + Math.max(1, cfg.rewardExpireMinutes) * 60_000L));
        player.sendSystemMessage(Component.literal("已发放奖励：" + def.display())
                .withStyle(ChatFormatting.GOLD));
        RelayNetworking.broadcastHud();
        return true;
    }

    /** 调试用：列出全部奖励名。 */
    public static String debugList() {
        StringBuilder sb = new StringBuilder();
        for (RewardDef def : RewardDef.values()) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(def.name());
        }
        return sb.toString();
    }

    /** 仅供 {@link RelaySupport} 之外的调用方判断"是否有奖励系统在跑"。 */
    public static boolean active(ServerPlayer player) {
        return player != null && Optional.ofNullable(ACTIVE.get(player.getUUID()))
                .map(list -> !list.isEmpty()).orElse(false);
    }

    /** 开局自检（写进日志）：奖励条数 + 概率归一结果。 */
    public static void logSelfCheck() {
        RelayConfig config = RelayConfig.get();
        int x = clampChance(config.rewardTimeChance);
        int y = clampChance(config.rewardItemChance);
        RelayMod.LOGGER.info("[RelaySurvival] 奖励自检：共 {} 条（避火/顽强/洞察/反转/腾云/疾速/饱腹/扭曲/铁壁/浸血"
                        + "/金苹果/牛排/装备修复/蓄力/末影珍珠/箭矢；其中金苹果·牛排·装备修复·末影珍珠·箭矢为即时生效），"
                        + "时长奖励 {}%（每次 {}s）/ 随机奖励 {}%（每次 1~{} 个）/ 过期 {} / 击杀冷却 {}min",
                RewardDef.values().length, x, config.rewardTimeBonusSeconds, y,
                config.rewardGrantsMax,
                config.rewardIsPermanent() ? "永久" : config.rewardExpireMinutes + "min",
                config.rewardKillCooldownMinutes);
        if (x + y < 100) {
            RelayMod.LOGGER.info("[RelaySurvival] 奖励概率归一：x+y={} < 100，开局时会把 y 改成 {}", x + y, 100 - x);
        }
    }
}
