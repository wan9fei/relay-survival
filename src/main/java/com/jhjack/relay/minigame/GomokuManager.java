package com.jhjack.relay.minigame;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.RelayMod;
import com.jhjack.relay.game.RelayGame;
import com.jhjack.relay.net.RelayGomokuPayload;
import com.jhjack.relay.net.RelayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 旁观小游戏：五子棋（**多桌并行**）。
 *
 * <p>流程：任意旁观者 {@code /relaygomoku start} 开一桌 → 其他人在聊天栏点按钮加入 → 两人坐满即开局
 * （先加入者执黑先行）→ 之后进入的人只能观战。棋盘显示在**物品栏界面**上（按 E 打开），点格子落子。
 *
 * <p>参与/观战同样要求"旁观模式 + 距离自己接力 ≥ {@code minigameMinEtaSeconds}"。
 */
public final class GomokuManager {

    public static final int SIZE = 15;
    private static final int EMPTY = 0, BLACK = 1, WHITE = 2;

    /** 一桌棋局。 */
    public static final class Game {
        final int id;
        UUID host;
        UUID black;
        UUID white;
        final Set<UUID> watchers = new LinkedHashSet<>();
        final byte[] board = new byte[SIZE * SIZE];
        int turn = BLACK;
        int lastRow = -1;
        int lastCol = -1;
        boolean finished;
        String result = "";

        Game(int id) {
            this.id = id;
        }

        boolean started() {
            return black != null && white != null;
        }

        boolean involves(UUID id) {
            return id != null && (id.equals(black) || id.equals(white) || watchers.contains(id));
        }

        int colorOf(UUID id) {
            if (id == null) {
                return 0;
            }
            if (id.equals(black)) {
                return BLACK;
            }
            if (id.equals(white)) {
                return WHITE;
            }
            return 0;
        }
    }

    private static final GomokuManager INSTANCE = new GomokuManager();

    public static GomokuManager get() {
        return INSTANCE;
    }

    private final Map<Integer, Game> games = new LinkedHashMap<>();
    private int nextId = 1;
    private MinecraftServer server;

    private GomokuManager() {
    }

    public void tick(MinecraftServer server) {
        this.server = server;
        // 桌子里的人离线/轮到接力 → 自动退出
        for (Game game : new ArrayList<>(games.values())) {
            for (UUID id : new ArrayList<>(game.watchers)) {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p == null || !eligible(p)) {
                    game.watchers.remove(id);
                }
            }
            for (UUID id : new ArrayList<>(List.of(game.black == null ? new UUID(0, 0) : game.black,
                    game.white == null ? new UUID(0, 0) : game.white))) {
                if (id.equals(new UUID(0, 0))) {
                    continue;
                }
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p == null || !eligible(p)) {
                    boolean wasBlack = id.equals(game.black);
                    if (wasBlack) {
                        game.black = null;
                    } else {
                        game.white = null;
                    }
                    if (game.started()) {
                        continue;
                    }
                    if (!game.finished) {
                        game.finished = true;
                        game.result = "有玩家离开（即将接力或掉线），本桌结束";
                        broadcast(game, Component.literal("♟ " + game.result).withStyle(ChatFormatting.GRAY));
                    }
                    sync(game);
                }
            }
        }
        games.entrySet().removeIf(e -> e.getValue().finished && e.getValue().watchers.isEmpty()
                && e.getValue().black == null && e.getValue().white == null);
    }

    public boolean eligible(ServerPlayer player) {
        if (player == null || !player.isSpectator()) {
            return false;
        }
        if (RelayGame.get().isInQueue(player)) {
            int[] ahead = RelayGame.get().queueAheadFor(player);
            if (ahead[1] >= 0 && ahead[1] < RelayConfig.get().minigameMinEtaSeconds) {
                return false;
            }
        }
        return true;
    }

    // ================================================================= 指令入口

    /** /relaygomoku start */
    public boolean create(ServerPlayer host) {
        if (!eligible(host)) {
            host.sendSystemMessage(Component.literal("需要是旁观模式，且距离你的接力回合至少 "
                    + (RelayConfig.get().minigameMinEtaSeconds / 60) + " 分钟").withStyle(ChatFormatting.RED));
            return false;
        }
        Game game = new Game(nextId++);
        game.host = host.getUUID();
        game.black = host.getUUID();
        games.put(game.id, game);
        host.sendSystemMessage(Component.literal("♟ 你开了第 " + game.id + " 桌五子棋（你执黑先行），等人加入")
                .withStyle(ChatFormatting.GREEN));
        broadcastToEligible(Component.literal("♟ " + host.getName().getString() + " 开了第 " + game.id
                        + " 桌五子棋，缺一位对手：").withStyle(ChatFormatting.AQUA)
                .append(Component.literal("[加入第 " + game.id + " 桌]").withStyle(Style.EMPTY
                        .withColor(ChatFormatting.GREEN).withBold(true)
                        .withClickEvent(new ClickEvent.RunCommand("/relaygomoku join " + game.id))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("坐白棋"))) ))
                .append(Component.literal("  ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal("[观战]").withStyle(Style.EMPTY
                        .withColor(ChatFormatting.GRAY)
                        .withClickEvent(new ClickEvent.RunCommand("/relaygomoku watch " + game.id))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("按 E 打开物品栏看棋盘"))))));
        sync(game);
        return true;
    }

    /** /relaygomoku join &lt;id&gt; */
    public boolean join(ServerPlayer player, int id) {
        Game game = games.get(id);
        if (game == null) {
            player.sendSystemMessage(Component.literal("没有第 " + id + " 桌").withStyle(ChatFormatting.RED));
            return false;
        }
        if (!eligible(player)) {
            player.sendSystemMessage(Component.literal("你现在不能参赛：需要旁观模式且距离接力 ≥ "
                    + (RelayConfig.get().minigameMinEtaSeconds / 60) + " 分钟").withStyle(ChatFormatting.RED));
            return false;
        }
        if (game.involves(player.getUUID())) {
            player.sendSystemMessage(Component.literal("你已经在这桌了").withStyle(ChatFormatting.GRAY));
            sync(game);
            return false;
        }
        if (game.started() || game.finished) {
            game.watchers.add(player.getUUID());
            player.sendSystemMessage(Component.literal("这桌已开局，你以观战身份加入（按 E 看棋盘）")
                    .withStyle(ChatFormatting.GRAY));
            sync(game);
            return true;
        }
        game.white = player.getUUID();
        broadcast(game, Component.literal("♟ 第 " + id + " 桌开局：")
                .withStyle(ChatFormatting.GOLD)
                .append(nameOf(game.black)).append(Component.literal("（黑） vs ").withStyle(ChatFormatting.GRAY))
                .append(nameOf(game.white)).append(Component.literal("（白）").withStyle(ChatFormatting.GRAY))
                .append(Component.literal("  按 E 打开物品栏落子").withStyle(ChatFormatting.DARK_GRAY)));
        sync(game);
        return true;
    }

    /** /relaygomoku watch &lt;id&gt; */
    public boolean watch(ServerPlayer player, int id) {
        Game game = games.get(id);
        if (game == null) {
            player.sendSystemMessage(Component.literal("没有第 " + id + " 桌").withStyle(ChatFormatting.RED));
            return false;
        }
        if (!eligible(player)) {
            player.sendSystemMessage(Component.literal("你现在不能观战：需要旁观模式且距离接力 ≥ "
                    + (RelayConfig.get().minigameMinEtaSeconds / 60) + " 分钟").withStyle(ChatFormatting.RED));
            return false;
        }
        if (game.colorOf(player.getUUID()) != 0) {
            player.sendSystemMessage(Component.literal("你是这桌的对局者").withStyle(ChatFormatting.GRAY));
            sync(game);
            return true;
        }
        game.watchers.add(player.getUUID());
        player.sendSystemMessage(Component.literal("你在观战第 " + id + " 桌（按 E 看棋盘）")
                .withStyle(ChatFormatting.GRAY));
        sync(game);
        return true;
    }

    /** /relaygomoku move &lt;row&gt; &lt;col&gt; （点击棋盘等价） */
    public boolean move(ServerPlayer player, int id, int row, int col) {
        Game game = games.get(id);
        if (game == null || game.finished) {
            return false;
        }
        if (!game.started()) {
            player.sendSystemMessage(Component.literal("这桌还没坐满两人").withStyle(ChatFormatting.RED));
            return false;
        }
        int color = game.colorOf(player.getUUID());
        if (color == 0) {
            player.sendSystemMessage(Component.literal("你只是观战者").withStyle(ChatFormatting.RED));
            return false;
        }
        if (color != game.turn) {
            player.sendSystemMessage(Component.literal("还没到你落子").withStyle(ChatFormatting.RED));
            return false;
        }
        if (row < 0 || row >= SIZE || col < 0 || col >= SIZE) {
            return false;
        }
        int index = row * SIZE + col;
        if (game.board[index] != EMPTY) {
            player.sendSystemMessage(Component.literal("这一格已经有子了").withStyle(ChatFormatting.RED));
            return false;
        }
        game.board[index] = (byte) color;
        game.lastRow = row;
        game.lastCol = col;
        if (checkWin(game, row, col, color)) {
            game.finished = true;
            game.result = nameOf(player.getUUID()).getString() + "（" + (color == BLACK ? "黑" : "白") + "）五子连珠获胜！";
            broadcast(game, Component.literal("🏆 " + game.result).withStyle(ChatFormatting.GOLD));
        } else if (isFull(game)) {
            game.finished = true;
            game.result = "棋盘已满，平局";
            broadcast(game, Component.literal("🤝 " + game.result).withStyle(ChatFormatting.YELLOW));
        } else {
            game.turn = color == BLACK ? WHITE : BLACK;
        }
        sync(game);
        return true;
    }

    /** 棋盘 UI 上的按钮：0=认输 1=离开 2=结束这桌。 */
    public boolean handleAction(ServerPlayer player, int id, int action) {
        return switch (action) {
            case 0 -> resign(player, id);
            case 1 -> leave(player, id);
            case 2 -> stop(player, id);
            default -> false;
        };
    }

    /** /relaygomoku resign */
    public boolean resign(ServerPlayer player, int id) {
        Game game = games.get(id);
        if (game == null || game.finished) {
            return false;
        }
        int color = game.colorOf(player.getUUID());
        if (color == 0) {
            return false;
        }
        game.finished = true;
        game.result = nameOf(player.getUUID()).getString() + " 认输，"
                + nameOf(color == BLACK ? game.white : game.black).getString() + " 获胜";
        broadcast(game, Component.literal("🏳 " + game.result).withStyle(ChatFormatting.YELLOW));
        sync(game);
        return true;
    }

    /** /relaygomoku leave */
    public boolean leave(ServerPlayer player, int id) {
        Game game = games.get(id);
        if (game == null) {
            return false;
        }
        game.watchers.remove(player.getUUID());
        if (player.getUUID().equals(game.black)) {
            game.black = null;
        } else if (player.getUUID().equals(game.white)) {
            game.white = null;
        }
        player.sendSystemMessage(Component.literal("已离开第 " + id + " 桌").withStyle(ChatFormatting.GRAY));
        if (!game.finished && !game.started()) {
            game.finished = true;
            game.result = "人数不足，本桌结束";
            broadcast(game, Component.literal("♟ " + game.result).withStyle(ChatFormatting.GRAY));
        }
        sync(game);
        return true;
    }

    /** /relaygomoku stop &lt;id&gt;（主持人/OP） */
    public boolean stop(ServerPlayer player, int id) {
        Game game = games.get(id);
        if (game == null) {
            return false;
        }
        boolean allowed = player.getUUID().equals(game.host) || player.getUUID().equals(game.black)
                || player.getUUID().equals(game.white);
        if (!allowed) {
            player.sendSystemMessage(Component.literal("只有这桌的玩家可以结束它").withStyle(ChatFormatting.RED));
            return false;
        }
        game.finished = true;
        game.result = "本桌已结束（" + player.getName().getString() + "）";
        broadcast(game, Component.literal("♟ " + game.result).withStyle(ChatFormatting.GRAY));
        sync(game);
        return true;
    }

    public String list() {
        if (games.isEmpty()) {
            return "当前没有五子棋桌（/relaygomoku start 开一桌）";
        }
        StringBuilder sb = new StringBuilder("五子棋桌：");
        for (Game game : games.values()) {
            sb.append(" [").append(game.id).append("] ")
                    .append(nameOf(game.black).getString()).append("/").append(nameOf(game.white).getString());
            if (game.finished) {
                sb.append("（已结束）");
            } else if (!game.started()) {
                sb.append("（等人）");
            } else {
                sb.append("（").append(game.turn == BLACK ? "黑方走" : "白方走").append("）");
            }
            sb.append(" 观众").append(game.watchers.size());
        }
        return sb.toString();
    }

    // ================================================================= 内部

    private boolean isFull(Game game) {
        for (byte b : game.board) {
            if (b == EMPTY) {
                return false;
            }
        }
        return true;
    }

    private boolean checkWin(Game game, int row, int col, int color) {
        int[][] dirs = {{0, 1}, {1, 0}, {1, 1}, {1, -1}};
        for (int[] d : dirs) {
            int count = 1;
            for (int sign = 1; sign >= -1; sign -= 2) {
                int r = row + d[0] * sign;
                int c = col + d[1] * sign;
                while (r >= 0 && r < SIZE && c >= 0 && c < SIZE && game.board[r * SIZE + c] == color) {
                    count++;
                    r += d[0] * sign;
                    c += d[1] * sign;
                }
            }
            if (count >= 5) {
                return true;
            }
        }
        return false;
    }

    private Component nameOf(UUID id) {
        if (id == null) {
            return Component.literal("（空位）").withStyle(ChatFormatting.DARK_GRAY);
        }
        ServerPlayer p = server != null ? server.getPlayerList().getPlayer(id) : null;
        return Component.literal(p != null ? p.getName().getString() : "?").withStyle(ChatFormatting.WHITE);
    }

    private String nameOfRaw(UUID id) {
        if (id == null) {
            return "";
        }
        ServerPlayer p = server != null ? server.getPlayerList().getPlayer(id) : null;
        return p != null ? p.getName().getString() : "?";
    }

    private void broadcast(Game game, Component message) {
        if (server == null) {
            return;
        }
        Set<UUID> targets = new LinkedHashSet<>(game.watchers);
        if (game.black != null) {
            targets.add(game.black);
        }
        if (game.white != null) {
            targets.add(game.white);
        }
        for (UUID id : targets) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                p.sendSystemMessage(message);
            }
        }
        RelayMod.LOGGER.info("[RelaySurvival][五子棋{}] {}", game.id, message.getString());
    }

    private void broadcastToEligible(Component message) {
        if (server == null) {
            return;
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (eligible(p)) {
                p.sendSystemMessage(message);
            }
        }
    }

    /** 把棋盘状态推给这桌的玩家与观众（客户端按 E 打开物品栏即可看到）。 */
    public void sync(Game game) {
        if (server == null) {
            return;
        }
        Set<UUID> targets = new LinkedHashSet<>(game.watchers);
        if (game.black != null) {
            targets.add(game.black);
        }
        if (game.white != null) {
            targets.add(game.white);
        }
        for (UUID id : targets) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                RelayNetworking.sendGomoku(p, toPayload(game, game.colorOf(id)));
            }
        }
    }

    private RelayGomokuPayload toPayload(Game game, int myColor) {
        StringBuilder sb = new StringBuilder(SIZE * SIZE);
        for (byte b : game.board) {
            sb.append((char) ('0' + b));
        }
        String status;
        if (game.finished) {
            status = game.result;
        } else if (!game.started()) {
            status = "等人加入";
        } else if (myColor == 0) {
            status = game.turn == BLACK ? "黑方思考中" : "白方思考中";
        } else if (myColor == game.turn) {
            status = "轮到你落子";
        } else {
            status = "等待对方落子";
        }
        return new RelayGomokuPayload(game.id, myColor, game.turn, game.lastRow, game.lastCol,
                sb.toString(), status, game.finished, nameOfRaw(game.black), nameOfRaw(game.white));
    }
}
