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
 * Bingo「轮换补给」的物品清单（v1.47.0）。
 *
 * <p>和 {@link KitManager} 的区别：**只记录"给什么"，不记录"放在哪个格子"**，
 * 发放时按顺序塞进背包（塞不下就丢在脚下）。
 *
 * <p>配置项 {@code bingoSupplyItemsJson}：
 * <ul>
 *   <li>空串（从没保存过）→ 用内置默认：无法破坏的鞘翅 + 无限烟花（与感染模式 800 格奖励同一件物品）；</li>
 *   <li>{@code []}（保存过但物品栏是空的）→ 什么都不发（功能关闭）。</li>
 * </ul>
 */
public final class SupplyManager {

    private SupplyManager() {
    }

    /** 配置里那串 JSON 是否"从没设置过"。 */
    public static boolean isUnset() {
        String json = RelayConfig.get().bingoSupplyItemsJson;
        return json == null;
    }

    /**
     * 当前生效的物品清单。
     *
     * <p>语义（v1.47.0）：
     * <ul>
     *   <li>{@code null}（字段缺失 / 老配置）→ 内置默认（鞘翅 + 无限烟花）；</li>
     *   <li>{@code ""}（配置里写了空串，也是默认值）→ 同上，内置默认；</li>
     *   <li>{@code []}（执行过 {@code /relay supply save} 且物品栏为空）→ **空列表 = 功能关闭**。</li>
     * </ul>
     */
    public static List<ItemStack> currentItems() {
        String json = RelayConfig.get().bingoSupplyItemsJson;
        if (json == null || json.isBlank()) {
            // 从没设置过（含默认值 ""）：用内置默认，而不是"关闭"
            return defaultItems();
        }
        List<ItemStack> parsed = parse(json);
        if (parsed == null) {
            return defaultItems();
        }
        return parsed;      // 可能是空列表（保存过空清单 → 关闭）
    }

    /** 用户是否显式保存过"空清单"（= 主动关闭该功能）。 */
    public static boolean isExplicitlyEmpty() {
        String json = RelayConfig.get().bingoSupplyItemsJson;
        if (json == null || json.isBlank()) {
            return false;
        }
        List<ItemStack> parsed = parse(json);
        return parsed != null && parsed.isEmpty();
    }

    /** 内置默认：无限耐久鞘翅 + 无限烟花（复用感染模式那两件）。 */
    public static List<ItemStack> defaultItems() {
        List<ItemStack> list = new ArrayList<>();
        list.add(TrackingSystem.createUnbreakableElytra());
        list.add(TrackingSystem.createInfiniteFireworks());
        return list;
    }

    /** 还会不会发放（轮数配置 + 物品清单都不为空）。 */
    public static boolean enabled() {
        return RelayConfig.get().bingoSupplyAfterRounds > 0 && !currentItems().isEmpty();
    }

    /** {@code /relay supply load}：把当前补给清单发到管理员物品栏（供修改）。 */
    public static void loadTo(ServerPlayer admin) {
        List<ItemStack> stacks = currentItems();
        if (stacks.isEmpty()) {
            admin.sendSystemMessage(Component.literal(
                            "当前轮换补给是**空**的（= 该功能关闭）。想启用就先把想要的物品摆到自己身上，再 /relay supply save")
                    .withStyle(ChatFormatting.YELLOW));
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
                        "已把轮换补给加载到你的物品栏：" + stacks.size() + " 件（不记槽位，发放时按顺序塞背包）")
                .withStyle(ChatFormatting.GREEN));
    }

    /** {@code /relay supply save}：把管理员物品栏里的非空物品保存为补给清单（**忽略槽位**）。 */
    public static void saveFrom(ServerPlayer admin) {
        List<ItemStack> items = new ArrayList<>();
        var inv = admin.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty()) {
                items.add(stack.copy());
            }
        }
        JsonArray array = new JsonArray();
        int saved = 0;
        for (ItemStack stack : items) {
            JsonElement encoded = ItemStack.CODEC.encodeStart(JsonOps.INSTANCE, stack)
                    .resultOrPartial(err -> RelayMod.LOGGER.warn("[RelaySurvival] 序列化补给物品失败：{}", err))
                    .orElse(null);
            if (encoded != null) {
                array.add(encoded);
                saved++;
            }
        }
        RelayConfig.get().bingoSupplyItemsJson = array.toString();
        RelayConfig.get().save();
        if (saved == 0) {
            admin.sendSystemMessage(Component.literal(
                            "已把轮换补给保存为**空**：Bingo 模式轮换 N 轮后不再发放任何物品（该功能关闭）")
                    .withStyle(ChatFormatting.YELLOW));
        } else {
            admin.sendSystemMessage(Component.literal(
                            "已保存轮换补给：" + saved + " 件（已写入 config/relay-survival.json）")
                    .withStyle(ChatFormatting.GREEN));
        }
    }

    /** 把补给发给某位接力者（背包塞不下就丢在脚下）。返回实际发放件数。 */
    public static int giveTo(ServerPlayer player) {
        if (player == null) {
            return 0;
        }
        List<ItemStack> items = currentItems();
        int given = 0;
        for (ItemStack item : items) {
            if (item == null || item.isEmpty()) {
                continue;
            }
            try {
                ItemStack copy = item.copy();
                if (!player.getInventory().add(copy)) {
                    player.drop(copy, false, net.minecraft.util.Prediction.SERVER_ONLY);
                }
                given++;
            } catch (Throwable t) {
                RelayMod.LOGGER.warn("[RelaySurvival] 发放轮换补给失败", t);
            }
        }
        if (given > 0) {
            try {
                player.containerMenu.broadcastChanges();
            } catch (Throwable ignored) {
                // 忽略
            }
        }
        return given;
    }

    private static List<ItemStack> parse(String json) {
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonArray()) {
                return null;
            }
            JsonArray array = root.getAsJsonArray();
            List<ItemStack> stacks = new ArrayList<>();
            for (JsonElement element : array) {
                if (element == null || element.isJsonNull()) {
                    continue;
                }
                ItemStack.CODEC.parse(JsonOps.INSTANCE, element)
                        .resultOrPartial(err -> RelayMod.LOGGER.warn("[RelaySurvival] 读取补给物品失败：{}", err))
                        .ifPresent(stacks::add);
            }
            return stacks;
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 解析轮换补给失败", t);
            return null;
        }
    }

    /** 一段可读的描述（日志/自检用）。 */
    public static String describe() {
        int rounds = RelayConfig.get().bingoSupplyAfterRounds;
        List<ItemStack> items = currentItems();
        String head = rounds <= 0
                ? "已关闭（轮数=0）"
                : (isExplicitlyEmpty()
                        ? "已关闭（清单被保存成空，轮数=" + rounds + "）"
                        : "第 " + rounds + " 轮后发放 " + items.size() + " 件：");
        if (rounds <= 0 || items.isEmpty()) {
            return head;
        }
        StringBuilder sb = new StringBuilder(head);
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append("、");
            }
            sb.append(items.get(i).getHoverName().getString())
                    .append("×").append(items.get(i).getCount());
        }
        return sb.toString();
    }
}
