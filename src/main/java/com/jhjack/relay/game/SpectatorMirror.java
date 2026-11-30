package com.jhjack.relay.game;

import com.jhjack.relay.RelayMod;
import com.jhjack.relay.net.RelayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 旁观者的<b>物品栏镜像</b>：旁观模式的物品栏本来是空的，这里把它同步成"当前接力者的物品栏"，
 * 方便旁观者按 E 就能看到接力者身上有什么。
 *
 * <ul>
 *   <li>只对<b>真正处于旁观模式</b>的玩家同步：OP 把自己切回创造/生存后立刻停止同步，
 *       并把<b>他自己原本的物品栏</b>还给他（进同步前先存了一份快照）；</li>
 *   <li><b>不在任何队伍的旁观者不同步</b>（他们看的就是空物品栏）；</li>
 *   <li>镜像写的是"玩家的物品栏"本身（客户端按 E 看到的就是它），每 5 tick 对一次，
 *       只在内容有变化时才发包；</li>
 *   <li>轮到他自己接力（成为接力者）时，直接丢掉快照 —— 此时物品栏已经由交接逻辑接管；</li>
 *   <li>掉线 / 整局结束时会把快照还回去，避免"镜像物品跟着玩家数据被存档"造成复制。</li>
 * </ul>
 */
public final class SpectatorMirror {

    /** 玩家 → 进镜像前的原始物品栏（只存一份，还原后清除）。 */
    private static final Map<UUID, List<ItemStack>> SAVED = new LinkedHashMap<>();
    /** 已经镜像过、当前内容与上次一致的槽位缓存（避免每 tick 发包）。 */
    private static final Map<UUID, List<ItemStack>> LAST_SENT = new LinkedHashMap<>();

    private static int tickCounter;

    private SpectatorMirror() {
    }

    public static void reset() {
        SAVED.clear();
        LAST_SENT.clear();
        tickCounter = 0;
        HotbarPreferenceManager.reset();
    }

    /** 整局 tick（由 RelayGame 调用）。 */
    public static void tick(MinecraftServer server) {
        RelayGame game = RelayGame.get();
        if (server == null || game.runtimes().isEmpty()) {
            return;
        }
        tickCounter++;
        boolean due = tickCounter % 5 == 0;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            RelayRuntime team = game.runtimeOf(player);
            if (team == null) {
                // 不在任何队伍的旁观者：不同步任何人的物品栏（自己的东西还给自己）
                restore(player);
                continue;
            }
            if (!player.isSpectator()) {
                // 生存中的参与者（接力者 / 多躯体的操纵者）：物品栏归他自己
                forget(player);
                continue;
            }
            if (!due) continue;
            ServerPlayer source = mirrorSourceFor(server, team, player);
            if (source == null) {
                // 本队暂时没有可同步的对象（掉线等待等）：保持现状
                continue;
            }
            mirror(player, source);
        }
    }

    /**
     * 镜像源：感染队「多躯体」时取**离该旁观者最近的存活感染者**；
     * 其他情况（以及找不到合适目标时）沿用本队接力者。
     */
    private static ServerPlayer mirrorSourceFor(MinecraftServer server, RelayRuntime team,
                                                ServerPlayer spectator) {
        if (team.bodyCount > 1 && !team.bodies().isEmpty()) {
            ServerPlayer best = null;
            double bestDistance = Double.MAX_VALUE;
            for (InfectedBody body : team.bodies()) {
                if (body.isDead() || body.controller == null) {
                    continue;
                }
                ServerPlayer candidate = server.getPlayerList().getPlayer(body.controller);
                if (candidate == null || candidate.isSpectator()
                        || candidate.getUUID().equals(spectator.getUUID())) {
                    continue;
                }
                if (!candidate.level().dimension().equals(spectator.level().dimension())) {
                    continue;
                }
                double distance = candidate.position().distanceToSqr(spectator.position());
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = candidate;
                }
            }
            if (best != null) {
                return best;
            }
        }
        return team.currentRunner();
    }

    // ================================================================= 镜像

    private static void mirror(ServerPlayer spectator, ServerPlayer runner) {
        try {
            HotbarPreferenceManager.MirrorResult pref = HotbarPreferenceManager.computeMirror(spectator, runner);
            if (pref.kind() == HotbarPreferenceManager.MirrorResult.Kind.SKIP) {
                return;
            }
            if (pref.kind() == HotbarPreferenceManager.MirrorResult.Kind.SYNC && pref.items() != null) {
                SAVED.computeIfAbsent(spectator.getUUID(), ignored -> snapshot(spectator));
                applyListToInventory(pref.items(), spectator, runner.getInventory().getSelectedSlot());
                LAST_SENT.put(spectator.getUUID(), snapshot(spectator));
                broadcast(spectator);
                return;
            }
            List<ItemStack> last = LAST_SENT.get(spectator.getUUID());
            if (last != null && same(last, spectator) && same(last, runner) && spectator.getInventory().getSelectedSlot() == runner.getInventory().getSelectedSlot()) {
                return;     // 上次同步之后双方都没变 → 不发包
            }
            SAVED.computeIfAbsent(spectator.getUUID(), ignored -> snapshot(spectator));   // 第一次镜像前先备份他自己的
            copyInventory(runner, spectator);
            LAST_SENT.put(spectator.getUUID(), snapshot(runner));
            broadcast(spectator);
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 同步旁观者物品栏失败", t);
        }
    }

    /** 旁观者通过快捷栏偏好调整自己镜像背包后，同步刷新 {@link #LAST_SENT} 缓存，避免下一 tick 误判重传。 */
    public static void recordProjectionCache(ServerPlayer spectator, List<ItemStack> items) {
        if (spectator == null || items == null) {
            return;
        }
        SAVED.computeIfAbsent(spectator.getUUID(), ignored -> snapshot(spectator));
        LAST_SENT.put(spectator.getUUID(), snapshot(spectator));
    }

    private static void applyListToInventory(List<ItemStack> src, ServerPlayer to, int selectedSlot) {
        var dst = to.getInventory();
        int size = Math.min(src.size(), dst.getContainerSize());
        for (int i = 0; i < size; i++) {
            dst.setItem(i, src.get(i).copy());
        }
        int clamped = Math.max(0, Math.min(8, selectedSlot));
        dst.setSelectedSlot(clamped);
    }

    private static void copyInventory(ServerPlayer from, ServerPlayer to) {
        var src = from.getInventory();
        var dst = to.getInventory();
        int size = Math.min(src.getContainerSize(), dst.getContainerSize());
        for (int i = 0; i < size; i++) {
            dst.setItem(i, src.getItem(i).copy());
        }
        // 当前选中的快捷栏槽位也跟一下，物品栏界面里的高亮与接力者一致
        to.getInventory().setSelectedSlot(from.getInventory().getSelectedSlot());
    }

    private static List<ItemStack> snapshot(ServerPlayer player) {
        var inv = player.getInventory();
        List<ItemStack> list = new ArrayList<>(inv.getContainerSize());
        for (int i = 0; i < inv.getContainerSize(); i++) {
            list.add(inv.getItem(i).copy());
        }
        return list;
    }

    private static boolean same(List<ItemStack> a, ServerPlayer player) {
        var b = player.getInventory();
        if (a.size() != b.getContainerSize()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!ItemStack.matches(a.get(i), b.getItem(i))) {
                return false;
            }
        }
        return true;
    }

    private static void broadcast(ServerPlayer player) {
        try {
            player.inventoryMenu.broadcastChanges();
            if (player.containerMenu != player.inventoryMenu) {
                player.containerMenu.broadcastChanges();
            }
        } catch (Throwable t) {
            RelayMod.LOGGER.debug("[RelaySurvival] 广播旁观者物品栏失败", t);
        }
    }

    // ================================================================= 还原 / 清理

    /** 把进镜像前的原始物品栏还给他。 */
    /** 把进镜像前的原始物品栏还给他（并同步给客户端）。 */
    public static void restore(ServerPlayer player) {
        if (restoreSilently(player)) {
            broadcast(player);
            RelayNetworking.sendHud(player);
        }
    }

    /**
     * 只写物品栏、不发包：掉线事件发生在 <b>Netty 线程</b>，
     * 这时必须在玩家数据存档前尽快把自己的东西写回去（发包留给主线程）。
     *
     * @return true = 确实还原了
     */
    public static boolean restoreSilently(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        List<ItemStack> saved = SAVED.remove(player.getUUID());
        LAST_SENT.remove(player.getUUID());
        HotbarPreferenceManager.clearPlayer(player.getUUID());
        if (saved == null) {
            return false;
        }
        try {
            var inv = player.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                inv.setItem(i, i < saved.size() ? saved.get(i).copy() : ItemStack.EMPTY);
            }
            return true;
        } catch (Throwable t) {
            RelayMod.LOGGER.warn("[RelaySurvival] 还原旁观者物品栏失败", t);
            return false;
        }
    }

    /** 丢掉快照（物品栏已经由交接逻辑接管，不能再还原）。 */
    private static void forget(ServerPlayer player) {
        SAVED.remove(player.getUUID());
        LAST_SENT.remove(player.getUUID());
        if (player != null) {
            HotbarPreferenceManager.clearPlayer(player.getUUID());
        }
    }

    /** 整局结束：除了"最后那位接力者"，其它人的物品栏都还原回去。 */
    public static void restoreAll(MinecraftServer server, Set<UUID> keep) {
        if (server == null) {
            reset();
            return;
        }
        Set<UUID> ids = new LinkedHashSet<>(SAVED.keySet());
        for (UUID id : ids) {
            if (keep != null && keep.contains(id)) {
                SAVED.remove(id);
                LAST_SENT.remove(id);
                continue;
            }
            restore(server.getPlayerList().getPlayer(id));
        }
        LAST_SENT.clear();
    }

    /** 调试用：现在镜像了几个人。 */
    public static int mirroredCount() {
        return SAVED.size();
    }
}
