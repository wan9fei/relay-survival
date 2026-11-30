package com.jhjack.relay.client;

import com.jhjack.relay.net.RelaySetupApplyPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * 接力设置界面（{@code /relay settings}）：模式、回合时间、感染模式参数、任务缩放。
 *
 * <p>内容较长，因此**整体可滚动**：鼠标滚轮或拖动右侧滚动条；标题固定在最上方，正文与按钮随滚动移动。
 */
public class RelaySetupScreen extends Screen {

    private static final int WIDTH = 240;
    private static final int ROW_H = 22;
    private static final int ROW_GAP = 4;
    private static final int HEADER = 46;

    /** 0=普通通关 1=挑战赛 2=感染模式 */
    private int mode;
    private int teams = 2;
    private int minutes = 10;
    private int infectionMinutes = 3;
    private int infectionHealth = 30;
    private boolean scaleTasks = true;
    /** 通关队奖励：x%（时长）/ y%（物品）/ 过期分钟 / 击杀冷却分钟 / 时长奖励秒数。 */
    private int rewardTimeChance = 50;
    private int rewardItemChance = 80;
    private int rewardExpireMinutes = 10;
    private int rewardKillCooldownMinutes = 5;
    private int rewardTimeBonusSeconds = 60;
    /** 感染模式重生冷却：基础秒数 / x 上限 / x 衰减距离 / 通关者重生等待. */
    private int respawnBaseSeconds = 60;
    private int respawnMaxBonus = 120;
    private int respawnRangeBlocks = 200;
    private int clearRespawnDelaySeconds = 5;
    /** 是否启用「800 格以外：无法破坏的鞘翅 + 无限烟花」。 */
    private boolean elytraReward = true;
    /** 高级参数（v1.33.0）：感染者躯体数 / 通关者基础血量 p / 每感染者 q / 血量半径 x / 掉落半径 x / 掉落百分比 y。 */
    private int infectedBodyCount = 1;
    private int clearBaseHealth = 20;
    private int clearBonusHealth = 10;
    private int clearHealthRange = 20;
    private int dropRange = 20;
    private int dropPercent = 30;
    /** 通关者皮肤显示为 Dream（需要客户端也装 mod）。 */
    private boolean dreamSkin = true;

    /** 感染队开局冻结（不能移动）与失明时长（秒，v1.40.9）。 */
    private int infectionFreezeSeconds = 60;
    private int infectionBlindSeconds = 60;
    /** 旁观者第二态「无法穿墙」总开关（v1.40.9）。 */
    private boolean solidSpectator = true;
    /** 两名接力者相距多少格以内时所有旁观者强制撞墙（0 = 关闭，v1.41.1）。 */
    private int solidCloseRadius = 32;
    /** 单次获得随机奖励的个数上限 1–3（v1.41.4）。 */
    private int rewardGrantsMax = 3;
    /** 轮换无敌秒数：通关者 / 感染者（0–20，v1.41.4）。 */
    private int clearGraceSeconds = 3;
    private int infectionGraceSeconds = 3;
    /** 感染者阵亡损失经验百分比（0–100，v1.41.5）。 */
    private int dropXpPercent = 50;
    /** 通关者阵亡掉落物品百分比 / 损失经验百分比（0–100，默认 100，v1.44.0）。 */
    private int clearDropPercent = 100;
    private int clearDropXpPercent = 100;
    /** 任务系统总开关（v1.41.9）。 */
    private boolean tasksOn = true;
    /** 旁观模式消息隔离（v1.46.0，默认启用）。 */
    private boolean spectatorChatIsolation = true;
    /** Bingo 轮换补给：多少轮后发放（0 = 关闭，v1.47.0）。 */
    private int bingoSupplyRounds = 3;
    /** 旁观玩家牵引总开关 + 牵引距离（8–256，256 = 无上限，v1.48.0）。 */
    private boolean spectatorLeachOn = true;
    private int leashRadius = 32;
    /** 服务端发来的配置串版本（v1.48.0；与本端 {@link RelayConfig#SETUP_CFG_VERSION} 不一致时提示）。 */
    private int serverCfgVersion = -1;
    /** Bingo 模式的两个开关（v1.42.0）。 */
    private boolean bingoAutoStart = true;
    private boolean bingoEndWhenFirstWin = true;
    /** 快捷栏偏好开关（v1.48.2）：允许下一位接力者在旁观时按 E 预调整物品栏顺序。 */
    private boolean hotbarPreference = true;

    /** 滚动偏移与内容总高（内容高度在 init 里更新）。 */
    private int scroll;
    private int contentHeight;
    /** 拖动滚动条状态。 */
    private boolean draggingBar;

    public RelaySetupScreen() {
        super(Component.literal("接力设置"));
    }

    public RelaySetupScreen(int mode, int teams, int minutes, int infectionMinutes,
                            int infectionHealth, boolean scaleTasks) {
        this();
        this.mode = mode;
        this.teams = teams;
        this.minutes = minutes;
        this.infectionMinutes = infectionMinutes;
        this.infectionHealth = infectionHealth;
        this.scaleTasks = scaleTasks;
    }

    public RelaySetupScreen(int mode, int teams, int minutes, int infectionMinutes,
                            int infectionHealth, boolean scaleTasks, int rewardTimeChance,
                            int rewardItemChance, int rewardExpireMinutes,
                            int rewardKillCooldownMinutes, int rewardTimeBonusSeconds) {
        this(mode, teams, minutes, infectionMinutes, infectionHealth, scaleTasks);
        this.rewardTimeChance = rewardTimeChance;
        this.rewardItemChance = rewardItemChance;
        this.rewardExpireMinutes = rewardExpireMinutes;
        this.rewardKillCooldownMinutes = rewardKillCooldownMinutes;
        this.rewardTimeBonusSeconds = rewardTimeBonusSeconds;
    }

    public RelaySetupScreen(int mode, int teams, int minutes, int infectionMinutes,
                            int infectionHealth, boolean scaleTasks, int rewardTimeChance,
                            int rewardItemChance, int rewardExpireMinutes,
                            int rewardKillCooldownMinutes, int rewardTimeBonusSeconds,
                            String respawnCfg, boolean elytraReward) {
        this(mode, teams, minutes, infectionMinutes, infectionHealth, scaleTasks, rewardTimeChance,
                rewardItemChance, rewardExpireMinutes, rewardKillCooldownMinutes, rewardTimeBonusSeconds,
                respawnCfg);
        this.elytraReward = elytraReward;
    }

    /**
     * 带「配置串版本」的构造（v1.48.0）：两端版本不一致时界面会提示，避免把设置显示成错值。
     */
    public RelaySetupScreen(int mode, int teams, int minutes, int infectionMinutes,
                            int infectionHealth, boolean scaleTasks, int rewardTimeChance,
                            int rewardItemChance, int rewardExpireMinutes,
                            int rewardKillCooldownMinutes, int rewardTimeBonusSeconds,
                            String respawnCfg, boolean elytraReward, int cfgVersion) {
        this(mode, teams, minutes, infectionMinutes, infectionHealth, scaleTasks, rewardTimeChance,
                rewardItemChance, rewardExpireMinutes, rewardKillCooldownMinutes, rewardTimeBonusSeconds,
                respawnCfg, elytraReward);
        this.serverCfgVersion = cfgVersion;
    }

    public RelaySetupScreen(int mode, int teams, int minutes, int infectionMinutes,
                            int infectionHealth, boolean scaleTasks, int rewardTimeChance,
                            int rewardItemChance, int rewardExpireMinutes,
                            int rewardKillCooldownMinutes, int rewardTimeBonusSeconds,
                            String respawnCfg) {
        this(mode, teams, minutes, infectionMinutes, infectionHealth, scaleTasks, rewardTimeChance,
                rewardItemChance, rewardExpireMinutes, rewardKillCooldownMinutes, rewardTimeBonusSeconds);
        String body = respawnCfg == null ? "" : respawnCfg;
        // v1.48.1：剥离版本前缀 `#v<版本>,`（旧服务端发的串没有前缀，直接解析；双端兼容）
        if (body.startsWith("#v")) {
            int comma = body.indexOf(',');
            if (comma > 2) {
                try {
                    this.serverCfgVersion = Integer.parseInt(body.substring(2, comma).trim());
                } catch (NumberFormatException ignored) {
                    this.serverCfgVersion = -1;
                }
                body = body.substring(comma + 1);
            }
        }
        String[] parts = body.isEmpty() ? new String[0] : body.split(",", -1);
        try {
            if (parts.length > 0) {
                respawnBaseSeconds = Integer.parseInt(parts[0].trim());
            }
            if (parts.length > 1) {
                respawnMaxBonus = Integer.parseInt(parts[1].trim());
            }
            if (parts.length > 2) {
                respawnRangeBlocks = Integer.parseInt(parts[2].trim());
            }
            if (parts.length > 3) {
                clearRespawnDelaySeconds = Integer.parseInt(parts[3].trim());
            }
            // 第 5–10 项：躯体数 / 动态血量 p,q,x / 掉落 x,y
            if (parts.length > 4) {
                infectedBodyCount = Integer.parseInt(parts[4].trim());
            }
            if (parts.length > 5) {
                clearBaseHealth = Integer.parseInt(parts[5].trim());
            }
            if (parts.length > 6) {
                clearBonusHealth = Integer.parseInt(parts[6].trim());
            }
            if (parts.length > 7) {
                clearHealthRange = Integer.parseInt(parts[7].trim());
            }
            if (parts.length > 8) {
                dropRange = Integer.parseInt(parts[8].trim());
            }
            if (parts.length > 9) {
                dropPercent = Integer.parseInt(parts[9].trim());
            }
            if (parts.length > 10) {
                dreamSkin = !"0".equals(parts[10].trim());
            }
            // 第 12–14 项：感染队冻结 / 失明秒数、旁观者第二态总开关
            if (parts.length > 11) {
                infectionFreezeSeconds = Integer.parseInt(parts[11].trim());
            }
            if (parts.length > 12) {
                infectionBlindSeconds = Integer.parseInt(parts[12].trim());
            }
            if (parts.length > 13) {
                solidSpectator = !"0".equals(parts[13].trim());
            }
            if (parts.length > 14) {
                solidCloseRadius = Integer.parseInt(parts[14].trim());
            }
            // 第 16–18 项：每次奖励个数上限、通关者/感染者轮换无敌秒数
            if (parts.length > 15) {
                rewardGrantsMax = Integer.parseInt(parts[15].trim());
            }
            if (parts.length > 16) {
                clearGraceSeconds = Integer.parseInt(parts[16].trim());
            }
            if (parts.length > 17) {
                infectionGraceSeconds = Integer.parseInt(parts[17].trim());
            }
            if (parts.length > 18) {
                dropXpPercent = Integer.parseInt(parts[18].trim());
            }
            if (parts.length > 19) {
                tasksOn = !"0".equals(parts[19].trim());
            }
            if (parts.length > 20) {
                bingoAutoStart = !"0".equals(parts[20].trim());
            }
            if (parts.length > 21) {
                bingoEndWhenFirstWin = !"0".equals(parts[21].trim());
            }
            if (parts.length > 22) {
                clearDropPercent = Integer.parseInt(parts[22].trim());
            }
            if (parts.length > 23) {
                clearDropXpPercent = Integer.parseInt(parts[23].trim());
            }
            if (parts.length > 24) {
                spectatorChatIsolation = !"0".equals(parts[24].trim());
            }
            if (parts.length > 25) {
                bingoSupplyRounds = Integer.parseInt(parts[25].trim());
            }
            if (parts.length > 26) {
                spectatorLeachOn = !"0".equals(parts[26].trim());
            }
            if (parts.length > 27) {
                leashRadius = Integer.parseInt(parts[27].trim());
            }
            if (parts.length > 32 && !parts[32].trim().isEmpty()) {
                hotbarPreference = !"0".equals(parts[32].trim());
            }
        } catch (NumberFormatException ignored) {
            // 解析不了就用默认值
        }
    }

    /** 打包给服务端：4 项重生冷却 + 7 项高级参数 + 3 项开局限制（顺序必须与 RelayConfig.applyRespawnCfg 一致）。 */
    private String respawnCfg() {
        // v1.48.1：带版本前缀（服务端会剥离；旧服务端解析失败时只会回退默认值，不会崩）
        return "#v" + com.jhjack.relay.RelayConfig.SETUP_CFG_VERSION + ","
                + respawnBaseSeconds + "," + respawnMaxBonus + "," + respawnRangeBlocks + ","
                + clearRespawnDelaySeconds + "," + infectedBodyCount + "," + clearBaseHealth + ","
                + clearBonusHealth + "," + clearHealthRange + "," + dropRange + "," + dropPercent
                + "," + (dreamSkin ? 1 : 0)
                + "," + infectionFreezeSeconds + "," + infectionBlindSeconds
                + "," + (solidSpectator ? 1 : 0) + "," + solidCloseRadius
                + "," + rewardGrantsMax + "," + clearGraceSeconds + "," + infectionGraceSeconds
                + "," + dropXpPercent + "," + (tasksOn ? 1 : 0)
                + "," + (bingoAutoStart ? 1 : 0) + "," + (bingoEndWhenFirstWin ? 1 : 0)
                + "," + clearDropPercent + "," + clearDropXpPercent
                + "," + (spectatorChatIsolation ? 1 : 0)
                // 第 26 项（v1.47.0）：Bingo 轮换补给轮数；之后的 Bingo 专属项服务端保持原值
                + "," + bingoSupplyRounds
                // 第 27–28 项（v1.48.0）：旁观牵引开关 / 距离（256 = 无上限）
                + "," + (spectatorLeachOn ? 1 : 0) + "," + leashRadius
                // 跳过第 29–32 项（Bingo 服务端专属），第 33 项 = 快捷栏偏好（v1.48.2）
                + ",,,,," + (hotbarPreference ? 1 : 0);
    }

    /**
     * 诊断用：把界面当前持有的全部配置值拼成一行（用于排查"重开界面回退默认值"）。
     *
     * <p>由 {@code -Drelay.test.settingsEcho=true} 触发，在界面创建后打进日志。
     */
    public String debugSnapshot() {
        return "mode=" + mode + " teams=" + teams + " minutes=" + minutes
                + " infectionMinutes=" + infectionMinutes + " infectionHealth=" + infectionHealth
                + " scaleTasks=" + scaleTasks
                + " rewardTimeChance=" + rewardTimeChance + " rewardItemChance=" + rewardItemChance
                + " rewardExpire=" + rewardExpireMinutes + " rewardCooldown=" + rewardKillCooldownMinutes
                + " rewardBonus=" + rewardTimeBonusSeconds
                + " respawnBase=" + respawnBaseSeconds + " respawnMax=" + respawnMaxBonus
                + " respawnRange=" + respawnRangeBlocks + " clearDelay=" + clearRespawnDelaySeconds
                + " bodyCount=" + infectedBodyCount + " clearBase=" + clearBaseHealth
                + " clearBonus=" + clearBonusHealth + " healthRange=" + clearHealthRange
                + " dropRange=" + dropRange + " dropPercent=" + dropPercent
                + " dropXp=" + dropXpPercent
                + " dreamSkin=" + dreamSkin + " freeze=" + infectionFreezeSeconds
                + " blind=" + infectionBlindSeconds + " solidSpectator=" + solidSpectator
                + " solidCloseRadius=" + solidCloseRadius + " rewardGrantsMax=" + rewardGrantsMax
                + " clearGrace=" + clearGraceSeconds + " infectionGrace=" + infectionGraceSeconds
                + " clearDrop=" + clearDropPercent + " clearDropXp=" + clearDropXpPercent
                + " tasksOn=" + tasksOn + " spectatorChatIsolation=" + spectatorChatIsolation
                + " bingoSupplyRounds=" + bingoSupplyRounds + " bingoAutoStart=" + bingoAutoStart
                + " bingoEndWhenFirstWin=" + bingoEndWhenFirstWin
                + " spectatorLeashOn=" + spectatorLeachOn + " leashRadius=" + leashRadius
                + " hotbarPreference=" + hotbarPreference
                + " elytraReward=" + elytraReward;
    }

    private String modeName() {
        return switch (mode) {
            case 1 -> "挑战赛（多队竞速）";
            case 2 -> "感染模式（感染队 vs 通关队）";
            case 3 -> "Bingo（接力 + Bingo 卡竞速）";
            default -> "普通通关模式";
        };
    }

    /**
     * 轮换补给的物品摘要（客户端拿不到服务端已保存的清单，只显示"用指令调整"的提示）。
     *
     * <p>真正的物品清单在服务端 {@code bingoSupplyItemsJson}，客户端只负责轮数输入框。
     */
    private String supplySummary() {
        return "物品用 /relay supply load|save 调整";
    }

    private int maxScroll() {
        return Math.max(0, contentHeight - viewHeight());
    }

    private int viewHeight() {
        return Math.max(60, this.height - HEADER - 8);
    }

    /** 分组标题（在 init 里记录位置，extractRenderState 里画出来），返回下一行的 y。 */
    private final java.util.List<String> sectionTitles = new java.util.ArrayList<>();
    private final java.util.List<Integer> sectionYs = new java.util.ArrayList<>();

    private int addSection(String title, int cx, int w, int y) {
        sectionTitles.add(title);
        sectionYs.add(y);
        return y + 16;
    }

    @Override
    protected void init() {
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
        sectionTitles.clear();
        sectionYs.clear();
        int cx = this.width / 2;
        int w = WIDTH;
        int y = HEADER - scroll;

        y = addSection("① 基本规则", cx, w, y);
        addRenderableWidget(Button.builder(Component.literal("模式：" + modeName()), b -> {
            mode = (mode + 1) % 4;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP;

        AbstractSliderButton teamSlider = new TeamsSlider(cx - w / 2, y, w, 20);
        teamSlider.active = mode == 1;
        addRenderableWidget(teamSlider);
        y += ROW_H + ROW_GAP;

        addRenderableWidget(new MinutesSlider(cx - w / 2, y, w, 20, 0));
        y += ROW_H + ROW_GAP;

        AbstractSliderButton infectionSlider = new MinutesSlider(cx - w / 2, y, w, 20, 1);
        infectionSlider.active = mode == 2;
        addRenderableWidget(infectionSlider);
        y += ROW_H + ROW_GAP;

        AbstractSliderButton healthSlider = new HealthSlider(cx - w / 2, y, w, 20);
        healthSlider.active = mode == 2;
        addRenderableWidget(healthSlider);
        y += ROW_H + ROW_GAP;

        // 任务系统总开关（v1.41.9）：所有模式都能调；关掉后不派发任何任务，HUD 任务板块隐藏
        addRenderableWidget(Button.builder(Component.literal(
                "任务系统：" + (tasksOn ? "启用（每回合派任务）" : "禁用（不发任务）")), b -> {
            tasksOn = !tasksOn;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP;

        // 旁观模式消息隔离（v1.46.0）：关掉后接力者也能看到旁观者的发言
        addRenderableWidget(Button.builder(Component.literal(
                "旁观消息隔离：" + (spectatorChatIsolation
                        ? "启用（旁观发言只有旁观者能看到）"
                        : "禁用（接力者也能看到旁观发言）")), b -> {
            spectatorChatIsolation = !spectatorChatIsolation;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP;

        // Bingo 模式的两个开关（v1.42.0）：只在 Bingo 模式下真正起作用
        addRenderableWidget(Button.builder(Component.literal(
                "Bingo 自动开局：" + (bingoAutoStart ? "是（/relay bingo 时顺便 /bingo start）" : "否（自己先开 Bingo）")), b -> {
            bingoAutoStart = !bingoAutoStart;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP;

        addRenderableWidget(Button.builder(Component.literal(
                "Bingo 一旦有人赢就结束：" + (bingoEndWhenFirstWin ? "是" : "否")), b -> {
            bingoEndWhenFirstWin = !bingoEndWhenFirstWin;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP;

        addRenderableWidget(Button.builder(Component.literal("任务按回合时长缩放：" + (scaleTasks ? "开" : "关")), b -> {
            scaleTasks = !scaleTasks;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP;

        // 通关队奖励（感染模式）：x% / y% / 过期分钟 / 击杀冷却分钟 / 时长奖励秒数
        y = addSection("② 通关队奖励", cx, w, y);
        AbstractSliderButton timeChanceSlider = new RewardSlider(cx - w / 2, y, w, 20, 0);
        timeChanceSlider.active = mode == 2;
        addRenderableWidget(timeChanceSlider);
        y += ROW_H + ROW_GAP;

        AbstractSliderButton itemChanceSlider = new RewardSlider(cx - w / 2, y, w, 20, 1);
        itemChanceSlider.active = mode == 2;
        addRenderableWidget(itemChanceSlider);
        y += ROW_H + ROW_GAP;

        AbstractSliderButton bonusSlider = new RewardSlider(cx - w / 2, y, w, 20, 4);
        bonusSlider.active = mode == 2;
        addRenderableWidget(bonusSlider);
        y += ROW_H + ROW_GAP;

        AbstractSliderButton expireSlider = new RewardSlider(cx - w / 2, y, w, 20, 2);
        expireSlider.active = mode == 2;
        addRenderableWidget(expireSlider);
        y += ROW_H + ROW_GAP;

        AbstractSliderButton cooldownSlider = new RewardSlider(cx - w / 2, y, w, 20, 3);
        cooldownSlider.active = mode == 2;
        addRenderableWidget(cooldownSlider);
        y += ROW_H + ROW_GAP;

        // 感染模式重生冷却（感染模式）：基础秒数 / x 上限 / x 衰减距离 / 通关者重生等待
        y = addSection("③ 死亡与重生", cx, w, y);
        AbstractSliderButton respawnBaseSlider = new RewardSlider(cx - w / 2, y, w, 20, 5);
        respawnBaseSlider.active = mode == 2;
        addRenderableWidget(respawnBaseSlider);
        y += ROW_H + ROW_GAP;

        AbstractSliderButton respawnMaxSlider = new RewardSlider(cx - w / 2, y, w, 20, 6);
        respawnMaxSlider.active = mode == 2;
        addRenderableWidget(respawnMaxSlider);
        y += ROW_H + ROW_GAP;

        AbstractSliderButton respawnRangeSlider = new RewardSlider(cx - w / 2, y, w, 20, 7);
        respawnRangeSlider.active = mode == 2;
        addRenderableWidget(respawnRangeSlider);
        y += ROW_H + ROW_GAP;

        AbstractSliderButton clearDelaySlider = new RewardSlider(cx - w / 2, y, w, 20, 8);
        clearDelaySlider.active = mode == 2;
        addRenderableWidget(clearDelaySlider);
        y += ROW_H + ROW_GAP;

        // 800 格以外的鞘翅 + 无限烟花：可选开关（感染模式）
        y = addSection("④ 追踪与装备", cx, w, y);
        addRenderableWidget(Button.builder(Component.literal(
                        "启用 800 格外鞘翅和烟花：" + (elytraReward ? "是" : "否")), b -> {
            elytraReward = !elytraReward;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP + 4;

        // 通关者皮肤 Dream（需要客户端也装本 mod）
        addRenderableWidget(Button.builder(Component.literal(
                "通关者皮肤显示为 Dream：" + (dreamSkin ? "是" : "否")), b -> {
            dreamSkin = !dreamSkin;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP + 4;

        // 旁观者第二态（无法穿墙）总开关（v1.40.9；需要客户端也装本 mod）
        addRenderableWidget(Button.builder(Component.literal(
                "旁观者第二态（撞墙、不能穿墙）：" + (solidSpectator ? "开" : "关")), b -> {
            solidSpectator = !solidSpectator;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP + 4;

        // 旁观玩家牵引：总开关 + 距离（v1.48.0）
        addRenderableWidget(Button.builder(Component.literal(
                "旁观玩家牵引至生存玩家：" + (spectatorLeachOn ? "是" : "否")), b -> {
            spectatorLeachOn = !spectatorLeachOn;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP + 4;

        // 快捷栏偏好（v1.48.2）：下一棒旁观者可按 E 预调整物品栏顺序
        addRenderableWidget(Button.builder(Component.literal(
                "快捷栏偏好（下一棒可预调物品栏）：" + (hotbarPreference ? "是" : "否")), b -> {
            hotbarPreference = !hotbarPreference;
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP + 4;

        // 感染者与血量（进阶）：躯体数 / 动态血量上限 p,q,x / 不完全死亡不掉落 x,y
        // 15/16 = 感染队开局冻结 / 失明秒数（v1.40.9）；17 = 旁观者撞墙半径；18/19/20 = 奖励个数与轮换无敌（v1.41.4）
        y = addSection("⑤ 进阶（掉落 / 奖励 / 无敌）", cx, w, y);
        for (int kind = 9; kind <= 24; kind++) {
            AbstractSliderButton slider = new RewardSlider(cx - w / 2, y, w, 20, kind);
            // 18（每次奖励个数）/ 19（通关者轮换无敌）/ 22、23（通关者不完全掉落，v1.44.0 四种模式都适用）
            // 24（旁观牵引距离，v1.48.0）所有模式都能调；其余 9–17、20、21 都是感染模式专属
            slider.active = mode == 2 || kind == 18 || kind == 19 || kind >= 22;
            addRenderableWidget(slider);
            y += ROW_H + ROW_GAP;
        }

        // Bingo 轮换补给（v1.47.0）：轮数用**输入框**直接输入数字（不是滑块）。
        // 物品清单用 /relay supply load|save 调整，这里只显示状态。
        addRenderableWidget(Button.builder(Component.literal(
                "Bingo 轮换补给（轮数用下方输入框）：" + (bingoSupplyRounds <= 0 ? "当前关闭" : "当前第 "
                        + bingoSupplyRounds + " 轮") + " ｜ " + supplySummary()), b -> {
            rebuildWidgets();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP;

        net.minecraft.client.gui.components.EditBox supplyRoundsBox =
                new net.minecraft.client.gui.components.EditBox(this.font,
                        cx - w / 2, y, w, 20, Component.literal("轮数"));
        supplyRoundsBox.setMaxLength(2);
        supplyRoundsBox.setValue(String.valueOf(bingoSupplyRounds));
        supplyRoundsBox.setHint(Component.literal("输入轮数：0 = 关闭"));
        supplyRoundsBox.setResponder(text -> {
            try {
                bingoSupplyRounds = Math.max(0, Math.min(99,
                        Integer.parseInt(text.trim().isEmpty() ? "0" : text.trim())));
            } catch (NumberFormatException ignored) {
                // 输入到一半保持原值
            }
        });
        addRenderableWidget(supplyRoundsBox);
        y += ROW_H + ROW_GAP;
        y += 4;

        y = addSection("⑥ 操作", cx, w, y);
        addRenderableWidget(Button.builder(Component.literal("保存并开始"), b -> {
            send(true);
            this.onClose();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP;

        addRenderableWidget(Button.builder(Component.literal("仅保存"), b -> {
            send(false);
            this.onClose();
        }).bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + ROW_GAP;

        addRenderableWidget(Button.builder(Component.literal("取消"), b -> this.onClose())
                .bounds(cx - w / 2, y, w, 20).build());
        y += ROW_H + 10;

        // 说明文字放在内容流里（随滚动移动），不再与控件重叠
        hintTop = y;
        hintBottom = y + 10 * 3;
        y += 10 * 3 + 6;

        contentHeight = y + scroll - HEADER;
        // 不在 init 里递归 rebuildWidgets（避免初始化期重入），只把 scroll 夹回范围内
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
        cullOffscreenWidgets();
    }

    /**
     * 把**完全滚出可视区**的控件设为不可见（v1.42.1）。
     *
     * <p>26.3 的新 GUI 渲染器对越界绘制极其严格：滚动后控件被摆到 y &gt; 屏幕高度时，
     * 控件内部的裁剪会算出超出画面的矩形，直接抛
     * {@code IllegalArgumentException: Scissor ... is out of bounds for render area} 让客户端崩溃
     * （玩家在「接力设置」里向下滚动时必崩）。
     *
     * <p>把这类控件置为 {@code visible = false} 后它们根本不参与渲染，也就不会产生越界的裁剪区。
     */
    private void cullOffscreenWidgets() {
        if (Boolean.getBoolean("relay.test.noCull")) {
            return;     // 诊断用：临时关闭裁剪，复现 1.42.0 的崩溃
        }
        int top = HEADER;
        int bottom = Math.max(HEADER, this.height);
        for (var child : this.children()) {
            if (child instanceof AbstractWidget widget) {
                int widgetTop = widget.getY();
                int widgetBottom = widgetTop + widget.getHeight();
                widget.visible = widgetBottom > top && widgetTop < bottom;
            }
        }
    }

    private int hintTop;
    private int hintBottom;

    private void send(boolean startNow) {
        ClientPlayNetworking.send(new RelaySetupApplyPayload(mode, teams, minutes * 60,
                infectionMinutes * 60, infectionHealth, scaleTasks, startNow,
                rewardTimeChance, rewardItemChance, rewardExpireMinutes,
                rewardKillCooldownMinutes, rewardTimeBonusSeconds, respawnCfg(), elytraReward));
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int max = maxScroll();
        if (max > 0 && scrollY != 0) {
            scroll = Math.max(0, Math.min(max, scroll - (int) (scrollY * 14)));
            rebuildWidgets();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (event.button() == 0 && maxScroll() > 0 && event.x() >= barX() && event.x() <= barX() + 4) {
            draggingBar = true;
            dragTo(event.y());
            return true;
        }
        return super.mouseClicked(event, doubled);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingBar) {
            dragTo(event.y());
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        draggingBar = false;
        return super.mouseReleased(event);
    }

    private void dragTo(double mouseY) {
        int trackTop = HEADER;
        int trackHeight = Math.max(20, viewHeight());
        float ratio = (float) ((mouseY - trackTop) / trackHeight);
        scroll = Math.max(0, Math.min(maxScroll(), (int) (ratio * contentHeight)));
        rebuildWidgets();
    }

    private int barX() {
        return this.width / 2 + WIDTH / 2 + 8;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        int cx = this.width / 2;

        // 不透明表头背景：挡住向上滚动时冒出来的按钮/文字，避免与表头三行重叠
        graphics.fill(0, 0, this.width, HEADER, 0xFF101010);
        graphics.fill(0, HEADER - 1, this.width, HEADER, 0xFF404040);

        // 固定表头
        graphics.centeredText(this.font, this.title, cx, 12, 0xFFFFD24A);
        graphics.centeredText(this.font, Component.literal(switch (mode) {
            case 1 -> "各队独立世界（同种子），先击败本队末影龙者获胜";
            case 2 -> "同一世界里：感染队每 " + infectionMinutes + " 分钟轮换、无任务";
            case 3 -> "同一世界里：队伍与胜负交给 Bingo，relay 只做每队轮换接力";
            default -> "全员一队，轮流接力，目标是击败末影龙";
        }), cx, 26, 0xFFAAAAAA);
        graphics.centeredText(this.font, Component.literal("滚轮滚动 / 拖动右侧滚动条"), cx, 36, 0xFF707070);
        // v1.48.0：两端配置串版本不一致 → 界面数值可能对应错位置，明确提示（否则看起来像"回退默认值"）
        if (serverCfgVersion >= 0 && serverCfgVersion != com.jhjack.relay.RelayConfig.SETUP_CFG_VERSION) {
            graphics.centeredText(this.font, Component.literal(
                            "⚠ 服务端配置版本 v" + serverCfgVersion + " ≠ 本端 v"
                                    + com.jhjack.relay.RelayConfig.SETUP_CFG_VERSION
                                    + "：部分设置可能显示成默认值，请把两端 mod 更新到同一版本"),
                    cx, 46, 0xFFFF5555);
        }

        // 分组标题（金色粗体）
        for (int i = 0; i < sectionTitles.size(); i++) {
            int ly = sectionYs.get(i);
            if (ly < HEADER - 12 || ly > this.height - 4) {
                continue;   // 滚出可视区就不画
            }
            graphics.text(this.font, sectionTitles.get(i), cx - WIDTH / 2, ly, 0xFFFFC64A, true);
            graphics.fill(cx - WIDTH / 2, ly + 11, cx + WIDTH / 2, ly + 12, 0x40FFC64A);
        }

        // 跟随滚动的说明文字（滚出可视区就不画：26.3 对越界文字同样会算出非法裁剪区）
        if (hintTop >= HEADER - 30 && hintTop <= this.height - 4) {
            graphics.centeredText(this.font, Component.literal("普通/通关队回合 " + minutes + " 分钟 · 感染队 "
                    + infectionMinutes + " 分钟 / " + infectionHealth + " 血"), cx, hintTop, 0xFFFFFFFF);
            graphics.centeredText(this.font, Component.literal("设置会写入 config/relay-survival.json"),
                    cx, hintTop + 10, 0xFF909090);
            graphics.centeredText(this.font, Component.literal("「保存并开始」= 保存后立刻按该模式开局"),
                    cx, hintTop + 20, 0xFF909090);
        }

        // 滚动条
        int max = maxScroll();
        if (max > 0) {
            int trackTop = HEADER;
            int trackHeight = viewHeight();
            graphics.fill(barX(), trackTop, barX() + 4, trackTop + trackHeight, 0x66000000);
            int thumbH = Math.max(16, (int) (trackHeight * ((float) trackHeight / contentHeight)));
            int thumbY = trackTop + (int) ((trackHeight - thumbH) * ((float) scroll / max));
            graphics.fill(barX(), thumbY, barX() + 4, thumbY + thumbH, 0xFF55FFAA);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** 分钟滑块：kind 0 = 普通/通关队回合（1–30 分钟），1 = 感染队回合（1–15 分钟）。 */
    private class MinutesSlider extends AbstractSliderButton {
        private final int kind;

        MinutesSlider(int x, int y, int width, int height, int kind) {
            super(x, y, width, height, Component.empty(),
                    kind == 0 ? (minutes - 1) / 29.0 : (infectionMinutes - 1) / 14.0);
            this.kind = kind;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(kind == 0
                    ? "普通/通关队回合：" + minutes + " 分钟"
                    : "感染队回合：" + infectionMinutes + " 分钟"));
        }

        @Override
        protected void applyValue() {
            if (kind == 0) {
                minutes = 1 + (int) Math.round(this.value * 29.0);
            } else {
                infectionMinutes = 1 + (int) Math.round(this.value * 14.0);
            }
        }
    }

    /** 队伍数量滑块：2–4 队。 */
    private class TeamsSlider extends AbstractSliderButton {
        TeamsSlider(int x, int y, int width, int height) {
            super(x, y, width, height, Component.empty(), (teams - 2) / 2.0);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal("挑战赛队伍数量：" + teams + " 队"));
        }

        @Override
        protected void applyValue() {
            teams = 2 + (int) Math.round(this.value * 2.0);
        }
    }

    /** 感染队血量滑块：10–60。 */
    private class HealthSlider extends AbstractSliderButton {
        HealthSlider(int x, int y, int width, int height) {
            super(x, y, width, height, Component.empty(), (infectionHealth - 10) / 50.0);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal("感染队血量：" + infectionHealth));
        }

        @Override
        protected void applyValue() {
            infectionHealth = 10 + (int) Math.round(this.value * 50.0);
        }
    }

    /**
     * 感染模式的数值滑块（仅感染模式生效）：
     * kind 0 = 时长奖励概率 x%（0–100）、1 = 物品奖励概率 y%（0–100）、
     * 2 = 过期分钟（1–30）、3 = 击杀冷却分钟（0–15）、4 = 时长奖励秒数（15–180）、
     * 5 = 重生基础秒数（0–300）、6 = 距离惩罚 x 上限（0–300）、7 = x 衰减距离（50–1000 格）、
     * 8 = 通关者重生等待（0–30 秒）。
     */
    private class RewardSlider extends AbstractSliderButton {
        private final int kind;

        RewardSlider(int x, int y, int width, int height, int kind) {
            super(x, y, width, height, Component.empty(), switch (kind) {
                case 0 -> rewardTimeChance / 100.0;
                case 1 -> rewardItemChance / 100.0;
                case 2 -> (rewardExpireMinutes - 1) / 29.0;
                case 3 -> rewardKillCooldownMinutes / 15.0;
                case 4 -> (rewardTimeBonusSeconds - 15) / 165.0;
                case 5 -> respawnBaseSeconds / 300.0;
                case 6 -> respawnMaxBonus / 300.0;
                case 7 -> (respawnRangeBlocks - 50) / 950.0;
                case 8 -> clearRespawnDelaySeconds / 30.0;
                case 9 -> (infectedBodyCount - 1) / 3.0;
                case 10 -> (clearBaseHealth - 10) / 30.0;
                case 11 -> clearBonusHealth / 20.0;
                case 12 -> clearHealthRange / 64.0;
                case 13 -> dropRange / 64.0;
                case 14 -> dropPercent / 100.0;
                case 15 -> infectionFreezeSeconds / 180.0;
                case 16 -> infectionBlindSeconds / 180.0;
                case 17 -> solidCloseRadius / 64.0;
                case 18 -> (rewardGrantsMax - 1) / 2.0;
                case 19 -> clearGraceSeconds / 20.0;
                case 20 -> infectionGraceSeconds / 20.0;
                case 21 -> dropXpPercent / 100.0;
                case 22 -> clearDropPercent / 100.0;
                case 23 -> clearDropXpPercent / 100.0;
                case 24 -> (leashRadius - 8) / (256.0 - 8.0);
                default -> 0.0;
            });
            this.kind = kind;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(switch (kind) {
                case 0 -> "完成任务·时长奖励概率：" + rewardTimeChance + "%";
                case 1 -> "完成任务·随机奖励概率：" + rewardItemChance + "%";
                case 2 -> rewardExpireMinutes >= 30
                        ? "奖励过期：永久（直到被消耗）"
                        : "奖励未使用过期：" + rewardExpireMinutes + " 分钟（拖到最右 = 永久）";
                case 3 -> "击杀感染者奖励冷却：" + rewardKillCooldownMinutes + " 分钟";
                case 4 -> "时长奖励每次：" + rewardTimeBonusSeconds + " 秒";
                case 5 -> "感染者重生基础：" + respawnBaseSeconds + " 秒";
                case 6 -> "重生距离惩罚上限：" + respawnMaxBonus + " 秒";
                case 7 -> "距离惩罚衰减距离：" + respawnRangeBlocks + " 格（超过此距离不惩罚）";
                case 8 -> "通关者阵亡·下一位重生等待：" + clearRespawnDelaySeconds + " 秒";
                case 9 -> "感染者可操纵躯体数：" + infectedBodyCount + " 具";
                case 10 -> "通关者基础血量上限：" + clearBaseHealth;
                case 11 -> "范围内每多 1 名感染者，血量上限 +" + clearBonusHealth;
                case 12 -> "动态血量判定半径：" + clearHealthRange + " 格（0=关闭）";
                case 13 -> "感染者掉落判定半径：" + dropRange + " 格（0=关闭）";
                case 14 -> "感染者不完全死亡掉落百分比：" + dropPercent + "%";
                case 15 -> "感染队开局冻结（不能移动）：" + infectionFreezeSeconds + " 秒";
                case 16 -> "感染队开局失明：" + infectionBlindSeconds + " 秒";
                case 17 -> "旁观者强制撞墙半径：" + solidCloseRadius + " 格（0=关闭，只按镜头判断）";
                case 18 -> "单次获得随机奖励个数：随机 1~" + rewardGrantsMax + " 个";
                case 19 -> "通关者轮换无敌：" + clearGraceSeconds + " 秒（0=关闭，无敌期间不能打玩家）";
                case 20 -> "感染者轮换无敌：" + infectionGraceSeconds + " 秒（0=关闭，仅感染模式）";
                case 21 -> "感染者阵亡损失经验：" + dropXpPercent + "%（转给通关者，0=关闭）";
                case 22 -> "通关者阵亡掉落物品：" + clearDropPercent + "%（100=原版全掉，0=不掉）";
                case 23 -> "通关者阵亡损失经验：" + clearDropXpPercent + "%（100=原版全损，0=不损）";
                case 24 -> leashRadius >= 256
                        ? "旁观玩家牵引距离：无上限（同维度有生存玩家就不传送）"
                        : "旁观玩家牵引距离：" + leashRadius + " 格（拉到最右 = 无上限）";
                default -> "";
            }));
        }

        @Override
        protected void applyValue() {
            switch (kind) {
                case 0 -> rewardTimeChance = (int) Math.round(this.value * 100.0);
                case 1 -> rewardItemChance = (int) Math.round(this.value * 100.0);
                case 2 -> rewardExpireMinutes = 1 + (int) Math.round(this.value * 29.0);
                case 3 -> rewardKillCooldownMinutes = (int) Math.round(this.value * 15.0);
                case 4 -> rewardTimeBonusSeconds = 15 + (int) Math.round(this.value * 165.0);
                case 5 -> respawnBaseSeconds = (int) Math.round(this.value * 300.0);
                case 6 -> respawnMaxBonus = (int) Math.round(this.value * 300.0);
                case 7 -> respawnRangeBlocks = 50 + (int) Math.round(this.value * 950.0);
                case 8 -> clearRespawnDelaySeconds = (int) Math.round(this.value * 30.0);
                case 9 -> infectedBodyCount = 1 + (int) Math.round(this.value * 3.0);
                case 10 -> clearBaseHealth = 10 + (int) Math.round(this.value * 30.0);
                case 11 -> clearBonusHealth = (int) Math.round(this.value * 20.0);
                case 12 -> clearHealthRange = (int) Math.round(this.value * 64.0);
                case 13 -> dropRange = (int) Math.round(this.value * 64.0);
                case 14 -> dropPercent = (int) Math.round(this.value * 100.0);
                case 15 -> infectionFreezeSeconds = (int) Math.round(this.value * 180.0);
                case 16 -> infectionBlindSeconds = (int) Math.round(this.value * 180.0);
                case 17 -> solidCloseRadius = (int) Math.round(this.value * 64.0);
                case 18 -> rewardGrantsMax = 1 + (int) Math.round(this.value * 2.0);
                case 19 -> clearGraceSeconds = (int) Math.round(this.value * 20.0);
                case 20 -> infectionGraceSeconds = (int) Math.round(this.value * 20.0);
                case 21 -> dropXpPercent = (int) Math.round(this.value * 100.0);
                case 22 -> clearDropPercent = (int) Math.round(this.value * 100.0);
                case 23 -> clearDropXpPercent = (int) Math.round(this.value * 100.0);
                case 24 -> leashRadius = 8 + (int) Math.round(this.value * (256.0 - 8.0));
                default -> {
                }
            }
        }
    }
}
