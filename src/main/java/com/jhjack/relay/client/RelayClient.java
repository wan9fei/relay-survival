package com.jhjack.relay.client;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.net.HudData;
import com.jhjack.relay.net.RelayHudPayload;
import com.jhjack.relay.net.RelayOpenSetupPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;

/**
 * 客户端入口：接收 HUD 数据、接收"打开设置界面"请求 + 注册右上角 HUD。
 */
public class RelayClient implements ClientModInitializer {

    /** Dream 皮肤的贴图路径（mod 内置资源 assets/relay_survival/textures/skin/dream.png）。 */
    public static final Identifier DREAM_SKIN_TEXTURE =
            Identifier.fromNamespaceAndPath("relay_survival", "textures/skin/dream.png");

    /** 当前需要换成 Dream 皮肤的玩家（通关队接力者）；null = 不替换。 */
    private static java.util.UUID dreamSkinUuid;

    /** 服务端下发的"我要不要与方块碰撞"原始标记（不依赖收到时的游戏状态）。 */
    private static volatile boolean solidSpectatorHud;

    private static long lastSolidLogAt;

    /** 碰撞兜底生效时打一条日志（3 秒最多一次），排查"能不能撞墙"用。 */
    public static void logSolidCollisionOnce() {
        long now = System.currentTimeMillis();
        if (now - lastSolidLogAt < 3000L) {
            return;
        }
        lastSolidLogAt = now;
        com.jhjack.relay.RelayMod.LOGGER.info(
                "[RelaySurvival] solid 碰撞生效：move 阶段已临时关闭 noPhysics");
    }

    /** 本地玩家当前是否要"与方块碰撞"（客户端 mixin 调用）。 */
    public static boolean solidSpectator() {        if (!solidSpectatorHud) {
            return false;
        }
        try {
            var minecraft = net.minecraft.client.Minecraft.getInstance();
            var me = minecraft == null ? null : minecraft.player;
            return me != null && me.isSpectator();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 该玩家的皮肤是否应显示为 Dream（客户端 mixin 调用）。 */
    public static boolean isDreamSkinTarget(java.util.UUID id) {
        return id != null && dreamSkinUuid != null && dreamSkinUuid.equals(id);
    }

    /** 最近一次收到（并被主线程采纳）的 HUD 数据。 */
    public static volatile HudData hud = new HudData();
    /** 收到该 HUD 的本地时刻，用于把 IGT 插值到"每帧刷新"。 */
    private static volatile long igtReceivedAtNanos = System.nanoTime();

    /**
     * 当前总用时的显示文字：以服务端基准值为准，叠加"收到之后经过的时间"（走表时），
     * 因此每帧都在变化，而不会卡成半秒一跳。
     */
    public static String igtDisplayText() {        HudData data = hud;
        if (data == null) {
            return "IGT: 00:00.000";
        }
        long ms = data.igtMillis;
        if (data.igtRunning) {
            ms += (System.nanoTime() - igtReceivedAtNanos) / 1_000_000L;
        }
        ms = Math.max(0L, ms);
        long minutes = ms / 60_000L;
        long seconds = (ms % 60_000L) / 1000L;
        long millis = ms % 1000L;
        return String.format("IGT: %02d:%02d.%03d", minutes, seconds, millis);
    }

    @Override
    public void onInitializeClient() {
        // 诊断钩子：只有 -Drelay.test.scrollSettings=true 时才生效（见 RelaySettingsScrollTest）
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(
                RelaySettingsScrollTest::tick);
        // 诊断钩子：-Drelay.test.connect=地址 时自动连服务器（配合服务端 -Drelay.test.bingoFlow=true）
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(
                RelayDevConnectTest::tick);
        // 诊断钩子：-Drelay.test.shots=true 时定期截图（用于确认 Bingo HUD 状态）
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(
                RelayHudShotTest::tick);
        ClientPlayNetworking.registerGlobalReceiver(com.jhjack.relay.net.CountdownHudCapability.TYPE, (payload, context) -> {});
        ClientPlayNetworking.registerGlobalReceiver(RelayHudPayload.TYPE, (payload, context) -> {
            HudData data = payload.toData();
            context.client().execute(() -> {
                hud = data;
                // 记住"要把谁的皮肤换成 Dream"：只认服务端给的目标（通关队接力者），
                // 不能再用 runnerUuid——那是"本队接力者"，感染队驾驶员的 HUD 里就是他自己
                try {
                    dreamSkinUuid = data.dreamSkinTarget != null && !data.dreamSkinTarget.isEmpty()
                            ? java.util.UUID.fromString(data.dreamSkinTarget) : null;
                } catch (Throwable ignored) {
                    dreamSkinUuid = null;
                }
                // 旁观者第二态：只记"服务端要我有碰撞"，是否旁观在 mixin 里实时判断
                if (data.solidSpectator != solidSpectatorHud) {
                    solidSpectatorHud = data.solidSpectator;
                    com.jhjack.relay.RelayMod.LOGGER.info("[RelaySurvival] 客户端 solid 状态 → {}",
                            solidSpectatorHud ? "开（与方块碰撞）" : "关（原版旁观）");
                }
                igtReceivedAtNanos = System.nanoTime();
            });
        });
        ClientPlayNetworking.registerGlobalReceiver(RelayOpenSetupPayload.TYPE, (payload, context) ->
                context.client().execute(() -> {
                    RelaySetupScreen screen = new RelaySetupScreen(
                            payload.mode(), payload.teams(), Math.max(1, payload.seconds() / 60),
                            Math.max(1, payload.infectionSeconds() / 60), (int) payload.infectionHealth(),
                            payload.scaleTasks(), payload.rewardTimeChance(), payload.rewardItemChance(),
                            payload.rewardExpire(), payload.rewardCooldown(), payload.rewardBonus(),
                            payload.respawnCfg(), payload.elytraReward());
                    // 诊断：-Drelay.test.settingsEcho=true 时把"界面收到的配置"打进日志，
                    // 用于排查"重开设置界面回退默认值"（对比服务端 respawnCfg 原串）
                    if (Boolean.getBoolean("relay.test.settingsEcho")) {
                        com.jhjack.relay.RelayMod.LOGGER.info("[settingsEcho] respawnCfg={}", payload.respawnCfg());
                        com.jhjack.relay.RelayMod.LOGGER.info("[settingsEcho] {}", screen.debugSnapshot());
                    }
                    context.client().setScreenAndShow(screen);
                }));
        ClientPlayNetworking.registerGlobalReceiver(com.jhjack.relay.net.RelayGomokuPayload.TYPE,
                (payload, context) -> context.client().execute(() -> GomokuOverlay.state = payload));
        ClientPlayNetworking.registerGlobalReceiver(com.jhjack.relay.net.RelayOpenBoardPayload.TYPE,
                (payload, context) -> context.client().execute(() -> context.client().setScreenAndShow(new GomokuScreen())));
        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath("relay_survival", "hud"),
                new RelayHud());

        // 死亡界面上的重生倒计时（感染模式：感染者死亡后要等 (60+x) 秒）
        net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.AFTER_INIT.register((client, screen, w, h) -> {
            if (screen instanceof net.minecraft.client.gui.screens.DeathScreen) {
                net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.afterExtract(screen)
                        .register((s, graphics, mouseX, mouseY, partialTick) ->
                                drawDeathRespawnHint(client, graphics));
            } else if (screen instanceof net.minecraft.client.gui.screens.inventory.InventoryScreen) {
                net.fabricmc.fabric.api.client.screen.v1.ScreenEvents.afterExtract(screen)
                        .register((s, graphics, mouseX, mouseY, partialTick) ->
                                drawSpectatorInventoryHint(client, graphics));
            }
        });
    }

    /** 旁观者按 E 打开物品栏时显示「可否作为下一棒预调偏好」提示。 */
    private static void drawSpectatorInventoryHint(net.minecraft.client.Minecraft client,
                                                   net.minecraft.client.gui.GuiGraphicsExtractor graphics) {
        try {
            if (client.player == null || !client.player.isSpectator()) {
                return;
            }
            HudData data = hud;
            if (data == null || !data.active || data.hideTimer) {
                return;
            }
            boolean editable = data.hotbarPrefEditable;
            net.minecraft.network.chat.Component text = net.minecraft.network.chat.Component.literal(
                    editable
                            ? "★ 你是下一棒：可直接整理物品栏作为交接偏好（不支持丢弃/合成）"
                            : "只读镜像：成为下一位接力者且开启「快捷栏偏好」时可预调顺序");
            var font = client.font;
            int cx = client.getWindow().getGuiScaledWidth() / 2;
            int cy = 6;
            int width = font.width(text);
            int color = editable ? 0xFF55FF55 : 0xFFBBBBBB;
            graphics.fill(cx - width / 2 - 5, cy - 3, cx + width / 2 + 5, cy + 10, 0x99000000);
            graphics.text(font, text, cx - width / 2, cy, color, true);
        } catch (Throwable ignored) {
        }
    }

    /** 在死亡界面中央下方画"重生倒计时 N 秒"。 */
    private static void drawDeathRespawnHint(net.minecraft.client.Minecraft client,
                                             net.minecraft.client.gui.GuiGraphicsExtractor graphics) {
        try {
            HudData data = hud;
            if (data == null || data.respawnSeconds <= 0) {
                return;
            }
            var font = client.font;
            int cx = client.getWindow().getGuiScaledWidth() / 2;
            int cy = client.getWindow().getGuiScaledHeight() / 2 + 34;
            net.minecraft.network.chat.Component text = net.minecraft.network.chat.Component
                    .literal("☠ 重生倒计时 " + data.respawnSeconds + " 秒");
            int width = font.width(text);
            graphics.fill(cx - width / 2 - 6, cy - 4, cx + width / 2 + 6, cy + 11, 0xAA000000);
            graphics.text(font, text, cx - width / 2, cy, 0xFFFF6666, true);
        } catch (Throwable ignored) {
            // 只是装饰，任何异常都不该影响死亡界面
        }
    }
}
