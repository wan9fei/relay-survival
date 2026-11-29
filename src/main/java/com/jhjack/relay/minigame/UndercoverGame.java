package com.jhjack.relay.minigame;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.RelayMod;
import com.jhjack.relay.game.RelayGame;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 旁观小游戏：谁是卧底。
 *
 * <p>规则（简化版）：
 * <ol>
 *   <li>主持人（发起者）规定"平民词 / 卧底词 / 卧底数量"（卧底数必须小于参与人数的 50%）；</li>
 *   <li>其他观众点击聊天栏按钮加入；</li>
 *   <li>按**接力队列顺序**轮流用一句话描述自己的词（用 {@code /relayspy desc <描述>}，聊天栏有便捷按钮）；</li>
 *   <li>一轮描述结束后投票，得票最多者出局；</li>
 *   <li>若出局者是卧底，**所有卧底共享一次猜词机会**：猜中平民词则卧底胜；</li>
 *   <li>平民胜：卧底全部出局且猜词失败；卧底胜：卧底人数 ≥ 平民人数，或猜词成功。</li>
 * </ol>
 *
 * <p>参与条件：**旁观模式**且"距离自己的接力回合 ≥ {@code minigameMinEtaSeconds}"（默认 20 分钟），
 * 防止马上要接力的人被小游戏耽误。
 */
public final class UndercoverGame {

    public enum Phase {IDLE, JOINING, DESCRIBING, VOTING, GUESSING, ENDED}

    private static final UndercoverGame INSTANCE = new UndercoverGame();

    public static UndercoverGame get() {
        return INSTANCE;
    }

    private MinecraftServer server;
    private Phase phase = Phase.IDLE;

    private UUID hostId;
    private String hostName = "";
    private String civilianWord = "";
    private String undercoverWord = "";
    private int undercoverCount;

    /** 参与者（不含主持人），按加入顺序。 */
    private final List<UUID> joined = new ArrayList<>();
    private final Map<UUID, String> names = new LinkedHashMap<>();
    private final Set<UUID> undercovers = new HashSet<>();
    private final Set<UUID> alive = new LinkedHashSet<>();

    /** 本轮的描述顺序（按接力队列顺序排序）。 */
    private final List<UUID> describeOrder = new ArrayList<>();
    private int describeIndex;
    /** 本轮已提交的描述：玩家 → 描述。 */
    private final Map<UUID, String> descriptions = new LinkedHashMap<>();

    /** 本轮投票：投票人 → 被投人。 */
    private final Map<UUID, UUID> votes = new HashMap<>();
    private int round;

    private UndercoverGame() {
    }

    // ================================================================= 查询

    public Phase phase() {
        return phase;
    }

    public boolean isActive() {
        return phase != Phase.IDLE && phase != Phase.ENDED;
    }

    public String hostName() {
        return hostName;
    }

    public List<UUID> participants() {
        return List.copyOf(joined);
    }

    public int undercoverCount() {
        return undercoverCount;
    }

    public int round() {
        return round;
    }

    public UUID currentDescriber() {
        if (phase != Phase.DESCRIBING || describeIndex < 0 || describeIndex >= describeOrder.size()) {
            return null;
        }
        return describeOrder.get(describeIndex);
    }

    /** 参与资格：旁观模式 + 距离自己接力 ≥ 配置分钟数（不在接力队列里也算合格）。 */
    public boolean eligible(ServerPlayer player) {
        if (player == null || !player.isSpectator()) {
            return false;
        }
        if (RelayGame.get().isInQueue(player)) {
            int[] ahead = RelayGame.get().queueAheadFor(player);
            int eta = ahead[1];
            if (eta >= 0 && eta < RelayConfig.get().minigameMinEtaSeconds) {
                return false;
            }
        }
        return true;
    }

    public String statusLine() {
        return switch (phase) {
            case IDLE -> "没有进行中的谁是卧底";
            case JOINING -> "报名中：主持人 " + hostName + "，已加入 " + joined.size()
                    + " 人（平民词/卧底词已设定，卧底 " + undercoverCount + " 人）";
            case DESCRIBING -> "第 " + round + " 轮描述中：" + nameOf(currentDescriber()) + " 正在描述";
            case VOTING -> "第 " + round + " 轮投票中，已投 " + votes.size() + "/" + alive.size();
            case GUESSING -> "卧底被投出，等待卧底猜词（共享一次机会）";
            case ENDED -> "上一局已结束";
        };
    }

    private String nameOf(UUID id) {
        if (id == null) {
            return "?";
        }
        ServerPlayer p = server != null ? server.getPlayerList().getPlayer(id) : null;
        return p != null ? p.getName().getString() : names.getOrDefault(id, "?");
    }

    // ================================================================= 主持流程

    /** 主持人发起（不带词）：/relayspy start —— 先开报名，人齐后再由 begin 定词。 */
    public boolean start(ServerPlayer host) {
        if (server == null || host == null) {
            return false;
        }
        if (isActive()) {
            host.sendSystemMessage(Component.literal("已经有一局谁是卧底在进行中").withStyle(ChatFormatting.RED));
            return false;
        }
        this.hostId = host.getUUID();
        this.hostName = host.getName().getString();
        this.civilianWord = "";
        this.undercoverWord = "";
        this.undercoverCount = 1;
        this.joined.clear();
        this.names.clear();
        this.undercovers.clear();
        this.alive.clear();
        this.descriptions.clear();
        this.votes.clear();
        this.round = 0;
        this.phase = Phase.JOINING;

        RelayMod.LOGGER.info("[RelaySurvival] 谁是卧底：{} 发起报名", hostName);
        broadcastToEligible(Component.literal("🎭 " + hostName + " 发起了「谁是卧底」！")
                .withStyle(ChatFormatting.LIGHT_PURPLE));
        broadcastJoinButton();
        host.sendSystemMessage(Component.literal("你是主持人：等大家加入后，用 ").withStyle(ChatFormatting.GRAY)
                .append(Component.literal("/relayspy begin <平民词> <卧底词> <卧底数>").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal(" 发词开局").withStyle(ChatFormatting.GRAY)));
        return true;
    }

    private void broadcastJoinButton() {
        Component message = Component.literal("点这里加入：").withStyle(ChatFormatting.GRAY)
                .append(Component.literal("[加入谁是卧底]").withStyle(Style.EMPTY
                        .withColor(ChatFormatting.AQUA).withBold(true)
                        .withClickEvent(new ClickEvent.RunCommand("/relayspy join"))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal(
                                "需要是旁观模式，且距离自己接力 ≥ "
                                        + (RelayConfig.get().minigameMinEtaSeconds / 60) + " 分钟")))));
        broadcastToEligible(message, hostId);   // 主持人自己不需要收到"加入"消息
    }

    public boolean join(ServerPlayer player) {
        if (phase != Phase.JOINING) {
            player.sendSystemMessage(Component.literal("现在不是报名阶段").withStyle(ChatFormatting.RED));
            return false;
        }
        if (player.getUUID().equals(hostId)) {
            player.sendSystemMessage(Component.literal("主持人不能参赛（你知道两个词）").withStyle(ChatFormatting.RED));
            return false;
        }
        if (joined.contains(player.getUUID())) {
            player.sendSystemMessage(Component.literal("你已经加入了").withStyle(ChatFormatting.GRAY));
            return false;
        }
        if (!eligible(player)) {
            player.sendSystemMessage(Component.literal("你暂时不能参加：需要是旁观模式，且距离你的接力回合至少 "
                    + (RelayConfig.get().minigameMinEtaSeconds / 60) + " 分钟")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        joined.add(player.getUUID());
        names.put(player.getUUID(), player.getName().getString());
        player.sendSystemMessage(Component.literal("已加入「谁是卧底」，当前 " + joined.size() + " 人")
                .withStyle(ChatFormatting.GREEN));
        broadcastToPlayers(Component.literal("🎭 " + player.getName().getString() + " 加入了（"
                + joined.size() + " 人）").withStyle(ChatFormatting.GRAY));
        return true;
    }

    /** 主持人开局并发词：/relayspy begin &lt;平民词&gt; &lt;卧底词&gt; &lt;卧底数&gt; */
    public boolean begin(ServerPlayer host, String civilian, String undercover, int spies) {
        if (phase != Phase.JOINING) {
            host.sendSystemMessage(Component.literal("当前不能开始").withStyle(ChatFormatting.RED));
            return false;
        }
        if (!host.getUUID().equals(hostId)) {
            host.sendSystemMessage(Component.literal("只有主持人可以开始").withStyle(ChatFormatting.RED));
            return false;
        }
        if (joined.size() < 3) {
            host.sendSystemMessage(Component.literal("至少 3 人才能开始（当前 " + joined.size() + " 人）")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (civilian == null || civilian.isBlank() || undercover == null || undercover.isBlank()) {
            host.sendSystemMessage(Component.literal("平民词/卧底词不能为空").withStyle(ChatFormatting.RED));
            return false;
        }
        if (civilian.equalsIgnoreCase(undercover)) {
            host.sendSystemMessage(Component.literal("两个词不能相同").withStyle(ChatFormatting.RED));
            return false;
        }
        if (spies < 1 || spies * 2 >= joined.size()) {
            host.sendSystemMessage(Component.literal("卧底数量必须 ≥1 且小于参与人数的一半（当前 "
                    + joined.size() + " 人）").withStyle(ChatFormatting.RED));
            return false;
        }
        this.civilianWord = civilian.trim();
        this.undercoverWord = undercover.trim();
        this.undercoverCount = spies;

        // 随机指定卧底
        undercovers.clear();
        List<UUID> pool = new ArrayList<>(joined);
        java.util.Collections.shuffle(pool);
        for (int i = 0; i < undercoverCount && i < pool.size(); i++) {
            undercovers.add(pool.get(i));
        }
        alive.clear();
        alive.addAll(joined);

        for (UUID id : joined) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null) {
                continue;
            }
            boolean spy = undercovers.contains(id);
            p.sendSystemMessage(Component.literal("你的词是：").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(spy ? undercoverWord : civilianWord)
                            .withStyle(spy ? ChatFormatting.RED : ChatFormatting.GREEN, ChatFormatting.BOLD)));
        }
        broadcastToPlayers(Component.literal("🎭 游戏开始！共 " + joined.size() + " 人，其中卧底 "
                + undercoverCount + " 人，平民 " + (joined.size() - undercoverCount) + " 人。")
                .withStyle(ChatFormatting.LIGHT_PURPLE));
        startRound();
        return true;
    }

    // ================================================================= 描述阶段

    private void startRound() {
        round++;
        descriptions.clear();
        votes.clear();
        describeOrder.clear();
        describeOrder.addAll(alive);
        // 按接力队列顺序描述（队列内按队列位置，非队列玩家排后面）
        RelayGame game = RelayGame.get();
        describeOrder.sort(Comparator.comparingInt(id -> {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null && game.isInQueue(p)) {
                int[] ahead = game.queueAheadFor(p);
                return ahead[0] >= 0 ? ahead[0] : 999;
            }
            return 1000;
        }));
        describeIndex = 0;
        phase = Phase.DESCRIBING;
        broadcastToPlayers(Component.literal("—— 第 " + round + " 轮：按顺序描述你的词 ——")
                .withStyle(ChatFormatting.GOLD));
        promptDescriber();
    }

    private void promptDescriber() {
        while (describeIndex < describeOrder.size() && !alive.contains(describeOrder.get(describeIndex))) {
            describeIndex++;
        }
        if (describeIndex >= describeOrder.size()) {
            startVoting();
            return;
        }
        UUID id = describeOrder.get(describeIndex);
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        Component prompt = Component.literal("轮到你描述了 ").withStyle(ChatFormatting.YELLOW)
                .append(Component.literal("[" + nameOf(id) + "]").withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" → 点这里填入指令，然后只写你的描述：").withStyle(ChatFormatting.GRAY))
                .append(Component.literal("[我要描述]").withStyle(Style.EMPTY
                        .withColor(ChatFormatting.AQUA).withBold(true)
                        .withClickEvent(new ClickEvent.SuggestCommand("/relayspy desc "))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("会把 /relayspy desc  填进聊天框")))));
        broadcastToPlayers(prompt);
        if (p != null) {
            p.sendSystemMessage(Component.literal("（挂机不描述时，由主持人用 /relayspy skip 跳过）")
                    .withStyle(ChatFormatting.DARK_GRAY));
        }
    }

    /** 主持人跳过当前描述者（用于挂机玩家）。 */
    public boolean skip(ServerPlayer actor) {
        if (phase != Phase.DESCRIBING) {
            actor.sendSystemMessage(Component.literal("现在不是描述阶段").withStyle(ChatFormatting.RED));
            return false;
        }
        UUID current = currentDescriber();
        if (!actor.getUUID().equals(hostId) && (current == null || !current.equals(actor.getUUID()))) {
            actor.sendSystemMessage(Component.literal("只有主持人（或本人）可以跳过描述").withStyle(ChatFormatting.RED));
            return false;
        }
        broadcastToPlayers(Component.literal(nameOf(current) + " 的描述被跳过")
                .withStyle(ChatFormatting.DARK_GRAY));
        describeIndex++;
        promptDescriber();
        return true;
    }

    /** 主持人把某人移出对局（挂机/捣乱）。 */
    public boolean kick(ServerPlayer actor, ServerPlayer target) {
        if (!isActive()) {
            actor.sendSystemMessage(Component.literal("没有进行中的游戏").withStyle(ChatFormatting.RED));
            return false;
        }
        if (!actor.getUUID().equals(hostId)) {
            actor.sendSystemMessage(Component.literal("只有主持人可以移出玩家").withStyle(ChatFormatting.RED));
            return false;
        }
        if (target == null || !joined.contains(target.getUUID())) {
            actor.sendSystemMessage(Component.literal("该玩家不在对局中").withStyle(ChatFormatting.RED));
            return false;
        }
        UUID id = target.getUUID();
        joined.remove(id);
        alive.remove(id);
        undercovers.remove(id);
        descriptions.remove(id);
        votes.remove(id);
        names.put(id, target.getName().getString());
        broadcastToPlayers(Component.literal("🎭 " + target.getName().getString() + " 被主持人移出对局")
                .withStyle(ChatFormatting.GRAY));
        if (phase == Phase.DESCRIBING && id.equals(currentDescriber())) {
            describeIndex++;
            promptDescriber();
        } else if (phase == Phase.VOTING && !alive.isEmpty() && votes.size() >= alive.size()) {
            tallyVotes();
        } else if (alive.isEmpty()) {
            end("所有人都已离开");
        }
        return true;
    }

    /** /relayspy desc &lt;描述&gt; */
    public boolean describe(ServerPlayer player, String text) {
        if (phase != Phase.DESCRIBING) {
            player.sendSystemMessage(Component.literal("现在不是描述阶段").withStyle(ChatFormatting.RED));
            return false;
        }
        UUID current = currentDescriber();
        if (current == null || !current.equals(player.getUUID())) {
            player.sendSystemMessage(Component.literal("还没轮到你").withStyle(ChatFormatting.RED));
            return false;
        }
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) {
            player.sendSystemMessage(Component.literal("描述不能为空").withStyle(ChatFormatting.RED));
            return false;
        }
        if (trimmed.length() > 60) {
            trimmed = trimmed.substring(0, 60);
        }
        descriptions.put(player.getUUID(), trimmed);
        broadcastToPlayers(Component.literal(nameOf(player.getUUID()) + "：").withStyle(ChatFormatting.WHITE)
                .append(Component.literal(trimmed).withStyle(ChatFormatting.YELLOW)));
        describeIndex++;
        promptDescriber();
        return true;
    }

    // ================================================================= 投票阶段

    private void startVoting() {
        phase = Phase.VOTING;
        votes.clear();
        broadcastToPlayers(Component.literal("—— 第 " + round + " 轮描述结束，开始投票 ——")
                .withStyle(ChatFormatting.GOLD));
        for (UUID voter : alive) {
            ServerPlayer p = server.getPlayerList().getPlayer(voter);
            if (p == null) {
                continue;
            }
            Component line = Component.literal("投票（选一个）：").withStyle(ChatFormatting.GRAY);
            for (UUID target : alive) {
                if (target.equals(voter)) {
                    continue;
                }
                line = line.copy().append(Component.literal(" [" + nameOf(target) + "]").withStyle(Style.EMPTY
                        .withColor(ChatFormatting.RED)
                        .withClickEvent(new ClickEvent.RunCommand("/relayspy vote " + nameOf(target)))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("投 " + nameOf(target))))));
            }
            p.sendSystemMessage(line);
        }
    }

    /** /relayspy vote &lt;玩家名&gt; */
    public boolean vote(ServerPlayer voter, String targetName) {
        if (phase != Phase.VOTING) {
            voter.sendSystemMessage(Component.literal("现在不是投票阶段").withStyle(ChatFormatting.RED));
            return false;
        }
        if (!alive.contains(voter.getUUID())) {
            voter.sendSystemMessage(Component.literal("你已出局").withStyle(ChatFormatting.RED));
            return false;
        }
        UUID target = null;
        for (UUID id : alive) {
            if (nameOf(id).equalsIgnoreCase(targetName)) {
                target = id;
                break;
            }
        }
        if (target == null) {
            voter.sendSystemMessage(Component.literal("没有这名玩家：" + targetName).withStyle(ChatFormatting.RED));
            return false;
        }
        if (target.equals(voter.getUUID())) {
            voter.sendSystemMessage(Component.literal("不能投自己").withStyle(ChatFormatting.RED));
            return false;
        }
        votes.put(voter.getUUID(), target);
        voter.sendSystemMessage(Component.literal("你投给了 " + nameOf(target)).withStyle(ChatFormatting.GRAY));
        if (votes.size() >= alive.size()) {
            tallyVotes();
        }
        return true;
    }

    private void tallyVotes() {
        Map<UUID, Integer> counts = new HashMap<>();
        for (UUID target : votes.values()) {
            counts.merge(target, 1, Integer::sum);
        }
        int max = 0;
        for (int c : counts.values()) {
            max = Math.max(max, c);
        }
        List<UUID> top = new ArrayList<>();
        for (Map.Entry<UUID, Integer> e : counts.entrySet()) {
            if (e.getValue() == max) {
                top.add(e.getKey());
            }
        }
        if (top.size() != 1) {
            broadcastToPlayers(Component.literal("平票（" + max + " 票），本轮无人出局，进入下一轮描述")
                    .withStyle(ChatFormatting.YELLOW));
            startRound();
            return;
        }
        UUID out = top.get(0);
        boolean wasUndercover = undercovers.contains(out);
        alive.remove(out);
        broadcastToPlayers(Component.literal("投票结果：").withStyle(ChatFormatting.GOLD)
                .append(Component.literal(nameOf(out)).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" 出局，身份是 ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(wasUndercover ? "卧底！" : "平民")
                        .withStyle(wasUndercover ? ChatFormatting.RED : ChatFormatting.GREEN)));
        if (wasUndercover) {
            long remainingSpies = undercovers.stream().filter(alive::contains).count();
            if (remainingSpies == 0) {
                phase = Phase.GUESSING;
                broadcastToPlayers(Component.literal("卧底全部出局！所有卧底共享一次猜词机会：猜中平民词即可翻盘")
                        .withStyle(ChatFormatting.LIGHT_PURPLE));
                ServerPlayer outPlayer = server.getPlayerList().getPlayer(out);
                if (outPlayer != null) {
                    outPlayer.sendSystemMessage(Component.literal("请猜平民词：").withStyle(ChatFormatting.GRAY)
                            .append(Component.literal("[我要猜词]").withStyle(Style.EMPTY
                                    .withColor(ChatFormatting.AQUA).withBold(true)
                                    .withClickEvent(new ClickEvent.SuggestCommand("/relayspy guess "))
                                    .withHoverEvent(new HoverEvent.ShowText(Component.literal("填入 /relayspy guess  再写你的答案"))))));
                }
                return;
            }
        }
        checkWinOrContinue();
    }

    // ================================================================= 猜词 / 结束

    /** 卧底猜词（共享一次机会，由被投出的卧底代表提交）。 */
    public boolean guess(ServerPlayer player, String word) {
        if (phase != Phase.GUESSING) {
            player.sendSystemMessage(Component.literal("现在不是猜词阶段").withStyle(ChatFormatting.RED));
            return false;
        }
        String guess = word == null ? "" : word.trim();
        boolean correct = guess.equalsIgnoreCase(civilianWord);
        broadcastToPlayers(Component.literal("卧底猜词：").withStyle(ChatFormatting.GOLD)
                .append(Component.literal(guess).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(correct ? " ✔ 猜中了！" : " ✘ 没猜中").withStyle(
                        correct ? ChatFormatting.RED : ChatFormatting.GREEN)));
        if (correct) {
            end("卧底猜中平民词（" + civilianWord + "），卧底获胜！");
        } else {
            end("卧底猜错，平民获胜！（平民词：" + civilianWord + "，卧底词：" + undercoverWord + "）");
        }
        return true;
    }

    private void checkWinOrContinue() {
        long spies = undercovers.stream().filter(alive::contains).count();
        long civils = alive.size() - spies;
        if (spies == 0) {
            end("卧底全部出局，平民获胜！（平民词：" + civilianWord + "，卧底词：" + undercoverWord + "）");
            return;
        }
        if (spies >= civils) {
            end("卧底人数已不少于平民，卧底获胜！（平民词：" + civilianWord + "，卧底词：" + undercoverWord + "）");
            return;
        }
        startRound();
    }

    public void stopByHost(ServerPlayer player, String reason) {
        if (!isActive()) {
            player.sendSystemMessage(Component.literal("没有进行中的游戏").withStyle(ChatFormatting.RED));
            return;
        }
        if (!player.getUUID().equals(hostId)) {
            player.sendSystemMessage(Component.literal("只有主持人可以结束").withStyle(ChatFormatting.RED));
            return;
        }
        end("主持人结束了游戏（" + reason + "）");
    }

    private void end(String message) {
        phase = Phase.ENDED;
        broadcastToPlayers(Component.literal("🎭 " + message).withStyle(ChatFormatting.LIGHT_PURPLE));
        RelayMod.LOGGER.info("[RelaySurvival] 谁是卧底结束：{}", message);
        // 结束后回到 IDLE，方便下一局
        phase = Phase.IDLE;
    }

    // ================================================================= Tick

    public void tick(MinecraftServer server) {
        this.server = server;
        if (!isActive()) {
            return;
        }
        // 资格复核：轮到接力 / 不再是旁观 / 离线 → 自动退出小游戏，不耽误正事
        for (UUID id : new ArrayList<>(joined)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null && eligible(p)) {
                continue;
            }
            joined.remove(id);
            alive.remove(id);
            undercovers.remove(id);
            descriptions.remove(id);
            votes.remove(id);
            broadcastToPlayers(Component.literal("🎭 " + nameOf(id) + " 即将接力或已不在旁观，自动退出小游戏")
                    .withStyle(ChatFormatting.GRAY));
            if (phase == Phase.DESCRIBING && id.equals(currentDescriber())) {
                describeIndex++;
                promptDescriber();
                return;
            }
            if (alive.isEmpty()) {
                end("所有人都退出了");
                return;
            }
            if (phase == Phase.VOTING && votes.size() >= alive.size()) {
                tallyVotes();
                return;
            }
        }
        // 主持人离线或即将接力 → 结束本局
        ServerPlayer host = hostId != null ? server.getPlayerList().getPlayer(hostId) : null;
        if (host == null || !eligible(host)) {
            end(host == null ? "主持人离线" : "主持人即将接力");
            return;
        }
        if (phase != Phase.DESCRIBING) {
            return;
        }
        // 描述没有超时；挂机玩家由主持人 /relayspy skip 跳过
    }

    // ================================================================= 广播

    /** 发给所有参与者 + 主持人。 */
    private void broadcastToPlayers(Component message) {
        Set<UUID> targets = new LinkedHashSet<>(joined);
        if (hostId != null) {
            targets.add(hostId);
        }
        for (UUID id : targets) {
            ServerPlayer p = server != null ? server.getPlayerList().getPlayer(id) : null;
            if (p != null) {
                p.sendSystemMessage(message);
            }
        }
        RelayMod.LOGGER.info("[RelaySurvival][卧底] {}", message.getString());
    }

    /** 发给所有"有资格参加"的旁观者（报名阶段的招募）；可排除若干玩家（例如主持人）。 */
    private void broadcastToEligible(Component message, java.util.UUID... exclude) {
        if (server == null) {
            return;
        }
        java.util.Set<java.util.UUID> skip = java.util.Set.of(exclude);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (skip.contains(p.getUUID())) {
                continue;
            }
            if (eligible(p)) {
                p.sendSystemMessage(message);
            }
        }
        RelayMod.LOGGER.info("[RelaySurvival][卧底] {}", message.getString());
    }
}
