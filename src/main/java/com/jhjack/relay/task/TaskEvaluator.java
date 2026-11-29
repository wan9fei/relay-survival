package com.jhjack.relay.task;

import com.jhjack.relay.game.RelayRuntime;
import com.jhjack.relay.game.TaskInstance;
import com.jhjack.relay.util.RelaySupport;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 任务判定：把 {@link Requirement} 落到实际的 Minecraft 世界上。
 */
public final class TaskEvaluator {

    private TaskEvaluator() {
    }

    /** 是否已达成（达成型任务）。 */
    public static boolean isSatisfied(ServerPlayer player, TaskInstance inst, RelayRuntime game) {
        Requirement req = inst.def.requirement();
        double n = req.number();
        switch (req.type()) {
            case ITEM_COUNT -> {
                return RelaySupport.countItems(player, s -> RelaySupport.matchesItem(s, req.param(0))) >= n;
            }
            case FOOD_COUNT -> {
                return RelaySupport.countItems(player, RelaySupport::isFood) >= n;
            }
            case FOOD_LEVEL -> {
                return player.getFoodData().getFoodLevel() >= n;
            }
            case KILL_CATEGORY, KILL_ENTITY -> {
                return inst.progress >= n;
            }
            case DIMENSION -> {
                return player.level().dimension().identifier().toString().equals(req.param(0));
            }
            case Y_AT_LEAST -> {
                return player.getY() >= n;
            }
            case Y_AT_MOST -> {
                return player.getY() <= n;
            }
            case DISTANCE_FROM_START -> {
                if (inst.anchor == null) {
                    return false;
                }
                if (!player.level().dimension().equals(inst.anchorDim)) {
                    return false;
                }
                return RelaySupport.horizontalDistance(player.position(), inst.anchor) >= n;
            }
            case BREAK_COUNT -> {
                return game.breakCount() >= n;
            }
            case PLACE_COUNT -> {
                return game.placeCount() >= n;
            }
            case PLACE_SPECIFIC -> {
                return inst.progress >= n;
            }
            case PIGLIN_TRADE -> {
                return inst.progress >= n;
            }
            case ARROW_SHOTS -> {
                return game.arrowCount() >= n;
            }
            case TAME_ENTITY -> {
                return countNearby(player, 48.0, e -> e instanceof TamableAnimal tame
                        && tame.getOwner() == player
                        && matchesType(e.getType(), req.params())) >= n;
            }
            case NEAR_ENTITY -> {
                return countNearby(player, n, e -> matchesType(e.getType(), req.params())) > 0;
            }
            case BIOME_TAG -> {
                return matchesBiome(player, req.params());
            }
            case BOAT_TRAVEL -> {
                // 只看"坐船移动了多少格"：进度条满 280 就算完成（不再要求身上带着船）
                return game.boatDistance() >= n;
            }
            case CHEST_NEAR_HANDOVER -> {
                return chestItemsNearHandover(game) >= n;
            }
            default -> {
                return false;
            }
        }
    }

    /** 约束型任务是否已被违反。 */
    public static boolean isViolated(ServerPlayer player, TaskInstance inst, RelayRuntime game) {
        Requirement req = inst.def.requirement();
        switch (req.type()) {
            case NO_FIRE -> {
                return player.isOnFire() || player.getRemainingFireTicks() > 0;
            }
            case NO_SWIM -> {
                return player.isSwimming() || player.isUnderWater();
            }
            case NO_SPRINT -> {
                return player.isSprinting();
            }
            case NO_JUMP -> {
                if (player.onGround() || player.isInWater() || player.isInLava()
                        || player.getVehicle() != null || player.isFallFlying()) {
                    return false;
                }
                return player.getDeltaMovement().y > 0.15;
            }
            case STAY_MOVING -> {
                if (inst.quietDistance >= 1.5) {
                    inst.quietDistance = 0;
                    inst.quietTicks = 0;
                    return false;
                }
                inst.quietTicks++;
                return inst.quietTicks > 200;
            }
            default -> {
                return false;
            }
        }
    }

    /** 击杀的实体是否计入该任务。 */
    public static boolean matchesKill(TaskDefinition def, LivingEntity killed) {
        Requirement req = def.requirement();
        switch (req.type()) {
            case KILL_CATEGORY -> {
                String category = req.param(0);
                if ("monster".equals(category)) {
                    return killed instanceof Monster;
                }
                if ("animal".equals(category)) {
                    return killed instanceof Animal;
                }
                return true;
            }
            case KILL_ENTITY -> {
                return matchesType(killed.getType(), req.params());
            }
            default -> {
                return false;
            }
        }
    }

    /** 任务是否允许在该玩家当前所在的维度出现。 */
    public static boolean allowsDimension(ServerPlayer player, TaskDefinition def) {
        return def.dimension().allows(player.level().dimension());
    }

    /** 判定方式的人类可读说明（调试用：核对任务执行是否正确）。 */
    public static String describeRule(TaskDefinition def) {
        ReqType type = def.requirement().type();
        if (type == ReqType.STAY_MOVING) {
            return "约束型（任意连续 10 秒内水平位移 > 1.5 格，超时立刻失败）";
        }
        if (type.isContinuous()) {
            return "约束型（全程保持，一旦违反立刻失败）";
        }
        return "达成型（任意时刻满足即成功）";
    }

    /** 放置的方块是否匹配 spec（"minecraft:gold_block" 形式）。 */
    public static boolean matchesBlock(net.minecraft.world.level.block.state.BlockState state, String spec) {
        if (state == null || spec == null) {
            return false;
        }
        Identifier want = Identifier.tryParse(spec);
        if (want == null) {
            return false;
        }
        Identifier actual = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return want.equals(actual);
    }

    /** 进度数值：{当前, 目标}；无数值进度或目标 &le; 0 时返回 {-1, -1}。 */
    public static int[] progressNumbers(ServerPlayer player, TaskInstance inst, RelayRuntime game) {
        Requirement req = inst.def.requirement();
        int need = req.intNumber();
        int cur = switch (req.type()) {
            case ITEM_COUNT -> Math.min(need,
                    RelaySupport.countItems(player, s -> RelaySupport.matchesItem(s, req.param(0))));
            case FOOD_COUNT -> Math.min(need, RelaySupport.countItems(player, RelaySupport::isFood));
            case KILL_CATEGORY, KILL_ENTITY, PLACE_SPECIFIC, PIGLIN_TRADE -> Math.min(need, inst.progress);
            case BREAK_COUNT -> Math.min(need, game.breakCount());
            case PLACE_COUNT -> Math.min(need, game.placeCount());
            case ARROW_SHOTS -> Math.min(need, game.arrowCount());
            case BOAT_TRAVEL -> (int) game.boatDistance();
            case DISTANCE_FROM_START -> (inst.anchor == null
                    || !player.level().dimension().equals(inst.anchorDim))
                    ? 0 : (int) RelaySupport.horizontalDistance(player.position(), inst.anchor);
            case Y_AT_LEAST, Y_AT_MOST -> (int) player.getY();
            case FOOD_LEVEL -> player.getFoodData().getFoodLevel();
            default -> -1;
        };
        if (cur < 0 || need <= 0) {
            return new int[]{-1, -1};
        }
        return new int[]{cur, need};
    }

    /** HUD 上的进度文字。 */
    public static String progressText(ServerPlayer player, TaskInstance inst, RelayRuntime game) {
        Requirement req = inst.def.requirement();
        int need = req.intNumber();
        switch (req.type()) {
            case ITEM_COUNT:
                return Math.min(need, RelaySupport.countItems(player, s -> RelaySupport.matchesItem(s, req.param(0))))
                        + "/" + need;
            case FOOD_COUNT:
                return Math.min(need, RelaySupport.countItems(player, RelaySupport::isFood)) + "/" + need;
            case KILL_CATEGORY:
            case KILL_ENTITY:
                return Math.min(need, inst.progress) + "/" + need;
            case BREAK_COUNT:
                return Math.min(need, game.breakCount()) + "/" + need;
            case PLACE_COUNT:
                return Math.min(need, game.placeCount()) + "/" + need;
            case PLACE_SPECIFIC:
                return Math.min(need, inst.progress) + "/" + need;
            case PIGLIN_TRADE:
                return Math.min(need, inst.progress) + "/" + need + " 次";
            case ARROW_SHOTS:
                return Math.min(need, game.arrowCount()) + "/" + need;
            case BOAT_TRAVEL:
                return (int) game.boatDistance() + "/" + need + " 格";
            case DISTANCE_FROM_START:
                if (inst.anchor == null || !player.level().dimension().equals(inst.anchorDim)) {
                    return "0/" + need + " 格";
                }
                return (int) RelaySupport.horizontalDistance(player.position(), inst.anchor) + "/" + need + " 格";
            case Y_AT_LEAST:
                return "y=" + (int) player.getY() + " / " + need;
            case Y_AT_MOST:
                return "y=" + (int) player.getY() + " / " + need;
            case FOOD_LEVEL:
                return "饥饿 " + player.getFoodData().getFoodLevel() + "/" + need;
            default:
                return "";
        }
    }

    // ------------------------------------------------------------------ 工具

    private static int countNearby(ServerPlayer player, double radius, Predicate<LivingEntity> filter) {
        AABB box = player.getBoundingBox().inflate(radius);
        List<LivingEntity> entities = player.level().getEntitiesOfClass(LivingEntity.class, box);
        int count = 0;
        for (LivingEntity e : entities) {
            if (filter.test(e)) {
                count++;
            }
        }
        return count;
    }

    private static boolean matchesType(net.minecraft.world.entity.EntityType<?> type, List<String> ids) {
        if (ids.isEmpty()) {
            return true;
        }
        Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        return key != null && ids.contains(key.toString());
    }

    private static boolean matchesBiome(ServerPlayer player, List<String> tags) {
        Holder<Biome> biome = player.level().getBiome(player.blockPosition());
        Optional<net.minecraft.resources.ResourceKey<Biome>> key = biome.unwrapKey();
        String path = key.map(k -> k.identifier().getPath()).orElse("");
        for (String tag : tags) {
            String needle = tag.startsWith("#") ? tag.substring(1) : tag;
            int idx = needle.indexOf(':');
            if (idx >= 0) {
                needle = needle.substring(idx + 1);
            }
            needle = needle.replace("is_", "");
            if (!needle.isEmpty() && path.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static int chestItemsNearHandover(RelayRuntime game) {
        if (game.server() == null || game.handoverPos() == null) {
            return 0;
        }
        ServerLevel level = game.server().getLevel(game.handoverDim());
        if (level == null) {
            return 0;
        }
        BlockPos center = BlockPos.containing(game.handoverPos());
        int total = 0;
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-1, -1, -1), center.offset(1, 1, 1))) {
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof Container container) {
                for (int i = 0; i < container.getContainerSize(); i++) {
                    total += container.getItem(i).getCount();
                }
            }
        }
        return total;
    }
}
