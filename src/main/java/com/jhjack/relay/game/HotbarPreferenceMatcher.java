package com.jhjack.relay.game;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 「快捷栏偏好」槽位重排与智能匹配器（纯逻辑，可独立单测）。
 *
 * <p>核心原则：
 * <ul>
 *   <li><b>100% 物品守恒</b>：交接时刻实有物品与顺序 B 的匹配是 1 对 1 置换——不复制、不吞没、不拆堆、不改耐久/组件；</li>
 *   <li><b>槽位优先级</b>：{@code 快捷栏 (0..8) > 副手 (40) > 装备栏 (39,38,37,36) > 主背包 (9..35)}；</li>
 *   <li><b>匹配强弱层级（从高到低）</b>：
 *     <ol>
 *       <li>完整数据 + 数量完全一致；</li>
 *       <li>完整非耐久组件 + 数量一致（工具/护甲磨损后仍精准匹配）；</li>
 *       <li>完整非耐久组件 + 任意数量（方块/食物/箭消耗或补充后按最接近数量匹配）；</li>
 *       <li>同物品类型（忽略附魔/改名变化）或同显示名；</li>
 *       <li>同功能类别替代（如铁镐升级为钻镐、面包换成烤牛肉、水桶变空桶），<b>绝不用腐肉/泥土按“数量=1”强占工具槽</b>；</li>
 *     </ol>
 *   </li>
 *   <li><b>装备栏防呆</b>：36–39 装备栏只接受可穿戴在对应部位的物品；</li>
 *   <li><b>新增/未匹配物品</b>：优先放入主背包 {@code 9..35} 空位，避免挤占下一棒故意留空的快捷栏槽位（但若某装备栏原本为空且新穿上了护甲，则保留穿戴）。</li>
 * </ul>
 */
public final class HotbarPreferenceMatcher {

    /** 玩家常规可编排槽位总数：0..35 背包 + 36..39 装备栏 + 40 副手。 */
    public static final int SLOT_COUNT = 41;
    public static final int OFFHAND_SLOT = Inventory.SLOT_OFFHAND; // 40

    /** 匹配槽位优先级：快捷栏 (0..8) > 副手 (40) > 装备栏 (头39/胸38/腿37/脚36) > 主背包 (9..35)。 */
    public static final int[] PRIORITY_SLOTS = buildPrioritySlots();
    /** 未匹配新增物品的落位顺序：主背包 (9..35) > 快捷栏 (0..8) > 副手 (40) > 装备栏 (39..36)。 */
    public static final int[] LEFTOVER_SLOTS = buildLeftoverSlots();

    private HotbarPreferenceMatcher() {
    }

    private static int[] buildPrioritySlots() {
        int[] out = new int[SLOT_COUNT];
        int pos = 0;
        for (int i = 0; i <= 8; i++) {
            out[pos++] = i;
        }
        out[pos++] = OFFHAND_SLOT;
        for (int i = 39; i >= 36; i--) {
            out[pos++] = i;
        }
        for (int i = 9; i <= 35; i++) {
            out[pos++] = i;
        }
        return out;
    }

    private static int[] buildLeftoverSlots() {
        int[] out = new int[SLOT_COUNT];
        int pos = 0;
        for (int i = 9; i <= 35; i++) {
            out[pos++] = i;
        }
        for (int i = 0; i <= 8; i++) {
            out[pos++] = i;
        }
        out[pos++] = OFFHAND_SLOT;
        for (int i = 39; i >= 36; i--) {
            out[pos++] = i;
        }
        return out;
    }

    /** 将物品栏索引 36..39 转为对应护甲 {@link EquipmentSlot}（非护甲槽返回 null）。 */
    public static EquipmentSlot armorSlotForInventoryIndex(int index) {
        return switch (index) {
            case 36 -> EquipmentSlot.FEET;
            case 37 -> EquipmentSlot.LEGS;
            case 38 -> EquipmentSlot.CHEST;
            case 39 -> EquipmentSlot.HEAD;
            default -> null;
        };
    }

    /**
     * 对物品底层访问的抽象（既可对接真实 {@link ItemStack}，也可在 JUnit 中用轻量模型全量单测）。
     */
    public interface ItemAccess<T> {
        boolean isEmpty(T item);

        int count(T item);

        int damage(T item);

        String itemId(T item);

        String displayName(T item);

        String category(T item);

        boolean exactFullMatch(T a, T b);

        boolean nonDamageComponentsMatch(T a, T b);

        boolean canPlaceInSlot(int targetSlot, T item);
    }

    private record PoolEntry<T>(int sourceSlot, T item) {
    }

    /**
     * 把 {@code preferred}（顺序 B）匹配并应用到 {@code actual}（交接时刻实际物品）上。
     *
     * @param preferred  下一位接力者预调整的目标布局（顺序 B，0..40）
     * @param baseline   进入编辑态前的参照布局（顺序 A，可为 null）
     * @param actual     当前接力者在交接/同步时刻的真实物品列表
     * @param access     物品属性与兼容判定适配器
     * @param emptyValue 空槽占位符（如 {@link ItemStack#EMPTY}）
     * @return 与 {@code actual} 等长的重排后物品列表（物品集合与原始 {@code actual} 完全守恒）
     */
    public static <T> List<T> applyPreference(
            List<T> preferred,
            List<T> baseline,
            List<T> actual,
            ItemAccess<T> access,
            T emptyValue) {
        if (actual == null || actual.isEmpty()) {
            return List.of();
        }
        int manageSize = Math.min(SLOT_COUNT, actual.size());
        List<T> result = new ArrayList<>(actual.size());
        for (int i = 0; i < manageSize; i++) {
            result.add(emptyValue);
        }
        // 41+（如动物护甲/鞍等扩展槽位）原样透传
        for (int i = manageSize; i < actual.size(); i++) {
            result.add(actual.get(i));
        }

        List<PoolEntry<T>> pool = new ArrayList<>();
        for (int i = 0; i < manageSize; i++) {
            T stack = actual.get(i);
            if (stack != null && !access.isEmpty(stack)) {
                pool.add(new PoolEntry<>(i, stack));
            }
        }
        if (pool.isEmpty()) {
            return result;
        }

        boolean[] assignedTarget = new boolean[manageSize];
        boolean[] usedPool = new boolean[pool.size()];

        // 5 级匹配强度：外层强度由强到弱，内层槽位按 快捷栏 > 副手 > 装备栏 > 主背包 遍历
        for (int tier = 0; tier <= 4; tier++) {
            for (int targetSlot : PRIORITY_SLOTS) {
                if (targetSlot >= manageSize || assignedTarget[targetSlot]) {
                    continue;
                }
                T want = preferred != null && targetSlot < preferred.size()
                        ? preferred.get(targetSlot)
                        : emptyValue;
                if (want == null || access.isEmpty(want)) {
                    continue;
                }

                int bestIdx = findBestCandidate(tier, targetSlot, want, pool, usedPool, access);
                if (bestIdx >= 0) {
                    result.set(targetSlot, pool.get(bestIdx).item());
                    assignedTarget[targetSlot] = true;
                    usedPool[bestIdx] = true;
                }
            }
        }

        // 未匹配的新增/剩余物品置入策略：
        // 1) 若某护甲槽在偏好与编辑基线中本来都空，而接力者后来新穿上了护甲，则保持穿戴
        for (int i = 0; i < pool.size(); i++) {
            if (usedPool[i]) {
                continue;
            }
            PoolEntry<T> entry = pool.get(i);
            int src = entry.sourceSlot();
            if (src >= 36 && src <= 39 && src < manageSize && !assignedTarget[src]) {
                boolean prefEmpty = preferred == null || src >= preferred.size()
                        || preferred.get(src) == null || access.isEmpty(preferred.get(src));
                boolean baseEmpty = baseline == null || src >= baseline.size()
                        || baseline.get(src) == null || access.isEmpty(baseline.get(src));
                if (prefEmpty && baseEmpty && access.canPlaceInSlot(src, entry.item())) {
                    result.set(src, entry.item());
                    assignedTarget[src] = true;
                    usedPool[i] = true;
                }
            }
        }

        // 2) 若原本就在主背包 (9..35) 且该槽仍空，优先就近留原位
        for (int i = 0; i < pool.size(); i++) {
            if (usedPool[i]) {
                continue;
            }
            PoolEntry<T> entry = pool.get(i);
            int src = entry.sourceSlot();
            if (src >= 9 && src <= 35 && src < manageSize && !assignedTarget[src]) {
                result.set(src, entry.item());
                assignedTarget[src] = true;
                usedPool[i] = true;
            }
        }

        // 3) 其余剩余物品按 LEFTOVER_SLOTS（主背包 > 快捷栏 > 副手 > 装备栏）填入空位
        for (int i = 0; i < pool.size(); i++) {
            if (usedPool[i]) {
                continue;
            }
            PoolEntry<T> entry = pool.get(i);
            boolean placed = false;
            for (int slot : LEFTOVER_SLOTS) {
                if (slot < manageSize && !assignedTarget[slot]
                        && access.canPlaceInSlot(slot, entry.item())) {
                    result.set(slot, entry.item());
                    assignedTarget[slot] = true;
                    usedPool[i] = true;
                    placed = true;
                    break;
                }
            }
            // 最后防御兜底：确保任何情况下不丢物品
            if (!placed) {
                for (int slot = 0; slot < manageSize; slot++) {
                    if (!assignedTarget[slot]) {
                        result.set(slot, entry.item());
                        assignedTarget[slot] = true;
                        usedPool[i] = true;
                        break;
                    }
                }
            }
        }
        return result;
    }

    private static <T> int findBestCandidate(
            int tier,
            int targetSlot,
            T want,
            List<PoolEntry<T>> pool,
            boolean[] usedPool,
            ItemAccess<T> access) {
        int bestIdx = -1;
        for (int i = 0; i < pool.size(); i++) {
            if (usedPool[i]) {
                continue;
            }
            T cand = pool.get(i).item();
            if (!access.canPlaceInSlot(targetSlot, cand)) {
                continue;
            }
            if (!matchesTier(tier, want, cand, access)) {
                continue;
            }
            if (bestIdx < 0 || compareCandidate(want, targetSlot, pool.get(i), pool.get(bestIdx), access) < 0) {
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static <T> boolean matchesTier(int tier, T want, T cand, ItemAccess<T> access) {
        return switch (tier) {
            case 0 -> access.exactFullMatch(want, cand);
            case 1 -> access.nonDamageComponentsMatch(want, cand)
                    && access.count(want) == access.count(cand);
            case 2 -> access.nonDamageComponentsMatch(want, cand);
            case 3 -> sameNonBlank(access.itemId(want), access.itemId(cand))
                    || sameNonBlank(access.displayName(want), access.displayName(cand));
            case 4 -> sameNonBlank(access.category(want), access.category(cand));
            default -> false;
        };
    }

    /** 候选优劣比较：同物品ID优先 > 数量完全一致 > 数量差最小 > 耐久差最小 > 原槽位不变 > 槽号更靠前。 */
    private static <T> int compareCandidate(
            T want,
            int targetSlot,
            PoolEntry<T> a,
            PoolEntry<T> b,
            ItemAccess<T> access) {
        boolean sameItemA = sameNonBlank(access.itemId(want), access.itemId(a.item()));
        boolean sameItemB = sameNonBlank(access.itemId(want), access.itemId(b.item()));
        if (sameItemA != sameItemB) {
            return sameItemA ? -1 : 1;
        }
        int wantCount = access.count(want);
        int countDiffA = Math.abs(access.count(a.item()) - wantCount);
        int countDiffB = Math.abs(access.count(b.item()) - wantCount);
        boolean exactCountA = countDiffA == 0;
        boolean exactCountB = countDiffB == 0;
        if (exactCountA != exactCountB) {
            return exactCountA ? -1 : 1;
        }
        if (countDiffA != countDiffB) {
            return Integer.compare(countDiffA, countDiffB);
        }
        int dmgDiffA = Math.abs(access.damage(a.item()) - access.damage(want));
        int dmgDiffB = Math.abs(access.damage(b.item()) - access.damage(want));
        if (dmgDiffA != dmgDiffB) {
            return Integer.compare(dmgDiffA, dmgDiffB);
        }
        boolean sameSlotA = a.sourceSlot() == targetSlot;
        boolean sameSlotB = b.sourceSlot() == targetSlot;
        if (sameSlotA != sameSlotB) {
            return sameSlotA ? -1 : 1;
        }
        return Integer.compare(a.sourceSlot(), b.sourceSlot());
    }

    private static boolean sameNonBlank(String a, String b) {
        return a != null && !a.isBlank() && a.equals(b);
    }

    /**
     * 推断物品的功能类别（供 Tier 4 同类替代匹配；纯文本特征判断，便于跨版本和无服务端单测）。
     */
    public static String classifyCategory(String itemId, boolean isFood, String equippableSlotName) {
        if (itemId == null || itemId.isBlank()) {
            return "";
        }
        String name = itemId.toLowerCase(Locale.ROOT);
        int colon = name.indexOf(':');
        if (colon >= 0) {
            name = name.substring(colon + 1);
        }
        if ("elytra".equals(name)) {
            return "ELYTRA";
        }
        if (name.endsWith("_sword")) {
            return "SWORD";
        }
        if (name.endsWith("_pickaxe")) {
            return "PICKAXE";
        }
        if (name.endsWith("_axe")) {
            return "AXE";
        }
        if (name.endsWith("_shovel")) {
            return "SHOVEL";
        }
        if (name.endsWith("_hoe")) {
            return "HOE";
        }
        if ("bow".equals(name)) {
            return "BOW";
        }
        if ("crossbow".equals(name)) {
            return "CROSSBOW";
        }
        if ("shield".equals(name)) {
            return "SHIELD";
        }
        if ("trident".equals(name)) {
            return "TRIDENT";
        }
        if ("mace".equals(name)) {
            return "MACE";
        }
        if ("bucket".equals(name) || "water_bucket".equals(name)
                || "lava_bucket".equals(name) || "powder_snow_bucket".equals(name)) {
            return "BUCKET";
        }
        if ("flint_and_steel".equals(name) || "fire_charge".equals(name)) {
            return "FIRE_STARTER";
        }
        if ("ender_pearl".equals(name)) {
            return "ENDER_PEARL";
        }
        if ("totem_of_undying".equals(name)) {
            return "TOTEM";
        }
        if ("potion".equals(name) || "splash_potion".equals(name) || "lingering_potion".equals(name)) {
            return "POTION";
        }
        if ("arrow".equals(name) || "spectral_arrow".equals(name) || "tipped_arrow".equals(name)) {
            return "ARROW";
        }
        if (name.endsWith("_helmet") || "turtle_helmet".equals(name) || "head".equals(equippableSlotName)) {
            return "HELMET";
        }
        if (name.endsWith("_chestplate") || "chest".equals(equippableSlotName)) {
            return "CHESTPLATE";
        }
        if (name.endsWith("_leggings") || "legs".equals(equippableSlotName)) {
            return "LEGGINGS";
        }
        if (name.endsWith("_boots") || "feet".equals(equippableSlotName)) {
            return "BOOTS";
        }
        if (isFood) {
            return "FOOD";
        }
        return "";
    }

    /** 面向真实 Minecraft {@link ItemStack} 的适配器（在运行时根据装备兼容关系安全落位）。 */
    public static ItemAccess<ItemStack> itemStackAccess(LivingEntity wearer) {
        return new ItemAccess<>() {
            @Override
            public boolean isEmpty(ItemStack item) {
                return item == null || item.isEmpty();
            }

            @Override
            public int count(ItemStack item) {
                return item == null ? 0 : item.getCount();
            }

            @Override
            public int damage(ItemStack item) {
                return item == null ? 0 : item.getDamageValue();
            }

            @Override
            public String itemId(ItemStack item) {
                if (item == null || item.isEmpty()) {
                    return "";
                }
                return item.typeHolder().getRegisteredName();
            }

            @Override
            public String displayName(ItemStack item) {
                if (item == null || item.isEmpty()) {
                    return "";
                }
                return item.getHoverName().getString();
            }

            @Override
            public String category(ItemStack item) {
                if (item == null || item.isEmpty()) {
                    return "";
                }
                var equippable = item.get(DataComponents.EQUIPPABLE);
                String eqName = equippable != null ? equippable.slot().getName() : "";
                boolean isFood = item.get(DataComponents.FOOD) != null;
                return classifyCategory(itemId(item), isFood, eqName);
            }

            @Override
            public boolean exactFullMatch(ItemStack a, ItemStack b) {
                if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
                    return false;
                }
                return ItemStack.matches(a, b);
            }

            @Override
            public boolean nonDamageComponentsMatch(ItemStack a, ItemStack b) {
                if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
                    return false;
                }
                if (a.getCount() == b.getCount()) {
                    return ItemStack.matchesIgnoringComponents(a, b, t -> t == DataComponents.DAMAGE);
                }
                return ItemStack.matchesIgnoringComponents(
                        a.copyWithCount(1), b.copyWithCount(1), t -> t == DataComponents.DAMAGE);
            }

            @Override
            public boolean canPlaceInSlot(int targetSlot, ItemStack item) {
                EquipmentSlot eq = armorSlotForInventoryIndex(targetSlot);
                if (eq == null) {
                    return true;
                }
                if (item == null || item.isEmpty()) {
                    return true;
                }
                if (wearer != null) {
                    return wearer.isEquippableInSlot(item, eq);
                }
                var equippable = item.get(DataComponents.EQUIPPABLE);
                return equippable != null && equippable.slot() == eq;
            }
        };
    }

    /** 直接用真实 {@link ItemStack} 执行重排（复制每个保留的栈，确保输入不被意外修改）。 */
    public static List<ItemStack> applyItemStackPreference(
            List<ItemStack> preferred,
            List<ItemStack> baseline,
            List<ItemStack> actual,
            LivingEntity wearer) {
        List<ItemStack> reordered = applyPreference(
                preferred, baseline, actual, itemStackAccess(wearer), ItemStack.EMPTY);
        List<ItemStack> copies = new ArrayList<>(reordered.size());
        for (ItemStack stack : reordered) {
            copies.add(stack == null || stack.isEmpty() ? ItemStack.EMPTY : stack.copy());
        }
        return copies;
    }
}
