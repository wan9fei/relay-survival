package com.jhjack.relay.game;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BingoTeamSyncTest {

    @Test
    void canonicalColorKeyNormalizesBingoAndRelayFormats() {
        assertEquals("pink", RelayGame.canonicalColorKey("bingo_pink"));
        assertEquals("pink", RelayGame.canonicalColorKey("bingo:bingo_pink"));
        assertEquals("pink", RelayGame.canonicalColorKey("light_purple"));
        assertEquals("pink", RelayGame.canonicalColorKey("粉队"));
        assertEquals("aqua", RelayGame.canonicalColorKey("bingo_aqua"));
        assertEquals("aqua", RelayGame.canonicalColorKey("cyan"));
        assertEquals("aqua", RelayGame.canonicalColorKey("青"));
        assertEquals("orange", RelayGame.canonicalColorKey("gold"));
        assertEquals("orange", RelayGame.canonicalColorKey("橙队"));
        assertEquals("gray", RelayGame.canonicalColorKey("grey"));
        assertEquals("gray", RelayGame.canonicalColorKey("bingo_gray"));
        assertEquals("red", RelayGame.canonicalColorKey("relay_red"));
    }

    @Test
    void resolveTeamIndexMatchesActiveBingoTeamsInsteadOfHardcodedFourColors() {
        List<RelayGame.TeamDescriptor> teams = List.of(
                new RelayGame.TeamDescriptor("bingo_pink", "relay_red", "粉队"),
                new RelayGame.TeamDescriptor("bingo_aqua", "relay_blue", "青队"),
                new RelayGame.TeamDescriptor("bingo_gray", "relay_green", "灰队")
        );

        assertEquals(0, RelayGame.resolveTeamDescriptorIndex("pink", teams, true));
        assertEquals(0, RelayGame.resolveTeamDescriptorIndex("bingo_pink", teams, true));
        assertEquals(0, RelayGame.resolveTeamDescriptorIndex("bingo:bingo_pink", teams, true));
        assertEquals(0, RelayGame.resolveTeamDescriptorIndex("粉队", teams, true));
        assertEquals(0, RelayGame.resolveTeamDescriptorIndex("粉", teams, true));

        assertEquals(1, RelayGame.resolveTeamDescriptorIndex("aqua", teams, true));
        assertEquals(1, RelayGame.resolveTeamDescriptorIndex("bingo_aqua", teams, true));
        assertEquals(1, RelayGame.resolveTeamDescriptorIndex("cyan", teams, true));
        assertEquals(1, RelayGame.resolveTeamDescriptorIndex("青队", teams, true));

        assertEquals(2, RelayGame.resolveTeamDescriptorIndex("bingo_gray", teams, true));
        assertEquals(2, RelayGame.resolveTeamDescriptorIndex("gray", teams, true));

        // Bingo 模式下不存在的队伍不能误映射到 0 号队
        assertEquals(-1, RelayGame.resolveTeamDescriptorIndex("red", teams, true));
        assertEquals(-1, RelayGame.resolveTeamDescriptorIndex("blue", teams, true));
        assertEquals(-1, RelayGame.resolveTeamDescriptorIndex("unknown", teams, true));
    }

    @Test
    void resolveTeamIndexSupportsChallengeAndPregameFallback() {
        List<RelayGame.TeamDescriptor> challenge = List.of(
                new RelayGame.TeamDescriptor(null, "relay_red", "红队"),
                new RelayGame.TeamDescriptor(null, "relay_blue", "蓝队")
        );

        assertEquals(0, RelayGame.resolveTeamDescriptorIndex("relay_red", challenge, false));
        assertEquals(1, RelayGame.resolveTeamDescriptorIndex("blue", challenge, false));
        assertEquals(2, RelayGame.resolveTeamDescriptorIndex("green", List.of(), false));
        assertEquals(3, RelayGame.resolveTeamDescriptorIndex("yellow", List.of(), false));
        assertEquals(-1, RelayGame.resolveTeamDescriptorIndex("invalid", challenge, false));
    }

    @Test
    void soloHudPolicyRegressionMatchesBaseline() {
        assertFalse(SoloHudPolicy.showDimensionTimer(1, 0));
        assertTrue(SoloHudPolicy.hideRelayTimer(1, false));
        assertTrue(SoloHudPolicy.showDimensionTimer(1, 6000));
        assertFalse(SoloHudPolicy.hideRelayTimer(1, true));
        assertFalse(SoloHudPolicy.showDimensionTimer(2, 6000));
        assertFalse(SoloHudPolicy.hideRelayTimer(2, false));
        assertFalse(SoloHudPolicy.showDimensionTimer(0, 6000));
        assertTrue(SoloHudPolicy.hideRelayTimer(0, false));
    }

    @Test
    void countdownStartTitleShowsBoldArabicNumerals() {
        for (int s = 1; s <= 5; s++) {
            var comp = CountdownCue.startTitleComponent(s);
            assertEquals(String.valueOf(s), comp.getString());
            assertTrue(comp.getStyle().isBold());
            assertTrue(CountdownClock.audible(s));
            assertEquals("距离你接力还有" + s + "秒钟",
                    CountdownCue.handoverSubtitleComponent(s).getString());
        }
        assertEquals(1L, CountdownCue.FIXED_SOUND_SEED);
        assertFalse(CountdownClock.audible(0));
        assertFalse(CountdownClock.audible(6));
    }
}
