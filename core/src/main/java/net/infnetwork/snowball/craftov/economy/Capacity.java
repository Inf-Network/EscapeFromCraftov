package net.infnetwork.snowball.craftov.economy;

import java.util.List;

/** Prices for one permanent expansion, shared with Paper's merchant. */
public final class Capacity {
    private Capacity() {}

    public static final int STASH_STEP = 30, MAX_STASH = 600, MAX_TIER = 4;
    private static final List<Long> SECURE_COST = List.of(0L, 0L, 180_000L, 650_000L, 1_800_000L);

    public static long securePrice(int targetTier) { return SECURE_COST.get(targetTier); }
    public static int secureSlots(int tier) { return 1 + 2 * Math.clamp(tier, 1, MAX_TIER); }
    public static long stashPrice(int capacity) { return 40_000L + (capacity - 120L) * 1_500L; }
}
