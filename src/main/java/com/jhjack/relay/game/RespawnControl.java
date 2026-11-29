package com.jhjack.relay.game;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.RelayMod;
import com.jhjack.relay.net.RelayNetworking;
import com.jhjack.relay.util.RelaySupport;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 感染模式的<b>重生冷却</b>（v1.25.0 重写：不再"真死"，改为<b>变旁观</b>）。
 *
 * <h2>为什么要重写</h2>
 * 旧实现是"拦掉客户端的复活请求、把人留在死亡界面，到点再用 {@code PlayerList#respawn} 重建实体"。
 * 实测发现两个致命问题：
 * <ul>
 *   <li>死亡界面的"重生"按钮点一次后就会变灰卡住（因为复活包被拦）；</li>
 *   <li>{@code PlayerList#respawn} 会<b>销毁旧 ServerPlayer 实体并新建一个</b>，在"实体/区块"状态本来就被
 *       偶发写坏的情况下（c2me 的异步实体加载等），很容易留下一个"服务端不 tick、客户端还在动"的幽灵玩家：
 *       挖方块不掉、姿势卡住、别人看他静止、他自己退服后还进不来。</li>
 * </ul>
 *
 * <h2>现在的做法</h2>
 * 受致命伤时<b>取消死亡</b>（{@code ServerLivingEntityEvents.ALLOW_DEATH} 返回 false），改为：
 * <ol>
 *   <li>立刻切成<b>旁观模式</b>（没有尸体、没有死亡界面、没有复活包，也就不会再有那种不同步）；</li>
 *   <li>血量回满（避免"0 血"状态被原版判定为死亡）；</li>
 *   <li>冷却期间位置<b>钉在原地</b>（旁观者能飞，防侦察）；</li>
 *   <li>倒计时结束：切回生存 → 传送到他自己的重生点（床/锚点还在就用，否则世界出生点）→ 满血。</li>
 * </ol>
 * 因为全程没有真正"死亡 → 复活"，也就没有实体重建，从根上避免了服务端/客户端不同步与"重进超时"。
 */
public final class RespawnControl {

    /** 一名正在等重生的玩家。 */
    private static final class Pending {
        int ticksLeft;
        final int totalSeconds;
        final int bonusSeconds;
        int elapsedTicks;
        /** 死亡瞬间的重生点（床/重生锚）；null = 没有（用世界出生点）。 */
        final ResourceKey<Level> anchorDim;
        final BlockPos anchorPos;
        boolean anchorRuleApplied;
        /** 冷却期间的"钉子"位置（防旁观者乱飞）。 */
        final Vec3 holdPos;
        final ResourceKey<Level> holdDim;

        Pending(int totalSeconds, int bonusSeconds, ResourceKey<Level> anchorDim, BlockPos anchorPos,
                Vec3 holdPos, ResourceKey<Level> holdDim) {
            this.totalSeconds = totalSeconds;
            this.ticksLeft = totalSeconds * 20;
            this.bonusSeconds = bonusSeconds;
            this.anchorDim = anchorDim;
            this.anchorPos = anchorPos;
            this.holdPos = holdPos;
            this.holdDim = holdDim;
        }
    }

    private static final Map<UUID, Pending> PENDING = new LinkedHashMap<>();
    private static final Map<UUID, Integer> LAST_ANNOUNCED = new LinkedHashMap<>();

    private RespawnControl() {
    }

    // ================================================================= 查询

    public static boolean isPending(UUID id) {
        return id != null && PENDING.containsKey(id);
    }

    public static int secondsLeft(UUID id) {
        Pending pending = id == null ? null : PENDING.get(id);
        return pending == null ? 0 : (pending.ticksLeft + 19) / 20;
    }

    public static int totalSeconds(UUID id) {
        Pending pending = id == null ? null : PENDING.get(id);
        return pending == null ? 0 : pending.totalSeconds;
    }

    public static void reset() {
        PENDING.clear();
        LAST_ANNOUNCED.clear();
    }

    // ================================================================= 开始冷却

    /** 调试用：不带距离惩罚与重生点信息。 */
    public static void begin(ServerPlayer player, int seconds, RelayRuntime team) {
        begin(player, seconds, 0, null, null, team);
    }

    /**
     * 让这名玩家进入重生冷却：<b>立刻变旁观</b>，到点再回到生存。
     *
     * @param player    受到致命伤 / 被淘汰的玩家
     * @param seconds   需要等待的秒数
     * @param bonus     本次应用的距离惩罚 x（秒），用于"床被挖掉"重算
     * @param anchorDim 重生点维度（null = 没有床/锚点）
     * @param anchorPos 重生点坐标
     * @param team      所属队伍（冷却期间该队接力倒计时暂停）
     */
    public static void begin(ServerPlayer player, int seconds, int bonus,
                             ResourceKey<Level> anchorDim, BlockPos anchorPos, RelayRuntime team) {
        if (player == null) {
            return;
        }
        int total = Math.max(1, seconds);
        if (PENDING.containsKey(player.getUUID())) {
            return;     // 已经在冷却里，别重复
        }
        try {
            // 先把血补回来（否则 0 血会被原版判定为死亡），再切旁观
            var maxHealth = player.getMaxHealth();
            player.setHealth(Math.max(1.0f, maxHealth));
            player.setRemainingFireTicks(0);
            player.fallDistance = 0.0;
            player.setGameMode(GameType.SPECTATOR);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 切换旁观失败", t);
        }
        PENDING.put(player.getUUID(), new Pending(total, Math.max(0, bonus), anchorDim, anchorPos,
                holdPositionOf(player), holdDimensionOf(player)));
        LAST_ANNOUNCED.remove(player.getUUID());
        // 只有"当前轮到他操作"时才暂停该队倒计时（别人阵亡不该冻住感染队的计时）
        if (team != null && team.isRunner(player)) {
            team.beginRespawnPause(total);
        }
        player.sendSystemMessage(Component.literal("☠ 你被击倒了：已转为旁观，" + total + " 秒后重生"
                        + (anchorPos != null ? "（重生点：你的床）" : "（重生点：世界出生点）"))
                .withStyle(ChatFormatting.RED));
        RelayNetworking.broadcastHud();
        RelayMod.LOGGER.info("[RelaySurvival] {} 进入重生冷却 {} 秒（x={}，已切旁观，位置 {}）",
                player.getName().getString(), total, bonus, player.position());
    }

    // ================================================================= 每 tick

    /** 冷却期间把旁观者钉在"重生点"（床头/世界出生点），而不是倒地位置。 */
    private static Vec3 holdPositionOf(ServerPlayer player) {
        Vec3 safe = RelayGame.get().safeRespawnPos(player);   // 床/出生点上方的可站立点
        return safe != null ? safe : player.position();
    }

    private static ResourceKey<Level> holdDimensionOf(ServerPlayer player) {
        RelayGame.RespawnSpot spot = RelayGame.get().resolveRespawnSpot(player);
        return spot != null && spot.dim() != null ? spot.dim() : player.level().dimension();
    }

    public static void tick(MinecraftServer server) {
        if (PENDING.isEmpty() || server == null) {
            return;
        }
        List<UUID> finished = new ArrayList<>();
        List<UUID> dropped = new ArrayList<>();
        for (Map.Entry<UUID, Pending> entry : PENDING.entrySet()) {
            UUID id = entry.getKey();
            Pending pending = entry.getValue();
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) {
                continue;               // 掉线中：冷却停住，回来看
            }
            if (!player.isSpectator()) {
                // 队伍变动（例如通关者阵亡加入感染队、applyGameModes 把他切成生存）不能当成"已复活"：
                // 冷却期间一律保持旁观，否则就会"跳过倒计时直接重生"。
                player.setGameMode(GameType.SPECTATOR);
                RelayMod.LOGGER.info("[RelaySurvival] {} 在重生冷却中被切成非旁观，已改回旁观（剩余 {} 秒）",
                        player.getName().getString(), (pending.ticksLeft + 19) / 20);
            }
            // 床被挖掉：用新重生点重算 x2（总等待 60+x1 → 60+x2）
            if (!pending.anchorRuleApplied && pending.anchorPos != null
                    && !isAnchorAlive(server, pending.anchorDim, pending.anchorPos)) {
                pending.anchorRuleApplied = true;
                applyAnchorBrokenRule(player, pending, finished);
                if (finished.contains(id)) {
                    continue;
                }
            }
            int left = pending.ticksLeft - 1;
            if (left <= 0) {
                finished.add(id);
                continue;
            }
            pending.ticksLeft = left;
            pending.elapsedTicks++;
            // 位置钉住：旁观者能穿墙飞，冷却期间不许跑去看对手（每 10 tick 检查一次）
            if (pending.elapsedTicks % 10 == 0 && pending.holdPos != null) {
                if (!pending.holdDim.equals(player.level().dimension())
                        || player.position().distanceToSqr(pending.holdPos) > 64.0) {
                    ServerLevel level = server.getLevel(pending.holdDim);
                    if (level != null) {
                        RelaySupport.teleport(player, level, pending.holdPos);
                    }
                }
            }
            int seconds = (left + 19) / 20;
            Integer last = LAST_ANNOUNCED.get(id);
            if (last == null || last != seconds) {
                LAST_ANNOUNCED.put(id, seconds);
                CountdownCue.play(player, seconds, "重生");
                if (seconds > 5 && seconds % 10 == 0 && !RelayNetworking.hasCountdownHud(player)) {
                    player.sendSystemMessage(Component.literal("重生 · " + seconds + " 秒")
                            .withStyle(ChatFormatting.GOLD), true);
                }
                RelayNetworking.broadcastHud();
            }
        }
        for (UUID id : dropped) {
            PENDING.remove(id);
            LAST_ANNOUNCED.remove(id);
        }
        for (UUID id : finished) {
            PENDING.remove(id);
            LAST_ANNOUNCED.remove(id);
            restoreSurvivor(server, id);
        }
        syncTeamPause(server);
    }

    /** 床被挖掉：改用世界出生点重算 x2；已等够就直接放人。 */
    private static void applyAnchorBrokenRule(ServerPlayer player, Pending pending, List<UUID> finished) {
        RelayConfig cfg = RelayConfig.get();
        int base = Math.max(0, cfg.infectionRespawnBaseSeconds);
        RelayGame.RespawnSpot worldSpawn = RelayGame.get().worldSpawnSpot();
        double distance = RelayGame.get().respawnDistanceForSpot(worldSpawn, RelayGame.get().clearTeam());
        int x2 = RelayGame.get().respawnBonus(distance);
        int newTotal = base + x2;
        int elapsed = pending.elapsedTicks / 20;
        int newRemaining = newTotal - elapsed;
        RelayMod.LOGGER.info("[RelaySurvival] {} 的重生点被破坏：x1={} → x2={}（距离={}），总等待 {}s → {}s，已等 {}s",
                player.getName().getString(), pending.bonusSeconds, x2,
                distance < 0 ? "无法比较" : Math.round(distance), pending.totalSeconds, newTotal, elapsed);
        if (newRemaining <= 0) {
            finished.add(player.getUUID());
            return;
        }
        pending.ticksLeft = newRemaining * 20;
        LAST_ANNOUNCED.remove(player.getUUID());
        RelayNetworking.broadcastHud();
    }

    private static boolean isAnchorAlive(MinecraftServer server, ResourceKey<Level> dim, BlockPos pos) {
        try {
            ServerLevel level = dim == null ? null : server.getLevel(dim);
            if (level == null) {
                return false;
            }
            BlockState state = level.getBlockState(pos);
            return state.getBlock() instanceof BedBlock || state.getBlock() instanceof RespawnAnchorBlock;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 冷却结束：切回生存 + 传送到重生点 + 满血。 */
    private static void restoreSurvivor(MinecraftServer server, UUID id) {
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        if (player == null) {
            return;
        }
        try {
            RelayGame game = RelayGame.get();
            RelayGame.RespawnSpot spot = game.resolveRespawnSpot(player);
            RelayRuntime infection = game.infectionTeam();
            // 只有"轮到他操作"时才回到生存；否则只是解除旁观冷却，继续旁观等接棒
            boolean isRunner = infection != null && infection.isRunner(player);
            if (isRunner) {
                player.setGameMode(GameType.SURVIVAL);
                Vec3 safe = game.safeRespawnPos(player);   // 床/出生点上方的可站立点（不再卡在方块里）
                if (safe != null) {
                    ServerLevel level = spot != null && spot.dim() != null
                            ? server.getLevel(spot.dim()) : (ServerLevel) player.level();
                    if (level != null) {
                        RelaySupport.teleport(player, level, safe);
                    }
                }
            }
            // 感染者 30 血 / 通关队 20 血
            if (game.isInfection() && infection != null && infection.isInQueue(player)) {
                game.applyInfectionHealth(player);
            } else {
                var attribute = player.getAttribute(
                        net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                if (attribute != null) {
                    attribute.setBaseValue(20.0);
                }
                player.setHealth(20.0f);
            }
            player.sendSystemMessage(Component.literal(isRunner
                            ? "✔ 重生完成！" : "✔ 重生冷却结束（等轮到你时再上场）")
                    .withStyle(ChatFormatting.GREEN));
            RelaySupport.playSound(player, net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL, 1.0f, 1.2f);
            RelayNetworking.broadcastHud();
            RelayMod.LOGGER.info("[RelaySurvival] {} 重生冷却结束（模式={}，是接力者={}，位置={}）",
                    player.getName().getString(), player.gameMode(), isRunner, player.position());
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 重生失败", t);
        }
    }

    /** 队伍接力倒计时的暂停长度 = **当前接力者**剩余冷却（别人在等重生不该冻住本队计时）。 */
    private static void syncTeamPause(MinecraftServer server) {
        RelayRuntime infection = RelayGame.get().infectionTeam();
        if (infection == null) {
            return;
        }
        int max = 0;
        for (ServerPlayer member : infection.onlineMembers()) {
            Pending pending = PENDING.get(member.getUUID());
            if (pending != null && infection.isRunner(member)) {
                max = Math.max(max, (pending.ticksLeft + 19) / 20);
            }
        }
        infection.setRespawnPause(max);
    }

    /** 队伍里正在等重生的成员（HUD 用）：返回最大剩余秒数与总秒数，没有则 null。 */
    public static int[] teamRespawnHud(RelayRuntime team) {
        if (team == null) {
            return null;
        }
        int bestLeft = 0;
        int bestTotal = 0;
        for (UUID id : team.order()) {
            Pending pending = PENDING.get(id);
            if (pending == null) {
                continue;
            }
            int left = (pending.ticksLeft + 19) / 20;
            if (left > bestLeft) {
                bestLeft = left;
                bestTotal = Math.max(left, pending.totalSeconds);
            }
        }
        return bestLeft > 0 ? new int[]{bestLeft, bestTotal} : null;
    }

    /** 队伍里正在等重生的队友（HUD 用）：返回 {名字, 剩余秒}，没有则 null。 */
    public static String[] pendingTeammate(RelayRuntime team, UUID exceptRunner) {
        if (team == null) {
            return null;
        }
        for (UUID id : team.order()) {
            if (id.equals(exceptRunner)) {
                continue;
            }
            int seconds = secondsLeft(id);
            if (seconds > 0) {
                var stats = team.stats().get(id);
                return new String[]{stats != null ? stats.name : "队友", String.valueOf(seconds)};
            }
        }
        return null;
    }
}
