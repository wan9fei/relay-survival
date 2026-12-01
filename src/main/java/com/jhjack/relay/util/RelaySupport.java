package com.jhjack.relay.util;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.RelayMod;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * 各种 Minecraft 侧的小工具：传送、交接、状态效果、掉落、标题。
 */
public final class RelaySupport {

    private static final Random RANDOM = new Random();

    /** 低价值物品（会被"随机丢弃"惩罚选中）。 */
    private static final Set<String> LOW_VALUE = Set.of(
            "minecraft:dirt", "minecraft:grass_block", "minecraft:sand", "minecraft:red_sand",
            "minecraft:gravel", "minecraft:cobblestone", "minecraft:stone", "minecraft:cobbled_deepslate",
            "minecraft:andesite", "minecraft:diorite", "minecraft:granite", "minecraft:tuff",
            "minecraft:netherrack", "minecraft:oak_leaves", "minecraft:oak_log", "minecraft:oak_planks",
            "minecraft:stick", "minecraft:wheat_seeds", "minecraft:melon_seeds", "minecraft:pumpkin_seeds",
            "minecraft:beetroot_seeds", "minecraft:sugar_cane", "minecraft:vine", "minecraft:snowball",
            "minecraft:flint", "minecraft:bowl", "minecraft:poisonous_potato", "minecraft:rotten_flesh",
            "minecraft:spider_eye", "minecraft:bone", "minecraft:string", "minecraft:feather",
            "minecraft:leather", "minecraft:chicken");

    private RelaySupport() {
    }

    public static Identifier id(String namespace, String path) {
        return Identifier.fromNamespaceAndPath(namespace, path);
    }

    // ------------------------------------------------------------------ 传送

    public static void teleport(ServerPlayer player, ServerLevel level, Vec3 pos) {
        try {
            player.teleportTo(level, pos.x, pos.y, pos.z, Collections.emptySet(),
                    player.getYRot(), player.getXRot(), true);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 传送失败", t);
        }
    }

    // ------------------------------------------------------------------ 效果

    public static void applyEffect(ServerPlayer player, String effectId, int seconds) {
        if (player == null || effectId == null || seconds <= 0) {
            return;
        }
        net.minecraft.core.Holder<MobEffect> effect = switch (effectId) {
            case "weakness" -> MobEffects.WEAKNESS;
            case "slowness" -> MobEffects.SLOWNESS;
            case "hunger" -> MobEffects.HUNGER;
            case "mining_fatigue" -> MobEffects.MINING_FATIGUE;
            case "blindness" -> MobEffects.BLINDNESS;
            default -> null;
        };
        if (effect == null) {
            return;
        }
        int ticks = seconds * 20;
        MobEffectInstance existing = player.getEffect(effect);
        if (existing != null && existing.getDuration() >= ticks) {
            return;
        }
        player.addEffect(new MobEffectInstance(effect, ticks, 0));
    }

    // ------------------------------------------------------------------ 掉落

    /** 随机丢弃一组低价值物品；没有低价值物品时改为扣 30 秒（由调用方决定）。 */
    public static boolean dropRandomLowValueItems(ServerPlayer player) {
        Inventory inv = player.getInventory();
        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty() || stack.getCount() < 4) {
                continue;
            }
            Identifier key = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (key != null && LOW_VALUE.contains(key.toString())) {
                candidates.add(i);
            }
        }
        if (candidates.isEmpty()) {
            return false;
        }
        int slot = candidates.get(RANDOM.nextInt(candidates.size()));
        ItemStack stack = inv.getItem(slot);
        ServerLevel level = player.level();
        ItemEntity entity = new ItemEntity(level, player.getX(), player.getEyeY(), player.getZ(), stack.copy());
        entity.setDeltaMovement(0, 0.2, 0);
        level.addFreshEntity(entity);
        inv.setItem(slot, ItemStack.EMPTY);
        player.containerMenu.broadcastChanges();
        return true;
    }

    // ------------------------------------------------------------------ 统计

    public static int countItems(Player player, java.util.function.Predicate<ItemStack> predicate) {
        int total = 0;
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && predicate.test(stack)) {
                total += stack.getCount();
            }
        }
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            // MAINHAND 是"当前选中快捷栏槽位"的别名，上面按格子统计时已经算过了，跳过去重
            if (slot == EquipmentSlot.MAINHAND) {
                continue;
            }
            ItemStack stack = player.getItemBySlot(slot);
            if (!stack.isEmpty() && predicate.test(stack)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    public static boolean isFood(ItemStack stack) {
        return !stack.isEmpty() && stack.get(net.minecraft.core.component.DataComponents.FOOD) != null;
    }

    public static boolean matchesItem(ItemStack stack, String spec) {
        if (stack.isEmpty() || spec == null) {
            return false;
        }
        Item item = stack.getItem();
        if (spec.startsWith("#")) {
            Identifier tagId = Identifier.tryParse(spec.substring(1));
            if (tagId == null) {
                return false;
            }
            net.minecraft.tags.TagKey<Item> tag = net.minecraft.tags.TagKey.create(
                    net.minecraft.core.registries.Registries.ITEM, tagId);
            return item.builtInRegistryHolder().is(tag);
        }
        Identifier want = Identifier.tryParse(spec);
        if (want == null) {
            return false;
        }
        Identifier actual = BuiltInRegistries.ITEM.getKey(item);
        return want.equals(actual);
    }

    // ------------------------------------------------------------------ 音效

    /** 只给某个玩家播放音效（倒计时提示音；使用随机 seed）。 */
    public static void playSound(ServerPlayer player, net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound,
                                 float volume, float pitch) {
        playSoundSeeded(player, sound, volume, pitch, java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    /** 同上，但直接收 {@link net.minecraft.sounds.SoundEvent}（有些常量不是 Holder）。 */
    public static void playSound(ServerPlayer player, net.minecraft.sounds.SoundEvent sound,
                                 float volume, float pitch) {
        if (sound == null) {
            return;
        }
        playSound(player, net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound),
                volume, pitch);
    }

    /** 以固定 seed 给某个玩家播放音效（用于多变体音效锁定同一采样与音高）。 */
    public static void playSoundSeeded(ServerPlayer player, net.minecraft.sounds.SoundEvent sound,
                                       float volume, float pitch, long seed) {
        if (sound == null) {
            return;
        }
        playSoundSeeded(player, net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound),
                volume, pitch, seed);
    }

    /** 以固定 seed 给某个玩家播放音效（{@link net.minecraft.core.Holder} 重载）。 */
    public static void playSoundSeeded(ServerPlayer player,
                                       net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound,
                                       float volume, float pitch, long seed) {
        if (player == null || sound == null) {
            return;
        }
        try {
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundPacket(
                    sound, net.minecraft.sounds.SoundSource.MASTER,
                    player.getX(), player.getY(), player.getZ(), volume, pitch, seed));
        } catch (Throwable t) {
            RelayMod.LOGGER.debug("[RelaySurvival] 音效发送失败", t);
        }
    }

    /** 在世界指定坐标播放带距离衰减的空间音效（离得越远越轻，超出原版范围听不到）。 */
    public static void playWorldSound(ServerLevel level, Vec3 pos, net.minecraft.sounds.SoundEvent sound,
                                      net.minecraft.sounds.SoundSource source, float volume, float pitch) {
        if (level == null || pos == null || sound == null) {
            return;
        }
        try {
            level.playSound(null, pos.x, pos.y, pos.z, sound, source, volume, pitch);
        } catch (Throwable t) {
            RelayMod.LOGGER.debug("[RelaySurvival] 空间音效播放失败", t);
        }
    }

    // ------------------------------------------------------------------ 标题

    public static void title(ServerPlayer player, Component title, Component subtitle,
                             int fadeIn, int stay, int fadeOut) {
        if (player == null) {
            return;
        }
        try {
            player.connection.send(new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut));
            player.connection.send(new ClientboundSetSubtitleTextPacket(subtitle));
            player.connection.send(new ClientboundSetTitleTextPacket(title));
        } catch (Throwable t) {
            // 标题只是锦上添花，失败不影响玩法
            RelayMod.LOGGER.debug("[RelaySurvival] 标题发送失败", t);
        }
    }

    public static Vec3 horizontal(Vec3 a, Vec3 b) {
        return new Vec3(a.x - b.x, 0, a.z - b.z);
    }

    public static double horizontalDistance(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    public static Level levelOf(ServerPlayer player) {
        return player.level();
    }
}
