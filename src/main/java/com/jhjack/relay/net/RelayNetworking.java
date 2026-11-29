package com.jhjack.relay.net;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.game.RelayGame;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
/**
 * 网络层：注册 HUD 包并广播。
 */
public final class RelayNetworking {

    private RelayNetworking() {
    }

    /** The solo timer uses the existing relay timer slot, even on clients without the new countdown rows. */
    public static boolean hasTimerPanel(ServerPlayer player) {
        return player != null && (RelayConfig.get().showHudForSpectators || RelayGame.get().isRunner(player))
                && ServerPlayNetworking.canSend(player, RelayHudPayload.TYPE);
    }

    public static boolean hasCountdownHud(ServerPlayer player) {
        return hasTimerPanel(player) && ServerPlayNetworking.canSend(player, CountdownHudCapability.TYPE);
    }

    /** 在 mod 初始化时调用（两端都要执行注册，客户端在 client entrypoint 里也会调一次）。 */
    public static void registerCommon() {
        PayloadTypeRegistry.clientboundPlay().register(CountdownHudCapability.TYPE, CountdownHudCapability.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RelayHudPayload.TYPE, RelayHudPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RelayOpenSetupPayload.TYPE, RelayOpenSetupPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RelayGomokuPayload.TYPE, RelayGomokuPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RelayOpenBoardPayload.TYPE, RelayOpenBoardPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RelaySetupApplyPayload.TYPE, RelaySetupApplyPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RelayGomokuMovePayload.TYPE, RelayGomokuMovePayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(RelayGomokuActionPayload.TYPE, RelayGomokuActionPayload.CODEC);
    }

    /** 给某名玩家推送五子棋棋盘。 */
    public static void sendGomoku(ServerPlayer player, RelayGomokuPayload payload) {
        if (ServerPlayNetworking.canSend(player, RelayGomokuPayload.TYPE)) {
            ServerPlayNetworking.send(player, payload);
        }
    }

    /** 让某名玩家打开独立的五子棋棋盘界面。 */
    public static void openBoard(ServerPlayer player) {
        if (ServerPlayNetworking.canSend(player, RelayOpenBoardPayload.TYPE)) {
            ServerPlayNetworking.send(player, new RelayOpenBoardPayload());
        }
    }

    /** 让某名玩家打开"接力设置"界面（带上服务端当前设置）。 */
    public static void openSetup(ServerPlayer player) {
        if (!ServerPlayNetworking.canSend(player, RelayOpenSetupPayload.TYPE)) {
            return;
        }
        RelayConfig cfg = RelayConfig.get();
        int mode = switch (cfg.gameMode == null ? "classic" : cfg.gameMode.toLowerCase()) {
            case "challenge" -> 1;
            case "infection" -> 2;
            case "bingo" -> 3;
            default -> 0;
        };
        ServerPlayNetworking.send(player, new RelayOpenSetupPayload(mode, cfg.challengeTeams,
                cfg.baseTurnSeconds, cfg.infectionTurnSeconds, cfg.infectionMaxHealth,
                cfg.scaleTasksByTurnLength,
                cfg.rewardTimeChance, cfg.rewardItemChance, cfg.rewardExpireMinutes,
                cfg.rewardKillCooldownMinutes, cfg.rewardTimeBonusSeconds, cfg.respawnCfg(),
                cfg.elytraRewardEnabled));
    }

    /** 把当前 HUD 状态发给每个玩家（内容按玩家所属队伍/是否该接棒定制）。 */
    public static void broadcastHud() {
        RelayGame game = RelayGame.get();
        if (game.server() == null) {
            return;
        }
        RelayConfig config = RelayConfig.get();
        for (ServerPlayer player : game.server().getPlayerList().getPlayers()) {
            if (!config.showHudForSpectators && !game.isRunner(player)) {
                continue;
            }
            if (!ServerPlayNetworking.canSend(player, RelayHudPayload.TYPE)) {
                continue;
            }
            try {
                ServerPlayNetworking.send(player, RelayHudPayload.of(game.buildHudDataFor(player)));
            } catch (Throwable t) {
                com.jhjack.relay.RelayMod.LOGGER.error("[RelaySurvival] 向 {} 推送 HUD 失败（已忽略）",
                        player.getName().getString(), t);
            }
        }
    }

    /** 给单个玩家发送当前 HUD（HUD 只是装饰，出错绝不向上抛）。 */
    public static void sendHud(ServerPlayer player) {
        RelayGame game = RelayGame.get();
        if (!ServerPlayNetworking.canSend(player, RelayHudPayload.TYPE)) {
            return;
        }
        try {
            ServerPlayNetworking.send(player, RelayHudPayload.of(game.buildHudDataFor(player)));
        } catch (Throwable t) {
            com.jhjack.relay.RelayMod.LOGGER.error("[RelaySurvival] 向 {} 推送 HUD 失败（已忽略）",
                    player.getName().getString(), t);
        }
    }
}
