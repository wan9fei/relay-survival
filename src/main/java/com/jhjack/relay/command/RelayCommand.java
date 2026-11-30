package com.jhjack.relay.command;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.game.PlayerStats;
import com.jhjack.relay.game.RelayGame;
import com.jhjack.relay.net.RelayNetworking;
import com.jhjack.relay.task.RelayTasks;
import com.jhjack.relay.task.TaskDefinition;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

/**
 * /relay 指令族（需要 OP 权限 2）。
 */
public final class RelayCommand {

    private RelayCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        // 任何玩家都能点的"跳过等待"（聊天栏按钮调用）
        dispatcher.register(Commands.literal("relaywait")
                .then(Commands.literal("skip").executes(ctx -> {
                    if (!RelayGame.get().isWaiting()) {
                        ctx.getSource().sendFailure(Component.literal("当前没有等待中的交接"));
                        return 0;
                    }
                    RelayGame.get().skipWait();
                    return 1;
                })));

        // 任何玩家都能点的"加入接力队列"（聊天栏按钮调用）；可选指定队伍
        dispatcher.register(Commands.literal("relayjoin")
                .executes(ctx -> joinQueue(ctx, -1))
                .then(Commands.argument("team", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .suggests(RelayCommand::suggestTeamsWithGray)
                        .executes(ctx -> {
                            String teamArg = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "team");
                            int parsed = parseTeam(teamArg);
                            if (parsed < 0) {
                                ctx.getSource().sendFailure(Component.literal(
                                        "找不到队伍：" + teamArg + "（可用：" + RelayGame.get().teamListDescription() + "）"));
                                return 0;
                            }
                            return joinQueue(ctx, parsed);
                        })));

        // 旁观小游戏：谁是卧底（所有玩家都可用，参与资格在游戏内判断）
        dispatcher.register(Commands.literal("relayspy")
                .then(Commands.literal("start").executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayer();
                    if (player == null) {
                        ctx.getSource().sendFailure(Component.literal("只有玩家可以主持"));
                        return 0;
                    }
                    return com.jhjack.relay.minigame.UndercoverGame.get().start(player) ? 1 : 0;
                }))
                .then(Commands.literal("begin")
                        .then(Commands.argument("平民词 卧底词 卧底数",
                                        com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                .executes(ctx -> beginUndercover(ctx,
                                        com.mojang.brigadier.arguments.StringArgumentType.getString(
                                                ctx, "平民词 卧底词 卧底数")))))
                .then(Commands.literal("join").executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayer();
                    if (player == null) {
                        return 0;
                    }
                    return com.jhjack.relay.minigame.UndercoverGame.get().join(player) ? 1 : 0;
                }))
                .then(Commands.literal("skip").executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayer();
                    if (player == null) {
                        return 0;
                    }
                    return com.jhjack.relay.minigame.UndercoverGame.get().skip(player) ? 1 : 0;
                }))
                .then(Commands.literal("kick")
                        .then(Commands.argument("玩家", net.minecraft.commands.arguments.EntityArgument.player())
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayer();
                                    if (player == null) {
                                        return 0;
                                    }
                                    ServerPlayer target = net.minecraft.commands.arguments.EntityArgument.getPlayer(ctx, "玩家");
                                    return com.jhjack.relay.minigame.UndercoverGame.get().kick(player, target) ? 1 : 0;
                                })))
                .then(Commands.literal("desc")
                        .then(Commands.argument("描述", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayer();
                                    if (player == null) {
                                        return 0;
                                    }
                                    String text = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "描述");
                                    return com.jhjack.relay.minigame.UndercoverGame.get().describe(player, text) ? 1 : 0;
                                })))
                .then(Commands.literal("vote")
                        .then(Commands.argument("玩家", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayer();
                                    if (player == null) {
                                        return 0;
                                    }
                                    String target = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "玩家");
                                    return com.jhjack.relay.minigame.UndercoverGame.get().vote(player, target) ? 1 : 0;
                                })))
                .then(Commands.literal("guess")
                        .then(Commands.argument("词", com.mojang.brigadier.arguments.StringArgumentType.greedyString())
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayer();
                                    if (player == null) {
                                        return 0;
                                    }
                                    String word = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "词");
                                    return com.jhjack.relay.minigame.UndercoverGame.get().guess(player, word) ? 1 : 0;
                                })))
                .then(Commands.literal("stop").executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayer();
                    if (player == null) {
                        return 0;
                    }
                    com.jhjack.relay.minigame.UndercoverGame.get().stopByHost(player, "手动结束");
                    return 1;
                }))
                .then(Commands.literal("status").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            com.jhjack.relay.minigame.UndercoverGame.get().statusLine()), false);
                    return 1;
                })));

        // 旁观小游戏：五子棋（多桌并行，棋盘显示在物品栏界面上）
        dispatcher.register(Commands.literal("relaygomoku")
                .then(Commands.literal("start").executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayer();
                    if (player == null) {
                        ctx.getSource().sendFailure(Component.literal("只有玩家可以开桌"));
                        return 0;
                    }
                    return com.jhjack.relay.minigame.GomokuManager.get().create(player) ? 1 : 0;
                }))
                .then(Commands.literal("board").executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayer();
                    if (player == null) {
                        ctx.getSource().sendFailure(Component.literal("只有玩家可以使用"));
                        return 0;
                    }
                    com.jhjack.relay.net.RelayNetworking.openBoard(player);
                    return 1;
                }))
                .then(Commands.literal("list").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(
                            com.jhjack.relay.minigame.GomokuManager.get().list()), false);
                    return 1;
                }))
                .then(Commands.literal("join")
                        .then(Commands.argument("桌号", IntegerArgumentType.integer(1, 999))
                                .executes(ctx -> gomoku(ctx, "join", IntegerArgumentType.getInteger(ctx, "桌号")))))
                .then(Commands.literal("watch")
                        .then(Commands.argument("桌号", IntegerArgumentType.integer(1, 999))
                                .executes(ctx -> gomoku(ctx, "watch", IntegerArgumentType.getInteger(ctx, "桌号")))))
                .then(Commands.literal("leave")
                        .then(Commands.argument("桌号", IntegerArgumentType.integer(1, 999))
                                .executes(ctx -> gomoku(ctx, "leave", IntegerArgumentType.getInteger(ctx, "桌号")))))
                .then(Commands.literal("resign")
                        .then(Commands.argument("桌号", IntegerArgumentType.integer(1, 999))
                                .executes(ctx -> gomoku(ctx, "resign", IntegerArgumentType.getInteger(ctx, "桌号")))))
                .then(Commands.literal("stop")
                        .then(Commands.argument("桌号", IntegerArgumentType.integer(1, 999))
                                .executes(ctx -> gomoku(ctx, "stop", IntegerArgumentType.getInteger(ctx, "桌号")))))
                .then(Commands.literal("move")
                        .then(Commands.argument("桌号", IntegerArgumentType.integer(1, 999))
                                .then(Commands.argument("行", IntegerArgumentType.integer(0, 14))
                                        .then(Commands.argument("列", IntegerArgumentType.integer(0, 14))
                                                .executes(ctx -> {
                                                    ServerPlayer player = ctx.getSource().getPlayer();
                                                    if (player == null) {
                                                        return 0;
                                                    }
                                                    return com.jhjack.relay.minigame.GomokuManager.get().move(player,
                                                            IntegerArgumentType.getInteger(ctx, "桌号"),
                                                            IntegerArgumentType.getInteger(ctx, "行"),
                                                            IntegerArgumentType.getInteger(ctx, "列")) ? 1 : 0;
                                                }))))));

        dispatcher.register(Commands.literal("relay")
                .requires(source -> source.permissions().hasPermission(
                        net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER))
                .then(Commands.literal("resetworld")
                        .then(Commands.literal("confirm")
                                .executes(ctx -> resetWorld(ctx, ""))
                                .then(Commands.argument("种子", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .executes(ctx -> resetWorld(ctx,
                                                com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "种子"))))))
                .then(Commands.literal("team")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "队伍：" + RelayGame.get().teamListDescription()), false);
                            return 1;
                        })
                        .then(Commands.argument("player", net.minecraft.commands.arguments.EntityArgument.player())
                                .then(Commands.argument("team", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .suggests(RelayCommand::suggestTeamsWithGray)
                                        .executes(ctx -> {
                                            ServerPlayer target = net.minecraft.commands.arguments.EntityArgument.getPlayer(ctx, "player");
                                            String team = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "team");
                                            int index = parseTeam(team);
                                            if (index < 0 || !RelayGame.get().movePlayerToTeam(target, index)) {
                                                ctx.getSource().sendFailure(Component.literal(
                                                        "移动失败（可用队伍：" + RelayGame.get().teamListDescription() + "；需游戏进行中且不在该队）"));
                                                return 0;
                                            }
                                            return 1;
                                        }))))
                .then(Commands.literal("start").executes(ctx -> start(ctx, 0)))
                .then(Commands.literal("bingo")
                        .executes(ctx -> bingo(ctx, 0))
                        .then(Commands.argument("teams", IntegerArgumentType.integer(2, 8))
                                .executes(ctx -> bingo(ctx,
                                        IntegerArgumentType.getInteger(ctx, "teams")))))
                .then(Commands.literal("settings").executes(RelayCommand::settings))
                .then(Commands.literal("hotbarpref")
                        .executes(ctx -> {
                            boolean on = RelayConfig.get().hotbarPreferenceEnabled;
                            ctx.getSource().sendSuccess(() -> Component.literal(
                                    "快捷栏偏好：" + (on ? "已开启（下一棒旁观者可按 E 预调整物品栏）" : "已关闭")), false);
                            return 1;
                        })
                        .then(Commands.literal("on").executes(ctx -> setHotbarPreference(ctx, true)))
                        .then(Commands.literal("off").executes(ctx -> setHotbarPreference(ctx, false))))
                .then(Commands.literal("kit")
                        .then(Commands.literal("load").executes(ctx -> kit(ctx, true)))
                        .then(Commands.literal("save").executes(ctx -> kit(ctx, false))))
                // /relay supply load|save：Bingo 轮换 N 轮后发放的物品清单（v1.47.0，不记槽位）
                .then(Commands.literal("supply")
                        .then(Commands.literal("load").executes(ctx -> supply(ctx, true)))
                        .then(Commands.literal("save").executes(ctx -> supply(ctx, false))))
                .then(Commands.literal("stop").executes(RelayCommand::stop))
                .then(Commands.literal("pause").executes(ctx -> {
                    RelayGame.get().pause();
                    return 1;
                }))
                .then(Commands.literal("resume").executes(ctx -> {
                    RelayGame.get().resume();
                    return 1;
                }))
                // /relay skip [all|队伍]：不带参数 = 只轮换"你所在的队伍"；all = 全部队伍
                .then(Commands.literal("skip")
                        .executes(ctx -> relaySkip(ctx, null))
                        .then(Commands.argument("team",
                                        com.mojang.brigadier.arguments.StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    builder.suggest("all");
                                    builder.suggest("red");
                                    builder.suggest("blue");
                                    builder.suggest("green");
                                    builder.suggest("yellow");
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> relaySkip(ctx,
                                        com.mojang.brigadier.arguments.StringArgumentType
                                                .getString(ctx, "team")))))
                .then(Commands.literal("back")
                        .executes(ctx -> relayBack(ctx, null))
                        .then(Commands.argument("team",
                                        com.mojang.brigadier.arguments.StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    builder.suggest("all");
                                    builder.suggest("red");
                                    builder.suggest("blue");
                                    builder.suggest("green");
                                    builder.suggest("yellow");
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> relayBack(ctx,
                                        com.mojang.brigadier.arguments.StringArgumentType
                                                .getString(ctx, "team")))))
                .then(Commands.literal("status").executes(RelayCommand::status))
                .then(Commands.literal("reload").executes(ctx -> {
                    RelayConfig.load();
                    ctx.getSource().sendSuccess(() -> Component.literal("配置已重新加载"), true);
                    return 1;
                }))
                .then(Commands.literal("time")
                        .then(Commands.argument("seconds", IntegerArgumentType.integer(5, 7200))
                                .executes(ctx -> {
                                    int seconds = IntegerArgumentType.getInteger(ctx, "seconds");
                                    // v1.41.8：改"该改的那支队伍"（执行者所在队 → 感染模式下的通关队 → 主队）
                                    String message = RelayGame.get().setRemainingSecondsFor(
                                            ctx.getSource().getPlayer(), seconds);
                                    if (message == null) {
                                        ctx.getSource().sendFailure(Component.literal("当前没有进行中的回合"));
                                        return 0;
                                    }
                                    ctx.getSource().sendSuccess(() -> Component.literal(message), true);
                                    return 1;
                                })))
                .then(Commands.literal("tasks")
                        .executes(ctx -> tasks(ctx, 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1, 20))
                                .executes(ctx -> tasks(ctx, IntegerArgumentType.getInteger(ctx, "page")))))
                .then(Commands.literal("add")
                        .then(Commands.argument("player", net.minecraft.commands.arguments.EntityArgument.player())
                                .executes(ctx -> {
                                    ServerPlayer target = net.minecraft.commands.arguments.EntityArgument.getPlayer(ctx, "player");
                                    return addToQueue(ctx, target, -1);
                                })
                                .then(Commands.argument("team", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .suggests(RelayCommand::suggestTeamsWithGray)
                                        .executes(ctx -> {
                                            ServerPlayer target = net.minecraft.commands.arguments.EntityArgument.getPlayer(ctx, "player");
                                            String teamArg = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "team");
                                            int teamIndex = parseTeam(teamArg);
                                            if (teamIndex < 0) {
                                                ctx.getSource().sendFailure(Component.literal(
                                                        "找不到队伍：" + teamArg + "（可用：" + RelayGame.get().teamListDescription() + "）"));
                                                return 0;
                                            }
                                            return addToQueue(ctx, target, teamIndex);
                                        }))))
                .then(Commands.literal("remove")
                        .then(Commands.argument("name", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    for (PlayerStats st : RelayGame.get().stats().values()) {
                                        builder.suggest(st.name);
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> {
                                    String name = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "name");
                                    if (!RelayGame.get().removeFromQueue(name)) {
                                        ctx.getSource().sendFailure(Component.literal("队列里没有 " + name));
                                        return 0;
                                    }
                                    return 1;
                                })))
                // /relay move <玩家> up|down：在队列里向前/向后挪一位（开局默认由队首开第一棒）
                .then(Commands.literal("move")
                        .then(Commands.argument("name",
                                        com.mojang.brigadier.arguments.StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    for (PlayerStats st : RelayGame.get().stats().values()) {
                                        builder.suggest(st.name);
                                    }
                                    return builder.buildFuture();
                                })
                                .then(Commands.literal("up").executes(ctx -> moveInQueue(ctx,
                                        com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "name"), -1)))
                                .then(Commands.literal("down").executes(ctx -> moveInQueue(ctx,
                                        com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "name"), 1)))))
                .then(Commands.literal("debug")
                        .then(Commands.literal("cmdtree").executes(RelayCommand::debugCommandTree))
                        .then(Commands.literal("dimensions").executes(RelayCommand::debugDimensions))
                        .then(Commands.literal("hud").executes(RelayCommand::debugHud))
                        .then(Commands.literal("eval").executes(RelayCommand::debugEval))
                        .then(Commands.literal("taskinfo")
                                .then(Commands.argument("id", IntegerArgumentType.integer(1, 999))
                                        .suggests((ctx, builder) -> {
                                            for (TaskDefinition def : RelayTasks.all()) {
                                                builder.suggest(def.id(), Component.literal(
                                                        "#" + def.id() + " " + def.displayName()));
                                            }
                                            return builder.buildFuture();
                                        })
                                        .executes(ctx -> debugTaskInfo(ctx,
                                                IntegerArgumentType.getInteger(ctx, "id")))))
                        .then(Commands.literal("rewards").executes(RelayCommand::debugRewards))
                        .then(Commands.literal("reward")
                                .then(Commands.argument("编号", IntegerArgumentType.integer(1, 99))
                                        .suggests((ctx, builder) -> {
                                            com.jhjack.relay.game.RewardDef[] all =
                                                    com.jhjack.relay.game.RewardDef.values();
                                            for (int i = 0; i < all.length; i++) {
                                                builder.suggest(i + 1, Component.literal(
                                                        "#" + (i + 1) + " " + all[i].display()));
                                            }
                                            return builder.buildFuture();
                                        })
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayer();
                                            if (player == null) {
                                                ctx.getSource().sendFailure(Component.literal("只有玩家可以使用"));
                                                return 0;
                                            }
                                            int index = IntegerArgumentType.getInteger(ctx, "编号");
                                            if (!com.jhjack.relay.game.RewardSystem.debugGrant(player, index)) {
                                                ctx.getSource().sendFailure(Component.literal(
                                                        "没有编号为 " + index + " 的奖励（共 "
                                                                + com.jhjack.relay.game.RewardDef.values().length
                                                                + " 条，用 /relay debug rewards 看编号）"));
                                                return 0;
                                            }
                                            return 1;
                                        })))
                        .then(Commands.literal("tracking").executes(RelayCommand::debugTracking))
                        .then(Commands.literal("bingo").executes(RelayCommand::debugBingo))
                        .then(Commands.literal("bingomotion").executes(RelayCommand::debugBingoMotion))
                        .then(Commands.literal("respawninfo").executes(RelayCommand::debugRespawnInfo))
                        .then(Commands.literal("hotbarpref")
                                .executes(ctx -> {
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "[快捷栏偏好] " + com.jhjack.relay.game.HotbarPreferenceManager.describeStatus()), false);
                                    return 1;
                                })
                                .then(Commands.literal("test").executes(ctx -> {
                                    String result = com.jhjack.relay.game.HotbarPreferenceManager.runLiveSelfTest(
                                            ctx.getSource().getServer());
                                    com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival][hotbarPrefTest] {}", result);
                                    ctx.getSource().sendSuccess(() -> Component.literal(
                                            "[hotbarPrefTest] " + result), false);
                                    return result.startsWith("PASS") ? 1 : 0;
                                })))
                        .then(Commands.literal("solid")
                                .executes(ctx -> debugSolid(ctx, "auto"))
                                .then(Commands.literal("on").executes(ctx -> debugSolid(ctx, "on")))
                                .then(Commands.literal("off").executes(ctx -> debugSolid(ctx, "off")))
                                .then(Commands.literal("auto").executes(ctx -> debugSolid(ctx, "auto"))))
                        .then(Commands.literal("bodies").executes(ctx -> {                            var game = com.jhjack.relay.game.RelayGame.get();
                            if (game.allTeams().isEmpty()) {
                                ctx.getSource().sendSuccess(() -> Component.literal("当前没有进行中的对局"), false);
                                return 0;
                            }
                            for (var rt : game.allTeams()) {
                                for (String line : rt.describeBodies()) {
                                    ctx.getSource().sendSuccess(() -> Component.literal(line)
                                            .withStyle(ChatFormatting.AQUA), false);
                                }
                            }
                            return 1;
                        }))
                        .then(Commands.literal("respawnpoint")
                                .executes(RelayCommand::showRespawnPoints)
                                .then(Commands.literal("set")
                                        .then(Commands.argument("team",
                                                        com.mojang.brigadier.arguments.StringArgumentType.word())
                                                .executes(ctx -> setRespawnPoint(ctx,
                                                        com.mojang.brigadier.arguments.StringArgumentType
                                                                .getString(ctx, "team"))))))
                        .then(Commands.literal("player")
                                .then(Commands.argument("name",
                                                com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .executes(ctx -> debugPlayer(ctx,
                                                com.mojang.brigadier.arguments.StringArgumentType
                                                        .getString(ctx, "name")))))
                        .then(Commands.literal("respawn")
                                .then(Commands.argument("seconds", IntegerArgumentType.integer(1, 600))
                                        .executes(ctx -> {
                                            ServerPlayer player = ctx.getSource().getPlayer();
                                            if (player == null) {
                                                ctx.getSource().sendFailure(Component.literal("只有玩家可以使用"));
                                                return 0;
                                            }
                                            int seconds = IntegerArgumentType.getInteger(ctx, "seconds");
                                            com.jhjack.relay.game.RespawnControl.begin(player, seconds,
                                                    RelayGame.get().runtimeOf(player));
                                            RelayGame.get().broadcast(Component.literal(
                                                    "[自检] 已给 " + player.getName().getString() + " 挂上 "
                                                            + seconds + " 秒重生冷却（界面倒计时 + 队伍倒计时暂停）"));
                                            return 1;
                                        })))
                        .then(Commands.literal("wait")
                                .then(Commands.argument("seconds", IntegerArgumentType.integer(5, 600))
                                        .executes(ctx -> {
                                            int seconds = IntegerArgumentType.getInteger(ctx, "seconds");
                                            RelayGame.get().debugBeginWait(seconds);
                                            ctx.getSource().sendSuccess(() -> Component.literal(
                                                    "已进入 " + seconds + " 秒等待期（tick freeze 测试）"), true);
                                            return 1;
                                        })))
                        .then(Commands.literal("offlinenext")
                                .then(Commands.argument("name", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .executes(ctx -> {
                                            String name = com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "name");
                                            boolean ok = RelayGame.get().debugInsertOfflineNext(name);
                                            if (!ok) {
                                                ctx.getSource().sendFailure(Component.literal("需要在接力进行中使用"));
                                                return 0;
                                            }
                                            return 1;
                                        })))
                .then(Commands.literal("task")
                        .then(Commands.argument("id", IntegerArgumentType.integer(1, 999))
                                .suggests((ctx, builder) -> {
                                    for (TaskDefinition def : RelayTasks.all()) {
                                        builder.suggest(def.id(), Component.literal(
                                                "#" + def.id() + " " + def.displayName()));
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> runDebugTask(ctx,
                                        IntegerArgumentType.getInteger(ctx, "id"), -1))
                                .then(Commands.argument("seconds",
                                                IntegerArgumentType.integer(5, 3600))
                                        .executes(ctx -> runDebugTask(ctx,
                                                IntegerArgumentType.getInteger(ctx, "id"),
                                                IntegerArgumentType.getInteger(ctx, "seconds"))))))));
    }

    /**
     * /relay debug task &lt;编号&gt; [秒数]：派发/调试一条任务。
     *
     * <p>带秒数时限时：<b>结算类任务也从"立即判定"改为"时间到后判定"</b>。
     */
    private static int runDebugTask(CommandContext<CommandSourceStack> ctx, int id, int seconds) {
        TaskDefinition def = RelayTasks.byId(id);
        if (def == null) {
            ctx.getSource().sendFailure(Component.literal("没有编号为 " + id
                    + " 的任务（共 " + RelayTasks.count() + " 条，编号连续 1–"
                    + RelayTasks.count() + "，用 /relay tasks 看列表）"));
            return 0;
        }
        ServerPlayer self = ctx.getSource().getPlayer();
        RelayGame game = RelayGame.get();
        if (!game.debugOrForceTask(self, id, seconds)) {
            ctx.getSource().sendFailure(Component.literal(game.hasRealGame()
                    ? "派发失败：需要在接力进行中"
                    : "开局前派发需要由玩家执行（调试沙盒要指定谁来试这条任务）"));
            return 0;
        }
        if (!game.hasRealGame()) {
            return 1;   // 调试沙盒自己会把说明发给执行者
        }
        RelayGame.get().broadcast(Component.literal("【管理员派发】#"
                        + def.id() + " " + def.displayName() + "（" + def.kind().label()
                        + "·" + def.dimension().label() + "，判定："
                        + def.requirement().describe() + "）"
                        + (seconds > 0 ? " ｜ 限时 " + seconds + " 秒（到点判定）" : ""))
                .withStyle(ChatFormatting.YELLOW));
        // 维度对不上时提醒一句（强制派发不会被维度过滤拦住，但会做不成）
        ServerPlayer runner = RelayGame.get().currentRunner();
        if (runner != null && !com.jhjack.relay.task.TaskEvaluator
                .allowsDimension(runner, def)) {
            RelayGame.get().broadcast(Component.literal(
                            "⚠ 该任务限定「" + def.dimension().label() + "」，而当前接力者 "
                                    + runner.getName().getString() + " 在 "
                                    + runner.level().dimension().identifier()
                                    + "：只能用来测判定逻辑，正常做不成")
                    .withStyle(ChatFormatting.RED));
        }
        RelayGame.get().broadcast(Component.literal(
                        "用 /relay debug eval 看这条任务的实时判定与进度")
                .withStyle(ChatFormatting.DARK_GRAY));
        return 1;
    }

    /**
     * 解析 {@code /relay skip|back} 的队伍参数：
     * <ul>
     *   <li>不带参数 → <b>执行者自己所在的队伍</b>；</li>
     *   <li>{@code all} → 所有队伍；</li>
     *   <li>{@code red/blue/green/yellow} 或 {@code 1-4} → 指定队伍。</li>
     * </ul>
     *
     * @return 队伍序号；-1 = all；-2 = 自己所在队伍；-3 = 解析失败或执行者不在队伍里
     */
    private static int resolveRelayTeamArg(CommandContext<CommandSourceStack> ctx, String arg) {
        if (arg == null || arg.isBlank()) {
            ServerPlayer self = ctx.getSource().getPlayer();
            if (self == null) {
                return -3;      // 控制台必须显式写 all / 队伍名
            }
            var rt = RelayGame.get().runtimeOf(self);
            return rt == null ? -3 : rt.teamIndex();
        }
        String a = arg.trim().toLowerCase();
        if (a.equals("all") || a.equals("全部") || a.equals("*")) {
            return -1;
        }
        int index = parseTeam(a);
        return index >= 0 ? index : -3;
    }

    private static int relaySkip(CommandContext<CommandSourceStack> ctx, String arg) {
        int team = resolveRelayTeamArg(ctx, arg);
        if (team == -3) {
            ctx.getSource().sendFailure(Component.literal(arg == null || arg.isBlank()
                    ? "你不在任何接力队伍里：请用 /relay skip all 或 /relay skip <队伍>"
                    : "队伍写法无效（用 all / red / blue / green / yellow 或 1-4）"));
            return 0;
        }
        RelayGame.get().skipTurn(team);
        return 1;
    }

    private static int relayBack(CommandContext<CommandSourceStack> ctx, String arg) {
        int team = resolveRelayTeamArg(ctx, arg);
        if (team == -3) {
            ctx.getSource().sendFailure(Component.literal(arg == null || arg.isBlank()
                    ? "你不在任何接力队伍里：请用 /relay back all 或 /relay back <队伍>"
                    : "队伍写法无效（用 all / red / blue / green / yellow 或 1-4）"));
            return 0;
        }
        RelayGame.get().switchToPreviousRunner(team);
        return 1;
    }

    /** /relay move &lt;玩家&gt; up|down：在队列里向前/向后挪一个位置。 */
    private static int moveInQueue(CommandContext<CommandSourceStack> ctx, String name, int delta) {
        if (!RelayGame.get().moveInQueue(name, delta)) {
            ctx.getSource().sendFailure(Component.literal("移动失败：队列里没有 " + name
                    + "，或者他已经在队首/队尾（至少要有 2 个人）"));
            return 0;
        }
        return 1;
    }

    /** /relay kit load|save：加载/保存通关队初始装备（消息文案在 KitManager 里）。 */
    private static int kit(CommandContext<CommandSourceStack> ctx, boolean load) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            ctx.getSource().sendFailure(Component.literal("only players"));
            return 0;
        }
        if (load) {
            com.jhjack.relay.game.KitManager.loadKitTo(player);
        } else {
            com.jhjack.relay.game.KitManager.saveKitFrom(player);
        }
        return 1;
    }

    /** /relay supply load|save：调整"Bingo 轮换 N 轮后发放"的物品清单（不记槽位）。 */
    private static int supply(CommandContext<CommandSourceStack> ctx, boolean load) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            ctx.getSource().sendFailure(Component.literal("只有玩家可以使用"));
            return 0;
        }
        if (load) {
            com.jhjack.relay.game.SupplyManager.loadTo(player);
        } else {
            com.jhjack.relay.game.SupplyManager.saveFrom(player);
        }
        com.jhjack.relay.game.RelayGame.get().broadcast(Component.literal(
                "[轮换补给] " + com.jhjack.relay.game.SupplyManager.describe()));
        return 1;
    }
    /** /relay start：直接按当前固化的设置开局（没有参数）。 */
    private static int start(CommandContext<CommandSourceStack> ctx, int ignored) {
        List<ServerPlayer> players = ctx.getSource().getServer().getPlayerList().getPlayers();
        if (players.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal("没有在线玩家"));
            return 0;
        }
        RelayGame.get().startWithConfiguredMode(players);
        return 1;
    }

    /** /relay settings：打开设置界面（模式 / 回合时间 / 感染队参数…）。 */
    private static int settings(CommandContext<CommandSourceStack> ctx) {
        ServerPlayer source = ctx.getSource().getPlayer();
        if (source == null) {
            ctx.getSource().sendFailure(Component.literal(
                    "控制台无法使用界面，请直接改 config/relay-survival.json（gameMode / baseTurnSeconds 等）"));
            return 0;
        }
        com.jhjack.relay.net.RelayNetworking.openSetup(source);
        ctx.getSource().sendSuccess(() -> Component.literal("已打开「接力设置」界面（保存后会写入配置文件）"), false);
        return 1;
    }

    /** /relay hotbarpref on|off：开关「快捷栏偏好」（下一棒可预调物品栏顺序）。 */
    private static int setHotbarPreference(CommandContext<CommandSourceStack> ctx, boolean enabled) {
        RelayConfig cfg = RelayConfig.get();
        cfg.hotbarPreferenceEnabled = enabled;
        cfg.save();
        if (!enabled) {
            com.jhjack.relay.game.HotbarPreferenceManager.reset();
        }
        com.jhjack.relay.net.RelayNetworking.broadcastHud();
        ctx.getSource().sendSuccess(() -> Component.literal(
                "快捷栏偏好已" + (enabled ? "开启：下一位接力者（旁观时）可按 E 预调整物品栏顺序" : "关闭")), true);
        return 1;
    }

    /** 只打开设置界面，不开局。 */
    private static int menu(CommandContext<CommandSourceStack> ctx) {
        ServerPlayer source = ctx.getSource().getPlayer();
        if (source == null) {
            ctx.getSource().sendFailure(Component.literal("控制台无法使用界面，请用 /relay start <秒数> 或 /relay challenge <队数> [秒数]"));
            return 0;
        }
        com.jhjack.relay.net.RelayNetworking.openSetup(source);
        return 1;
    }

    /**
     * 解析 {@code /relayspy begin &lt;平民词&gt; &lt;卧底词&gt; &lt;卧底数&gt;}。
     *
     * <p>为了让中文/任意字符都能直接输入，这里用**单个 greedy 字符串**接收，
     * 再自己切词（支持空格分隔、{@code |} 分隔、以及用引号包住带空格的词）——
     * 避免注册自定义参数类型（那会让没注册的服务器在发指令树时崩掉，玩家无法进服）。
     */
    private static int beginUndercover(CommandContext<CommandSourceStack> ctx, String raw) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            ctx.getSource().sendFailure(Component.literal("只有玩家可以主持"));
            return 0;
        }
        List<String> parts = splitWords(raw);
        if (parts.size() < 3) {
            ctx.getSource().sendFailure(Component.literal(
                    "格式：/relayspy begin <平民词> <卧底词> <卧底数>（例：/relayspy begin 苹果 梨 1）"));
            return 0;
        }
        int spies;
        try {
            spies = Integer.parseInt(parts.get(parts.size() - 1).trim());
        } catch (NumberFormatException e) {
            ctx.getSource().sendFailure(Component.literal("最后一项要写卧底数量（数字），例：/relayspy begin 苹果 梨 1"));
            return 0;
        }
        String civilian = parts.get(0);
        String undercover = parts.get(1);
        return com.jhjack.relay.minigame.UndercoverGame.get().begin(player, civilian, undercover, spies) ? 1 : 0;
    }

    /** 切词：支持空格分隔、{@code |} 分隔与引号包裹。 */
    private static List<String> splitWords(String raw) {
        List<String> out = new ArrayList<>();
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return out;
        }
        if (text.indexOf('|') >= 0) {
            for (String piece : text.split("\\|")) {
                if (!piece.isBlank()) {
                    out.add(stripQuotes(piece.trim()));
                }
            }
            return out;
        }
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                inQuotes = !inQuotes;
                continue;
            }
            if (!inQuotes && Character.isWhitespace(c)) {
                if (current.length() > 0) {
                    out.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) {
            out.add(current.toString());
        }
        return out;
    }

    private static String stripQuotes(String text) {
        String s = text.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    /**
     * 自检：把整棵指令树里所有**参数类型**都过一遍 {@code ArgumentTypeInfos.unpack}
     * （这正是玩家进服时 {@code ClientboundCommandsPacket.createEntry} 做的事）。
     * 任何一个参数类型没注册，玩家就会在放置阶段崩掉、客户端只显示"无效的玩家数据"。
     */
    private static int debugCommandTree(CommandContext<CommandSourceStack> ctx) {
        var dispatcher = ctx.getSource().getServer().getCommands().getDispatcher();
        List<String> bad = new ArrayList<>();
        int total = 0;
        java.util.Deque<com.mojang.brigadier.tree.CommandNode<CommandSourceStack>> stack =
                new java.util.ArrayDeque<>(dispatcher.getRoot().getChildren());
        while (!stack.isEmpty()) {
            var node = stack.pop();
            if (node instanceof com.mojang.brigadier.tree.ArgumentCommandNode<?, ?> argNode) {
                total++;
                try {
                    net.minecraft.commands.synchronization.ArgumentTypeInfos.unpack(
                            (com.mojang.brigadier.arguments.ArgumentType<?>) argNode.getType());
                } catch (Throwable t) {
                    bad.add("/" + argNode.getName() + " → " + t.getClass().getSimpleName() + ": " + t.getMessage());
                }
            }
            stack.addAll(node.getChildren());
        }
        int checked = total;
        if (bad.isEmpty()) {
            com.jhjack.relay.game.RelayGame.get().broadcast(Component.literal(
                    "[自检] 指令树通过：检查 " + checked + " 个参数节点，全部参数类型已注册（玩家可正常进服）"));
            return 1;
        }
        com.jhjack.relay.game.RelayGame.get().broadcast(Component.literal(
                "[自检] 指令树失败（会导致玩家无法进服）："));
        for (String line : bad) {
            com.jhjack.relay.game.RelayGame.get().broadcast(Component.literal("  " + line));
        }
        return 0;
    }

    /**
     * 自检：队伍维度与传送门映射（不依赖是否有玩家/是否开局）。
     * 用来验证"在 teamN 维度里点门会去本队对应维度"以及"点火放行"。
     */
    private static int debugDimensions(CommandContext<CommandSourceStack> ctx) {
        var server = ctx.getSource().getServer();
        var game = com.jhjack.relay.game.RelayGame.get();
        game.attachServer(server);
        StringBuilder sb = new StringBuilder("[自检] 队伍维度与传送门映射（当前运行中的队伍数："
                + game.runtimes().size() + "）\n");
        for (int i = 2; i <= 4; i++) {
            var ow = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.DIMENSION,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("relay_survival", "team" + i + "_overworld"));
            var nether = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.DIMENSION,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("relay_survival", "team" + i + "_the_nether"));
            var end = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.DIMENSION,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("relay_survival", "team" + i + "_the_end"));
            sb.append("team").append(i)
                    .append(" 已加载=").append(server.getLevel(ow) != null
                            && server.getLevel(nether) != null && server.getLevel(end) != null)
                    .append(" 点火放行: 主世界=").append(game.isTeamPortalDimension(ow))
                    .append(" 下界=").append(game.isTeamPortalDimension(nether))
                    .append(" 末地=").append(game.isTeamPortalDimension(end)).append("(应为 false)\n");
            sb.append("   主世界+下界门 → ").append(game.mapPortalTarget(ow, net.minecraft.world.level.Level.NETHER).identifier())
                    .append("\n   主世界+末地门 → ").append(game.mapPortalTarget(ow, net.minecraft.world.level.Level.END).identifier())
                    .append("\n   下界+回程(原版算出 NETHER) → ").append(game.mapPortalTarget(nether, net.minecraft.world.level.Level.NETHER).identifier())
                    .append("\n   末地+回程(原版算出 END) → ").append(game.mapPortalTarget(end, net.minecraft.world.level.Level.END).identifier())
                    .append('\n');
        }
        sb.append("原版三维度不受影响：主世界+下界门 → ")
                .append(game.mapPortalTarget(net.minecraft.world.level.Level.OVERWORLD, net.minecraft.world.level.Level.NETHER).identifier());
        game.broadcast(Component.literal(sb.toString()));
        return 1;
    }

    /** /relay resetworld confirm &lt;seed&gt;：登记世界重置并停服（下次启动生成全新世界）。 */
    private static int resetWorld(CommandContext<CommandSourceStack> ctx, String seed) {
        var server = ctx.getSource().getServer();
        if (!com.jhjack.relay.util.WorldResetter.requestReset(seed)) {
            ctx.getSource().sendFailure(Component.literal("登记失败，请查看日志"));
            return 0;
        }
        com.jhjack.relay.game.RelayGame.get().broadcast(Component.literal(
                "⚠ 世界重置已登记（新种子：" + (seed.isBlank() ? "随机" : seed) + "）。"
                        + "服务器将在 5 秒后自动停止并重启，重启时会删除当前世界并生成全新世界。"));
        // 删世界必须先停服，所以这里"无人值守"地完成：5 秒后拉起新进程（同 JVM/同参数），再停掉本进程
        Thread restarter = new Thread(() -> {
            try {
                Thread.sleep(5000L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            boolean launched = com.jhjack.relay.util.WorldResetter.launchRestart();
            server.execute(() -> {
                if (!launched) {
                    com.jhjack.relay.game.RelayGame.get().broadcast(Component.literal(
                            "⚠ 自动重启未能拉起新进程：本次只会停服，请手动启动服务器（重启后世界才会重置）"));
                }
                server.halt(false);
            });
        }, "relay-resetworld");
        restarter.setDaemon(true);
        restarter.start();
        return 1;
    }

    /** 自检：生成一次 HUD（可用于复现/确认"无接力者时生成 HUD"这类问题）。 */
    private static int debugHud(CommandContext<CommandSourceStack> ctx) {
        var game = com.jhjack.relay.game.RelayGame.get();
        var rt = game.primary();
        if (rt == null) {
            game.broadcast(Component.literal("[自检] HUD：当前没有队伍（先 /relay start 开局）"));
            return 1;
        }
        try {
            var data = rt.buildHudData();
            game.broadcast(Component.literal("[自检] HUD 生成成功：队伍=" + rt.teamName()
                    + " 阶段=" + rt.phase()
                    + " 当前接力者=" + (data.runnerUuid == null || data.runnerUuid.isEmpty() ? "无" : data.runnerName)
                    + " 上一位=" + (data.prevName.isEmpty() ? "无" : data.prevName)
                    + " 下一位=" + (data.nextName.isEmpty() ? "无" : data.nextName)));
            return 1;
        } catch (Throwable t) {
            game.broadcast(Component.literal("[自检] HUD 生成失败：" + t));
            return 0;
        }
    }

    /** 自检：列出全部通关队奖励（感染模式）。用法：/relay debug reward <名称> 直接发一条。 */
    private static int debugRewards(CommandContext<CommandSourceStack> ctx) {
        StringBuilder sb = new StringBuilder("[自检] 奖励清单：");
        for (com.jhjack.relay.game.RewardDef def : com.jhjack.relay.game.RewardDef.values()) {
            sb.append("\n · ").append(def.name()).append(" / ").append(def.display())
                    .append("（权重 ").append(def.weight()).append("，")
                    .append(switch (def.scope()) {
                        case ANY -> "任意维度";
                        case NETHER -> "仅下界";
                        case END -> "仅末地";
                    })
                    .append("）").append(def.detail());
        }
        sb.append("\n用 /relay debug reward <英文名或中文名> 给自己发一条（例：/relay debug reward FIRE_WARD）");
        String text = sb.toString();
        // 用 broadcast 而不是 sendSuccess：命令行/函数里都能看到（函数源会吞掉 sendSuccess）
        for (String line : text.split("\n")) {
            com.jhjack.relay.game.RelayGame.get().broadcast(Component.literal(line));
        }
        return 1;
    }

    /** 自检：打印追踪系统状态（目标 / 维度 / 跨维度累计）。 */
    private static int debugTracking(CommandContext<CommandSourceStack> ctx) {
        com.jhjack.relay.game.RelayGame.get().broadcast(Component.literal(
                "[自检] 追踪：" + com.jhjack.relay.game.TrackingSystem.debugState()));
        return 1;
    }

    /** {@code /relay debug bingomotion}：验证 relay 能否调用 Bingo 的"收到移动包"处理（假人补包是否可用）。 */
    private static int debugBingoMotion(CommandContext<CommandSourceStack> ctx) {
        var player = ctx.getSource().getPlayer();
        if (player == null) {
            ctx.getSource().sendFailure(Component.literal("只有玩家可以使用"));
            return 0;
        }
        boolean ok = com.jhjack.relay.game.BingoFakeMotion.feedFor(player);
        com.jhjack.relay.game.RelayGame.get().broadcast(Component.literal(
                "[自检] 假人移动补包反射：" + (ok ? "可用（已给 " + player.getName().getString() + " 记一次移动）"
                        : "不可用（Bingo 版本不匹配？）")).withStyle(ok ? ChatFormatting.GREEN : ChatFormatting.RED));
        return ok ? 1 : 0;
    }

    /** {@code /relay debug bingo}：打印 Bingo 状态/队伍/成绩，排查"收物品不涨进度"。 */
    private static int debugBingo(CommandContext<CommandSourceStack> ctx) {
        if (!com.jhjack.relay.bingo.BingoAdapter.available()) {
            ctx.getSource().sendFailure(Component.literal("没有检测到 Yet Another Minecraft BINGO"));
            return 0;
        }
        for (String line : com.jhjack.relay.game.RelayGame.get().debugBingo()) {
            com.jhjack.relay.game.RelayGame.get().broadcast(
                    Component.literal("[Bingo] " + line).withStyle(ChatFormatting.AQUA));
        }
        return 1;
    }

    /** 五子棋指令统一入口。 */
    private static int gomoku(CommandContext<CommandSourceStack> ctx, String action, int id) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            ctx.getSource().sendFailure(Component.literal("只有玩家可以使用"));
            return 0;
        }
        var manager = com.jhjack.relay.minigame.GomokuManager.get();
        boolean ok = switch (action) {
            case "join" -> manager.join(player, id);
            case "watch" -> manager.watch(player, id);
            case "leave" -> manager.leave(player, id);
            case "resign" -> manager.resign(player, id);
            case "stop" -> manager.stop(player, id);
            default -> false;
        };
        return ok ? 1 : 0;
    }

    /** 为 {@code /relay add} / {@code /relay team} / {@code /relayjoin} 提供动态队伍补全。 */
    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions> suggestTeamsWithGray(
            CommandContext<CommandSourceStack> ctx,
            com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        RelayGame game = RelayGame.get();
        var runtimes = game.runtimes();
        if (runtimes.isEmpty()) {
            builder.suggest("1");
            builder.suggest("2");
            builder.suggest("red");
            builder.suggest("blue");
        } else {
            for (int i = 0; i < runtimes.size(); i++) {
                var rt = runtimes.get(i);
                builder.suggest(String.valueOf(i + 1));
                if (game.isBingo() && rt.bingoTeamId() != null && !rt.bingoTeamId().isBlank()) {
                    builder.suggest(rt.bingoTeamId());
                    String colorKey = RelayGame.canonicalColorKey(rt.bingoTeamId());
                    if (!colorKey.isBlank()) {
                        builder.suggest(colorKey);
                    }
                } else {
                    String colorKey = RelayGame.canonicalColorKey(rt.scoreboardTeamName());
                    if (!colorKey.isBlank()) {
                        builder.suggest(colorKey);
                    }
                }
            }
        }
        builder.suggest("gray");
        return builder.buildFuture();
    }

    /** 把队伍写法（1-N / red / pink / bingo_pink / 灰队…）解析成 0 基序号或 {@link RelayGame#SPECTATOR_TEAM_INDEX}；无法识别返回 -1。 */
    private static int parseTeam(String team) {
        if (team == null || team.isBlank()) {
            return -1;
        }
        String t = team.trim().toLowerCase(java.util.Locale.ROOT);
        if (t.equals(RelayGame.SPECTATOR_TEAM) || t.equals("spectator") || t.equals("spectators")) {
            return RelayGame.SPECTATOR_TEAM_INDEX;
        }
        RelayGame game = RelayGame.get();
        // 先检查运行中队伍（例如 Bingo 随机抽到 bingo_gray 时，bingo_gray / gray 应命中该队伍而非旁观）
        int matched = game.teamIndexOfScoreboardTeam(team);
        if (matched >= 0 && (game.isBingo() || !(t.equals("gray") || t.equals("grey") || t.equals("灰") || t.equals("灰队")))) {
            return matched;
        }
        // 灰队（旁观·不参与接力）：/relayjoin gray、/relay team <玩家> 灰
        if (t.equals("gray") || t.equals("grey") || t.equals("灰") || t.equals("灰队") || t.contains("灰")) {
            return RelayGame.SPECTATOR_TEAM_INDEX;
        }
        try {
            int n = Integer.parseInt(t);
            if (n == 5 && game.runtimes().size() <= 4) {
                return RelayGame.SPECTATOR_TEAM_INDEX;
            }
            return n >= 1 ? n - 1 : -1;
        } catch (NumberFormatException e) {
            return matched;
        }
    }

    private static int addToQueue(CommandContext<CommandSourceStack> ctx, ServerPlayer target, int teamIndex) {
        RelayGame game = RelayGame.get();
        if (!game.addToQueue(target, teamIndex)) {
            if (game.runtimes().isEmpty() && teamIndex != RelayGame.SPECTATOR_TEAM_INDEX) {
                ctx.getSource().sendFailure(Component.literal("当前没有正在进行的接力"));
            } else if (teamIndex >= game.runtimes().size() && teamIndex != RelayGame.SPECTATOR_TEAM_INDEX) {
                ctx.getSource().sendFailure(Component.literal(
                        "队伍编号超出范围（可用：" + game.teamListDescription() + "）"));
            } else {
                ctx.getSource().sendFailure(Component.literal(target.getName().getString() + " 已经在队列里了（或用 /relay team 换队）"));
            }
            return 0;
        }
        return 1;
    }

    private static int joinQueue(CommandContext<CommandSourceStack> ctx, int teamIndex) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            ctx.getSource().sendFailure(Component.literal("只有玩家可以使用"));
            return 0;
        }
        if (teamIndex == RelayGame.SPECTATOR_TEAM_INDEX) {
            // 灰队：任何时刻都能"退出接力，只当旁观者"
            if (!RelayGame.get().moveToSpectatorTeam(player)) {
                ctx.getSource().sendFailure(Component.literal("加入灰队失败"));
                return 0;
            }
            return 1;
        }
        if (!RelayGame.get().isRunning()) {
            ctx.getSource().sendFailure(Component.literal("当前没有正在进行的接力"));
            return 0;
        }
        if (!RelayGame.get().addToQueue(player, teamIndex)) {
            ctx.getSource().sendFailure(Component.literal("加入失败（可能你已经在队列里了，或队伍不存在）"));
            return 0;
        }
        return 1;
    }

    private static int challenge(CommandContext<CommandSourceStack> ctx, int teams, int seconds) {
        List<ServerPlayer> players = ctx.getSource().getServer().getPlayerList().getPlayers();
        if (players.size() < teams) {
            ctx.getSource().sendFailure(Component.literal("在线玩家不足 " + teams + " 人，无法分成 " + teams + " 队"));
            return 0;
        }
        RelayGame.get().beginChallenge(players, teams, seconds);
        return 1;
    }

    /** {@code /relay bingo [队伍数]}：队伍与胜负交给 Bingo，relay 只做每队轮换接力。 */
    private static int bingo(CommandContext<CommandSourceStack> ctx, int teams) {
        if (!com.jhjack.relay.bingo.BingoAdapter.available()) {
            ctx.getSource().sendFailure(Component.literal(
                    "没有检测到 Yet Another Minecraft BINGO（yet-another-minecraft-bingo），无法开始 Bingo 模式"));
            return 0;
        }
        List<ServerPlayer> players = ctx.getSource().getServer().getPlayerList().getPlayers();
        if (players.isEmpty()) {
            ctx.getSource().sendFailure(Component.literal("当前没有在线玩家"));
            return 0;
        }
        RelayConfig cfg = com.jhjack.relay.RelayConfig.get();
        ctx.getSource().sendSuccess(() -> Component.literal("[自检] Bingo 状态="
                + com.jhjack.relay.bingo.BingoAdapter.statusName()
                + " ｜ 队伍=" + com.jhjack.relay.bingo.BingoAdapter.progressSummary()
                + " ｜ 指令树：" + com.jhjack.relay.bingo.BingoAdapter.describeCommands(
                        ctx.getSource().getServer())), false);
        RelayGame.get().beginBingo(players, cfg.baseTurnSeconds, teams);
        return 1;
    }

    private static int stop(CommandContext<CommandSourceStack> ctx) {
        RelayGame.get().stopGame("管理员手动结束");
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> ctx) {
        RelayGame game = RelayGame.get();
        CommandSourceStack source = ctx.getSource();
        source.sendSuccess(() -> Component.literal("=== 接力生存状态（"
                + (game.isBingo() ? "Bingo " + game.runtimes().size() + " 队"
                        : game.isChallenge() ? "挑战赛 " + game.runtimes().size() + " 队" : "经典") + "）===")
                .withStyle(ChatFormatting.GOLD), false);
        if (game.isChallenge()) {
            for (com.jhjack.relay.game.RelayRuntime rt : game.runtimes()) {
                source.sendSuccess(() -> Component.literal("【" + rt.teamName() + "】"
                        + rt.phase() + " ｜ 第 " + rt.round() + " 轮 ｜ 第 " + rt.turnNumber() + " 回合 ｜ 剩余 "
                        + RelayGame.formatTime(rt.remainingSeconds())
                        + (rt.isFinished() ? " ｜ 已击杀末影龙" : "")), false);
                source.sendSuccess(() -> Component.literal("    顺序：" + rt.queueDescription()), false);
                if (rt.normalTask() != null) {
                    source.sendSuccess(() -> Component.literal("    常规任务：" + rt.normalTask().def.displayName()), false);
                }
                if (rt.suddenTask() != null) {
                    source.sendSuccess(() -> Component.literal("    突发任务：" + rt.suddenTask().def.displayName()), false);
                }
            }
        } else {
            com.jhjack.relay.game.RelayRuntime rt = game.primary();
            source.sendSuccess(() -> Component.literal("阶段：" + game.phase()
                    + " ｜ 第 " + game.round() + " 轮 ｜ 第 " + game.turnNumber() + " 回合"), false);
            ServerPlayer runner = game.currentRunner();
            source.sendSuccess(() -> Component.literal("当前接力者："
                    + (runner == null ? "无" : runner.getName().getString())
                    + " ｜ 剩余 " + RelayGame.formatTime(game.remainingSeconds())), false);
            source.sendSuccess(() -> Component.literal("接力顺序：" + game.queueDescription()), false);
            if (rt != null && rt.normalTask() != null) {
                source.sendSuccess(() -> Component.literal("常规任务：" + rt.normalTask().def.displayName()), false);
            }
            if (rt != null && rt.suddenTask() != null) {
                source.sendSuccess(() -> Component.literal("突发任务：" + rt.suddenTask().def.displayName()), false);
            }
        }
        for (PlayerStats st : game.stats().values()) {
            source.sendSuccess(() -> Component.literal(st.summary()), false);
        }
        return 1;
    }

    private static int tasks(CommandContext<CommandSourceStack> ctx, int page) {
        CommandSourceStack source = ctx.getSource();
        java.util.List<TaskDefinition> all = RelayTasks.all();
        int perPage = 10;
        int pages = Math.max(1, (all.size() + perPage - 1) / perPage);
        int p = Math.max(1, Math.min(pages, page));
        int from = (p - 1) * perPage;
        int to = Math.min(all.size(), from + perPage);
        source.sendSuccess(() -> Component.literal("共 " + all.size() + " 个任务（第 " + p + "/" + pages
                + " 页，用 /relay tasks <页码> 翻页，用 /relay debug taskinfo <编号> 看判定口径）")
                .withStyle(ChatFormatting.GOLD), false);
        for (TaskDefinition def : all.subList(from, to)) {
            String time = def.hasTimer() ? (def.durationSeconds() / 60) + "m" + (def.durationSeconds() % 60) + "s" : "结算";
            source.sendSuccess(() -> Component.literal("#" + def.id() + " [" + def.kind().label() + "·"
                    + def.dimension().label() + "] " + def.displayName() + " ｜ " + time
                    + " ｜ ✔" + def.reward().describe() + " ｜ ✘" + def.penalty().describe()), false);
        }
        return 1;
    }

    /** /relay debug taskinfo <编号>：看一条任务的完整定义与判定口径（用来核对任务是否正确）。 */
    private static int debugTaskInfo(CommandContext<CommandSourceStack> ctx, int id) {
        TaskDefinition def = RelayTasks.byId(id);
        if (def == null) {
            ctx.getSource().sendFailure(Component.literal("没有编号为 " + id + " 的任务（共 "
                    + RelayTasks.count() + " 条，编号连续 1–" + RelayTasks.count() + "）"));
            return 0;
        }
        var game = com.jhjack.relay.game.RelayGame.get();
        String time = def.hasTimer()
                ? (def.durationSeconds() / 60) + " 分 " + (def.durationSeconds() % 60) + " 秒"
                : "回合结束时判定";
        game.broadcast(Component.literal("── #" + def.id() + " " + def.displayName()
                + " ──").withStyle(ChatFormatting.GOLD));
        game.broadcast(Component.literal("类型：" + def.kind().label() + " ｜ 维度：" + def.dimension().label()
                + " ｜ 时限：" + time).withStyle(ChatFormatting.YELLOW));
        game.broadcast(Component.literal("判定口径：" + def.requirement().describe())
                .withStyle(ChatFormatting.WHITE));
        game.broadcast(Component.literal("判定方式：" + com.jhjack.relay.task.TaskEvaluator.describeRule(def)
                + " ｜ 判定字段：" + def.requirement().type().name()).withStyle(ChatFormatting.GRAY));
        game.broadcast(Component.literal("成功奖励：" + def.reward().describe() + " ｜ 失败惩罚："
                + def.penalty().describe()).withStyle(ChatFormatting.GRAY));
        game.broadcast(Component.literal("用 /relay task " + def.id()
                + " 立刻派发给当前接力者，再用 /relay debug eval 看实时判定").withStyle(ChatFormatting.DARK_GRAY));
        return 1;
    }

    /** /relay debug player <名字>：排查"人物卡住/不同步"用的玩家状态快照。 */
    private static int debugPlayer(CommandContext<CommandSourceStack> ctx, String name) {
        var game = RelayGame.get();
        var server = ctx.getSource().getServer();
        net.minecraft.server.level.ServerPlayer p = null;
        for (net.minecraft.server.level.ServerPlayer online : server.getPlayerList().getPlayers()) {
            if (online.getName().getString().equalsIgnoreCase(name)) {
                p = online;
                break;
            }
        }
        if (p == null) {
            ctx.getSource().sendFailure(Component.literal("没有在线的玩家 " + name));
            return 0;
        }
        boolean chunkLoaded = p.level() instanceof net.minecraft.server.level.ServerLevel level
                && level.hasChunkAt(p.blockPosition());
        boolean frozen = p.level().tickRateManager().isFrozen();
        game.broadcast(Component.literal("[自检] " + p.getName().getString() + "：模式=" + p.gameMode()
                + " 血量=" + p.getHealth() + " 死亡中=" + p.isDeadOrDying() + " 旁观=" + p.isSpectator()
                + " 已移除=" + p.isRemoved()));
        game.broadcast(Component.literal("  位置=" + String.format("%.1f, %.1f, %.1f",
                        p.getX(), p.getY(), p.getZ()) + " 维度=" + p.level().dimension().identifier()
                + " 区块已加载=" + chunkLoaded + " 世界tick冻结=" + frozen + " 骑乘=" + (p.getVehicle() != null)));
        game.broadcast(Component.literal("  连接=" + (p.connection != null ? "在线" : "无")
                + " ｜ 当前线程=" + Thread.currentThread().getName()
                + " ｜ 轮换无敌剩余=" + game.graceSecondsLeft(p) + "s"));
        return 1;
    }

    /** /relay debug eval：把当前所有任务的"实时判定"打出来（核对任务执行是否正确）。 */
    private static int debugEval(CommandContext<CommandSourceStack> ctx) {
        var game = com.jhjack.relay.game.RelayGame.get();
        if (game.runtimes().isEmpty()) {
            game.broadcast(Component.literal("[自检] 当前没有队伍（先 /relay start 开局）"));
            return 0;
        }
        for (var rt : game.runtimes()) {
            for (String line : rt.evaluateReport()) {
                game.broadcast(Component.literal(line));
            }
        }
        return 1;
    }

    /** /relay debug respawnpoint：打印感染队 / 通关队各自的队伍重生点。 */
    private static int showRespawnPoints(CommandContext<CommandSourceStack> ctx) {
        var game = com.jhjack.relay.game.RelayGame.get();
        if (game.infectionTeam() == null) {
            ctx.getSource().sendSuccess(() -> Component.literal("当前没有进行中的感染模式对局"), false);
            return 0;
        }
        for (var rt : game.allTeams()) {
            String where = rt.respawnPos() == null ? "未记录"
                    : rt.respawnDim().identifier() + " " + String.format("%.1f, %.1f, %.1f",
                    rt.respawnPos().x, rt.respawnPos().y, rt.respawnPos().z);
            ctx.getSource().sendSuccess(() -> Component.literal("【" + rt.teamName() + "】重生点 = " + where)
                    .withStyle(ChatFormatting.AQUA), false);
        }
        ctx.getSource().sendSuccess(() -> Component.literal(
                "用 /relay debug respawnpoint set <感染|通关> 把自己当前位置设成该队重生点"), false);
        return 1;
    }

    /** /relay debug respawnpoint set <队伍>：把执行者当前位置设为该队的队伍重生点。 */
    private static int setRespawnPoint(CommandContext<CommandSourceStack> ctx, String team) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            ctx.getSource().sendFailure(Component.literal("只有玩家可以使用（用你的位置作为重生点）"));
            return 0;
        }
        var game = com.jhjack.relay.game.RelayGame.get();
        String key = team == null ? "" : team.trim().toLowerCase();
        com.jhjack.relay.game.RelayRuntime target = null;
        if (game.isInfection()) {
            if (key.equals("感染") || key.equals("infected") || key.equals("infect")
                    || key.equals("1") || key.equals("red") || key.equals("感染队")) {
                target = game.infectionTeam();
            } else if (key.equals("通关") || key.equals("clear") || key.equals("2")
                    || key.equals("通关队")) {
                target = game.clearTeam();
            }
        }
        if (target == null) {
            int index = parseTeam(key);
            var teams = game.allTeams();
            if (index >= 0 && index < teams.size()) {
                target = teams.get(index);
            }
        }
        if (target == null) {
            ctx.getSource().sendFailure(Component.literal("找不到队伍：" + team
                    + "（感染模式可用：感染 / 通关）"));
            return 0;
        }
        target.recordRespawnPoint(player.level().dimension(), player.position());
        String name = target.teamName();
        ctx.getSource().sendSuccess(() -> Component.literal("已把【" + name + "】的重生点设为你的位置："
                + String.format("%.1f, %.1f, %.1f", player.getX(), player.getY(), player.getZ()))
                .withStyle(ChatFormatting.GREEN), false);
        return 1;
    }

    /**
     * /relay debug solid [on|off|auto]：手动热切换**自己**的旁观者第二态（无法穿墙），
     * {@code auto} = 恢复自动规则。需要客户端也装本 mod 才能看到碰撞效果。
     */
    private static int debugSolid(CommandContext<CommandSourceStack> ctx, String mode) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player == null) {
            ctx.getSource().sendFailure(Component.literal("只有玩家可以使用"));
            return 0;
        }
        var game = com.jhjack.relay.game.RelayGame.get();
        Boolean value = "on".equals(mode) ? Boolean.TRUE : "off".equals(mode) ? Boolean.FALSE : null;
        game.setSolidSpectatorOverride(player, value);
        String now = game.isSolidSpectator(player.getUUID()) ? "无法穿墙态" : "原版旁观态";
        String hint = value == null ? "自动" : mode;
        player.sendSystemMessage(Component.literal("旁观者状态：" + now + "（模式 " + hint + "）")
                .withStyle(ChatFormatting.AQUA));
        // 顺带把 auto 的判据摊开（为什么是这个状态），省得靠猜
        player.sendSystemMessage(Component.literal(game.describeSolidRule(player))
                .withStyle(ChatFormatting.GRAY));
        return 1;
    }

    /** /relay debug respawninfo：打印每名感染者的"重生点距离 → x → 总等待"。 */
    private static int debugRespawnInfo(CommandContext<CommandSourceStack> ctx) {
        var game = com.jhjack.relay.game.RelayGame.get();
        com.jhjack.relay.RelayConfig cfg = com.jhjack.relay.RelayConfig.get();
        if (!game.isInfection()) {
            game.broadcast(Component.literal("[自检] 重生冷却只在感染模式生效（当前不是感染模式）"));
            return 0;
        }
        game.broadcast(Component.literal("[自检] 重生冷却：基础 " + cfg.infectionRespawnBaseSeconds
                + "s ｜ x 上限 " + cfg.infectionRespawnMaxBonusSeconds + "s ｜ 衰减距离 "
                + cfg.infectionRespawnRangeBlocks + " 格 ｜ 通关者重生等待 " + cfg.clearRespawnDelaySeconds + "s"));
        var infection = game.infectionTeam();
        var clear = game.clearTeam();
        if (infection == null || clear == null) {
            game.broadcast(Component.literal("（没有感染队/通关队）"));
            return 0;
        }
        var runner = clear.currentRunner();
        game.broadcast(Component.literal("通关者：" + (runner != null ? runner.getName().getString() : "无")));
        for (net.minecraft.server.level.ServerPlayer p : infection.onlineMembers()) {
            double distance = game.respawnDistanceToClear(p, clear);
            int bonus = game.respawnBonus(distance);
            game.broadcast(Component.literal("· " + p.getName().getString() + "：重生点距通关者 "
                    + (distance < 0 ? "跨维度（x=0）" : Math.round(distance) + " 格")
                    + " → x=" + bonus + " → 总等待 " + (cfg.infectionRespawnBaseSeconds + bonus) + " 秒"));
        }
        return 1;
    }
}
