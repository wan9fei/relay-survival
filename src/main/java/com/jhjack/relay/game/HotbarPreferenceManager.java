package com.jhjack.relay.game;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.RelayMod;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 下一位接力者「快捷栏偏好」会话管理（服务端权威）。
 *
 * <p>核心流程：
 * <ol>
 *   <li>当设置开启、且当前旁观玩家正是所属队伍的「下一个接力者」时，允许其在按 E 打开自己的
 *       {@link InventoryMenu} 后合法重排 {@code 5..45} 槽位（装备栏 / 主背包 / 快捷栏 / 副手），
 *       严格拦截 {@code THROW}、{@code CLONE}、合成格 {@code 0..4} 与屏外丢弃；</li>
 *   <li>编辑完成后把结果保存为「顺序 B」，期间若接力者物品发生新增/消耗/磨损，
 *       {@link SpectatorMirror} 会把实时物品按 {@link HotbarPreferenceMatcher} 映射后投影给下一棒；</li>
 *   <li>正式交接时在 {@link RelayRuntime} 内把交接快照按「顺序 B」智能重排并交还下一棒，随后清理会话。</li>
 * </ol>
 */
public final class HotbarPreferenceManager {

    private static final int MIN_EDITABLE_MENU_SLOT = InventoryMenu.ARMOR_SLOT_START; // 5
    private static final int MAX_EDITABLE_MENU_SLOT = InventoryMenu.SHIELD_SLOT;      // 45

    private static final class PreferenceSession {
        final UUID playerId;
        final int teamIndex;
        final UUID runnerId;
        final int turnNumber;
        final List<ItemStack> baselineA;
        List<ItemStack> preferredB;
        List<ItemStack> lastSourceSeen;
        boolean dirty;

        PreferenceSession(UUID playerId, int teamIndex, UUID runnerId, int turnNumber, List<ItemStack> baselineA) {
            this.playerId = playerId;
            this.teamIndex = teamIndex;
            this.runnerId = runnerId;
            this.turnNumber = turnNumber;
            this.baselineA = baselineA;
            this.preferredB = copyList(baselineA);
            this.lastSourceSeen = copyList(baselineA);
        }
    }

    /** 玩家 UUID → 当前有效编辑会话。 */
    private static final Map<UUID, PreferenceSession> SESSIONS = new LinkedHashMap<>();

    private HotbarPreferenceManager() {
    }

    public static void reset() {
        SESSIONS.clear();
    }

    public static void clearPlayer(UUID playerId) {
        if (playerId != null) {
            SESSIONS.remove(playerId);
        }
    }

    public static void clearForTeam(RelayRuntime team) {
        if (team == null) {
            return;
        }
        Iterator<Map.Entry<UUID, PreferenceSession>> it = SESSIONS.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().teamIndex == team.teamIndex()) {
                it.remove();
            }
        }
    }

    /** 当前这名旁观者是否处于「允许调整下一棒物品栏偏好」的资格状态（供网络鉴权与 HUD 提示共用）。 */
    public static boolean canEdit(ServerPlayer player) {
        if (player == null || player.hasDisconnected() || !player.isSpectator()) {
            return false;
        }
        RelayConfig cfg = RelayConfig.get();
        if (!cfg.hotbarPreferenceEnabled || !cfg.handoverInventory) {
            return false;
        }
        RelayGame game = RelayGame.get();
        if (!game.isRunning()) {
            return false;
        }
        RelayRuntime team = game.runtimeOf(player);
        if (team == null) {
            return false;
        }
        if (team.bodyCount > 1 && team.isInfectionSide()) {
            return false;
        }
        if (team.order().size() < 2) {
            return false;
        }
        ServerPlayer runner = team.currentRunner();
        if (runner == null || runner.getUUID().equals(player.getUUID())) {
            return false;
        }
        ServerPlayer next = team.peekNextRunner();
        return next != null && next.getUUID().equals(player.getUUID());
    }

    /** 是否已为该玩家建立过有效会话。 */
    public static boolean hasSession(UUID playerId) {
        return playerId != null && SESSIONS.containsKey(playerId);
    }

    /**
     * 鉴权旁观者的 {@link ServerboundContainerClickPacket}：仅允许合法重排本人镜像背包，
     * 严禁丢出世界、操作合成栏或复制物品。
     */
    public static boolean allowSpectatorContainerClick(ServerPlayer player, ServerboundContainerClickPacket packet) {
        if (!canEdit(player) || packet == null) {
            return false;
        }
        if (player.containerMenu != player.inventoryMenu
                || packet.containerId() != player.inventoryMenu.containerId) {
            return false;
        }
        ContainerInput input = packet.containerInput();
        if (input == null) {
            return false;
        }
        short slotNum = packet.slotNum();
        switch (input) {
            case PICKUP, QUICK_MOVE, PICKUP_ALL -> {
                if (!isEditableMenuSlot(slotNum)) {
                    return false;
                }
            }
            case SWAP -> {
                if (!isEditableMenuSlot(slotNum)) {
                    return false;
                }
                int btn = packet.buttonNum();
                if (!((btn >= 0 && btn <= 8) || btn == Inventory.SLOT_OFFHAND)) {
                    return false;
                }
            }
            case QUICK_CRAFT -> {
                if (slotNum != -999 && !isEditableMenuSlot(slotNum)) {
                    return false;
                }
            }
            default -> {
                // 拦截 THROW / CLONE 等一切会掉出世界或刷物品的操作
                return false;
            }
        }
        if (packet.changedSlots() != null) {
            for (int changedSlot : packet.changedSlots().keySet()) {
                if (!isEditableMenuSlot(changedSlot)) {
                    return false;
                }
            }
        }

        ensureSession(player);
        return true;
    }

    /** 允许点击在服务端执行完 {@code containerMenu.clicked(...)} 后的收尾与提交。 */
    public static void afterAllowedContainerClick(ServerPlayer player) {
        if (player == null) {
            return;
        }
        clearCraftSlotsSafely(player);
        commitIfIdleCursor(player);
    }

    /** 关闭物品栏（按 E / ESC）前若光标上还捏着物品，安全塞回旁观者镜像背包，绝不掉落实体。 */
    public static void sanitizeOnContainerClose(ServerPlayer player) {
        if (player == null || !player.isSpectator() || !hasSession(player.getUUID())) {
            return;
        }
        clearCraftSlotsSafely(player);
        ItemStack carried = player.containerMenu.getCarried();
        if (!carried.isEmpty()) {
            if (!placeBackInSpectatorInventory(player, carried)) {
                // 兜底也不 drop，直接回退
                RelayMod.LOGGER.debug("[RelaySurvival] 旁观者关闭物品栏时未能塞回光标物品（已忽略，不掉落）：{}",
                        player.getName().getString());
            }
            player.containerMenu.setCarried(ItemStack.EMPTY);
            commitIfIdleCursor(player);
            try {
                player.inventoryMenu.broadcastChanges();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 为 {@link SpectatorMirror} 判断并生成当前应同步给旁观者的物品列表。
     *
     * @return {@code null} 表示无需走偏好投影（按原版 {@link SpectatorMirror} 直接镜像 {@code runner}）；
     *         {@link MirrorResult#skip()} 表示玩家正在拖拽中或无需刷新；
     *         {@link MirrorResult#sync(List)} 表示需要写入的新投影物品栏。
     */
    public static MirrorResult computeMirror(ServerPlayer spectator, ServerPlayer runner) {
        if (spectator == null || runner == null) {
            return MirrorResult.passthru();
        }
        PreferenceSession session = pruneAndGetSession(spectator, runner);
        if (session == null || !session.dirty) {
            // 还未进入偏好编辑：如果玩家正在拖拽也别硬刷；否则按常规镜像
            if (!spectator.containerMenu.getCarried().isEmpty()) {
                return MirrorResult.skip();
            }
            return MirrorResult.passthru();
        }
        // 已启用偏好：拖拽途中绝不中断光标状态
        if (!spectator.containerMenu.getCarried().isEmpty()) {
            return MirrorResult.skip();
        }
        List<ItemStack> runnerNow = snapshotInventory(runner);
        boolean sourceChanged = !sameStacks(session.lastSourceSeen, runnerNow);
        if (!sourceChanged) {
            // 源端没变，由 SpectatorMirror 检查客户端是否与缓存一致即可，不重复覆写
            return MirrorResult.skip();
        }
        List<ItemStack> projected = HotbarPreferenceMatcher.applyItemStackPreference(
                session.preferredB, session.baselineA, runnerNow, spectator);
        session.lastSourceSeen = runnerNow;
        return MirrorResult.sync(projected);
    }

    /**
     * 在 {@link RelayRuntime} 正式交接前，按下一位接力者的偏好 B 重排角色快照 {@code snap}。
     */
    public static RelayRuntime.CharacterSnapshot applyOnHandover(
            RelayRuntime team,
            ServerPlayer prev,
            ServerPlayer next,
            RelayRuntime.CharacterSnapshot snap) {
        if (next == null || snap == null) {
            clearForTeam(team);
            return snap;
        }
        // 清理接收方旁观光标，避免交接瞬间遗留客户端幽灵光标物
        try {
            if (!next.containerMenu.getCarried().isEmpty()) {
                next.containerMenu.setCarried(ItemStack.EMPTY);
            }
        } catch (Throwable ignored) {
        }

        PreferenceSession session = SESSIONS.remove(next.getUUID());
        if (session == null || !session.dirty) {
            clearForTeam(team);
            return snap;
        }
        if (!RelayConfig.get().hotbarPreferenceEnabled || !RelayConfig.get().handoverInventory) {
            clearForTeam(team);
            return snap;
        }
        if (team != null && session.teamIndex != team.teamIndex()) {
            clearForTeam(team);
            return snap;
        }
        if (!snap.playerId().equals(session.runnerId)) {
            clearForTeam(team);
            return snap;
        }

        List<ItemStack> reorderedInv = HotbarPreferenceMatcher.applyItemStackPreference(
                session.preferredB, session.baselineA, snap.inventory(), next);
        List<ItemStack> updatedEquipment = rebuildEquipment(reorderedInv, snap.equipment());

        clearForTeam(team);
        RelayMod.LOGGER.info("[RelaySurvival] 已为下一棒 {} 应用快捷栏偏好（交接前源={}，第 {} 回合）",
                next.getName().getString(), snap.name(), session.turnNumber);

        return new RelayRuntime.CharacterSnapshot(
                snap.playerId(), snap.name(), snap.pos(), snap.dim(),
                reorderedInv, updatedEquipment, snap.enderChest(), snap.effects(),
                snap.respawn(), snap.respawnForced(),
                snap.selectedSlot(),
                snap.xpLevel(), snap.xpTotal(), snap.xpProgress(),
                snap.health(), snap.food(), snap.saturation(), snap.vehicle());
    }

    private static List<ItemStack> rebuildEquipment(List<ItemStack> inv, List<ItemStack> origEquipment) {
        EquipmentSlot[] slots = EquipmentSlot.values();
        List<ItemStack> out = new ArrayList<>(Math.max(slots.length, origEquipment.size()));
        for (int i = 0; i < slots.length; i++) {
            EquipmentSlot eq = slots[i];
            int invIdx = switch (eq) {
                case FEET -> 36;
                case LEGS -> 37;
                case CHEST -> 38;
                case HEAD -> 39;
                case OFFHAND -> Inventory.SLOT_OFFHAND;
                default -> -1;
            };
            if (invIdx >= 0 && invIdx < inv.size()) {
                out.add(inv.get(invIdx).copy());
            } else if (i < origEquipment.size()) {
                out.add(origEquipment.get(i).copy());
            } else {
                out.add(ItemStack.EMPTY);
            }
        }
        return out;
    }

    private static boolean isEditableMenuSlot(int menuSlot) {
        return menuSlot >= MIN_EDITABLE_MENU_SLOT && menuSlot <= MAX_EDITABLE_MENU_SLOT;
    }

    private static void ensureSession(ServerPlayer player) {
        RelayGame game = RelayGame.get();
        RelayRuntime team = game.runtimeOf(player);
        if (team == null) {
            return;
        }
        ServerPlayer runner = team.currentRunner();
        if (runner == null) {
            return;
        }
        PreferenceSession existing = SESSIONS.get(player.getUUID());
        if (existing != null && existing.teamIndex == team.teamIndex()
                && existing.runnerId.equals(runner.getUUID())
                && existing.turnNumber == team.turnNumber()) {
            return;
        }
        List<ItemStack> baseline = snapshotInventory(runner);
        SESSIONS.put(player.getUUID(), new PreferenceSession(
                player.getUUID(), team.teamIndex(), runner.getUUID(), team.turnNumber(), baseline));
    }

    private static PreferenceSession pruneAndGetSession(ServerPlayer player, ServerPlayer runner) {
        PreferenceSession session = SESSIONS.get(player.getUUID());
        if (session == null) {
            return null;
        }
        if (!canEdit(player)) {
            SESSIONS.remove(player.getUUID());
            return null;
        }
        RelayRuntime team = RelayGame.get().runtimeOf(player);
        if (team == null || session.teamIndex != team.teamIndex()
                || !session.runnerId.equals(runner.getUUID())
                || session.turnNumber != team.turnNumber()) {
            SESSIONS.remove(player.getUUID());
            return null;
        }
        return session;
    }

    private static void commitIfIdleCursor(ServerPlayer player) {
        if (!player.containerMenu.getCarried().isEmpty()) {
            return;
        }
        PreferenceSession session = SESSIONS.get(player.getUUID());
        if (session == null) {
            return;
        }
        session.preferredB = snapshotInventory(player);
        session.dirty = true;
        RelayRuntime team = RelayGame.get().runtimeOf(player);
        ServerPlayer runner = team != null ? team.currentRunner() : null;
        if (runner != null) {
            session.lastSourceSeen = snapshotInventory(runner);
        }
        SpectatorMirror.recordProjectionCache(player, session.preferredB);
    }

    private static void clearCraftSlotsSafely(ServerPlayer player) {
        try {
            player.inventoryMenu.getCraftSlots().clearContent();
            player.inventoryMenu.getResultSlot().set(ItemStack.EMPTY);
        } catch (Throwable ignored) {
        }
    }

    private static boolean placeBackInSpectatorInventory(ServerPlayer player, ItemStack stack) {
        var inv = player.getInventory();
        for (int slot : HotbarPreferenceMatcher.LEFTOVER_SLOTS) {
            if (slot < inv.getContainerSize() && inv.getItem(slot).isEmpty()
                    && HotbarPreferenceMatcher.itemStackAccess(player).canPlaceInSlot(slot, stack)) {
                inv.setItem(slot, stack.copy());
                return true;
            }
        }
        return false;
    }

    public static List<ItemStack> snapshotInventory(ServerPlayer player) {
        var inv = player.getInventory();
        int size = Math.min(HotbarPreferenceMatcher.SLOT_COUNT, inv.getContainerSize());
        List<ItemStack> list = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            list.add(inv.getItem(i).copy());
        }
        return list;
    }

    private static List<ItemStack> copyList(List<ItemStack> src) {
        List<ItemStack> out = new ArrayList<>(src.size());
        for (ItemStack s : src) {
            out.add(s == null || s.isEmpty() ? ItemStack.EMPTY : s.copy());
        }
        return out;
    }

    private static boolean sameStacks(List<ItemStack> a, List<ItemStack> b) {
        if (a == null || b == null || a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!ItemStack.matches(a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** 返回当前快捷栏偏好状态描述（/relay debug hotbarpref 用）。 */
    public static String describeStatus() {
        RelayConfig cfg = RelayConfig.get();
        StringBuilder sb = new StringBuilder();
        sb.append("开关=").append(cfg.hotbarPreferenceEnabled)
                .append(" ｜ 交接背包=").append(cfg.handoverInventory)
                .append(" ｜ 活动会话=").append(SESSIONS.size());
        for (PreferenceSession s : SESSIONS.values()) {
            sb.append(" [team=").append(s.teamIndex)
                    .append(" turn=").append(s.turnNumber)
                    .append(" dirty=").append(s.dirty).append(']');
        }
        return sb.toString();
    }

    /**
     * 服务端联调自测（/relay debug hotbarpref test）：
     * 对正在运行的团队执行真实 {@link ServerboundContainerClickPacket}（经过 Mixin）与交接验证。
     */
    public static String runLiveSelfTest(net.minecraft.server.MinecraftServer server) {
        RelayGame game = RelayGame.get();
        RelayRuntime team = game.primary();
        if (team == null || !game.isRunning() || team.order().size() < 2) {
            return "FAIL: 需要至少 2 人进行中的接力局";
        }
        ServerPlayer runner = team.currentRunner();
        ServerPlayer next = team.peekNextRunner();
        if (runner == null || next == null) {
            return "FAIL: 缺少当前或下一位接力者";
        }
        // 1) 给 runner 准备顺序 A：0=钻剑, 1=铁镐, 2=面包x8, 39=铁头盔, 40=盾牌
        var rInv = runner.getInventory();
        for (int i = 0; i < rInv.getContainerSize(); i++) {
            rInv.setItem(i, ItemStack.EMPTY);
        }
        rInv.setItem(0, new ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD));
        rInv.setItem(1, new ItemStack(net.minecraft.world.item.Items.IRON_PICKAXE));
        rInv.setItem(2, new ItemStack(net.minecraft.world.item.Items.BREAD, 8));
        rInv.setItem(39, new ItemStack(net.minecraft.world.item.Items.IRON_HELMET));
        rInv.setItem(40, new ItemStack(net.minecraft.world.item.Items.SHIELD));
        rInv.setSelectedSlot(0);

        // 2) 触发 5 tick 镜像同步，让 next 收到顺序 A
        for (int i = 0; i < 5; i++) {
            SpectatorMirror.tick(server);
        }
        if (!canEdit(next)) {
            return "FAIL: canEdit(next) 应为 true";
        }

        // 3) 通过真实 packet handler 校验非法操作必须被拒绝（THROW / 合成格 slot 1 / 非下一棒）
        var emptyChanged = new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<net.minecraft.network.HashedStack>();
        var throwPkt = new ServerboundContainerClickPacket(
                0, next.inventoryMenu.getStateId(), (short) 36, (byte) 0,
                ContainerInput.THROW, emptyChanged, net.minecraft.network.HashedStack.EMPTY);
        if (allowSpectatorContainerClick(next, throwPkt)) {
            return "FAIL: THROW 竟然没有被拦截";
        }
        var craftPkt = new ServerboundContainerClickPacket(
                0, next.inventoryMenu.getStateId(), (short) 1, (byte) 0,
                ContainerInput.PICKUP, emptyChanged, net.minecraft.network.HashedStack.EMPTY);
        if (allowSpectatorContainerClick(next, craftPkt)) {
            return "FAIL: 合成格竟然没有被拦截";
        }
        for (UUID id : team.order()) {
            ServerPlayer other = server.getPlayerList().getPlayer(id);
            if (other != null && !other.getUUID().equals(runner.getUUID())
                    && !other.getUUID().equals(next.getUUID()) && canEdit(other)) {
                return "FAIL: 非下一棒旁观者 " + other.getName().getString() + " 被误判为可编辑";
            }
        }

        // 4) 发送真实包：交换 menu slot 36 (inv 0) 与 hotbar 1 (inv 1)：剑 <-> 镐
        //    交换 menu slot 38 (inv 2) 与副手 40：面包 <-> 盾牌
        var swapSwordPick = new ServerboundContainerClickPacket(
                0, next.inventoryMenu.getStateId(), (short) 36, (byte) 1,
                ContainerInput.SWAP, emptyChanged, net.minecraft.network.HashedStack.EMPTY);
        next.connection.handleContainerClick(swapSwordPick);
        var swapBreadShield = new ServerboundContainerClickPacket(
                0, next.inventoryMenu.getStateId(), (short) 38, (byte) 40,
                ContainerInput.SWAP, emptyChanged, net.minecraft.network.HashedStack.EMPTY);
        next.connection.handleContainerClick(swapBreadShield);

        PreferenceSession s = SESSIONS.get(next.getUUID());
        if (s == null || !s.dirty) {
            return "FAIL: 点击后未形成偏好会话";
        }

        // 5) 调整期间 runner 状态变化：铁镐掉耐久 50、吃掉 3 个面包（剩 5）、捡到 12 个圆石在 slot 4
        ItemStack pick = rInv.getItem(1);
        pick.setDamageValue(50);
        rInv.getItem(2).setCount(5);
        rInv.setItem(4, new ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 12));

        // 6) 执行交接 -> next 成为接力者
        game.skipTurn(-1);

        var nInv = next.getInventory();
        String s0 = nInv.getItem(0).typeHolder().getRegisteredName() + ":" + nInv.getItem(0).getDamageValue();
        String s1 = nInv.getItem(1).typeHolder().getRegisteredName();
        String s2 = nInv.getItem(2).typeHolder().getRegisteredName();
        String s39 = nInv.getItem(39).typeHolder().getRegisteredName();
        String s40 = nInv.getItem(40).typeHolder().getRegisteredName() + "x" + nInv.getItem(40).getCount();
        String s9 = nInv.getItem(9).typeHolder().getRegisteredName() + "x" + nInv.getItem(9).getCount();

        boolean ok = s0.equals("minecraft:iron_pickaxe:50")
                && s1.equals("minecraft:diamond_sword")
                && s2.equals("minecraft:shield")
                && s39.equals("minecraft:iron_helmet")
                && s40.equals("minecraft:breadx5")
                && s9.equals("minecraft:cobblestonex12")
                && SESSIONS.isEmpty();
        return (ok ? "PASS" : "FAIL")
                + " next=" + next.getName().getString()
                + " [0]=" + s0 + " [1]=" + s1 + " [2]=" + s2
                + " [39]=" + s39 + " [40]=" + s40 + " [9]=" + s9;
    }

    public record MirrorResult(Kind kind, List<ItemStack> items) {
        public enum Kind {
            PASSTHRU,
            SKIP,
            SYNC
        }

        public static MirrorResult passthru() {
            return new MirrorResult(Kind.PASSTHRU, null);
        }

        public static MirrorResult skip() {
            return new MirrorResult(Kind.SKIP, null);
        }

        public static MirrorResult sync(List<ItemStack> items) {
            return new MirrorResult(Kind.SYNC, items);
        }
    }
}
