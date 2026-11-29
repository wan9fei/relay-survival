package com.jhjack.relay.bingo.api;

import net.minecraft.ChatFormatting;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BingoApiBridgeHelperTest {

    @Test
    void labelColorAndKeyMatchBingoTeamPresets() {
        assertEquals("pink", BingoApiBridge.keyOf("bingo_pink"));
        assertEquals("pink", BingoApiBridge.keyOf("bingo:bingo_pink"));
        assertEquals("粉队", BingoApiBridge.labelFor("bingo_pink"));
        assertEquals(ChatFormatting.LIGHT_PURPLE, BingoApiBridge.colorFor("bingo_pink"));

        assertEquals("红队", BingoApiBridge.labelFor("bingo_red"));
        assertEquals(ChatFormatting.RED, BingoApiBridge.colorFor("bingo_red"));

        assertEquals("蓝队", BingoApiBridge.labelFor("bingo_blue"));
        assertEquals(ChatFormatting.BLUE, BingoApiBridge.colorFor("bingo_blue"));

        assertEquals("青队", BingoApiBridge.labelFor("bingo_aqua"));
        assertEquals(ChatFormatting.AQUA, BingoApiBridge.colorFor("bingo_aqua"));

        assertEquals("橙队", BingoApiBridge.labelFor("bingo_orange"));
        assertEquals(ChatFormatting.GOLD, BingoApiBridge.colorFor("bingo_orange"));
    }
}
