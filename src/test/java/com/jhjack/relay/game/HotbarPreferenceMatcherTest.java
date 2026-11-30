package com.jhjack.relay.game;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HotbarPreferenceMatcherTest {

    private record FakeItem(
            String id,
            String componentSig,
            String displayName,
            String category,
            int count,
            int damage,
            int armorSlot) {

        static final FakeItem EMPTY = new FakeItem("", "", "", "", 0, 0, -1);

        boolean isEmpty() {
            return count <= 0 || id.isEmpty();
        }
    }

    private static final HotbarPreferenceMatcher.ItemAccess<FakeItem> ACCESS =
            new HotbarPreferenceMatcher.ItemAccess<>() {
                @Override
                public boolean isEmpty(FakeItem item) {
                    return item == null || item.isEmpty();
                }

                @Override
                public int count(FakeItem item) {
                    return item == null ? 0 : item.count();
                }

                @Override
                public int damage(FakeItem item) {
                    return item == null ? 0 : item.damage();
                }

                @Override
                public String itemId(FakeItem item) {
                    return item == null ? "" : item.id();
                }

                @Override
                public String displayName(FakeItem item) {
                    return item == null ? "" : item.displayName();
                }

                @Override
                public String category(FakeItem item) {
                    return item == null ? "" : item.category();
                }

                @Override
                public boolean exactFullMatch(FakeItem a, FakeItem b) {
                    return !isEmpty(a) && !isEmpty(b)
                            && a.id().equals(b.id())
                            && a.componentSig().equals(b.componentSig())
                            && a.displayName().equals(b.displayName())
                            && a.count() == b.count()
                            && a.damage() == b.damage();
                }

                @Override
                public boolean nonDamageComponentsMatch(FakeItem a, FakeItem b) {
                    return !isEmpty(a) && !isEmpty(b)
                            && a.id().equals(b.id())
                            && a.componentSig().equals(b.componentSig())
                            && a.displayName().equals(b.displayName());
                }

                @Override
                public boolean canPlaceInSlot(int targetSlot, FakeItem item) {
                    if (targetSlot >= 36 && targetSlot <= 39) {
                        return isEmpty(item) || item.armorSlot() == targetSlot;
                    }
                    return true;
                }
            };

    private static List<FakeItem> emptySlots() {
        return new ArrayList<>(Collections.nCopies(HotbarPreferenceMatcher.SLOT_COUNT, FakeItem.EMPTY));
    }

    private static FakeItem item(String id, int count) {
        String cat = HotbarPreferenceMatcher.classifyCategory(id, false, "");
        int armorSlot = switch (cat) {
            case "HELMET" -> 39;
            case "CHESTPLATE" -> 38;
            case "LEGGINGS" -> 37;
            case "BOOTS" -> 36;
            default -> -1;
        };
        return new FakeItem(id, "plain", id, cat, count, 0, armorSlot);
    }

    private static FakeItem food(String id, int count) {
        return new FakeItem(id, "plain", id, HotbarPreferenceMatcher.classifyCategory(id, true, ""), count, 0, -1);
    }

    private static FakeItem tool(String id, String enchSig, int damage) {
        return new FakeItem(id, enchSig, id, HotbarPreferenceMatcher.classifyCategory(id, false, ""), 1, damage, -1);
    }

    @Test
    void exactReorderAcrossHotbarOffhandArmorAndInventory() {
        List<FakeItem> prefB = emptySlots();
        prefB.set(0, item("minecraft:diamond_sword", 1));
        prefB.set(1, tool("minecraft:iron_pickaxe", "eff3", 10));
        prefB.set(40, item("minecraft:shield", 1));
        prefB.set(39, item("minecraft:iron_helmet", 1));
        prefB.set(15, item("minecraft:cobblestone", 32));

        List<FakeItem> actual = emptySlots();
        actual.set(9, item("minecraft:diamond_sword", 1));
        actual.set(5, tool("minecraft:iron_pickaxe", "eff3", 10));
        actual.set(20, item("minecraft:shield", 1));
        actual.set(3, item("minecraft:iron_helmet", 1));
        actual.set(2, item("minecraft:cobblestone", 32));

        List<FakeItem> res = HotbarPreferenceMatcher.applyPreference(prefB, null, actual, ACCESS, FakeItem.EMPTY);
        assertEquals("minecraft:diamond_sword", res.get(0).id());
        assertEquals("minecraft:iron_pickaxe", res.get(1).id());
        assertEquals("minecraft:shield", res.get(40).id());
        assertEquals("minecraft:iron_helmet", res.get(39).id());
        assertEquals("minecraft:cobblestone", res.get(15).id());
    }

    @Test
    void distinguishesDamagedEnchantedToolsAndNearestStackCount() {
        List<FakeItem> prefB = emptySlots();
        prefB.set(0, tool("minecraft:diamond_pickaxe", "silk_touch", 12));
        prefB.set(1, tool("minecraft:diamond_pickaxe", "fortune3", 30));
        prefB.set(2, item("minecraft:cobblestone", 64));
        prefB.set(20, item("minecraft:cobblestone", 12));

        List<FakeItem> actual = emptySlots();
        // 两把镐都消耗了耐久，顺序也和 B 反了；64 圆石被用掉 4 个变成 60，12 圆石没变
        actual.set(10, tool("minecraft:diamond_pickaxe", "fortune3", 140));
        actual.set(11, tool("minecraft:diamond_pickaxe", "silk_touch", 90));
        actual.set(12, item("minecraft:cobblestone", 12));
        actual.set(13, item("minecraft:cobblestone", 60));

        List<FakeItem> res = HotbarPreferenceMatcher.applyPreference(prefB, null, actual, ACCESS, FakeItem.EMPTY);
        assertEquals("silk_touch", res.get(0).componentSig());
        assertEquals(90, res.get(0).damage());
        assertEquals("fortune3", res.get(1).componentSig());
        assertEquals(140, res.get(1).damage());
        assertEquals(60, res.get(2).count());
        assertEquals(12, res.get(20).count());
    }

    @Test
    void respectsSlotPriorityHotbarOverOffhandOverArmorOverInventory() {
        List<FakeItem> prefB = emptySlots();
        prefB.set(2, item("minecraft:ender_pearl", 16));   // 快捷栏
        prefB.set(40, item("minecraft:ender_pearl", 16));  // 副手
        prefB.set(18, item("minecraft:ender_pearl", 16));  // 物品栏

        List<FakeItem> actual = emptySlots();
        // 只剩 2 组（原接力者扔掉了 1 组且各消耗了 3 个），必须先保 2(快捷栏) 和 40(副手)
        actual.set(19, item("minecraft:ender_pearl", 13));
        actual.set(25, item("minecraft:ender_pearl", 13));

        List<FakeItem> res = HotbarPreferenceMatcher.applyPreference(prefB, null, actual, ACCESS, FakeItem.EMPTY);
        assertEquals("minecraft:ender_pearl", res.get(2).id());
        assertEquals("minecraft:ender_pearl", res.get(40).id());
        assertTrue(res.get(18).isEmpty());
    }

    @Test
    void smartCategoryUpgradeReplacesToolAndFoodWithoutJunkPollution() {
        List<FakeItem> prefB = emptySlots();
        prefB.set(0, item("minecraft:iron_pickaxe", 1));
        prefB.set(1, item("minecraft:water_bucket", 1));
        prefB.set(2, food("minecraft:bread", 8));
        prefB.set(3, item("minecraft:diamond_sword", 1)); // 原接力者丢掉了，且身上只有腐肉=1

        List<FakeItem> actual = emptySlots();
        actual.set(10, item("minecraft:diamond_pickaxe", 1)); // 升级了工具
        actual.set(11, item("minecraft:bucket", 1));          // 水倒出了成空桶
        actual.set(12, food("minecraft:cooked_beef", 5));     // 换成了熟牛肉
        actual.set(4, item("minecraft:rotten_flesh", 1));     // 数量=1 的垃圾，绝不该顶替剑槽！

        List<FakeItem> res = HotbarPreferenceMatcher.applyPreference(prefB, null, actual, ACCESS, FakeItem.EMPTY);
        assertEquals("minecraft:diamond_pickaxe", res.get(0).id());
        assertEquals("minecraft:bucket", res.get(1).id());
        assertEquals("minecraft:cooked_beef", res.get(2).id());
        // slot 3 应留空，腐肉退回主背包而不污染快捷栏
        assertTrue(res.get(3).isEmpty());
        assertEquals("minecraft:rotten_flesh", res.get(9).id());
    }

    @Test
    void unmatchedNewItemGoesToMainInventoryAndNeverStealsClearedHotbarSlot() {
        List<FakeItem> baselineA = emptySlots();
        baselineA.set(0, item("minecraft:stone_sword", 1));
        baselineA.set(5, item("minecraft:dirt", 10));

        List<FakeItem> prefB = emptySlots();
        prefB.set(0, item("minecraft:stone_sword", 1));
        prefB.set(22, item("minecraft:dirt", 10)); // 下一棒把泥土挪走、故意清空 slot 5

        List<FakeItem> actual = emptySlots();
        actual.set(0, item("minecraft:stone_sword", 1));
        actual.set(22, item("minecraft:dirt", 10));
        actual.set(5, item("minecraft:gravel", 4)); // 接力者随后在 slot 5 捡到了砂砾

        List<FakeItem> res = HotbarPreferenceMatcher.applyPreference(prefB, baselineA, actual, ACCESS, FakeItem.EMPTY);
        assertTrue(res.get(5).isEmpty(), "故意腾空的快捷栏不应被新捡的杂物占回");
        assertEquals("minecraft:gravel", res.get(9).id());
    }

    @Test
    void newlyEquippedArmorStaysInArmorSlotWhenBaselineAndPrefWereEmpty() {
        List<FakeItem> baselineA = emptySlots();
        List<FakeItem> prefB = emptySlots();
        prefB.set(0, item("minecraft:iron_sword", 1));

        List<FakeItem> actual = emptySlots();
        actual.set(0, item("minecraft:iron_sword", 1));
        actual.set(39, item("minecraft:iron_helmet", 1)); // 原接力者新戴上的头盔

        List<FakeItem> res = HotbarPreferenceMatcher.applyPreference(prefB, baselineA, actual, ACCESS, FakeItem.EMPTY);
        assertEquals("minecraft:iron_helmet", res.get(39).id());
    }

    @Test
    void conservesEveryNonEmptyStackExactlyWithoutDuplicationOrLoss() {
        List<FakeItem> prefB = emptySlots();
        for (int i = 0; i < 9; i++) {
            prefB.set(i, item("minecraft:oak_planks", 10 + i));
        }
        prefB.set(40, item("minecraft:torch", 16));
        prefB.set(39, item("minecraft:iron_helmet", 1));

        List<FakeItem> actual = emptySlots();
        int nonEmptyCount = 0;
        for (int i = 0; i < 36; i++) {
            actual.set(i, item("minecraft:cobblestone", i + 1));
            nonEmptyCount++;
        }
        actual.set(40, item("minecraft:torch", 16));
        actual.set(39, item("minecraft:iron_helmet", 1));
        nonEmptyCount += 2;

        List<FakeItem> res = HotbarPreferenceMatcher.applyPreference(prefB, null, actual, ACCESS, FakeItem.EMPTY);
        int actualOutCount = 0;
        for (FakeItem s : res) {
            if (!s.isEmpty()) {
                actualOutCount++;
            }
        }
        assertEquals(nonEmptyCount, actualOutCount);
    }

    @Test
    void armorSlotRejectsNonEquippableItems() {
        List<FakeItem> prefB = emptySlots();
        prefB.set(39, item("minecraft:diamond_helmet", 1));
        prefB.set(0, item("minecraft:cobblestone", 1));

        List<FakeItem> actual = emptySlots();
        // 头盔丢了，但有一个名称/种类都不同的物品；装备栏 39 绝不能塞进非头盔物品
        actual.set(9, item("minecraft:stone", 1));

        List<FakeItem> res = HotbarPreferenceMatcher.applyPreference(prefB, null, actual, ACCESS, FakeItem.EMPTY);
        assertTrue(res.get(39).isEmpty());
        assertEquals("minecraft:stone", res.get(9).id());
    }

    @Test
    void configRespawnCfgRoundtripPreservesBingoFieldsAndHotbarPref() {
        com.jhjack.relay.RelayConfig cfg = new com.jhjack.relay.RelayConfig();
        cfg.bingoAbortIfNotStartedSeconds = 77;
        cfg.bingoFakeMotionPump = false;
        cfg.bingoFakeMotionSeconds = 42;
        cfg.bingoForceStartSeconds = 19;
        cfg.hotbarPreferenceEnabled = false;

        String packed = cfg.respawnCfg();
        com.jhjack.relay.RelayConfig target = new com.jhjack.relay.RelayConfig();
        target.applyRespawnCfg(packed);
        assertEquals(false, target.hotbarPreferenceEnabled);
        assertEquals(77, target.bingoAbortIfNotStartedSeconds);
        assertEquals(false, target.bingoFakeMotionPump);
        assertEquals(42, target.bingoFakeMotionSeconds);
        assertEquals(19, target.bingoForceStartSeconds);

        // 模拟设置界面发包（中间 28..31 用空串占位保留服务端值，只传 32 = hotbarPreferenceEnabled）
        String uiLike = "#v49,60,120,200,5,1,20,10,20,20,30,1,60,60,1,32,3,3,3,50,1,1,1,100,100,1,3,1,32,,,,,1";
        target.applyRespawnCfg(uiLike);
        assertEquals(true, target.hotbarPreferenceEnabled);
        assertEquals(77, target.bingoAbortIfNotStartedSeconds);
        assertEquals(false, target.bingoFakeMotionPump);
        assertEquals(42, target.bingoFakeMotionSeconds);
        assertEquals(19, target.bingoForceStartSeconds);
    }
}
