package com.jhjack.relay.game;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bingo 分队复用 / 灰队排除的纯逻辑单测（不启动 MC 服务端）。
 *
 * <p>覆盖验收要求的三类：
 * <ul>
 *   <li>灰队（relay_gray）排除；</li>
 *   <li>已有 relay_red / relay_blue 分队 → bingo_red / bingo_blue 的原班复用映射；</li>
 *   <li>1 支已有队伍 + 未分队玩家补成第 2 队（混合补位）。</li>
 * </ul>
 */
class BingoTeamReuseTest {

    @Test
    void spectatorTeamNameRecognizesRelayGrayOnly() {
        assertTrue(RelayGame.isSpectatorTeamName("relay_gray"));
        assertTrue(RelayGame.isSpectatorTeamName("RELAY_GRAY"));
        assertFalse(RelayGame.isSpectatorTeamName("relay_red"));
        assertFalse(RelayGame.isSpectatorTeamName("bingo_gray"));
        assertFalse(RelayGame.isSpectatorTeamName(null));
    }

    @Test
    void rejectsReuseWhenOnlySpectatorsOrNobodyGrouped() {
        // 只有灰队成员：没有可复用的参赛队伍，必须回退（返回 null）。
        Map<String, List<String>> onlyGray = new LinkedHashMap<>();
        onlyGray.put("relay_gray", List.of("BotE"));
        assertNull(RelayGame.planVanillaTeamReuse(onlyGray, List.of("BotA", "BotB")));

        // 完全没分队：同样回退。
        assertNull(RelayGame.planVanillaTeamReuse(Map.of(), List.of("BotA", "BotB")));
    }

    @Test
    void grayMemberIsExcludedFromReusedTeams() {
        // BotA/BotB 在 relay_red，BotC/BotD 在 relay_blue，BotE 是灰队旁观者。
        Map<String, List<String>> groups = new LinkedHashMap<>();
        groups.put("relay_red", List.of("BotA", "BotB"));
        groups.put("relay_blue", List.of("BotC", "BotD"));
        groups.put("relay_gray", List.of("BotE"));

        List<RelayGame.BingoTeamPlan<String>> plan =
                RelayGame.planVanillaTeamReuse(groups, List.of());

        assertNotNull(plan);
        assertEquals(2, plan.size());
        assertEquals(List.of("BotA", "BotB"), playersOf(plan, "bingo_red"));
        assertEquals(List.of("BotC", "BotD"), playersOf(plan, "bingo_blue"));
        // 灰队成员绝不能出现在任何 Bingo 队伍里
        for (RelayGame.BingoTeamPlan<String> team : plan) {
            assertFalse(team.players().contains("BotE"), "灰队成员被错误分入 " + team.bingoTeamId());
        }
    }

    @Test
    void reusesExistingRelayRedAndBlueWithoutReshuffling() {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        // 故意打乱插入顺序，验证映射仍然确定（relay_red→bingo_red、relay_blue→bingo_blue）。
        groups.put("relay_blue", List.of("BotC", "BotD"));
        groups.put("relay_red", List.of("BotA", "BotB"));

        List<RelayGame.BingoTeamPlan<String>> plan =
                RelayGame.planVanillaTeamReuse(groups, List.of());

        assertNotNull(plan);
        assertEquals(2, plan.size());
        assertEquals(List.of("BotA", "BotB"), playersOf(plan, "bingo_red"));
        assertEquals(List.of("BotC", "BotD"), playersOf(plan, "bingo_blue"));
    }

    @Test
    void singleExistingTeamPlusUnassignedFormsSecondTeamWithoutSplitting() {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        groups.put("relay_red", List.of("BotA", "BotB"));

        List<RelayGame.BingoTeamPlan<String>> plan =
                RelayGame.planVanillaTeamReuse(groups, List.of("BotC", "BotD"));

        assertNotNull(plan);
        assertEquals(2, plan.size());
        // 原队不拆散
        assertEquals(List.of("BotA", "BotB"), playersOf(plan, "bingo_red"));
        // 未分队玩家整体补成第 2 队
        assertEquals(List.of("BotC", "BotD"), playersOf(plan, "bingo_blue"));
    }

    @Test
    void extraUnassignedPlayersFillSmallestGroupWhenTwoTeamsExist() {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        groups.put("relay_red", List.of("BotA", "BotB", "BotC"));
        groups.put("relay_blue", List.of("BotD"));

        List<RelayGame.BingoTeamPlan<String>> plan =
                RelayGame.planVanillaTeamReuse(groups, List.of("BotE"));

        assertNotNull(plan);
        assertEquals(2, plan.size());
        // 原组队关系必须保持（A/B/C 仍同队，D 仍单独）
        assertEquals(List.of("BotA", "BotB", "BotC"), playersOf(plan, "bingo_red"));
        List<String> blue = playersOf(plan, "bingo_blue");
        assertTrue(blue.contains("BotD"));
        assertTrue(blue.contains("BotE"), "未分队者应补进人数最少的蓝队");
        assertEquals(5, plan.get(0).players().size() + plan.get(1).players().size());
    }

    @Test
    void customVanillaTeamsMapDeterministicallyAndAvoidGrayPreset() {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        groups.put("team_b", List.of("BotB"));
        groups.put("team_a", List.of("BotA"));

        List<RelayGame.BingoTeamPlan<String>> plan =
                RelayGame.planVanillaTeamReuse(groups, List.of());

        assertNotNull(plan);
        // team_a 排序在前 → bingo_red；team_b → bingo_blue
        assertEquals(List.of("BotA"), playersOf(plan, "bingo_red"));
        assertEquals(List.of("BotB"), playersOf(plan, "bingo_blue"));
        for (RelayGame.BingoTeamPlan<String> team : plan) {
            assertFalse("bingo_gray".equals(team.bingoTeamId()), "自定义队伍不应映射到 bingo_gray");
        }
    }

    /** 取某支 Bingo 队伍（按 id）的成员列表；找不到返回空表。 */
    private static List<String> playersOf(List<RelayGame.BingoTeamPlan<String>> plan, String bingoTeamId) {
        for (RelayGame.BingoTeamPlan<String> team : plan) {
            if (bingoTeamId.equals(team.bingoTeamId())) {
                return team.players();
            }
        }
        return new ArrayList<>();
    }
}
