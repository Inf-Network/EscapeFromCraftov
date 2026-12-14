package net.infnetwork.snowball.craftov.core.replay;

/** Both hosts sample at 10 Hz, slow the last second and hold the final fall. */
public final class ReplayTiming {
    public static final int STEP = 2;
    public static final int KEEP_TICKS = 200;
    public static final int WINDOW_TICKS = 120;
    public static final int SLOW_TICKS = 20;
    public static final int TAIL_TICKS = 15;
    public static final int DELAY_TICKS = 30;

    private ReplayTiming() {}

    public static double next(double tick, long end) {
        return tick + (end - tick <= SLOW_TICKS ? 0.5 : 1.0);
    }
}
