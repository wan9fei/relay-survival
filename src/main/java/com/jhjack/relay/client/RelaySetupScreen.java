package com.jhjack.relay.client;

import com.jhjack.relay.RelayConfig;
import com.jhjack.relay.net.RelaySetupApplyPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 接力设置界面（{@code /relay settings}）：采用类似 Jade / Malilib 的「二级分栏 + 固定顶底栏 + 搜索过滤」排布。
 *
 * <p>结构：
 * <ul>
 *   <li>顶部固定栏：标题、当前模式概要、配置版本提示、关键词搜索框；</li>
 *   <li>左侧一级分类栏：基础规则 / 旁观与偏好 / 掉落与保护 / 感染模式 / 奖励系统 / Bingo 竞速 / 全部设置；</li>
 *   <li>右侧二级内容区（可滚动并裁剪越界控件）：按二级子标题分组显示对应设置项；</li>
 *   <li>底部固定操作栏：保存并开始 / 仅保存 / 取消（无需滚到底即可随时保存）。</li>
 * </ul>
 */
public class RelaySetupScreen extends Screen {

    private static final int ROW_H = 20;
    private static final int ROW_GAP = 5;
    private static final int HEADER = 48;
    private static final int FOOTER = 34;

    private enum Category {
        ALL("全部设置", 0xFFFFD24A),
        GENERAL("基础规则", 0xFF55FFAA),
        SPECTATOR("旁观与偏好", 0xFF55CCFF),
        DEATH("掉落与保护", 0xFFFFAA55),
        INFECTION("感染模式", 0xFFFF6666),
        REWARDS("奖励系统", 0xFFEE88FF),
        BINGO("Bingo 竞速", 0xFF66EE66);

        final String label;
        final int accent;

        Category(String label, int accent) {
            this.label = label;
            this.accent = accent;
        }
    }

    /** 0=普通通关 1=挑战赛 2=感染模式 3=Bingo */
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
    /** 感染模式重生冷却：基础秒数 / x 上限 / x 衰减距离 / 通关者重生等待。 */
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
    /** 快捷栏偏好开关（v1.49.0）：允许下一位接力者在旁观时按 E 预调整物品栏顺序。 */
    private boolean hotbarPreference = true;

    /** 一级分类选择与搜索过滤状态。 */
    private Category selectedCategory = Category.GENERAL;
    private String searchQuery = "";
    private EditBox searchBox;
    private boolean keepSearchFocus;

    /** 滚动状态。 */
    private int scroll;
    private int contentHeight;
    private boolean draggingBar;

    /** 右侧滚动区控件清单（仅这部分参与滚出视口裁剪，顶部/左侧/底部固定栏不参与裁剪）。 */
    private final List<AbstractWidget> scrollWidgets = new ArrayList<>();
    private final List<String> sectionTitles = new ArrayList<>();
    private final List<Integer> sectionYs = new ArrayList<>();
    private final List<CategoryButtonRef> categoryRefs = new ArrayList<>();

    private record CategoryButtonRef(Category category, int x, int y, int w, int h) {
    }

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
            if (parts.length > 0 && !parts[0].trim().isEmpty()) {
                respawnBaseSeconds = Integer.parseInt(parts[0].trim());
            }
            if (parts.length > 1 && !parts[1].trim().isEmpty()) {
                respawnMaxBonus = Integer.parseInt(parts[1].trim());
            }
            if (parts.length > 2 && !parts[2].trim().isEmpty()) {
                respawnRangeBlocks = Integer.parseInt(parts[2].trim());
            }
            if (parts.length > 3 && !parts[3].trim().isEmpty()) {
                clearRespawnDelaySeconds = Integer.parseInt(parts[3].trim());
            }
            if (parts.length > 4 && !parts[4].trim().isEmpty()) {
                infectedBodyCount = Integer.parseInt(parts[4].trim());
            }
            if (parts.length > 5 && !parts[5].trim().isEmpty()) {
                clearBaseHealth = Integer.parseInt(parts[5].trim());
            }
            if (parts.length > 6 && !parts[6].trim().isEmpty()) {
                clearBonusHealth = Integer.parseInt(parts[6].trim());
            }
            if (parts.length > 7 && !parts[7].trim().isEmpty()) {
                clearHealthRange = Integer.parseInt(parts[7].trim());
            }
            if (parts.length > 8 && !parts[8].trim().isEmpty()) {
                dropRange = Integer.parseInt(parts[8].trim());
            }
            if (parts.length > 9 && !parts[9].trim().isEmpty()) {
                dropPercent = Integer.parseInt(parts[9].trim());
            }
            if (parts.length > 10 && !parts[10].trim().isEmpty()) {
                dreamSkin = !"0".equals(parts[10].trim());
            }
            if (parts.length > 11 && !parts[11].trim().isEmpty()) {
                infectionFreezeSeconds = Integer.parseInt(parts[11].trim());
            }
            if (parts.length > 12 && !parts[12].trim().isEmpty()) {
                infectionBlindSeconds = Integer.parseInt(parts[12].trim());
            }
            if (parts.length > 13 && !parts[13].trim().isEmpty()) {
                solidSpectator = !"0".equals(parts[13].trim());
            }
            if (parts.length > 14 && !parts[14].trim().isEmpty()) {
                solidCloseRadius = Integer.parseInt(parts[14].trim());
            }
            if (parts.length > 15 && !parts[15].trim().isEmpty()) {
                rewardGrantsMax = Integer.parseInt(parts[15].trim());
            }
            if (parts.length > 16 && !parts[16].trim().isEmpty()) {
                clearGraceSeconds = Integer.parseInt(parts[16].trim());
            }
            if (parts.length > 17 && !parts[17].trim().isEmpty()) {
                infectionGraceSeconds = Integer.parseInt(parts[17].trim());
            }
            if (parts.length > 18 && !parts[18].trim().isEmpty()) {
                dropXpPercent = Integer.parseInt(parts[18].trim());
            }
            if (parts.length > 19 && !parts[19].trim().isEmpty()) {
                tasksOn = !"0".equals(parts[19].trim());
            }
            if (parts.length > 20 && !parts[20].trim().isEmpty()) {
                bingoAutoStart = !"0".equals(parts[20].trim());
            }
            if (parts.length > 21 && !parts[21].trim().isEmpty()) {
                bingoEndWhenFirstWin = !"0".equals(parts[21].trim());
            }
            if (parts.length > 22 && !parts[22].trim().isEmpty()) {
                clearDropPercent = Integer.parseInt(parts[22].trim());
            }
            if (parts.length > 23 && !parts[23].trim().isEmpty()) {
                clearDropXpPercent = Integer.parseInt(parts[23].trim());
            }
            if (parts.length > 24 && !parts[24].trim().isEmpty()) {
                spectatorChatIsolation = !"0".equals(parts[24].trim());
            }
            if (parts.length > 25 && !parts[25].trim().isEmpty()) {
                bingoSupplyRounds = Integer.parseInt(parts[25].trim());
            }
            if (parts.length > 26 && !parts[26].trim().isEmpty()) {
                spectatorLeachOn = !"0".equals(parts[26].trim());
            }
            if (parts.length > 27 && !parts[27].trim().isEmpty()) {
                leashRadius = Integer.parseInt(parts[27].trim());
            }
            if (parts.length > 32 && !parts[32].trim().isEmpty()) {
                hotbarPreference = !"0".equals(parts[32].trim());
            }
        } catch (NumberFormatException ignored) {
        }
    }

    private String respawnCfg() {
        return "#v" + RelayConfig.SETUP_CFG_VERSION + ","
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
                + "," + bingoSupplyRounds
                + "," + (spectatorLeachOn ? 1 : 0) + "," + leashRadius
                + ",,,,," + (hotbarPreference ? 1 : 0);
    }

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

    private String supplySummary() {
        return "物品用 /relay supply load|save 调整";
    }

    // ------------------------------------------------------------ 布局计算（自适应窗口尺寸）

    private int sidebarWidth() {
        return this.width < 360 ? 78 : 104;
    }

    private int outerMargin() {
        return Math.max(8, (this.width - 470) / 2);
    }

    private int sidebarX() {
        return outerMargin();
    }

    private int contentX() {
        return sidebarX() + sidebarWidth() + 8;
    }

    private int contentWidth() {
        int rightEdge = this.width - outerMargin() - 10;
        return Math.max(170, Math.min(340, rightEdge - contentX()));
    }

    private int viewTop() {
        return HEADER + 6;
    }

    private int viewBottom() {
        return Math.max(viewTop() + 40, this.height - FOOTER - 6);
    }

    private int viewHeight() {
        return Math.max(40, viewBottom() - viewTop());
    }

    private int maxScroll() {
        return Math.max(0, contentHeight - viewHeight());
    }

    private int barX() {
        return contentX() + contentWidth() + 4;
    }

    private record Entry(Category category, String subSection, String keywords,
                         java.util.function.Supplier<AbstractWidget> factory) {
    }

    private List<Entry> buildEntries(int x, int w) {
        List<Entry> list = new ArrayList<>();

        // ---- 一级分类 1：基础规则 ----
        list.add(new Entry(Category.GENERAL, "玩法模式与队列", "模式 通关 挑战 感染 bingo 队伍 数量", () ->
                Button.builder(Component.literal("模式：" + modeName()), b -> {
                    mode = (mode + 1) % 4;
                    rebuildWidgets();
                }).bounds(x, 0, w, ROW_H).build()));
        list.add(new Entry(Category.GENERAL, "玩法模式与队列", "挑战 队伍 数量 teams", () -> {
            AbstractSliderButton s = new TeamsSlider(x, 0, w, ROW_H);
            s.active = mode == 1;
            return s;
        }));
        list.add(new Entry(Category.GENERAL, "回合与任务节奏", "回合 时间 分钟 通关 任务 缩放 外观 dream", () ->
                new MinutesSlider(x, 0, w, ROW_H, 0)));
        list.add(new Entry(Category.GENERAL, "回合与任务节奏", "任务 开关 启用 禁用", () ->
                Button.builder(Component.literal("任务系统：" + (tasksOn ? "启用（每回合派任务）" : "禁用（不发任务）")), b -> {
                    tasksOn = !tasksOn;
                    rebuildWidgets();
                }).bounds(x, 0, w, ROW_H).build()));
        list.add(new Entry(Category.GENERAL, "回合与任务节奏", "任务 缩放 时长", () ->
                Button.builder(Component.literal("任务按回合时长缩放：" + (scaleTasks ? "开" : "关")), b -> {
                    scaleTasks = !scaleTasks;
                    rebuildWidgets();
                }).bounds(x, 0, w, ROW_H).build()));
        list.add(new Entry(Category.GENERAL, "外观显示", "皮肤 dream 通关者", () ->
                Button.builder(Component.literal("通关者皮肤显示为 Dream：" + (dreamSkin ? "是" : "否")), b -> {
                    dreamSkin = !dreamSkin;
                    rebuildWidgets();
                }).bounds(x, 0, w, ROW_H).build()));

        // ---- 一级分类 2：旁观与偏好 ----
        list.add(new Entry(Category.SPECTATOR, "物品栏偏好与沟通", "快捷栏 偏好 物品栏 顺序 预调 e", () ->
                Button.builder(Component.literal("快捷栏偏好（下一棒可预调物品栏）：" + (hotbarPreference ? "是" : "否")), b -> {
                    hotbarPreference = !hotbarPreference;
                    rebuildWidgets();
                }).bounds(x, 0, w, ROW_H).build()));
        list.add(new Entry(Category.SPECTATOR, "物品栏偏好与沟通", "旁观 聊天 消息 隔离", () ->
                Button.builder(Component.literal("旁观消息隔离：" + (spectatorChatIsolation
                        ? "启用（仅旁观可见）"
                        : "禁用（接力者也可见）")), b -> {
                    spectatorChatIsolation = !spectatorChatIsolation;
                    rebuildWidgets();
                }).bounds(x, 0, w, ROW_H).build()));
        list.add(new Entry(Category.SPECTATOR, "物理碰撞与牵引", "旁观 第二态 撞墙 穿墙 实体", () ->
                Button.builder(Component.literal("旁观者第二态（撞墙、不能穿墙）：" + (solidSpectator ? "开" : "关")), b -> {
                    solidSpectator = !solidSpectator;
                    rebuildWidgets();
                }).bounds(x, 0, w, ROW_H).build()));
        list.add(new Entry(Category.SPECTATOR, "物理碰撞与牵引", "强制 撞墙 半径 穿墙", () ->
                new RewardSlider(x, 0, w, ROW_H, 17)));
        list.add(new Entry(Category.SPECTATOR, "物理碰撞与牵引", "牵引 跟随 传送 生存 开关", () ->
                Button.builder(Component.literal("旁观玩家牵引至生存玩家：" + (spectatorLeachOn ? "是" : "否")), b -> {
                    spectatorLeachOn = !spectatorLeachOn;
                    rebuildWidgets();
                }).bounds(x, 0, w, ROW_H).build()));
        list.add(new Entry(Category.SPECTATOR, "物理碰撞与牵引", "牵引 距离 半径 无上限", () ->
                new RewardSlider(x, 0, w, ROW_H, 24)));

        // ---- 一级分类 3：掉落与保护 ----
        list.add(new Entry(Category.DEATH, "轮换保护", "轮换 无敌 通关者 保护", () ->
                new RewardSlider(x, 0, w, ROW_H, 19)));
        list.add(new Entry(Category.DEATH, "不完全死亡掉落（全模式）", "掉落 物品 百分比 通关者 阵亡", () ->
                new RewardSlider(x, 0, w, ROW_H, 22)));
        list.add(new Entry(Category.DEATH, "不完全死亡掉落（全模式）", "经验 损失 百分比 通关者 阵亡", () ->
                new RewardSlider(x, 0, w, ROW_H, 23)));
        list.add(new Entry(Category.DEATH, "不完全死亡掉落（全模式）", "重生 等待 阵亡 下一位", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 8);
            s.active = mode == 2;
            return s;
        }));

        // ---- 一级分类 4：感染模式 ----
        list.add(new Entry(Category.INFECTION, "感染队基础与开局限制", "感染 回合 分钟", () -> {
            AbstractSliderButton s = new MinutesSlider(x, 0, w, ROW_H, 1);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "感染队基础与开局限制", "感染 血量 生命", () -> {
            AbstractSliderButton s = new HealthSlider(x, 0, w, ROW_H);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "感染队基础与开局限制", "感染 冻结 不能移动", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 15);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "感染队基础与开局限制", "感染 失明", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 16);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "感染队基础与开局限制", "感染 轮换 无敌", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 20);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "躯体与动态血量", "感染 躯体 数量", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 9);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "躯体与动态血量", "通关者 基础 血量 上限", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 10);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "躯体与动态血量", "每多 感染者 血量 加成", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 11);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "躯体与动态血量", "动态血量 判定 半径", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 12);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "感染者重生冷却", "重生 基础 秒数", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 5);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "感染者重生冷却", "重生 距离 惩罚 上限", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 6);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "感染者重生冷却", "衰减 距离 格", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 7);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "掉落与追踪装备", "800 鞘翅 烟花 追踪", () -> {
            Button b = Button.builder(Component.literal("启用 800 格外鞘翅和烟花：" + (elytraReward ? "是" : "否")), btn -> {
                elytraReward = !elytraReward;
                rebuildWidgets();
            }).bounds(x, 0, w, ROW_H).build();
            b.active = mode == 2;
            return b;
        }));
        list.add(new Entry(Category.INFECTION, "掉落与追踪装备", "感染者 掉落 判定 半径", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 13);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "掉落与追踪装备", "感染者 掉落 百分比", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 14);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.INFECTION, "掉落与追踪装备", "感染者 阵亡 经验 损失", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 21);
            s.active = mode == 2;
            return s;
        }));

        // ---- 一级分类 5：奖励系统 ----
        list.add(new Entry(Category.REWARDS, "奖励触发概率与上限", "时长 奖励 概率", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 0);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.REWARDS, "奖励触发概率与上限", "随机 奖励 概率", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 1);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.REWARDS, "奖励触发概率与上限", "单次 奖励 个数 上限", () ->
                new RewardSlider(x, 0, w, ROW_H, 18)));
        list.add(new Entry(Category.REWARDS, "奖励时长与冷却", "时长 奖励 秒数", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 4);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.REWARDS, "奖励时长与冷却", "过期 分钟 永久", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 2);
            s.active = mode == 2;
            return s;
        }));
        list.add(new Entry(Category.REWARDS, "奖励时长与冷却", "击杀 感染者 冷却", () -> {
            AbstractSliderButton s = new RewardSlider(x, 0, w, ROW_H, 3);
            s.active = mode == 2;
            return s;
        }));

        // ---- 一级分类 6：Bingo 竞速 ----
        list.add(new Entry(Category.BINGO, "对局联动", "bingo 自动 开局 start", () ->
                Button.builder(Component.literal("Bingo 自动开局：" + (bingoAutoStart ? "是（自动 /bingo start）" : "否（手动开局）")), b -> {
                    bingoAutoStart = !bingoAutoStart;
                    rebuildWidgets();
                }).bounds(x, 0, w, ROW_H).build()));
        list.add(new Entry(Category.BINGO, "对局联动", "bingo 赢 结束 firstwin", () ->
                Button.builder(Component.literal("Bingo 一旦有人赢就结束：" + (bingoEndWhenFirstWin ? "是" : "否")), b -> {
                    bingoEndWhenFirstWin = !bingoEndWhenFirstWin;
                    rebuildWidgets();
                }).bounds(x, 0, w, ROW_H).build()));
        list.add(new Entry(Category.BINGO, "轮换补给（鞘翅 / 烟花）", "bingo 补给 轮数 supply 鞘翅", () ->
                Button.builder(Component.literal("Bingo 轮换补给："
                        + (bingoSupplyRounds <= 0 ? "关闭" : "第 " + bingoSupplyRounds + " 轮后发放")
                        + " ｜ " + supplySummary()), b -> rebuildWidgets()).bounds(x, 0, w, ROW_H).build()));
        list.add(new Entry(Category.BINGO, "轮换补给（鞘翅 / 烟花）", "bingo 补给 轮数 输入", () -> {
            EditBox box = new EditBox(this.font, x, 0, w, ROW_H, Component.literal("轮数"));
            box.setMaxLength(2);
            box.setValue(String.valueOf(bingoSupplyRounds));
            box.setHint(Component.literal("输入补给触发轮数：0 = 关闭"));
            box.setResponder(text -> {
                try {
                    bingoSupplyRounds = Math.max(0, Math.min(99,
                            Integer.parseInt(text.trim().isEmpty() ? "0" : text.trim())));
                } catch (NumberFormatException ignored) {
                }
            });
            return box;
        }));

        return list;
    }

    @Override
    protected void init() {
        scrollWidgets.clear();
        sectionTitles.clear();
        sectionYs.clear();
        categoryRefs.clear();

        int sbX = sidebarX();
        int sbW = sidebarWidth();
        int ctX = contentX();
        int ctW = contentWidth();

        // 1) 顶部固定搜索框（始终在视野内，不随滚动裁剪）
        int searchW = Math.min(132, Math.max(88, this.width / 4));
        int searchX = Math.min(ctX + ctW - searchW + 14, this.width - outerMargin() - searchW);
        searchBox = new EditBox(this.font, searchX, 14, searchW, 18, Component.literal("搜索设置"));
        searchBox.setMaxLength(24);
        searchBox.setValue(searchQuery);
        searchBox.setHint(Component.literal("搜索设置..."));
        searchBox.setResponder(q -> {
            String next = q == null ? "" : q;
            if (!next.equals(searchQuery)) {
                searchQuery = next;
                scroll = 0;
                keepSearchFocus = true;
                rebuildWidgets();
            }
        });
        addRenderableWidget(searchBox);
        if (keepSearchFocus) {
            keepSearchFocus = false;
            setFocused(searchBox);
        }

        // 2) 左侧一级分类按钮栏
        int tabY = viewTop();
        for (Category cat : Category.values()) {
            boolean activeTab = searchQuery.isBlank() && selectedCategory == cat;
            String title = (activeTab ? "▸ " : "  ") + cat.label;
            Button tabBtn = Button.builder(Component.literal(title), b -> {
                selectedCategory = cat;
                searchQuery = "";
                scroll = 0;
                rebuildWidgets();
            }).bounds(sbX, tabY, sbW, 20).build();
            categoryRefs.add(new CategoryButtonRef(cat, sbX, tabY, sbW, 20));
            addRenderableWidget(tabBtn);
            tabY += 23;
        }

        // 3) 右侧二级分组内容区（受 scroll 影响）
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);
        boolean searching = !q.isEmpty();
        int y = viewTop() - scroll;
        String lastSub = null;
        Category lastCat = null;

        for (Entry entry : buildEntries(ctX, ctW)) {
            if (!searching && selectedCategory != Category.ALL && entry.category() != selectedCategory) {
                continue;
            }
            AbstractWidget widget = entry.factory().get();
            if (searching) {
                String haystack = (entry.category().label + " " + entry.subSection() + " "
                        + entry.keywords() + " " + widget.getMessage().getString()).toLowerCase(Locale.ROOT);
                if (!haystack.contains(q)) {
                    continue;
                }
            }
            String headerText = (searching || selectedCategory == Category.ALL)
                    ? entry.category().label + " · " + entry.subSection()
                    : entry.subSection();
            if (!headerText.equals(lastSub) || entry.category() != lastCat) {
                lastSub = headerText;
                lastCat = entry.category();
                if (!sectionTitles.isEmpty()) {
                    y += 4;
                }
                sectionTitles.add(headerText);
                sectionYs.add(y);
                y += 16;
            }
            widget.setY(y);
            addRenderableWidget(widget);
            scrollWidgets.add(widget);
            y += ROW_H + ROW_GAP;
        }

        if (scrollWidgets.isEmpty()) {
            sectionTitles.add("未找到匹配「" + searchQuery.trim() + "」的设置项");
            sectionYs.add(y + 10);
            y += 30;
        }

        contentHeight = Math.max(0, y + scroll - viewTop() + 6);
        scroll = Math.max(0, Math.min(scroll, maxScroll()));

        // 4) 底部固定操作栏（随时点保存/取消）
        int footY = this.height - FOOTER + 7;
        int btnW = Math.min(104, Math.max(70, (this.width - outerMargin() * 2 - 16) / 3));
        int totalBtnW = btnW * 3 + 16;
        int bx = (this.width - totalBtnW) / 2;

        addRenderableWidget(Button.builder(Component.literal("保存并开始"), b -> {
            send(true);
            this.onClose();
        }).bounds(bx, footY, btnW, 20).build());

        addRenderableWidget(Button.builder(Component.literal("仅保存"), b -> {
            send(false);
            this.onClose();
        }).bounds(bx + btnW + 8, footY, btnW, 20).build());

        addRenderableWidget(Button.builder(Component.literal("取消"), b -> this.onClose())
                .bounds(bx + (btnW + 8) * 2, footY, btnW, 20).build());

        cullOffscreenWidgets();
    }

    /** 仅裁剪右侧滚动区中完全离开视口的控件，防止 MC 26.3 Scissor 越界崩溃。 */
    private void cullOffscreenWidgets() {
        if (Boolean.getBoolean("relay.test.noCull")) {
            return;
        }
        int top = viewTop();
        int bottom = viewBottom();
        for (AbstractWidget widget : scrollWidgets) {
            int widgetTop = widget.getY();
            int widgetBottom = widgetTop + widget.getHeight();
            widget.visible = widgetTop >= top && widgetBottom <= bottom;
        }
    }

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
        if (event.button() == 0 && maxScroll() > 0
                && event.x() >= barX() - 2 && event.x() <= barX() + 6
                && event.y() >= viewTop() && event.y() <= viewBottom()) {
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
        int trackTop = viewTop();
        int trackHeight = Math.max(20, viewHeight());
        float ratio = (float) ((mouseY - trackTop) / trackHeight);
        scroll = Math.max(0, Math.min(maxScroll(), (int) (ratio * maxScroll())));
        rebuildWidgets();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        // 先画右侧区域底板 + 左侧栏底板
        int sbX = sidebarX();
        int sbW = sidebarWidth();
        int ctX = contentX();
        int ctW = contentWidth();
        int vTop = viewTop();
        int vBot = viewBottom();
        int footTop = this.height - FOOTER;

        graphics.fill(0, 0, this.width, HEADER, 0xEE10131A);
        graphics.fill(0, HEADER - 1, this.width, HEADER, 0xFF3A4252);
        graphics.fill(sbX - 3, vTop - 2, sbX + sbW + 3, vBot + 2, 0x770D1016);
        graphics.fill(ctX - 4, vTop - 2, ctX + ctW + 4, vBot + 2, 0x660B0E14);
        graphics.fill(0, footTop, this.width, this.height, 0xEE10131A);
        graphics.fill(0, footTop, this.width, footTop + 1, 0xFF3A4252);

        super.extractRenderState(graphics, mouseX, mouseY, partialTick);

        // 左侧选中态彩色指示条（Jade / Malilib 分栏风）
        for (CategoryButtonRef ref : categoryRefs) {
            boolean activeTab = searchQuery.isBlank() && selectedCategory == ref.category();
            if (activeTab) {
                graphics.fill(ref.x(), ref.y() + 2, ref.x() + 3, ref.y() + ref.h() - 2, ref.category().accent);
            }
        }

        // 右侧二级分栏标题（只画在视口内的部分）
        for (int i = 0; i < sectionTitles.size(); i++) {
            int ly = sectionYs.get(i);
            if (ly < vTop - 2 || ly > vBot - 12) {
                continue;
            }
            int accent = searchQuery.isBlank() ? selectedCategory.accent : 0xFFFFD24A;
            graphics.fill(ctX, ly + 1, ctX + 2, ly + 10, accent);
            graphics.text(this.font, sectionTitles.get(i), ctX + 6, ly + 1, 0xFFFFD24A, true);
            graphics.fill(ctX, ly + 12, ctX + ctW, ly + 13, 0x44FFD24A);
        }

        // 顶部固定文字
        graphics.text(this.font, Component.literal("接力设置 · " + modeName()),
                sbX, 10, 0xFFFFD24A, true);
        graphics.text(this.font, Component.literal("回合 " + minutes + "m · 感染 "
                        + infectionMinutes + "m/" + infectionHealth + "❤ · config/relay-survival.json"),
                sbX, 24, 0xFF9AA4B4, false);
        if (serverCfgVersion >= 0 && serverCfgVersion != RelayConfig.SETUP_CFG_VERSION) {
            graphics.text(this.font, Component.literal(
                            "⚠ 服务端 v" + serverCfgVersion + " ≠ 本端 v" + RelayConfig.SETUP_CFG_VERSION),
                    sbX, 35, 0xFFFF6666, false);
        } else {
            graphics.text(this.font, Component.literal("左侧切换分栏 · 右侧滚轮浏览 · 右上角可关键词检索"),
                    sbX, 35, 0xFF6B7485, false);
        }

        // 右侧滚动条
        int max = maxScroll();
        if (max > 0) {
            int trackHeight = viewHeight();
            graphics.fill(barX(), vTop, barX() + 4, vTop + trackHeight, 0x66000000);
            int thumbH = Math.max(16, (int) (trackHeight * ((float) trackHeight / Math.max(1, contentHeight))));
            int thumbY = vTop + (int) ((trackHeight - thumbH) * ((float) scroll / max));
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
                        : "奖励未使用过期：" + rewardExpireMinutes + " 分钟（最右=永久）";
                case 3 -> "击杀感染者奖励冷却：" + rewardKillCooldownMinutes + " 分钟";
                case 4 -> "时长奖励每次：" + rewardTimeBonusSeconds + " 秒";
                case 5 -> "感染者重生基础：" + respawnBaseSeconds + " 秒";
                case 6 -> "重生距离惩罚上限：" + respawnMaxBonus + " 秒";
                case 7 -> "距离惩罚衰减距离：" + respawnRangeBlocks + " 格";
                case 8 -> "通关者阵亡·下一位重生等待：" + clearRespawnDelaySeconds + " 秒";
                case 9 -> "感染者可操纵躯体数：" + infectedBodyCount + " 具";
                case 10 -> "通关者基础血量上限：" + clearBaseHealth;
                case 11 -> "范围内每多 1 感染者血量 +" + clearBonusHealth;
                case 12 -> "动态血量判定半径：" + clearHealthRange + " 格（0=关闭）";
                case 13 -> "感染者掉落判定半径：" + dropRange + " 格（0=关闭）";
                case 14 -> "感染者不完全死亡掉落：" + dropPercent + "%";
                case 15 -> "感染队开局冻结（不能动）：" + infectionFreezeSeconds + " 秒";
                case 16 -> "感染队开局失明：" + infectionBlindSeconds + " 秒";
                case 17 -> "旁观者强制撞墙半径：" + solidCloseRadius + " 格（0=按镜头）";
                case 18 -> "单次获得随机奖励个数：1~" + rewardGrantsMax + " 个";
                case 19 -> "通关者轮换无敌：" + clearGraceSeconds + " 秒（0=关闭）";
                case 20 -> "感染者轮换无敌：" + infectionGraceSeconds + " 秒（0=关闭）";
                case 21 -> "感染者阵亡损失经验：" + dropXpPercent + "%（转给通关者）";
                case 22 -> "通关者阵亡掉落物品：" + clearDropPercent + "%（100=全掉）";
                case 23 -> "通关者阵亡损失经验：" + clearDropXpPercent + "%（100=全损）";
                case 24 -> leashRadius >= 256
                        ? "旁观玩家牵引距离：无上限"
                        : "旁观玩家牵引距离：" + leashRadius + " 格";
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
