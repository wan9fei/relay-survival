package com.jhjack.relay.game;

/** Standalone regression, no running Minecraft server required. */
public class SoloHudRegression {
    public static void main(String[] args) {
        check(1, 0, false, true);   // no gameplay clock (including standalone Bingo)
        check(1, 6000, true, false); // gameplay publishes in /relay start OR built-in Bingo
        check(1, 0, false, true);   // gameplay clears timer
        check(2, 6000, false, false); // multiplayer uses the actual relay timer
        check(0, 6000, false, true);  // spectator has no team timer
    }
    static void check(int members, int total, boolean expectedClock, boolean expectedCompact) {
        boolean clock = SoloHudPolicy.showDimensionTimer(members, total);
        if (clock != expectedClock || SoloHudPolicy.hideRelayTimer(members, clock) != expectedCompact)
            throw new AssertionError("members=" + members + " total=" + total);
    }
}
