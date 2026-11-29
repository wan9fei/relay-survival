package com.jhjack.relay.game;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.RelayMod;
import com.mojang.serialization.JsonOps;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * 通关队初始装备（Kit）：**按槽位精确保存/加载**。
 *
 * <p>槽位语义与 {@code Inventory.getContainerSize()} 一致：0–35 主背包+快捷栏、36–39 盔甲、40 副手，
 * 所以"面包放在第 9 格""铁头盔戴在头上"会被原样保留下来。
 *
 * <p>序列化用 {@link ItemStack#CODEC} + {@link JsonOps}（配置里是一段 JSON 字符串，可直接手改）。
 */
public final class KitManager {

    private static final int SLOTS = 41;

    private KitManager() {
    }

    /** /relay kit load：把已保存的初始装备发到管理员物品栏（供修改）。 */
    public static void loadKitTo(ServerPlayer admin) {
        String json = RelayConfig.get().infectionKitJson;
        if (json == null || json.isBlank()) {
            admin.sendSystemMessage(Component.literal(
                            "还没有保存过通关队初始装备：请先把装备摆到自己身上，再执行 /relay kit save")
                    .withStyle(ChatFormatting.YELLOW));
            return;
        }
        List<ItemStack> stacks = parse(json);
        if (stacks == null) {
            admin.sendSystemMessage(Component.literal("加载失败：配置里的初始装备数据无法解析（详见日志）")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        var inv = admin.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            inv.setItem(i, ItemStack.EMPTY);
        }
        for (int i = 0; i < stacks.size() && i < inv.getContainerSize(); i++) {
            inv.setItem(i, stacks.get(i).copy());
        }
        admin.containerMenu.broadcastChanges();
        admin.sendSystemMessage(Component.literal(
                        "已把通关队初始装备加载到你的物品栏（含装备槽）；改好后用 /relay kit save 保存")
                .withStyle(ChatFormatting.GREEN));
    }

    /** /relay kit save：把管理员当前物品栏（含装备槽）保存为通关队初始装备。 */
    public static void saveKitFrom(ServerPlayer admin) {
        List<ItemStack> stacks = new ArrayList<>();
        var inv = admin.getInventory();
        int count = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i).copy();
            stacks.add(stack);
            if (!stack.isEmpty()) {
                count++;
            }
        }
        JsonArray array = new JsonArray();
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) {
                array.add(com.google.gson.JsonNull.INSTANCE);
                continue;
            }
            JsonElement encoded = ItemStack.CODEC.encodeStart(JsonOps.INSTANCE, stack)
                    .resultOrPartial(err -> RelayMod.LOGGER.warn("[RelaySurvival] 序列化物品失败：{}", err))
                    .orElse(null);
            if (encoded == null) {
                array.add(com.google.gson.JsonNull.INSTANCE);
            } else {
                array.add(encoded);
            }
        }
        // v1.47.0：**允许保存空物品栏** —— 用于"把开局装备置空"
        RelayConfig.get().infectionKitJson = array.toString();
        RelayConfig.get().save();
        if (count == 0) {
            admin.sendSystemMessage(Component.literal(
                            "已保存**空**的开局装备：之后四种模式开局都会是空手（想恢复请再摆好装备执行 /relay kit save）")
                    .withStyle(ChatFormatting.YELLOW));
        } else {
            admin.sendSystemMessage(Component.literal(
                            "已保存通关队初始装备：" + count + " 件（含槽位信息，已写入 config/relay-survival.json）")
                    .withStyle(ChatFormatting.GREEN));
        }
    }

    /**
     * 是否已经用 {@code /relay kit save} 保存过**非空**的初始装备。
     *
     * <p>v1.47.0：保存空物品栏是合法的（= 把开局装备置空），那种情况这里返回 {@code false}，
     * 调用方按"没有装备"处理（尤其 Bingo 模式就不会去清空 Bingo 自己发的装备）。
     */
    public static boolean hasKit() {
        String json = RelayConfig.get().infectionKitJson;
        if (json == null || json.isBlank()) {
            return false;
        }
        List<ItemStack> stacks = parse(json);
        if (stacks == null) {
            return false;
        }
        for (ItemStack stack : stacks) {
            if (!stack.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** 已保存的初始装备里有几件非空物品（用于日志/提示）。 */
    public static int savedItemCount() {
        String json = RelayConfig.get().infectionKitJson;
        if (json == null || json.isBlank()) {
            return 0;
        }
        List<ItemStack> stacks = parse(json);
        if (stacks == null) {
            return 0;
        }
        int n = 0;
        for (ItemStack stack : stacks) {
            if (!stack.isEmpty()) {
                n++;
            }
        }
        return n;
    }

    /**
     * 感染模式开局：把初始装备按槽位发给通关队。
     *
     * <p><b>没在游戏前用 {@code /relay kit save} 设置过 → 通关队就是空手开局</b>
     * （规格：不再送石工具 + 面包）。设置过就按保存的槽位发放。
     */
    public static void applyToClearTeam(List<ServerPlayer> clear) {
        String json = RelayConfig.get().infectionKitJson;
        List<ItemStack> stacks = (json == null || json.isBlank()) ? null : parse(json);
        if (stacks == null) {
            // 没有设置过初始装备：清空后空手开局
            for (ServerPlayer p : clear) {
                try {
                    var inv = p.getInventory();
                    for (int i = 0; i < inv.getContainerSize(); i++) {
                        inv.setItem(i, ItemStack.EMPTY);
                    }
                    p.containerMenu.broadcastChanges();
                } catch (Throwable t) {
                    RelayMod.LOGGER.warn("[RelaySurvival] 清空通关队物品栏失败", t);
                }
            }
            RelayMod.LOGGER.info("[RelaySurvival] 未设置通关队初始装备（/relay kit save）→ 通关队空手开局（{} 人）",
                    clear.size());
            return;
        }
        int given = 0;
        for (ServerPlayer p : clear) {
            try {
                var inv = p.getInventory();
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    inv.setItem(i, ItemStack.EMPTY);
                }
                for (int i = 0; i < stacks.size() && i < inv.getContainerSize(); i++) {
                    inv.setItem(i, stacks.get(i).copy());
                    if (!stacks.get(i).isEmpty()) {
                        given++;
                    }
                }
                p.containerMenu.broadcastChanges();
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 发放通关队初始装备失败", t);
            }
        }
        RelayMod.LOGGER.info("[RelaySurvival] 已按保存的配置发放通关队初始装备：{} 人，共 {} 件",
                clear.size(), given);
    }

    private static List<ItemStack> parse(String json) {
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonArray()) {
                return null;
            }
            JsonArray array = root.getAsJsonArray();
            List<ItemStack> stacks = new ArrayList<>();
            for (int i = 0; i < SLOTS; i++) {
                stacks.add(ItemStack.EMPTY);
            }
            for (int i = 0; i < array.size() && i < SLOTS; i++) {
                JsonElement element = array.get(i);
                if (element == null || element.isJsonNull()) {
                    continue;
                }
                final int slot = i;
                ItemStack.CODEC.parse(JsonOps.INSTANCE, element)
                        .resultOrPartial(err -> RelayMod.LOGGER.warn("[RelaySurvival] 读取物品失败：{}", err))
                        .ifPresent(stack -> stacks.set(slot, stack));
            }
            return stacks;
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 解析初始装备失败", t);
            return null;
        }
    }

    /** 内置默认装备：石剑/石镐/石斧/石锹 + 3 个面包（快捷栏 1–5 格）。 */
    private static List<ItemStack> defaultKit() {
        List<ItemStack> list = new ArrayList<>();
        for (int i = 0; i < SLOTS; i++) {
            list.add(ItemStack.EMPTY);
        }
        list.set(0, new ItemStack(net.minecraft.world.item.Items.STONE_SWORD));
        list.set(1, new ItemStack(net.minecraft.world.item.Items.STONE_PICKAXE));
        list.set(2, new ItemStack(net.minecraft.world.item.Items.STONE_AXE));
        list.set(3, new ItemStack(net.minecraft.world.item.Items.STONE_SHOVEL));
        list.set(4, new ItemStack(net.minecraft.world.item.Items.BREAD, 3));
        return list;
    }
}
