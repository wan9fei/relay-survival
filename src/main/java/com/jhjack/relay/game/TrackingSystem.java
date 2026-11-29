package com.jhjack.relay.game;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.RelayMod;
import com.jhjack.relay.util.RelaySupport;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 感染模式 · 感染队专属的「追踪指南针 + 距离越远越强」。
 *
 * <p>追踪对象是<b>通关队当前接力者</b>：
 * <ul>
 *   <li><b>追踪指南针</b>：感染队每人一支（自定义名"追踪指南针"），针尖实时指向目标；
 *       目标不在同一维度时原版罗盘指不了，此时改为指向<b>目标在本维度的最后所在处</b>（通常就是传送门），
 *       见 {@link #updateCompass}；</li>
 *   <li><b>距离越远越强</b>（阈值 200 / 400 / 600 / 800 格，效果<b>累加</b>）：
 *       <ul>
 *         <li>≥200 格：迅捷 I</li>
 *         <li>≥400 格：迅捷 II + 海豚的恩惠 I</li>
 *         <li>≥600 格：迅捷 III + 跳跃提升 II + 海豚的恩惠 I</li>
 *         <li>≥800 格：可以在<b>聊天栏点按钮领取</b>「无法破坏的鞘翅 + 无限烟花火箭」；
 *             掉回 800 格以内时这两样东西<b>消失</b>，若当时在空中则获得摔落免疫，
 *             直到他触水或触地（{@link #FALL_IMMUNE}）。</li>
 *       </ul>
 *   </li>
 *   <li><b>跨维度总距离</b>：目标不在你所在的维度时，
 *       {@code 总距离 = 你到他"在本维度最后位置"的距离 + 他"进入当前维度后走过的净位移"}；
 *       档位按总距离判定（这样他跑到下界/末地继续推进时，档位不会掉回 0）。</li>
 * </ul>
 */
public final class TrackingSystem {

    /** 分档阈值（格）。 */
    public static final int[] THRESHOLDS = {200, 400, 600, 800};

    private static final String COMPASS_NAME = "追踪指南针";
    /** 最高档发放物（靠自定义名识别，避免误删玩家自己的东西）。 */
    private static final String ELYTRA_NAME = "追踪者的鞘翅";
    private static final String FIREWORK_NAME = "追踪者的烟花";

    /** 目标在每个维度的最后位置（跨维度时用它当"锚点"）。 */
    private static final Map<ResourceKey<Level>, Vec3> LAST_SEEN = new LinkedHashMap<>();
    /** 目标"这次进入某维度时"的第一个位置（跨维度总距离的第二段：入口 → 当前位置）。 */
    private static final Map<ResourceKey<Level>, Vec3> ENTRY_POS = new LinkedHashMap<>();
    private static UUID trackedId;
    private static ResourceKey<Level> trackedDim;

    /** 领了最高档装备的玩家：摔落免疫（接触水/地面后失效）。 */
    private static final Set<UUID> FALL_IMMUNE = new HashSet<>();
    /** 玩家 → 当前档位（用于只在换档时播报）。 */
    private static final Map<UUID, Integer> TIER = new HashMap<>();
    /** 感染者（持针者）在每个维度的最后位置 / 进入位置（跨维度算总距离的参照）。 */
    private static final Map<UUID, Map<ResourceKey<Level>, Vec3>> HUNTER_SEEN = new HashMap<>();
    private static final Map<UUID, Map<ResourceKey<Level>, Vec3>> HUNTER_ENTRY = new HashMap<>();
    /** 玩家 → 上次播报"换档"的时刻（毫秒），避免阈值附近抖动刷屏。 */
    private static final Map<UUID, Long> LAST_TIER_ANNOUNCE = new HashMap<>();
    /** 已经拿到最高档装备的玩家（掉回 800 内会清掉）。 */
    private static final Set<UUID> GEAR_GRANTED = new HashSet<>();

    private static int tickCounter;

    private TrackingSystem() {
    }

    public static void reset() {
        LAST_SEEN.clear();
        ENTRY_POS.clear();
        trackedId = null;
        trackedDim = null;
        FALL_IMMUNE.clear();
        TIER.clear();
        HUNTER_SEEN.clear();
        HUNTER_ENTRY.clear();
        LAST_TIER_ANNOUNCE.clear();
        GEAR_GRANTED.clear();
        tickCounter = 0;
    }

    /** 摔落免疫是否生效（由 RewardSystem 在伤害事件里调用）。 */
    public static boolean consumeFallImmunity(ServerPlayer player) {
        return player != null && FALL_IMMUNE.contains(player.getUUID());
    }

    /** 整局 tick（由 RelayGame 调用）。 */
    public static void tick() {
        RelayGame game = RelayGame.get();
        if (!game.isInfection()) {
            return;
        }
        RelayRuntime clear = game.clearTeam();
        RelayRuntime infection = game.infectionTeam();
        if (clear == null || infection == null || !clear.isRunning()) {
            return;
        }
        ServerPlayer target = clear.currentRunner();
        updateTracking(target);
        expireFallImmunity(infection);
        // 记录"持针感染者"在自己各维度的位置（跨维度总距离的参照），每 tick 一次
        for (ServerPlayer hunter : infection.onlineMembers()) {
            if (!hunter.isSpectator()) {
                recordHunterPosition(hunter);
            }
        }
        tickCounter++;
        if (tickCounter % 10 != 0 || target == null) {
            return;
        }
        for (ServerPlayer hunter : infection.onlineMembers()) {
            // 只有"正在操作的那位感染者"需要指南针与档位加成（其他成员此刻是旁观者）
            if (hunter.isSpectator()) {
                continue;
            }
            updateCompass(hunter, target);
            applyTiers(hunter, target);
        }
    }

    // ================================================================= 距离记录

    /**
     * 记录目标的位置：
     * <ul>
     *   <li>每个维度都留一份"最后位置"（跨维度时当指南针锚点与第一段距离的基准）；</li>
     *   <li>每次<b>进入某维度</b>时记下"入口位置"，用于算第二段距离（入口 → 当前位置）。</li>
     * </ul>
     */
    private static void updateTracking(ServerPlayer target) {
        if (target == null) {
            return;
        }
        UUID id = target.getUUID();
        if (!id.equals(trackedId)) {
            trackedId = id;
            LAST_SEEN.clear();
            ENTRY_POS.clear();
            trackedDim = null;
        }
        ResourceKey<Level> dim = target.level().dimension();
        Vec3 pos = target.position();
        if (trackedDim == null || !dim.equals(trackedDim)) {
            ENTRY_POS.put(dim, pos);   // 刚进入（或首次出现在）这个维度
        }
        trackedDim = dim;
        LAST_SEEN.put(dim, pos);
    }

    /** 追踪目标是不是这名玩家。 */
    public static boolean isTracking(ServerPlayer player) {
        return player != null && player.getUUID().equals(trackedId);
    }

    /**
     * <b>总距离</b>：从锚点（某个坐标 + 它所在的维度）到追踪目标的估计距离。
     *
     * <ul>
     *   <li>同维度 → 锚点到目标当前位置的水平距离；</li>
     *   <li>不同维度 → 锚点到「目标在本维度的最后位置」的距离
     *       <b>+</b> 目标「进入当前维度后走过的净位移」；</li>
     *   <li>目标从没去过锚点所在维度 → -1（无法估计）。</li>
     * </ul>
     */
    public static double totalDistanceTo(Vec3 anchorPos, ResourceKey<Level> anchorDim) {
        if (anchorPos == null || anchorDim == null || trackedDim == null) {
            return -1;
        }
        if (anchorDim.equals(trackedDim)) {
            Vec3 now = LAST_SEEN.get(trackedDim);
            return now == null ? -1 : RelaySupport.horizontalDistance(anchorPos, now);
        }
        Vec3 last = LAST_SEEN.get(anchorDim);
        if (last == null) {
            // 没有"目标在本维度"的记录：退化成"目标自身在本维度的净位移"（有限值，不再无限远）
            return travelSinceEntering();
        }
        return RelaySupport.horizontalDistance(anchorPos, last) + travelSinceEntering();
    }

    // ================================================================= 持针感染者位置（跨维度参照）

    /** 记录持针感染者在自己各维度的"最后位置"与"进入位置"。 */
    private static void recordHunterPosition(ServerPlayer hunter) {
        Map<ResourceKey<Level>, Vec3> seen = HUNTER_SEEN.computeIfAbsent(
                hunter.getUUID(), k -> new HashMap<>());
        Map<ResourceKey<Level>, Vec3> entry = HUNTER_ENTRY.computeIfAbsent(
                hunter.getUUID(), k -> new HashMap<>());
        ResourceKey<Level> dim = hunter.level().dimension();
        seen.put(dim, hunter.position());
        entry.putIfAbsent(dim, hunter.position());
    }

    private static Vec3 hunterSeenIn(UUID hunterId, ResourceKey<Level> dim) {
        Map<ResourceKey<Level>, Vec3> map = hunterId == null ? null : HUNTER_SEEN.get(hunterId);
        return map == null || dim == null ? null : map.get(dim);
    }

    private static Vec3 hunterEntryIn(UUID hunterId, ResourceKey<Level> dim) {
        Map<ResourceKey<Level>, Vec3> map = hunterId == null ? null : HUNTER_ENTRY.get(hunterId);
        return map == null || dim == null ? null : map.get(dim);
    }

    /** 感染者"进入当前维度后走了多远"（入口 → 现在）。 */
    private static double hunterTravel(ServerPlayer hunter) {
        Vec3 entry = hunterEntryIn(hunter.getUUID(), hunter.level().dimension());
        return entry == null ? 0.0 : RelaySupport.horizontalDistance(entry, hunter.position());
    }

    /**
     * 总距离（**所有减法都在同一维度内完成**，绝不跨维度相减）：
     * <ol>
     *   <li><b>同维度</b>：两点直线距离；</li>
     *   <li><b>通关者来过感染者的维度</b>：该维度内两点距离 + 通关者在自身维度的净位移；</li>
     *   <li><b>通关者从没来过</b>（典型：感染者先进了下界）：以"通关者当前维度"为参照，
     *       感染者在该维度的最后位置 ↔ 通关者当前位置，再加感染者在当前维度的位移；</li>
     *   <li><b>连参照都没有</b>：感染者在本维度的位移（有限值，不再"视为无限远"）。</li>
     * </ol>
     */
    public static double totalDistanceTo(ServerPlayer hunter) {
        if (hunter == null || trackedDim == null) {
            return -1;
        }
        ResourceKey<Level> hunterDim = hunter.level().dimension();
        Vec3 hunterNow = hunter.position();
        if (hunterDim.equals(trackedDim)) {
            Vec3 runnerNow = LAST_SEEN.get(trackedDim);
            double d = runnerNow == null ? -1 : RelaySupport.horizontalDistance(hunterNow, runnerNow);
            logDistance(hunter, trackedDim, d, 0, d);
            return d;
        }
        Vec3 runnerInHunterDim = LAST_SEEN.get(hunterDim);
        if (runnerInHunterDim != null) {
            double bridge = RelaySupport.horizontalDistance(hunterNow, runnerInHunterDim);
            double travel = travelSinceEntering();
            logDistance(hunter, hunterDim, bridge, travel, bridge + travel);
            return bridge + travel;
        }
        Vec3 hunterInRunnerDim = hunterSeenIn(hunter.getUUID(), trackedDim);
        Vec3 runnerNow = LAST_SEEN.get(trackedDim);
        double mine = hunterTravel(hunter);
        if (hunterInRunnerDim != null && runnerNow != null) {
            double bridge = RelaySupport.horizontalDistance(hunterInRunnerDim, runnerNow);
            logDistance(hunter, trackedDim, bridge, mine, bridge + mine);
            return bridge + mine;
        }
        logDistance(hunter, hunterDim, -1, mine, mine);
        return mine;
    }

    /** 每 5 秒打一条 DEBUG（排查距离/档位时用）。 */
    private static void logDistance(ServerPlayer hunter, ResourceKey<Level> refDim,
                                    double bridge, double travel, double total) {
        if (tickCounter % 100 != 0) {
            return;
        }
        RelayMod.LOGGER.debug("[追踪] {} refDim={} 参照距离={} + 位移={} = 总 {} 格",
                hunter.getName().getString(), refDim == null ? "?" : refDim.identifier(),
                bridge < 0 ? "无" : Math.round(bridge), Math.round(travel), Math.round(total));
    }

    /** 目标"进入当前维度后走过的净位移"（入口位置 → 当前位置）。 */
    private static double travelSinceEntering() {
        if (trackedDim == null) {
            return 0;
        }
        Vec3 entry = ENTRY_POS.get(trackedDim);
        Vec3 now = LAST_SEEN.get(trackedDim);
        if (entry == null || now == null) {
            return 0;
        }
        return RelaySupport.horizontalDistance(entry, now);
    }

    /**
     * 观察者看目标的距离信息。
     *
     * @param sameDimension 目标是否与观察者同维度
     * @param blocks        到「目标在本维度的最后位置」的距离（同维度 = 到本人）
     * @param totalBlocks   总距离（档位判定用；同维度时等于 {@code blocks}）
     */
    public record Distance(boolean sameDimension, double blocks, double totalBlocks) {
        public int rounded() {
            return blocks < 0 ? -1 : (int) Math.round(blocks);
        }

        public int roundedTotal() {
            return totalBlocks < 0 ? -1 : (int) Math.round(totalBlocks);
        }
    }

    public static Distance distanceFor(ServerPlayer observer) {
        if (observer == null || trackedDim == null) {
            return new Distance(false, -1, -1);
        }
        double total = totalDistanceTo(observer);   // 新算法：同维度相加，绝不跨维度相减
        ResourceKey<Level> dim = observer.level().dimension();
        if (dim.equals(trackedDim)) {
            return new Distance(true, total, total);
        }
        Vec3 anchor = LAST_SEEN.get(dim);
        double blocks = anchor == null ? -1 : RelaySupport.horizontalDistance(observer.position(), anchor);
        return new Distance(false, blocks, total);
    }

    /** 档位按<b>总距离</b>判定。 */
    private static int tierOf(Distance distance) {
        double d = distance.totalBlocks();
        if (d < 0) {
            return 0;
        }
        int tier = 0;
        for (int i = 0; i < THRESHOLDS.length; i++) {
            if (d >= THRESHOLDS[i]) {
                tier = i + 1;
            }
        }
        return tier;
    }

    private static String tierLabel(int tier) {
        boolean gear = RelayConfig.get().elytraRewardEnabled;
        return switch (tier) {
            case 1 -> "迅捷 I";
            case 2 -> "迅捷 II + 海豚的恩惠 I";
            case 3 -> "迅捷 III + 跳跃提升 II + 海豚的恩惠 I";
            case 4 -> gear
                    ? "迅捷 III + 跳跃提升 II + 海豚的恩惠 I（鞘翅 + 无限烟花）"
                    : "迅捷 III + 跳跃提升 II + 海豚的恩惠 I";
            default -> "无加成";
        };
    }

    // ================================================================= 档位效果

    private static void applyTiers(ServerPlayer hunter, ServerPlayer target) {
        if (!RelayConfig.get().trackingTiersEnabled) {
            removeGearIfHolding(hunter);   // 关掉档位时：把发出去的装备收回来，不留残留
            return;
        }
        Distance distance = distanceFor(hunter);
        int tier = tierOf(distance);
        Integer previous = TIER.put(hunter.getUUID(), tier);

        // 效果累加：迅捷 I→II→III，≥400 起加海豚的恩惠，≥600 起加跳跃提升
        if (tier >= 1) {
            effect(hunter, MobEffects.SPEED, Math.min(2, tier - 1));
        }
        if (tier >= 2) {
            effect(hunter, MobEffects.DOLPHINS_GRACE, 0);
        }
        if (tier >= 3) {
            effect(hunter, MobEffects.JUMP_BOOST, 1);
        }

        if (tier >= 4) {
            if (RelayConfig.get().elytraRewardEnabled) {
                // 最高档：自动给（可在 /relay settings 里关掉"800 格外鞘翅与烟花"）
                ensureElytra(hunter);
                ensureFireworksIfHolding(hunter);
            } else {
                removeGearIfHolding(hunter);
            }
        } else {
            removeGearIfHolding(hunter);   // 掉回 800 格以内：鞘翅与烟花消失
        }

        // actionbar：只在"手持指南针"时显示（距离 + 总距离 + 档位）
        if (isHoldingCompass(hunter)) {
            String text;
            if (!distance.sameDimension()) {
                text = distance.rounded() < 0
                        ? "🧭 目标不在此维度（针指向你进来的传送门）｜ 总距离 " + distance.roundedTotal()
                        + " 格 ｜ " + tierLabel(tier)
                        : "🧭 目标不在此维度 ｜ 最后位置 " + distance.rounded() + " 格 ｜ 总距离 "
                        + distance.roundedTotal() + " 格 ｜ " + tierLabel(tier);
            } else {
                text = "🧭 目标 " + target.getName().getString() + " ｜ " + distance.rounded() + " 格 ｜ "
                        + tierLabel(tier);
            }
            hunter.sendSystemMessage(Component.literal(text).withStyle(ChatFormatting.AQUA), true);
        }

        // 换档播报：加 15 秒静默期，避免距离在阈值附近来回抖动时刷屏
        if (previous == null || previous != tier) {
            announceTierChange(hunter, tier);
        }
    }

    /** 档位变化播报（每名玩家 15 秒内最多一条）。 */
    private static void announceTierChange(ServerPlayer hunter, int tier) {
        long now = System.currentTimeMillis();
        Long last = LAST_TIER_ANNOUNCE.get(hunter.getUUID());
        if (last != null && now - last < 15_000L) {
            return;
        }
        LAST_TIER_ANNOUNCE.put(hunter.getUUID(), now);
        RelayRuntime infection = RelayGame.get().infectionTeam();
        if (infection != null) {
            infection.broadcastTeam(Component.literal("🧭 " + hunter.getName().getString()
                            + " 的距离档位：" + tierLabel(tier))
                    .withStyle(tier == 0 ? ChatFormatting.GRAY : ChatFormatting.AQUA));
        }
    }

    /** 手里（主手/副手）拿着我们发的追踪指南针？ */
    private static boolean isHoldingCompass(ServerPlayer hunter) {
        return isOurCompass(hunter.getMainHandItem()) || isOurCompass(hunter.getOffhandItem());
    }

    private static boolean isOurCompass(ItemStack stack) {
        return !stack.isEmpty() && stack.getItem() == Items.COMPASS && hasName(stack, COMPASS_NAME);
    }

    private static void effect(ServerPlayer player, net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> effect,
                               int amplifier) {
        try {
            // 3 秒刷新一次，脱离档位后自然失效
            player.addEffect(new MobEffectInstance(effect, 60, amplifier, false, true, true));
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 追踪档位效果失败", t);
        }
    }

    // ================================================================= 最高档装备（自动发放 / 收回）

    /**
     * 最高档：给一件"耐久无限"的鞘翅（胸甲空着就直接穿）。
     * <b>自动发放</b>，是否启用由 {@code /relay settings} 里的「800 格外鞘翅与烟花」开关决定。
     */
    private static void ensureElytra(ServerPlayer hunter) {
        if (hasElytra(hunter)) {
            return;
        }
        try {
            ItemStack elytra = createUnbreakableElytra();
            ItemStack chest = hunter.getItemBySlot(EquipmentSlot.CHEST);
            if (chest.isEmpty()) {
                hunter.setItemSlot(EquipmentSlot.CHEST, elytra);
            } else if (!hunter.getInventory().add(elytra)) {
                hunter.drop(elytra, false, net.minecraft.util.Prediction.SERVER_ONLY);
            }
            hunter.containerMenu.broadcastChanges();
            GEAR_GRANTED.add(hunter.getUUID());
            FALL_IMMUNE.add(hunter.getUUID());
            hunter.sendSystemMessage(Component.literal(
                            "🪽 距离超过 800 格：获得无法破坏的鞘翅（回到 800 格以内会消失；空中消失则免疫摔落）")
                    .withStyle(ChatFormatting.AQUA));
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 发放追踪鞘翅失败", t);
        }
    }

    private static ItemStack newElytra() {
        ItemStack elytra = new ItemStack(Items.ELYTRA);
        elytra.set(DataComponents.UNBREAKABLE, net.minecraft.util.Unit.INSTANCE);
        elytra.set(DataComponents.CUSTOM_NAME, Component.literal(ELYTRA_NAME).withStyle(ChatFormatting.AQUA));
        return elytra;
    }

    /**
     * 对外暴露的"无限耐久鞘翅"（v1.47.0）。
     *
     * <p>与 800 格追踪奖励**完全同一件物品**（同名字、同 {@code UNBREAKABLE}），Bingo 的"轮换 N 轮后补给"复用它。
     *
     * <p>v1.47.1：自带 {@code custom_data:{replace:false}} 标记 —— 不完全死亡掉落时**不会掉**
     * （用组件而非标签，所以不会误保护同名的普通鞘翅）。
     */
    public static ItemStack createUnbreakableElytra() {
        return RelayGame.markKeepOnPartialDeath(newElytra());
    }

    /** 对外暴露的"无限烟花火箭"（v1.47.0，与 800 格追踪奖励同一件物品；v1.47.1 起打上不掉落标记）。 */
    public static ItemStack createInfiniteFireworks() {
        return RelayGame.markKeepOnPartialDeath(newItemFireworks());
    }

    /** 这件物品是不是"我们发的鞘翅"（供后续判定/清理复用）。 */
    public static boolean isOurElytraItem(ItemStack stack) {
        return isOurElytra(stack);
    }

    private static void giveFireworks(ServerPlayer hunter) {
        ItemStack rockets = createInfiniteFireworks();
        if (!hunter.getInventory().add(rockets)) {
            hunter.drop(rockets, false, net.minecraft.util.Prediction.SERVER_ONLY);
        }
        hunter.containerMenu.broadcastChanges();
    }

    private static ItemStack newItemFireworks() {
        ItemStack rockets = new ItemStack(Items.FIREWORK_ROCKET, 64);
        rockets.set(DataComponents.FIREWORKS, new Fireworks(3, List.of()));
        rockets.set(DataComponents.CUSTOM_NAME, Component.literal(FIREWORK_NAME).withStyle(ChatFormatting.AQUA));
        return rockets;
    }

    /**
     * 手里拿着我们发的鞘翅/烟花时，烟花用完自动补一叠（"无限烟花"）。
     * <b>按物品判断</b>而不是按"谁领的"，这样接力换人后（装备随角色交给下一位）依然生效。
     */
    private static void ensureFireworksIfHolding(ServerPlayer hunter) {
        if (hasFireworks(hunter) || !hasElytra(hunter)) {
            return;
        }
        try {
            giveFireworks(hunter);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 补充烟花失败", t);
        }
    }

    /**
     * 掉回 800 格以内：把身上属于"追踪者"的鞘翅与烟花收走；并给摔落免疫
     * （无论当时在不在空中都给，落地/入水后由 {@link #expireFallImmunity} 清掉，安全且不会误伤）。
     *
     * <p>同样<b>按物品判断</b>：接力棒换人后装备还在下一位身上，也能被正常收回。
     */
    private static void removeGearIfHolding(ServerPlayer hunter) {
        if (hunter == null || !hasGear(hunter)) {
            return;
        }
        GEAR_GRANTED.remove(hunter.getUUID());
        boolean airborne = !hunter.onGround() && !hunter.isInWater() && !hunter.isInLava();
        try {
            int removed = 0;
            // 胸甲槽
            if (isOurElytra(hunter.getItemBySlot(EquipmentSlot.CHEST))) {
                hunter.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
                removed++;
            }
            var inventory = hunter.getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                ItemStack stack = inventory.getItem(i);
                if (isOurElytra(stack) || isOurFireworks(stack)) {
                    inventory.setItem(i, ItemStack.EMPTY);
                    removed++;
                }
            }
            hunter.containerMenu.broadcastChanges();
            // 摔落免疫：无条件给（下一 tick 若在地面/水里就会被清掉）
            FALL_IMMUNE.add(hunter.getUUID());
            hunter.sendSystemMessage(Component.literal("🪽 已回到 800 格以内：追踪者的鞘翅与烟花消失"
                            + (airborne ? "（你在空中，免疫摔落伤害直到触水或触地）" : ""))
                    .withStyle(ChatFormatting.GRAY));
            RelayMod.LOGGER.info("[RelaySurvival] 收回追踪装备：{} 件（{}，空中={}）",
                    removed, hunter.getName().getString(), airborne);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 收回追踪装备失败", t);
        }
    }

    /** 身上有没有我们发的最高档装备。 */
    public static boolean hasGear(ServerPlayer hunter) {
        return hunter != null && (hasElytra(hunter) || hasFireworks(hunter));
    }

    private static boolean isOurElytra(ItemStack stack) {
        return !stack.isEmpty() && stack.getItem() == Items.ELYTRA && hasName(stack, ELYTRA_NAME);
    }

    private static boolean isOurFireworks(ItemStack stack) {
        return !stack.isEmpty() && stack.getItem() == Items.FIREWORK_ROCKET && hasName(stack, FIREWORK_NAME);
    }

    private static boolean hasName(ItemStack stack, String name) {
        Component custom = stack.get(DataComponents.CUSTOM_NAME);
        return custom != null && name.equals(custom.getString());
    }

    private static boolean hasElytra(ServerPlayer hunter) {
        if (isOurElytra(hunter.getItemBySlot(EquipmentSlot.CHEST))) {
            return true;
        }
        var inventory = hunter.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (isOurElytra(inventory.getItem(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasFireworks(ServerPlayer hunter) {
        var inventory = hunter.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (isOurFireworks(inventory.getItem(i))) {
                return true;
            }
        }
        return false;
    }

    /** 接触水或地面 → 摔落免疫失效。 */
    private static void expireFallImmunity(RelayRuntime infection) {
        if (FALL_IMMUNE.isEmpty()) {
            return;
        }
        for (ServerPlayer player : infection.onlineMembers()) {
            if (!FALL_IMMUNE.contains(player.getUUID())) {
                continue;
            }
            if (player.onGround() || player.isInWater()) {
                FALL_IMMUNE.remove(player.getUUID());
            }
        }
    }

    // ================================================================= 指南针

    /**
     * 更新指南针指向：
     * <ul>
     *   <li>目标与感染者同维度 → 指向目标当前所在处；</li>
     *   <li>目标在别的维度 → 指向<b>目标在本维度的最后所在处</b>（通常是他穿过的传送门）。</li>
     * </ul>
     * 原版罗盘只在"目标位置与持有者同维度"时才指（见 {@code CompassAngleState}），
     * 所以跨维度时把锚点换成本维度里的最后位置，针才能正常指过去。
     */
    private static void updateCompass(ServerPlayer hunter, ServerPlayer target) {
        if (!RelayConfig.get().trackingCompassEnabled) {
            return;
        }
        try {
            ItemStack compass = findCompass(hunter);
            if (compass == null) {
                compass = createCompass();
                if (!hunter.getInventory().add(compass)) {
                    hunter.drop(compass, false, net.minecraft.util.Prediction.SERVER_ONLY);
                }
            }
            boolean sameDimension = target.level().dimension().equals(hunter.level().dimension());
            if (sameDimension) {
                // tracked=false 很关键：tracked=true 时原版 CompassItem#inventoryTick 会检查
                // "那个位置是不是磁石方块"，不是就把目标清空（针就乱转了）。
                compass.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(
                        Optional.of(GlobalPos.of(target.level().dimension(), target.blockPosition())), false));
            } else {
                ResourceKey<Level> dim = hunter.level().dimension();
                Vec3 anchor = LAST_SEEN.get(dim);
                if (anchor == null) {
                    // 目标从没来过这个维度 → 指向"感染者自己进来的传送门"，针才有意义且不会乱转
                    anchor = hunterEntryIn(hunter.getUUID(), dim);
                }
                if (anchor == null) {
                    anchor = hunter.position();     // 连入口都没有：指向自己（角度稳定，不乱转）
                }
                compass.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(
                        Optional.of(GlobalPos.of(dim, BlockPos.containing(
                                anchor.x, anchor.y, anchor.z))), false));
            }
            hunter.containerMenu.broadcastChanges();
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 更新追踪指南针失败", t);
        }
    }

    private static ItemStack createCompass() {
        ItemStack compass = new ItemStack(Items.COMPASS);
        compass.set(DataComponents.CUSTOM_NAME, Component.literal(COMPASS_NAME)
                .withStyle(ChatFormatting.AQUA));
        return compass;
    }

    /** 找到身上那支我们发的指南针（按自定义名识别，不动玩家自己的罗盘）。 */
    private static ItemStack findCompass(ServerPlayer hunter) {
        var inventory = hunter.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.getItem() != Items.COMPASS) {
                continue;
            }
            Component name = stack.get(DataComponents.CUSTOM_NAME);
            if (name != null && COMPASS_NAME.equals(name.getString())) {
                return stack;
            }
        }
        return null;
    }

    /** 给感染队全员补一支指南针（开局 / 丢了的时候）。 */
    public static void giveCompasses(RelayRuntime infection) {
        if (!RelayConfig.get().trackingCompassEnabled || infection == null) {
            return;
        }
        for (ServerPlayer hunter : infection.onlineMembers()) {
            if (findCompass(hunter) == null) {
                ItemStack compass = createCompass();
                if (!hunter.getInventory().add(compass)) {
                    hunter.drop(compass, false, net.minecraft.util.Prediction.SERVER_ONLY);
                }
                hunter.containerMenu.broadcastChanges();
            }
        }
    }

    /** 距离文字（供聊天栏/调试用）。 */
    public static String describe(ServerPlayer observer) {
        Distance distance = distanceFor(observer);
        if (!distance.sameDimension()) {
            return distance.rounded() < 0
                    ? "目标不在此维度（本维度没有他的最后位置，总距离 " + distance.roundedTotal() + " 格）"
                    : "目标不在此维度（最后位置 " + distance.rounded() + " 格，总距离 "
                    + distance.roundedTotal() + " 格）";
        }
        return distance.rounded() + " 格";
    }

    /** 调试：把当前追踪状态写成一行。 */
    public static String debugState() {
        StringBuilder sb = new StringBuilder();
        sb.append("tracked=").append(trackedId == null ? "-" : trackedId);
        sb.append(" dim=").append(trackedDim == null ? "-" : trackedDim.identifier());
        sb.append(" lastSeen=");
        List<String> parts = new ArrayList<>();
        LAST_SEEN.forEach((key, value) -> parts.add(key.identifier().getPath() + ":"
                + (int) value.x + "," + (int) value.y + "," + (int) value.z));
        sb.append(parts.isEmpty() ? "-" : String.join(" ", parts));
        sb.append(" 入口后位移=").append(Math.round(travelSinceEntering()));
        return sb.toString();
    }

    /**
     * 开局自检（写进日志）：指南针 / 鞘翅 / 烟花三种物品能不能真的造出来并序列化成功。
     * 这些是运行时才会暴露的组件 API 问题，靠编译期检查发现不了。
     */
    public static void logSelfCheck() {
        try {
            ItemStack compass = createCompass();
            compass.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(
                    Optional.of(GlobalPos.of(Level.OVERWORLD, new BlockPos(0, 64, 0))), true));
            boolean compassOk = ItemStack.CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, compass)
                    .result().isPresent();

            boolean elytraOk = ItemStack.CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, newElytra())
                    .result().isPresent();

            ItemStack rockets = new ItemStack(Items.FIREWORK_ROCKET, 64);
            rockets.set(DataComponents.FIREWORKS, new Fireworks(3, List.of()));
            boolean rocketOk = ItemStack.CODEC.encodeStart(com.mojang.serialization.JsonOps.INSTANCE, rockets)
                    .result().isPresent();

            RelayMod.LOGGER.info("[RelaySurvival] 追踪自检：指南针={} 鞘翅={} 烟花={} ｜ 档位阈值={}/{}/{}/{} 格"
                            + "（≥400 起加海豚的恩惠，≥600 起加跳跃提升，≥800 聊天栏领取鞘翅+无限烟花）",
                    compassOk, elytraOk, rocketOk,
                    THRESHOLDS[0], THRESHOLDS[1], THRESHOLDS[2], THRESHOLDS[3]);
        } catch (Throwable t) {
            RelayMod.LOGGER.error("[RelaySurvival] 追踪自检失败", t);
        }
    }
}
