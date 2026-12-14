package net.infnetwork.snowball.craftov.economy;

import net.infnetwork.snowball.craftov.profile.Profile;

import java.util.List;

/** Intel earnings in units of 1/3,600,000 coin. Both servers use the same clock and rounding rules. */
public final class IntelIncome {
    private static final long HOUR = 3_600_000L;
    private static final long HALF = HOUR / 2;

    private IntelIncome() {}

    public static long rate(Profile p, List<Long> rates) {
        if (rates.isEmpty()) rates = HideoutTable.INCOME;
        return rates.get(Math.clamp(p.hideout.getOrDefault("intel", 0), 0, rates.size() - 1));
    }

    public static long pending(Profile p, List<Long> rates, long now) {
        return accrued(p, rates, now).amount();
    }

    public static long claim(Profile p, List<Long> rates, long now) {
        var earnings = accrued(p, rates, now);
        if (earnings.amount() <= 0) return 0;
        return earnings.credit(p);
    }

    /** Close the old rate interval even if it pays zero. The fraction belongs to the next interval. */
    public static long upgrade(Profile p, List<Long> rates, long now) {
        return accrued(p, rates, now).credit(p);
    }

    private static Earnings accrued(Profile p, List<Long> rates, long now) {
        if (p.hideout.getOrDefault("intel", 0) <= 0 || p.intelSince <= 0) return new Earnings(0, now, 0);
        if (now <= p.intelSince) return new Earnings(0, p.intelSince, p.intelRemainder);
        long elapsed = Math.min(now - p.intelSince, 24 * HOUR);
        // Shift half a coin before division. Rounding up leaves a negative carry, so splitting
        // the same interval into many claims cannot earn extra coins, including at exact ties.
        long hourly = Math.max(0, rate(p, rates));
        // Split off whole coins per millisecond so the numerator fits even for high custom rates.
        long whole = Math.multiplyExact(hourly / HOUR, elapsed);
        long shifted = (hourly % HOUR) * elapsed + HALF + p.intelRemainder;
        return new Earnings(Math.addExact(whole, shifted / HOUR), now, shifted % HOUR - HALF);
    }

    private record Earnings(long amount, long since, long remainder) {
        long credit(Profile p) {
            p.money = Math.addExact(p.money, amount);
            p.intelSince = since;
            p.intelRemainder = remainder;
            return amount;
        }
    }
}
