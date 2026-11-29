package com.jhjack.relay.game;

/** A published gameplay clock, not the selected relay game mode, owns the solo timer slot. */
final class SoloHudPolicy {
    private SoloHudPolicy() {}

    static boolean showDimensionTimer(int teamSize, int publishedTotalTicks) {
        return teamSize == 1 && publishedTotalTicks > 0;
    }

    static boolean hideRelayTimer(int teamSize, boolean dimensionTimer) {
        return teamSize <= 1 && !dimensionTimer;
    }
}
