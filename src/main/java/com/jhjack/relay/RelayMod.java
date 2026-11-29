package com.jhjack.relay;

import com.jhjack.relay.command.RelayCommand;
import com.jhjack.relay.game.RelayGame;
import com.jhjack.relay.net.RelayNetworking;
import com.jhjack.relay.task.RelayTasks;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityCombatEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.item.BlockItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 接力生存通关 —— 主入口。
 */
public class RelayMod implements ModInitializer {

    public static final String MOD_ID = "relay_survival";
    public static final Logger LOGGER = LoggerFactory.getLogger("RelaySurvival");

    @Override
    public void onInitialize() {
        // 世界重置申请：必须在世界加载之前处理（删世界目录 + 改 level-seed）
        com.jhjack.relay.util.WorldResetter.applyPendingReset();
        RelayConfig.load();
        RelayNetworking.registerCommon();
        registerEvents();
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) -> RelayCommand.register(dispatcher));
        LOGGER.info("[RelaySurvival] 已加载，任务总数 {}", RelayTasks.count());
    }

    private void registerEvents() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> RelayGame.get().attachServer(server));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            RelayGame.get().attachServer(server);
            RelayGame.get().ensureScoreboardTeams();   // 开局前就能用 /team join 分队
            RelayGame.get().ensureHealthObjective();   // ❤ 血量计分板（名字下方显示）
            RelayGame.get().logPortalMixinSelfCheck(); // 传送门 Mixin/映射自检（写进日志）
            RelayGame.get().applyServerGameRules();    // 旁观不加载区块 + 立即重生
            RelayGame.get().logMannequinSelfCheck();   // 替身实体自检
            RelayGame.get().cleanupStaleWaitMarkers(); // 清理上次残留的替身假人
            com.jhjack.relay.game.RewardSystem.logSelfCheck();    // 通关队奖励自检
            com.jhjack.relay.game.TrackingSystem.logSelfCheck();  // 追踪指南针/鞘翅/烟花自检
            LOGGER.info("[RelaySurvival] 任务表自检：{} 条 ｜ {} ｜ 任务系统：{}",
                    RelayTasks.count(), RelayTasks.validateNumbering(),
                    com.jhjack.relay.RelayConfig.get().tasksEnabled ? "启用" : "已禁用（不派发任何任务）");
            // Bingo 适配自检：装了就把 API 桥接初始化好，没装就说明 Bingo 模式不可用
            boolean bingoReady = com.jhjack.relay.bingo.BingoAdapter.bridge() != null;
            LOGGER.info("[RelaySurvival] Bingo 自检：{}",
                    bingoReady
                            ? "已对接（/relay bingo 可用，状态 " + com.jhjack.relay.bingo.BingoAdapter.statusName()
                              + "，读到 " + com.jhjack.relay.bingo.BingoAdapter.teams().size() + " 支队伍）"
                            : "未检测到 yet-another-minecraft-bingo（Bingo 模式不可用，其余模式不受影响）");
            if (bingoReady) {
                // 把 /bingo 真实注册的子指令打出来：不同版本/权限配置下 join 之类可能被隐藏或改名
                LOGGER.info("[RelaySurvival] Bingo 指令树：{}", com.jhjack.relay.bingo.BingoAdapter.describeCommands(server));
                // 诊断：-Drelay.test.bingoShuffle=2 时在开服时试跑一次 /bingo shuffleteams，验证指令是否存在
                String testShuffle = System.getProperty("relay.test.bingoShuffle");
                if (testShuffle != null && !testShuffle.isBlank()) {
                    int teams = 2;
                    try {
                        teams = Integer.parseInt(testShuffle.trim());
                    } catch (NumberFormatException ignored) {
                        // 用默认值
                    }
                    LOGGER.info("[RelaySurvival][test] shuffleteams 前队伍数={}",
                            com.jhjack.relay.bingo.BingoAdapter.teams().size());
                    String result = com.jhjack.relay.bingo.BingoAdapter.executeCommand(
                            server, "bingo shuffleteams " + teams);
                    LOGGER.info("[RelaySurvival][test] /bingo shuffleteams {} → {}", teams, result);
                    LOGGER.info("[RelaySurvival][test] shuffleteams 后队伍数={}",
                            com.jhjack.relay.bingo.BingoAdapter.teams().size());
                }
            }
            com.jhjack.relay.RelayConfig cfg = com.jhjack.relay.RelayConfig.get();
            com.jhjack.relay.game.RelayGame game = RelayGame.get();
            LOGGER.info("[RelaySurvival] 重生冷却自检：感染者基础={}s ｜ x 上限={}s（距离 0 格）｜ 衰减距离={} 格"
                            + " ｜ 采样 x：0格={} 100格={} 200格={} 300格={} ｜ 通关者阵亡后下一位等待={}s",
                    cfg.infectionRespawnBaseSeconds, cfg.infectionRespawnMaxBonusSeconds,
                    cfg.infectionRespawnRangeBlocks,
                    game.respawnBonus(0), game.respawnBonus(100), game.respawnBonus(200), game.respawnBonus(300),
                    cfg.clearRespawnDelaySeconds);
            // v1.44.0：不完全掉落百分比 → keep_inventory 判定自检
            LOGGER.info("[RelaySurvival] 死亡掉落自检：通关者 掉落={}% 经验={}% ｜ 感染者 掉落={}% 经验={}%"
                            + " ｜ 普通/挑战/Bingo keepInventory={} ｜ 感染模式 keepInventory={}（四项全 100% 才 false）",
                    cfg.clearDropPercent, cfg.clearXpLossPercent,
                    cfg.infectedDropPercent, cfg.infectedXpLossPercent,
                    cfg.needsPartialDeathKeep(false), cfg.needsPartialDeathKeep(true));
            // v1.47.0：开局装备与 Bingo 轮换补给自检
            LOGGER.info("[RelaySurvival] 开局装备自检：/relay kit 已保存 {} 件 ｜ Bingo 轮换补给：{}",
                    com.jhjack.relay.game.KitManager.savedItemCount(),
                    com.jhjack.relay.game.SupplyManager.describe());
            // v1.47.0：不掉落物品标签
            try {
                var registry = server.registryAccess()
                        .lookupOrThrow(net.minecraft.core.registries.Registries.ITEM);
                var tag = registry.getOrThrow(RelayGame.KEEP_ON_PARTIAL_DEATH_TAG);
                int n = 0;
                for (var holder : tag) {
                    n++;
                }
                LOGGER.info("[RelaySurvival] 不掉落标签自检：relay_survival:keep_on_partial_death 里有 {} 件物品",
                        n);
            } catch (Throwable t) {
                LOGGER.warn("[RelaySurvival] 不掉落标签读取失败（数据包没加载？）", t);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> RelayGame.get().onServerStopped());

        ServerTickEvents.END_SERVER_TICK.register(server -> RelayGame.get().onServerTick(server));

        // 进服：只做"记录 + 排队"，真正的处理放到本 tick 的任务队列里，
        // 这样即使我们的逻辑再慢也不会卡住玩家登录（避免"重进超时"）。
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            if (player == null) {
                return;
            }
            String name = player.getName().getString();
            LOGGER.info("[RelaySurvival] JOIN：{} 已连接（线程 {}），排队处理中",
                    name, Thread.currentThread().getName());
            server.execute(() -> {
                long started = System.nanoTime();
                try {
                    RelayGame.get().onPlayerJoin(player);
                } catch (Throwable t) {
                    // 进服流程绝对不能被本模组的任何逻辑打断
                    LOGGER.error("[RelaySurvival] 进服处理异常（已忽略）", t);
                } finally {
                    LOGGER.info("[RelaySurvival] JOIN 处理完成：{}（{} ms）",
                            name, (System.nanoTime() - started) / 1_000_000L);
                }
                // 诊断：-Drelay.test.bingoFlow=true 时，第一个玩家进来后自动跑一遍
                // /bingo shuffleteams → /relay bingo，用来端到端验证"没分队也能开局"
                if (Boolean.getBoolean("relay.test.bingoFlow")) {
                    runBingoFlowTestOnce(server);
                }
                // 诊断：-Drelay.test.deathDrop=true 时，普通模式开局 → 给接力者物品/经验 → /kill，
                // 验证 keep_inventory + 手动"不完全掉落"是否按百分比生效（v1.44.0）
                if (Boolean.getBoolean("relay.test.deathDrop")) {
                    runDeathDropTestOnce(server);
                }
                // 诊断：-Drelay.test.leash=true 时验证 Bingo 旁观牵引（v1.45.0 规则 A）
                if (Boolean.getBoolean("relay.test.leash")) {
                    runBingoLeashTestOnce(server);
                }
                if (Boolean.getBoolean("relay.test.v146")) {
                    runV146TestOnce(server);
                }
                if (Boolean.getBoolean("relay.test.v147")) {
                    runV147TestOnce(server);
                }
                if (Boolean.getBoolean("relay.test.v1471")) {
                    runV1471TestOnce(server);
                }
                // 诊断：-Drelay.test.settingsEcho=true 时，玩家进服 5 秒后自动打开一次设置界面，
                // 用于对比"界面回读值 vs 服务端实际配置"（排查重开界面回退默认值）
                if (Boolean.getBoolean("relay.test.settingsEcho")) {
                    runSettingsEchoOnce(server);
                }
            });
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            try {
                ServerPlayer p = handler.getPlayer();
                LOGGER.info("[RelaySurvival] DISCONNECT：{}（线程 {}）",
                        p != null ? p.getName().getString() : "?",
                        Thread.currentThread().getName());
                RelayGame.get().onPlayerDisconnect(p);
            } catch (Throwable t) {
                LOGGER.error("[RelaySurvival] 断线处理异常（已忽略）", t);
            }
        });

        // 聊天隔离（第一层，最直接）：取消原版广播，自己按"旁观/生存"分组投递
        net.fabricmc.fabric.api.message.v1.ServerMessageEvents.ALLOW_CHAT_MESSAGE.register(
                (message, sender, bound) -> {
                    RelayGame game = RelayGame.get();
                    if (!game.chatIsolationActive()) {
                        return true;
                    }
                    game.redeliverChat(message, sender, bound);
                    return false;   // 已自行投递，取消原版广播
                });

        // 五子棋落子（客户端点击棋盘）
        net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.registerGlobalReceiver(
                com.jhjack.relay.net.RelayGomokuMovePayload.TYPE,
                (payload, context) -> context.server().execute(() ->
                        com.jhjack.relay.minigame.GomokuManager.get()
                                .move(context.player(), payload.id(), payload.row(), payload.col())));

        // 五子棋 UI 按钮（认输 / 离开 / 结束这桌）
        net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.registerGlobalReceiver(
                com.jhjack.relay.net.RelayGomokuActionPayload.TYPE,
                (payload, context) -> context.server().execute(() ->
                        com.jhjack.relay.minigame.GomokuManager.get()
                                .handleAction(context.player(), payload.id(), payload.action())));

        // 设置界面提交的参数：写入配置（固化），可选立刻开局
        net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.registerGlobalReceiver(
                com.jhjack.relay.net.RelaySetupApplyPayload.TYPE,
                (payload, context) -> context.server().execute(() -> {
                    RelayConfig cfg = RelayConfig.get();
                    cfg.gameMode = switch (payload.mode()) {
                        case 1 -> "challenge";
                        case 2 -> "infection";
                        case 3 -> "bingo";
                        default -> "classic";
                    };
                    cfg.challengeTeams = Math.max(2, Math.min(4, payload.teams()));
                    cfg.baseTurnSeconds = Math.max(60, Math.min(7200, payload.seconds()));
                    cfg.infectionTurnSeconds = Math.max(30, Math.min(3600, payload.infectionSeconds()));
                    cfg.infectionMaxHealth = Math.max(1f, Math.min(200f, payload.infectionHealth()));
                    cfg.scaleTasksByTurnLength = payload.scaleTasks();
                    cfg.rewardTimeChance = Math.max(0, Math.min(100, payload.rewardTimeChance()));
                    cfg.rewardItemChance = Math.max(0, Math.min(100, payload.rewardItemChance()));
                    cfg.rewardExpireMinutes = Math.max(1, Math.min(120, payload.rewardExpire()));
                    cfg.rewardKillCooldownMinutes = Math.max(0, Math.min(60, payload.rewardCooldown()));
                    cfg.rewardTimeBonusSeconds = Math.max(5, Math.min(600, payload.rewardBonus()));
                    cfg.applyRespawnCfg(payload.respawnCfg());
                    cfg.elytraRewardEnabled = payload.elytraReward();
                    cfg.save();
                    LOGGER.info("[RelaySurvival] {} 保存设置：模式={} 队伍={} 回合={}s 感染回合={}s 感染血量={} 任务缩放={}",
                            context.player().getName().getString(), cfg.gameMode, cfg.challengeTeams,
                            cfg.baseTurnSeconds, cfg.infectionTurnSeconds, cfg.infectionMaxHealth,
                            cfg.scaleTasksByTurnLength);
                    LOGGER.info("[RelaySurvival] 奖励设置：x={}% y={}% 时长={}s 过期={}min 击杀冷却={}min",
                            cfg.rewardTimeChance, cfg.rewardItemChance, cfg.rewardTimeBonusSeconds,
                            cfg.rewardExpireMinutes, cfg.rewardKillCooldownMinutes);
                    LOGGER.info("[RelaySurvival] 重生冷却：感染者基础={}s x上限={}s 衰减距离={}格 通关者等待={}s",
                            cfg.infectionRespawnBaseSeconds, cfg.infectionRespawnMaxBonusSeconds,
                            cfg.infectionRespawnRangeBlocks, cfg.clearRespawnDelaySeconds);
                    LOGGER.info("[RelaySurvival] 开局限制：感染队冻结={}s / 失明={}s ｜ 旁观者第二态={} ｜ Dream 皮肤={}",
                            cfg.infectionFreezeSeconds, cfg.infectionBlindSeconds,
                            cfg.solidSpectatorEnabled, cfg.clearRunnerDreamSkin);
                    LOGGER.info("[RelaySurvival] 奖励与无敌：每次奖励 1~{} 个 ｜ 奖励过期 {} ｜ 通关者无敌 {}s ｜ 感染者无敌 {}s ｜ 感染者阵亡损失经验 {}%",
                            cfg.rewardGrantsMax,
                            cfg.rewardIsPermanent() ? "永久（直到被消耗）" : cfg.rewardExpireMinutes + " 分钟",
                            cfg.clearGraceSeconds, cfg.infectionGraceSeconds, cfg.infectedXpLossPercent);
                    // 总开关可能刚被改：立刻重算一次（否则要等下一局 / 下一个 10 tick）
                    com.jhjack.relay.game.RelayGame.get().refreshSolidSpectators();
                    // 任务系统开关：立刻应用到正在跑的各队
                    com.jhjack.relay.game.RelayGame.get().applyTasksSetting();
                    context.player().sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            "设置已保存：模式=" + switch (payload.mode()) {
                                case 1 -> "挑战赛";
                                case 2 -> "感染模式";
                                case 3 -> "Bingo";
                                default -> "普通通关";
                            } + " ｜ 回合 " + (cfg.baseTurnSeconds / 60) + " 分钟 ｜ 感染队 "
                                    + (cfg.infectionTurnSeconds / 60) + " 分钟 / " + (int) cfg.infectionMaxHealth + " 血")
                            .withStyle(net.minecraft.ChatFormatting.GREEN));
                    if (!payload.startNow()) {
                        return;
                    }
                    java.util.List<net.minecraft.server.level.ServerPlayer> players =
                            context.server().getPlayerList().getPlayers();
                    if (players.isEmpty()) {
                        return;
                    }
                    switch (payload.mode()) {
                        case 1 -> RelayGame.get().beginChallenge(players, cfg.challengeTeams, cfg.baseTurnSeconds);
                        case 2 -> RelayGame.get().beginInfection(players, cfg.baseTurnSeconds,
                                cfg.infectionTurnSeconds, cfg.infectionMaxHealth);
                        case 3 -> RelayGame.get().beginBingo(players, cfg.baseTurnSeconds);
                        default -> RelayGame.get().beginGame(players, cfg.baseTurnSeconds);
                    }
                }));

        // 击杀
        ServerEntityCombatEvents.AFTER_KILLED_OTHER_ENTITY.register(
                (level, killer, killed, damageSource) -> RelayGame.get().onKill(killer, killed));
        // 受伤（不阻止伤害；通关队奖励可以直接取消某次伤害：腾云 / 摔落免疫）
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (entity instanceof ServerPlayer player) {
                // 轮换无敌（v1.41.4）：无敌期间**免疫一切伤害**
                if (com.jhjack.relay.game.RelayGame.get().isGraceProtected(player)) {
                    return false;
                }
                // 轮换无敌期间**打不到其他玩家**（打生物、打怪照常）
                if (source.getEntity() instanceof ServerPlayer attacker
                        && attacker != player
                        && com.jhjack.relay.game.RelayGame.get().isGraceProtected(attacker)) {
                    return false;
                }
                if (com.jhjack.relay.game.RewardSystem.onIncomingDamage(player, source, amount)) {
                    return false;   // 取消这次伤害
                }
                RelayGame.get().onDamaged(player);
            }
            return true;
        });

        // 蓄力奖励（v1.41.5）：暴击箭命中感染者 → 等效"力量附魔 +5 级"的额外伤害（共 2 发）
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseAmount, damageTaken, blocked) -> {
            if (entity instanceof ServerPlayer victim) {
                com.jhjack.relay.game.RewardSystem.onChargedArrowHit(victim, source, baseAmount);
            }
        });

        // 致命伤拦截（感染模式）：不真死，改为"变旁观 + 重生冷却"。
        // 返回 false = 取消这次死亡 → 没有死亡界面、没有复活包、不走 PlayerList#respawn 重建实体，
        // 从根上避免"服务端/客户端不同步 / 重生按钮卡灰 / 退服后进不来"。
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> {
            if (entity instanceof ServerPlayer player) {
                try {
                    if (RelayGame.get().interceptLethalDamage(player, source)) {
                        LOGGER.info("[RelaySurvival] 已拦截 {} 的致命伤（改为旁观 + 重生冷却）",
                                player.getName().getString());
                        return false;
                    }
                } catch (Throwable t) {
                    LOGGER.error("[RelaySurvival] 致命伤拦截异常（放行，让它正常死亡）", t);
                }
            }
            return true;
        });

        // 末影龙死亡（哪支队伍的龙由管理器判定）+ 玩家死亡（感染模式换队；兜底）
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof EnderDragon && entity.level() instanceof net.minecraft.server.level.ServerLevel level) {
                RelayGame.get().onDragonKilled(level);
            } else if (entity instanceof ServerPlayer player) {
                try {
                    RelayGame.get().onPlayerDeath(player);
                } catch (Throwable t) {
                    LOGGER.error("[RelaySurvival] 处理玩家死亡异常（已忽略）", t);
                }
            }
        });

        // 跨维度
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register(
                (player, origin, destination) -> RelayGame.get().onPlayerChangedLevel(player));

        // 破坏方块
        PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
            if (player instanceof ServerPlayer serverPlayer) {
                RelayGame.get().onBlockBroken(serverPlayer);
            }
        });

        // 放置方块（两段式确认，见 RelayGame#onUseBlockItem）
        UseBlockCallback.EVENT.register((player, level, hand, hitResult) -> {
            if (player instanceof ServerPlayer serverPlayer
                    && !level.isClientSide()
                    && player.getItemInHand(hand).getItem() instanceof BlockItem) {
                RelayGame.get().onUseBlockItem(serverPlayer, hitResult.getBlockPos(), hitResult.getDirection());
            }
            return InteractionResult.PASS;
        });

        // 攻击实体
        AttackEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
            if (player instanceof ServerPlayer serverPlayer) {
                RelayGame.get().onAttack(serverPlayer, entity);
                // 通关队奖励「浸血」：首次击打感染者
                com.jhjack.relay.game.RewardSystem.onRunnerAttackedInfector(serverPlayer, entity);
            }
            return InteractionResult.PASS;
        });

        // 右键实体：与猪灵完成交易（任务 #46，手持金锭）
        UseEntityCallback.EVENT.register((player, level, hand, entity, hitResult) -> {
            if (player instanceof ServerPlayer serverPlayer
                    && entity instanceof net.minecraft.world.entity.monster.piglin.Piglin piglin
                    && !piglin.isBaby()
                    && serverPlayer.getItemInHand(hand).is(net.minecraft.world.item.Items.GOLD_INGOT)) {
                RelayGame.get().onPiglinTrade(serverPlayer);
            }
            return InteractionResult.PASS;
        });
    }

    // ================================================================= 诊断钩子（默认关闭）

    private static boolean bingoFlowTested;

    /**
     * 端到端自测：等第一个玩家进服 → {@code /bingo shuffleteams 2} → {@code /relay bingo}，
     * 再把结果打进日志。只有 {@code -Drelay.test.bingoFlow=true} 时才会执行一次。
     */
    private static void runBingoFlowTestOnce(net.minecraft.server.MinecraftServer server) {
        if (bingoFlowTested) {
            return;
        }
        bingoFlowTested = true;
        final boolean withBots = Boolean.getBoolean("relay.test.carpetBots");
        // 注意：**绝不能在主线程 sleep**（会卡 tick、触发服务端看门狗）——等待一律放独立线程
        Thread setup = new Thread(() -> {
            try {
                Thread.sleep(3000L);
                if (withBots) {
                    for (String bot : java.util.List.of("BotA", "BotB", "BotC")) {
                        server.execute(() -> LOGGER.info("[RelaySurvival][flow] spawn 假人 {} → {}", bot,
                                com.jhjack.relay.bingo.BingoAdapter.executeCommand(server, "player " + bot + " spawn")));
                    }
                    // Carpet 的 spawn 是异步的（还要查 Mojang 档案），轮询等在线人数到齐
                    for (int i = 0; i < 120 && server.getPlayerList().getPlayers().size() < 4; i++) {
                        Thread.sleep(500L);
                    }
                }
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> runBingoFlowBody(server));
        }, "relay-bingo-flow-setup");
        setup.setDaemon(true);
        setup.start();
    }

    /** 自测主体（在主线程跑：不能有任何 sleep/阻塞）。 */
    private static void runBingoFlowBody(net.minecraft.server.MinecraftServer server) {
        // 用 final 的可变列表，方便后续使用（lambda 里不能重新赋值）
        final java.util.List<net.minecraft.server.level.ServerPlayer> players =
                new java.util.ArrayList<>(server.getPlayerList().getPlayers());
        LOGGER.info("[RelaySurvival][flow] 开始自测：在线 {} 人 ｜ 分队列前 Bingo 队伍数={}",
                players.size(), com.jhjack.relay.bingo.BingoAdapter.teams().size());
            String shuffle = com.jhjack.relay.bingo.BingoAdapter.executeCommand(server, "bingo shuffleteams 2");
            LOGGER.info("[RelaySurvival][flow] /bingo shuffleteams 2 → {}", shuffle);
            for (com.jhjack.relay.bingo.BingoTeamView team : com.jhjack.relay.bingo.BingoAdapter.teams()) {
                LOGGER.info("[RelaySurvival][flow]   队伍 {}（{}）成员={}", team.id(), team.label(),
                        team.players().size());
            }
            // 模拟"玩家之前手动 /bingo end"留下的粘性结束标记：修复前会在几秒内把 relay 自己停掉
            com.jhjack.relay.bingo.BingoAdapter.debugSetEnded(true);
            LOGGER.info("[RelaySurvival][flow] 已模拟过期的\"Bingo 已结束\"标记，开始 beginBingo");
            RelayGame.get().beginBingo(players, com.jhjack.relay.RelayConfig.get().baseTurnSeconds, 2);
            LOGGER.info("[RelaySurvival][flow] beginBingo 后：模式={} ｜ relay 队数={}",
                    RelayGame.get().mode(), RelayGame.get().runtimes().size());
            for (var rt : RelayGame.get().runtimes()) {
                LOGGER.info("[RelaySurvival][flow]   relay 队 {}（Bingo {}）成员数={}",
                        rt.teamName(), rt.bingoTeamId(), rt.order().size());
            }
            // 6 秒后再看一次：Bingo 是否真的进入 PLAYING（这一步以前失败 → 收物品不涨进度）
            Thread watch = new Thread(() -> {
                try {
                    Thread.sleep(6000L);
                } catch (InterruptedException ignored) {
                    return;
                }
                server.execute(() -> {
                    LOGGER.info("[RelaySurvival][flow] 6 秒后 Bingo 状态={} 状态机={} ｜ relay 模式={} ｜ relay 队数={}（应当仍是 BINGO / 非0）",
                            com.jhjack.relay.bingo.BingoAdapter.statusName(),
                            com.jhjack.relay.bingo.BingoAdapter.stateName(),
                            RelayGame.get().mode(), RelayGame.get().runtimes().size());
                    for (com.jhjack.relay.bingo.BingoTeamView team : com.jhjack.relay.bingo.BingoAdapter.teams()) {
                        LOGGER.info("[RelaySurvival][flow]   队伍 {}（{}）{}卡/{}线/{}物 成员={}",
                                team.label(), team.id(), team.cards(), team.lines(), team.items(),
                                team.players().size());
                    }
                    // 20 秒后调用 stopGame，验证 /relay stop 会把 Bingo 一起收掉
                    Thread stopThread = new Thread(() -> {
                        try {
                            Thread.sleep(14000L);
                        } catch (InterruptedException ignored) {
                            return;
                        }
                        server.execute(() -> {
                            LOGGER.info("[RelaySurvival][flow] stop 前卡组={}",
                                    com.jhjack.relay.bingo.BingoAdapter.cardSignature());
                            RelayGame.get().stopGame("flow test：模拟 /relay stop");
                            LOGGER.info("[RelaySurvival][flow] stopGame 立刻：Bingo 状态={} 状态机={}（应是 POSTGAME，正在播结算）",
                                    com.jhjack.relay.bingo.BingoAdapter.statusName(),
                                    com.jhjack.relay.bingo.BingoAdapter.stateName());
                        });
                        try {
                            Thread.sleep(8000L);
                        } catch (InterruptedException ignored) {
                            return;
                        }
                        server.execute(() -> LOGGER.info(
                                "[RelaySurvival][flow] stop 8 秒后：Bingo 状态={} 状态机={} ｜ 卡组={}（应是 PREGAME + 新卡）",
                                com.jhjack.relay.bingo.BingoAdapter.statusName(),
                                com.jhjack.relay.bingo.BingoAdapter.stateName(),
                                com.jhjack.relay.bingo.BingoAdapter.cardSignature()));
                        try {
                            Thread.sleep(1000L);
                        } catch (InterruptedException ignored) {
                            return;
                        }
                        // 再开第二局，验证卡组确实换了新的
                        server.execute(() -> RelayGame.get().beginBingo(
                                server.getPlayerList().getPlayers(),
                                com.jhjack.relay.RelayConfig.get().baseTurnSeconds, 2));
                        try {
                            Thread.sleep(15000L);
                        } catch (InterruptedException ignored) {
                            return;
                        }
                        server.execute(() -> LOGGER.info(
                                "[RelaySurvival][flow] 第二局 15 秒后：Bingo 状态={} 状态机={} ｜ 卡组={} ｜ relay 队数={} ｜ 成绩={}（不应立刻 postgame）",
                                com.jhjack.relay.bingo.BingoAdapter.statusName(),
                                com.jhjack.relay.bingo.BingoAdapter.stateName(),
                                com.jhjack.relay.bingo.BingoAdapter.cardSignature(),
                                RelayGame.get().runtimes().size(),
                                com.jhjack.relay.bingo.BingoAdapter.progressSummary()));
                    }, "relay-bingo-flow-stop");
                    stopThread.setDaemon(true);
                    stopThread.start();
                    // 假人补移动包验证：对真人调用 feedFor（假人走同一条代码路径），
                    // 再读回 Bingo 记录的时间戳 —— 有值就说明 loading 判定能被满足
                    if (!players.isEmpty()) {
                        var probe = players.get(0);
                        boolean fed = com.jhjack.relay.game.BingoFakeMotion.feedFor(probe);
                        Object stamp = com.jhjack.relay.game.BingoFakeMotion.lastMovementFor(probe);
                        LOGGER.info("[RelaySurvival][flow] 移动补包：feedFor={} ｜ Bingo 记录的最后移动时间={}（null=没记录）",
                                fed, stamp);
                    }
                    // 反射改队伍测试：把第一个玩家"移到"他现在所在的队（同队应当是幂等的）
                    var teamsNow = com.jhjack.relay.bingo.BingoAdapter.teams();
                    if (!teamsNow.isEmpty() && !players.isEmpty()) {
                        var first = players.get(0);
                        boolean ok = com.jhjack.relay.bingo.BingoAdapter.setPlayerTeam(
                                first.getUUID(), first.getName().getString(), teamsNow.get(0).id());
                        LOGGER.info("[RelaySurvival][flow] 反射入队测试：{} → {} = {}",
                                first.getName().getString(), teamsNow.get(0).id(), ok);
                        if (!ok) {
                            boolean removed = com.jhjack.relay.bingo.BingoAdapter.removePlayerFromTeams(first.getUUID());
                            LOGGER.info("[RelaySurvival][flow] 反射移出测试 = {}", removed);
                        }
                    }
                });
            }, "relay-bingo-flow-watch");
            watch.setDaemon(true);
            watch.start();
    }

    // ================================================================= 死亡掉落自测（v1.44.0）

    private static boolean deathDropTested;

    /**
     * 端到端自测：普通模式开局 → 给接力者 10 件物品 + 100 经验 → {@code /kill} →
     * 打印 keep_inventory、掉落数量、剩余物品与经验。
     */
    private static void runDeathDropTestOnce(net.minecraft.server.MinecraftServer server) {
        if (deathDropTested) {
            return;
        }
        deathDropTested = true;
        final boolean withBots = Boolean.getBoolean("relay.test.carpetBots");
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(3000L);
                if (withBots) {
                    for (String bot : java.util.List.of("BotA", "BotB")) {
                        server.execute(() -> com.jhjack.relay.bingo.BingoAdapter.executeCommand(
                                server, "player " + bot + " spawn"));
                    }
                    for (int i = 0; i < 40 && server.getPlayerList().getPlayers().size() < 2; i++) {
                        Thread.sleep(500L);
                    }
                }
                Thread.sleep(2000L);
                server.execute(() -> RelayGame.get().beginGame(
                        server.getPlayerList().getPlayers(),
                        com.jhjack.relay.RelayConfig.get().baseTurnSeconds));
                Thread.sleep(9000L);       // 等 5 秒开局倒计时
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> {
                RelayGame game = RelayGame.get();
                LOGGER.info("[RelaySurvival][drop] 开局后：模式={} ｜ keepInventory 规则={} ｜ 实际 gamerule={}",
                        game.mode(), game.keepInventoryForMode(),
                        server.getGameRules().get(net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY));
                ServerPlayer runner = null;
                for (var rt : game.runtimes()) {
                    if (rt.currentRunner() != null) {
                        runner = rt.currentRunner();
                        break;
                    }
                }
                if (runner == null) {
                    LOGGER.warn("[RelaySurvival][drop] 没有接力者，测试中止");
                    return;
                }
                // 塞 10 个**不同物品**（各占一个槽，避免 add() 自动合并成一摞）+ 100 经验
                net.minecraft.world.item.Item[] items = {
                        net.minecraft.world.item.Items.DIRT, net.minecraft.world.item.Items.STONE,
                        net.minecraft.world.item.Items.COBBLESTONE, net.minecraft.world.item.Items.OAK_LOG,
                        net.minecraft.world.item.Items.COAL, net.minecraft.world.item.Items.IRON_INGOT,
                        net.minecraft.world.item.Items.GOLD_INGOT, net.minecraft.world.item.Items.BREAD,
                        net.minecraft.world.item.Items.APPLE, net.minecraft.world.item.Items.ARROW
                };
                for (int i = 0; i < items.length; i++) {
                    runner.getInventory().setItem(i, new net.minecraft.world.item.ItemStack(items[i], 1));
                }
                runner.giveExperiencePoints(100);
                runner.containerMenu.broadcastChanges();
                LOGGER.info("[RelaySurvival][drop] 死亡前：{} 背包非空槽={} ｜ 经验={}",
                        runner.getName().getString(), countNonEmpty(runner), runner.totalExperience);
                com.jhjack.relay.bingo.BingoAdapter.executeCommand(
                        server, "kill " + runner.getName().getString());
                final java.util.UUID id = runner.getUUID();
                Thread after = new Thread(() -> {
                    try {
                        Thread.sleep(3000L);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                    server.execute(() -> {
                        ServerPlayer p = server.getPlayerList().getPlayer(id);
                        LOGGER.info("[RelaySurvival][drop] 死亡后：在线={} 背包非空槽={} ｜ 经验={}",
                                p != null, p == null ? -1 : countNonEmpty(p),
                                p == null ? -1 : p.totalExperience);
                    });
                }, "relay-drop-after");
                after.setDaemon(true);
                after.start();
            });
        }, "relay-drop-setup");
        t.setDaemon(true);
        t.start();
    }

    private static int countNonEmpty(net.minecraft.server.level.ServerPlayer player) {
        int n = 0;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (!inv.getItem(i).isEmpty()) {
                n++;
            }
        }
        return n;
    }

    // ================================================================= 设置回读自测（v1.48.0）

    private static boolean settingsEchoTested;

    /** 玩家进服 5 秒后，给所有人打开一次设置界面，并把服务端当前配置打进日志。 */
    private static void runSettingsEchoOnce(net.minecraft.server.MinecraftServer server) {
        if (settingsEchoTested) {
            return;
        }
        settingsEchoTested = true;
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(5000L);
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> {
                var cfg = com.jhjack.relay.RelayConfig.get();
                LOGGER.info("[settingsEcho] 服务端配置：respawnCfg={}", cfg.respawnCfg());
                LOGGER.info("[settingsEcho] 服务端关键项：clearDrop={} clearDropXp={} bingoSupply={}"
                                + " leashOn={} leashRadius={} chatIso={}",
                        cfg.clearDropPercent, cfg.clearXpLossPercent, cfg.bingoSupplyAfterRounds,
                        cfg.spectatorLeashEnabled, cfg.spectatorLeashRadius, cfg.isolateSpectatorChat);
                for (var p : server.getPlayerList().getPlayers()) {
                    com.jhjack.relay.net.RelayNetworking.openSetup(p);
                }
            });
        }, "relay-settings-echo");
        t.setDaemon(true);
        t.start();
    }

    // ================================================================= v1.47.1 自测：组件级保护

    private static boolean v1471Tested;

    /**
     * 验证"按物品组件区分同名物品"：给接力者 10 件普通泥土 + 3 件带 {@code custom_data:{replace:false}} 的泥土，
     * 用 100% 掉落跑一次，期望只剩带标记的 3 件。同时打印默认补给两件是否带标记。
     */
    private static void runV1471TestOnce(net.minecraft.server.MinecraftServer server) {
        if (v1471Tested) {
            return;
        }
        v1471Tested = true;
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(3000L);
                for (String bot : java.util.List.of("BotA", "BotB")) {
                    server.execute(() -> com.jhjack.relay.bingo.BingoAdapter.executeCommand(
                            server, "player " + bot + " spawn"));
                }
                for (int i = 0; i < 40 && server.getPlayerList().getPlayers().size() < 2; i++) {
                    Thread.sleep(500L);
                }
                Thread.sleep(1500L);
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> RelayGame.get().beginGame(
                    server.getPlayerList().getPlayers(), 3600));
            try {
                Thread.sleep(9000L);
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> {
                var rt = RelayGame.get().runtimes().isEmpty() ? null : RelayGame.get().runtimes().get(0);
                var runner = rt == null ? null : rt.currentRunner();
                if (runner == null) {
                    LOGGER.warn("[RelaySurvival][v1471] 没有接力者，测试中止");
                    return;
                }
                LOGGER.info("[RelaySurvival][v1471] 默认补给保护：鞘翅={} 烟花={}",
                        RelayGame.isDeathDropProtected(
                                com.jhjack.relay.game.TrackingSystem.createUnbreakableElytra()),
                        RelayGame.isDeathDropProtected(
                                com.jhjack.relay.game.TrackingSystem.createInfiniteFireworks()));
                var inv = runner.getInventory();
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    inv.setItem(i, net.minecraft.world.item.ItemStack.EMPTY);
                }
                for (int i = 0; i < 10; i++) {
                    inv.setItem(i, new net.minecraft.world.item.ItemStack(
                            net.minecraft.world.item.Items.DIRT, 1));
                }
                for (int i = 10; i < 13; i++) {
                    var marked = new net.minecraft.world.item.ItemStack(
                            net.minecraft.world.item.Items.DIRT, 1);
                    RelayGame.markKeepOnPartialDeath(marked);
                    inv.setItem(i, marked);
                }
                runner.containerMenu.broadcastChanges();
                LOGGER.info("[RelaySurvival][v1471] 死亡前：非空槽={} ｜ 普通泥土={} 带标记泥土={}",
                        countNonEmpty(runner),
                        countItem(runner, net.minecraft.world.item.Items.DIRT, false),
                        countItem(runner, net.minecraft.world.item.Items.DIRT, true));
                com.jhjack.relay.bingo.BingoAdapter.executeCommand(
                        server, "kill " + runner.getName().getString());
                final java.util.UUID id = runner.getUUID();
                Thread after = new Thread(() -> {
                    try {
                        Thread.sleep(3000L);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                    server.execute(() -> {
                        var p = server.getPlayerList().getPlayer(id);
                        LOGGER.info("[RelaySurvival][v1471] 死亡后：在线={} 非空槽={}（期望 3）"
                                        + " ｜ 普通泥土={}（期望 0）带标记泥土={}（期望 3）",
                                p != null, p == null ? -1 : countNonEmpty(p),
                                p == null ? -1 : countItem(p, net.minecraft.world.item.Items.DIRT, false),
                                p == null ? -1 : countItem(p, net.minecraft.world.item.Items.DIRT, true));
                    });
                }, "relay-v1471-after");
                after.setDaemon(true);
                after.start();
            });
        }, "relay-v1471-setup");
        t.setDaemon(true);
        t.start();
    }

    /** 数背包里某种物品（{@code marked} 决定只数带保护标记的还是不带标记的）。 */
    private static int countItem(net.minecraft.server.level.ServerPlayer player,
                                 net.minecraft.world.item.Item item, boolean marked) {
        int n = 0;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var st = inv.getItem(i);
            if (st.isEmpty() || st.getItem() != item) {
                continue;
            }
            if (RelayGame.isDeathDropProtected(st) == marked) {
                n++;
            }
        }
        return n;
    }

    // ================================================================= v1.47.0 自测：空kit / 不掉落tag / 轮换补给

    private static boolean v147Tested;

    /**
     * 验证 v1.47.0 三项：
     * <ol>
     *   <li>空物品栏 {@code /relay kit save} 能把开局装备置空（保存后 {@code hasKit()==false}）；</li>
     *   <li>{@code relay_survival:keep_on_partial_death} 标签里的物品在 50% 掉落时**不掉**；</li>
     *   <li>Bingo 第 N 轮后接力者收到轮换补给（默认鞘翅 + 无限烟花）。</li>
     * </ol>
     */
    private static void runV147TestOnce(net.minecraft.server.MinecraftServer server) {
        if (v147Tested) {
            return;
        }
        v147Tested = true;
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(3000L);
                for (String bot : java.util.List.of("BotA", "BotB", "BotC")) {
                    server.execute(() -> com.jhjack.relay.bingo.BingoAdapter.executeCommand(
                            server, "player " + bot + " spawn"));
                }
                for (int i = 0; i < 60 && server.getPlayerList().getPlayers().size() < 4; i++) {
                    Thread.sleep(500L);
                }
                Thread.sleep(1500L);
            } catch (InterruptedException ignored) {
                return;
            }
            // 1) 空物品栏保存 → hasKit 应为 false
            server.execute(() -> {
                var players = server.getPlayerList().getPlayers();
                if (players.isEmpty()) {
                    return;
                }
                var admin = players.get(0);
                var inv = admin.getInventory();
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    inv.setItem(i, net.minecraft.world.item.ItemStack.EMPTY);
                }
                com.jhjack.relay.game.KitManager.saveKitFrom(admin);
                LOGGER.info("[RelaySurvival][v147] 空物品栏保存后 hasKit={}（期望 false） savedCount={}",
                        com.jhjack.relay.game.KitManager.hasKit(),
                        com.jhjack.relay.game.KitManager.savedItemCount());
            });
            try {
                Thread.sleep(1500L);
            } catch (InterruptedException ignored) {
                return;
            }
            // 2) 不掉落 tag：给接力者 10 件普通物品 + 2 件带 tag 的物品（用原版 tag 里的物品做代表）
            server.execute(() -> {
                RelayGame.get().beginBingo(server.getPlayerList().getPlayers(), 3600, 2);
            });
            try {
                Thread.sleep(12000L);
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> {
                var rule = server.getGameRules().get(
                        net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY);
                LOGGER.info("[RelaySurvival][v147] Bingo 开局：keep_inventory={} 补给状态={}",
                        rule, RelayGame.get().bingoSupplyState());
            });
            // 等接力轮换到第 1 轮之后（回合 25 秒 × 2 队），检查接力者是否真的收到补给
            try {
                Thread.sleep(40000L);
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> {
                LOGGER.info("[RelaySurvival][v147] 40 秒后补给状态={}", RelayGame.get().bingoSupplyState());
                for (var rt : RelayGame.get().runtimes()) {
                    var runner = rt.currentRunner();
                    if (runner == null) {
                        continue;
                    }
                    int elytra = 0;
                    int rockets = 0;
                    var inv = runner.getInventory();
                    for (int i = 0; i < inv.getContainerSize(); i++) {
                        var st = inv.getItem(i);
                        if (st.isEmpty()) {
                            continue;
                        }
                        if (com.jhjack.relay.game.TrackingSystem.isOurElytraItem(st)) {
                            elytra++;
                        }
                        if (st.getItem() == net.minecraft.world.item.Items.FIREWORK_ROCKET) {
                            rockets++;
                        }
                    }
                    LOGGER.info("[RelaySurvival][v147] {}（{}）第 {} 轮 接力者 {}：鞘翅={} 烟花={}",
                            rt.teamName(), rt.bingoTeamId(), rt.round(),
                            runner.getName().getString(), elytra, rockets);
                }
            });
        }, "relay-v147-setup");
        t.setDaemon(true);
        t.start();
    }
    // ================================================================= v1.46.0 自测：keepInventory + kit

    private static boolean v146Tested;

    /**
     * 验证 v1.46.0 两项：
     * <ol>
     *   <li>Bingo 模式开局后 {@code keep_inventory} 是否按 50/50 自动置为 true；</li>
     *   <li>{@code /relay kit save} 的装备是否发到了 Bingo 接力者身上。</li>
     * </ol>
     * 另外验证 classic 模式下 kit 也会发放。用 {@code -Drelay.test.v146=true} 触发。
     */
    private static void runV146TestOnce(net.minecraft.server.MinecraftServer server) {
        if (v146Tested) {
            return;
        }
        v146Tested = true;
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(3000L);
                for (String bot : java.util.List.of("BotA", "BotB", "BotC")) {
                    server.execute(() -> com.jhjack.relay.bingo.BingoAdapter.executeCommand(
                            server, "player " + bot + " spawn"));
                }
                for (int i = 0; i < 60 && server.getPlayerList().getPlayers().size() < 4; i++) {
                    Thread.sleep(500L);
                }
                Thread.sleep(2000L);
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> {
                LOGGER.info("[RelaySurvival][v146] ===== Bingo 模式 =====");
                RelayGame.get().beginBingo(server.getPlayerList().getPlayers(), 3600, 2);
            });
            try {
                Thread.sleep(12000L);
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> {
                var rule = server.getGameRules().get(
                        net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY);
                LOGGER.info("[RelaySurvival][v146] Bingo 开局后 keep_inventory={}（期望 true，因为 50/50）", rule);
                for (var rt : RelayGame.get().runtimes()) {
                    var runner = rt.currentRunner();
                    if (runner == null) {
                        continue;
                    }
                    LOGGER.info("[RelaySurvival][v146] Bingo 接力队 {} 接力者 {} 背包非空槽={}",
                            rt.teamName(), runner.getName().getString(), countNonEmpty(runner));
                }
            });
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> {
                LOGGER.info("[RelaySurvival][v146] ===== classic 模式 =====");
                RelayGame.get().stopGame("v146 test：切 classic");
                RelayGame.get().beginGame(server.getPlayerList().getPlayers(), 3600);
            });
            try {
                Thread.sleep(10000L);
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> {
                var rule = server.getGameRules().get(
                        net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY);
                LOGGER.info("[RelaySurvival][v146] classic 开局后 keep_inventory={}（期望 true）", rule);
                if (!RelayGame.get().runtimes().isEmpty()) {
                    var runner = RelayGame.get().runtimes().get(0).currentRunner();
                    if (runner != null) {
                        LOGGER.info("[RelaySurvival][v146] classic 接力者 {} 背包非空槽={}（期望 2：石剑 + 面包）",
                                runner.getName().getString(), countNonEmpty(runner));
                    }
                }
            });
        }, "relay-v146-setup");
        t.setDaemon(true);
        t.start();
    }
    // ================================================================= Bingo 旁观牵引自测（v1.45.0）

    private static boolean bingoLeashTested;

    /**
     * 验证 Bingo 旁观牵引（规则 A）。三个场景依次执行，每个场景等 3 秒后打印位置变化：
     * <ol>
     *   <li>旁观者放到**另一队**生存玩家身边（距本队接力者很远）→ 期望**不被传送**；</li>
     *   <li>旁观者放到**没有生存玩家**的维度（末地）→ 期望被传送回生存玩家身边；</li>
     *   <li>旁观者放到**本队**接力者同维度 32 格内 → 期望不动。</li>
     * </ol>
     */
    private static void runBingoLeashTestOnce(net.minecraft.server.MinecraftServer server) {
        if (bingoLeashTested) {
            return;
        }
        bingoLeashTested = true;
        Thread setup = new Thread(() -> {
            try {
                Thread.sleep(3000L);
                for (String bot : java.util.List.of("BotA", "BotB", "BotC")) {
                    server.execute(() -> com.jhjack.relay.bingo.BingoAdapter.executeCommand(
                            server, "player " + bot + " spawn"));
                }
                for (int i = 0; i < 60 && server.getPlayerList().getPlayers().size() < 4; i++) {
                    Thread.sleep(500L);
                }
                Thread.sleep(2500L);
            } catch (InterruptedException ignored) {
                return;
            }
            // 先**确定性地**把人分进 2 支 Bingo 队伍（shuffleteams 只看当时在线的人，容易只成一队）
            server.execute(() -> {
                com.jhjack.relay.bingo.BingoAdapter.normalizeToPregame(server);
                com.jhjack.relay.bingo.BingoAdapter.executeCommand(server, "bingo shuffleteams 2");
                var teams = com.jhjack.relay.bingo.BingoAdapter.teams();
                if (teams.size() < 2) {
                    LOGGER.warn("[RelaySurvival][leash] Bingo 队伍不足 2 支（{}），测试可能失败", teams.size());
                    return;
                }
                var players = server.getPlayerList().getPlayers();
                for (int i = 0; i < players.size(); i++) {
                    var team = teams.get(i % 2);
                    boolean ok = com.jhjack.relay.bingo.BingoAdapter.setPlayerTeam(
                            players.get(i).getUUID(), players.get(i).getName().getString(), team.id());
                    LOGGER.info("[RelaySurvival][leash] 分队：{} → {}（{}）",
                            players.get(i).getName().getString(), team.id(), ok);
                }
            });
            try {
                Thread.sleep(2000L);
            } catch (InterruptedException ignored) {
                return;
            }
            // 回合拉长到 1 小时，避免测试期间角色轮换导致"旁观者换人"
            server.execute(() -> RelayGame.get().beginBingo(
                    server.getPlayerList().getPlayers(), 3600, 2));
            try {
                Thread.sleep(14000L);       // 开局倒计时 + 进入 PLAYING
            } catch (InterruptedException ignored) {
                return;
            }
            // 钉住 UUID：整轮测试都用同一个人
            final java.util.UUID[] ids = new java.util.UUID[3];
            server.execute(() -> {
                var ctx = leashContext(server);
                if (ctx == null) {
                    LOGGER.warn("[RelaySurvival][leash] 缺少旁观者/生存玩家，测试中止");
                    return;
                }
                ids[0] = ctx.spectator().getUUID();
                ids[1] = ctx.ownRunner() == null ? null : ctx.ownRunner().getUUID();
                ids[2] = ctx.otherTeamSurvivor().getUUID();
                var other = ctx.otherTeamSurvivor();
                var far = other.position().add(300.0, 0.0, 0.0);
                com.jhjack.relay.util.RelaySupport.teleport(other, other.level(), far);
                com.jhjack.relay.util.RelaySupport.teleport(ctx.spectator(), other.level(), far.add(3.0, 0.0, 0.0));
                LOGGER.info("[RelaySurvival][leash] 场景1：旁观者 {} 与另一队生存玩家 {} 一起放到 300 格外"
                                + "（本队接力者 {}）",
                        ctx.spectator().getName().getString(), other.getName().getString(),
                        ctx.ownRunner() == null ? "无" : ctx.ownRunner().getName().getString());
            });
            logAfter(server, ids, "场景1（另一队生存玩家身边 300 格外，期望留在原地 ≈287）", 4000L, () -> {
                server.execute(() -> {
                    var sp = server.getPlayerList().getPlayer(ids[0]);
                    var end = server.getLevel(net.minecraft.world.level.Level.END);
                    if (sp == null || end == null) {
                        return;
                    }
                    LOGGER.info("[RelaySurvival][leash] 场景2：把旁观者 {} 单独送到末地（没有生存玩家）",
                            sp.getName().getString());
                    com.jhjack.relay.util.RelaySupport.teleport(sp, end,
                            new net.minecraft.world.phys.Vec3(0.5, 100.0, 0.5));
                });
                logAfter(server, ids, "场景2（无生存玩家的维度，期望被传送回 overworld）", 4000L, () -> {
                    server.execute(() -> {
                        var sp = server.getPlayerList().getPlayer(ids[0]);
                        var runner = ids[1] == null ? null : server.getPlayerList().getPlayer(ids[1]);
                        if (sp == null || runner == null) {
                            return;
                        }
                        LOGGER.info("[RelaySurvival][leash] 场景3：把旁观者 {} 放到本队接力者 {} 附近 5 格",
                                sp.getName().getString(), runner.getName().getString());
                        com.jhjack.relay.util.RelaySupport.teleport(sp,
                                runner.level(), runner.position().add(5, 0, 0));
                    });
                    logAfter(server, ids, "场景3（本队接力者 ≤32 格，期望不动 ≈+5）", 4000L, () -> {
                        server.execute(() -> {
                            var sp = server.getPlayerList().getPlayer(ids[0]);
                            var runner = ids[1] == null ? null : server.getPlayerList().getPlayer(ids[1]);
                            if (sp == null || runner == null) {
                                return;
                            }
                            LOGGER.info("[RelaySurvival][leash] 场景4：把旁观者 {} 单独放到同维度 300 格外",
                                    sp.getName().getString());
                            com.jhjack.relay.util.RelaySupport.teleport(sp,
                                    runner.level(), runner.position().add(300, 0, 300));
                        });
                        logAfter(server, ids, "场景4（同维度孤立 300 格，期望被拉回 ≈本队接力者）", 4000L, () -> {
                            // ===== 回归：classic 模式（按"世界"隔离的旧规则，应当保持不变）=====
                            server.execute(() -> {
                                RelayGame.get().stopGame("leash test：切 classic 回归");
                                RelayGame.get().beginGame(server.getPlayerList().getPlayers(), 3600);
                                LOGGER.info("[RelaySurvival][leash] 回归 classic：已开局（4 人 1 队）");
                            });
                            logAfter(server, ids, "classic 开局 8 秒后（等待倒计时结束）", 8000L, () -> {
                                server.execute(() -> {
                                    var sp = anySpectator(server);
                                    var runner = RelayGame.get().runtimes().isEmpty()
                                            ? null : RelayGame.get().runtimes().get(0).currentRunner();
                                    if (sp == null || runner == null) {
                                        return;
                                    }
                                    ids[0] = sp.getUUID();
                                    LOGGER.info("[RelaySurvival][leash] 回归 classic：把旁观者 {} 单独放到 300 格外"
                                                    + "（接力者 {}）",
                                            sp.getName().getString(), runner.getName().getString());
                                    com.jhjack.relay.util.RelaySupport.teleport(sp,
                                            runner.level(), runner.position().add(300, 0, 300));
                                });
                                logAfter(server, ids, "回归 classic（期望被拉回到接力者附近）", 4000L, () -> {
                                    // ===== 回归：感染模式（旧规则：最近的任意非旁观玩家）=====
                                    server.execute(() -> {
                                        RelayGame.get().stopGame("leash test：切 infection 回归");
                                        RelayGame.get().beginInfection(server.getPlayerList().getPlayers(),
                                                3600, 600, 20);
                                        LOGGER.info("[RelaySurvival][leash] 回归 infection：已开局");
                                    });
                                    logAfter(server, ids, "infection 开局 8 秒后（等待倒计时结束）", 8000L, () -> {
                                        server.execute(() -> {
                                            var sp = anySpectator(server);
                                            var runner = RelayGame.get().runtimes().isEmpty()
                                                    ? null : RelayGame.get().runtimes().get(0).currentRunner();
                                            if (sp == null || runner == null) {
                                                return;
                                            }
                                            ids[0] = sp.getUUID();
                                            LOGGER.info("[RelaySurvival][leash] 回归 infection：把旁观者 {} 单独放到 300 格外",
                                                    sp.getName().getString());
                                            com.jhjack.relay.util.RelaySupport.teleport(sp,
                                                    runner.level(), runner.position().add(300, 0, 0));
                                        });
                                        logAfter(server, ids, "回归 infection（期望被拉回）", 4000L, () -> {
                                            LOGGER.info("[RelaySurvival][leash] 全部场景结束");
                                        });
                                    });
                                });
                            });
                        });
                    });
                });
            });
        }, "relay-leash-setup");
        setup.setDaemon(true);
        setup.start();
    }
    /** 当前任意一个"真旁观者"（非接力者），用于回归测试。 */
    private static net.minecraft.server.level.ServerPlayer anySpectator(
            net.minecraft.server.MinecraftServer server) {
        var game = RelayGame.get();
        for (var p : server.getPlayerList().getPlayers()) {
            if (!p.isSpectator()) {
                continue;
            }
            boolean isRunner = false;
            for (var rt : game.runtimes()) {
                if (rt.isRunner(p)) {
                    isRunner = true;
                    break;
                }
            }
            if (!isRunner) {
                return p;
            }
        }
        return null;
    }
    /** 旁观者 + 本队接力者 + 另一队生存玩家。 */
    private record LeashContext(net.minecraft.server.level.ServerPlayer spectator,
                                net.minecraft.server.level.ServerPlayer ownRunner,
                                net.minecraft.server.level.ServerPlayer otherTeamSurvivor) {
    }

    private static LeashContext leashContext(net.minecraft.server.MinecraftServer server) {
        RelayGame game = RelayGame.get();
        for (var rt : game.runtimes()) {
            net.minecraft.server.level.ServerPlayer spectator = null;
            for (var id : rt.order()) {
                var p = server.getPlayerList().getPlayer(id);
                if (p != null && p.isSpectator()) {
                    spectator = p;
                    break;
                }
            }
            if (spectator == null) {
                continue;
            }
            var ownRunner = rt.currentRunner();
            net.minecraft.server.level.ServerPlayer other = null;
            for (var other2 : game.runtimes()) {
                if (other2 == rt) {
                    continue;
                }
                var r = other2.currentRunner();
                if (r != null && !r.isSpectator() && !r.isDeadOrDying()) {
                    other = r;
                    break;
                }
            }
            if (other == null) {
                continue;
            }
            return new LeashContext(spectator, ownRunner, other);
        }
        return null;
    }

    /** 等 {@code delayMs} 后在主线程打印钉住的旁观者位置（用于对比"有没有被传送"）。 */
    private static void logAfter(net.minecraft.server.MinecraftServer server, java.util.UUID[] ids,
                                 String label, long delayMs, Runnable next) {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ignored) {
                return;
            }
            server.execute(() -> {
                var s = server.getPlayerList().getPlayer(ids[0]);
                var runner = ids[1] == null ? null : server.getPlayerList().getPlayer(ids[1]);
                if (s == null) {
                    LOGGER.info("[RelaySurvival][leash] {}：旁观者已离线", label);
                } else {
                    LOGGER.info("[RelaySurvival][leash] {}：{} 在 {} {}（本队接力者 {}）",
                            label, s.getName().getString(),
                            s.level().dimension().identifier(),
                            String.format("%.1f, %.1f, %.1f", s.getX(), s.getY(), s.getZ()),
                            runner == null ? "离线" : String.format("%.1f, %.1f, %.1f",
                                    runner.getX(), runner.getY(), runner.getZ()));
                }
                if (next != null) {
                    next.run();
                }
            });
        }, "relay-leash-check");
        t.setDaemon(true);
        t.start();
    }
}