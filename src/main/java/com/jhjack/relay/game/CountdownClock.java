package com.jhjack.relay.game;

/** Presentation only: never drives game transitions. */
public final class CountdownClock {
    private CountdownClock() {}
    public static int seconds(int ticks) { return ticks <= 0 ? 0 : 1 + (ticks - 1) / 20; }
    public static boolean audible(int seconds) { return seconds >= 1 && seconds <= 5; }
    public static float pitch(int seconds) { return 1.0f + (5 - seconds) * 0.10f; }
}
