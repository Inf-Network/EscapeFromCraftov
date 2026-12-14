package net.infnetwork.snowball.craftov.minestom;

/** One seat's brief two-way protection while the returning client loads its original raid. */
final class RejoinGrace {
    private static final int TICKS = 40;
    private long until;

    void start(long now) { until = now + TICKS; }
    boolean active(long tick) { return until != 0 && tick >= until - TICKS && tick < until; }
    void clear() { until = 0; }
}
