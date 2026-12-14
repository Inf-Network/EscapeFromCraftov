package net.infnetwork.snowball.craftov.core.luck;

import net.infnetwork.snowball.craftov.profile.Profile.Luck;
import net.infnetwork.snowball.craftov.profile.Profile.LuckRaid;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Paper's personal loot curves and end-of-raid ledger. Times are wall-clock milliseconds,
 * except for the duration of a raid, which is measured by its own simulation clock. */
public final class LuckRules {
    private static final long DAY = 86_400_000L;
    private final Map<String, Object> settings;

    public LuckRules(Map<String, ?> luck) {
        var values = new HashMap<String, Object>();
        flatten(values, "", luck);
        settings = Map.copyOf(values);
    }

    private static void flatten(Map<String, Object> out, String prefix, Map<?, ?> raw) {
        raw.forEach((name, value) -> {
            String key = prefix + name;
            if (value instanceof Map<?, ?> nested) flatten(out, key + ".", nested);
            else if (value != null) out.put(key, value);
        });
    }

    private Number number(String key, Number fallback) {
        return settings.get(key) instanceof Number n ? n : fallback;
    }

    private double value(String key, double fallback) { return number(key, fallback).doubleValue(); }
    private int count(String key, int fallback) { return number(key, fallback).intValue(); }
    public boolean enabled() { return !Boolean.FALSE.equals(settings.get("enabled")); }
    public boolean notifyBoost() { return Boolean.TRUE.equals(settings.get("compensation.notify")); }

    public double pityChance(String rarity, int searches) {
        boolean red = rarity.equals("RED");
        int hard = Math.max(1, count("pity." + rarity + ".hard", red ? 240 : 30));
        int soft = Math.clamp(count("pity." + rarity + ".soft", red ? 120 : 15), 0, hard - 1);
        return searches >= hard ? 1 : searches <= soft ? 0 : (searches - soft) / (double) (hard - soft);
    }

    private int jackpotHard() { return Math.max(1, count("jackpot.hard-raids", 1000)); }
    public int jackpotSoft() { return Math.clamp(count("jackpot.soft-raids", 700), 0, jackpotHard() - 1); }

    public double jackpotChance(int raids) {
        int soft = jackpotSoft();
        if (raids >= jackpotHard()) return 1;
        return raids < soft ? 0 : value("jackpot.soft-chance", .02) * (raids - soft + 1) / (jackpotHard() - soft);
    }

    public long minimum() { return Math.max(1, number("quota.min-item-value", 100_000).longValue()); }
    public double quotaChance() { return value("quota.chance", .25); }
    public long refund(long price) { return Math.round(price * Math.max(0, value("quota.refund", .5))); }
    public double boost(String rarity) {
        return Math.max(1, value("compensation.multiplier." + rarity, rarity.equals("RED") ? 2.5 : 2));
    }

    /** The configured limit applies only to accrued credit. Never clip an existing balance. */
    public void credit(Luck luck, long amount) {
        long cap = Math.max(0, number("quota.cap", 1_500_000).longValue());
        if (amount > 0 && luck.quota < cap) luck.quota += Math.min(amount, cap - luck.quota);
    }

    public void decay(Luck luck, long now) {
        long from = Math.max(luck.quotaAt, luck.playedAt + Math.round(value("quota.decay-after-days", 3) * DAY));
        double rate = Math.clamp(value("quota.decay-per-day", .1), 0, 1);
        if (luck.quota > 0 && luck.playedAt > 0 && now > from && rate > 0) {
            luck.quota = Math.round(luck.quota * Math.pow(1 - rate, (now - from) / (double) DAY));
        }
        luck.quotaAt = Math.max(now, luck.quotaAt);
    }

    private int history() { return Math.max(1, count("behaviour.raids", 20)); }
    private long window() { return Math.round(value("compensation.window-hours", 24) * 3_600_000); }

    private double scaled(String key, double raw, double scale) {
        return Math.clamp(raw / Math.max(.01, value("behaviour." + key, scale)), -1, 1);
    }

    /** The current qualifying raid participates in its own behaviour multiplier, newest first. */
    public double multiplier(Luck luck) {
        int n = 0, kills = 0, deaths = 0, reds = 0, coop = 0;
        double gains = 0, losses = 0;
        for (LuckRaid line : luck.raids) {
            if (!line.qualified || !finalLoss(line)) continue;
            gains += Math.max(0, line.net);
            losses -= Math.min(0, line.net);
            kills += line.kills;
            deaths += line.deaths;
            if (line.red) reds++;
            coop += line.coop;
            if (++n == history()) break;
        }
        if (n == 0) return 1;
        double base = Math.max(1, value("behaviour.profit-base", 50000));
        double profit = scaled("profit-scale", Math.log((gains + base) / (losses + base)) / Math.log(2), 2);
        double kd = scaled("kd-scale", Math.log((kills + 1.0) / (deaths + 1.0)) / Math.log(2), 2);
        double red = scaled("red-scale", (double) reds / n - value("behaviour.red-baseline", .15), .3);
        double cooperation = Math.clamp((double) coop / n / Math.max(.01, value("behaviour.coop-target", 1)), 0, 1);
        double m = 1 - value("behaviour.profit-weight", .4) * profit - value("behaviour.kd-weight", .15) * kd
                - value("behaviour.red-weight", .3) * red + value("behaviour.coop-weight", .25) * cooperation;
        double min = value("behaviour.min", .3);
        return Math.clamp(m, min, Math.max(min, value("behaviour.max", 2)));
    }

    public long income(String tier, int shift, int seconds, int searches, double multiplier) {
        double minutes = Math.min(seconds / 60.0, value("quota.max-minutes", 30));
        int counted = Math.min(searches, count("quota.max-searches", 30));
        double base = minutes * value("quota.per-minute", 1500) + counted * value("quota.per-search", 1200);
        return Math.max(0, Math.round(base * value("quota.tier." + tier, 1 + .5 * shift) * multiplier));
    }

    private long threshold(String tier) {
        long fallback = switch (tier) {
            case "CONFIDENTIAL" -> 600_000;
            case "SECRET" -> 1_500_000;
            default -> 200_000;
        };
        return Math.max(1, number("compensation.threshold." + tier, fallback).longValue());
    }

    // A provisional return can still disappear. Do not consume the loss in another raid's
    // compensation window until every return is revoked or the originating raid closes.
    private static boolean finalLoss(LuckRaid line) {
        return line.pending == null || !line.pending.squadOpen && line.pending.returns.isEmpty();
    }

    public double lossScore(Luck luck, long now) {
        double score = 0;
        for (var line : luck.raids) {
            if (finalLoss(line) && !line.compensated && line.time > now - window()) score -= line.net / (double) threshold(line.tier);
        }
        return score;
    }

    /** Complete a detached ledger exactly once. Imported open lines belong to past Paper runs. */
    public void finish(Luck luck, LuckRaid line, int shift, int seconds, int searches, boolean boosted,
                       List<String> jackpots, Set<String> found) {
        if (luck.raids.stream().anyMatch(old -> old.raid.equals(line.raid))) {
            throw new IllegalStateException("Luck already settled for " + line.raid);
        }
        line.qualified = seconds >= count("qualify.min-seconds", 240) && searches >= count("qualify.min-searches", 3);
        luck.raids.addFirst(line);
        int qualified = 0;
        long since = line.time - window();
        for (var it = luck.raids.iterator(); it.hasNext();) {
            LuckRaid old = it.next();
            boolean keep = old.qualified && ++qualified <= history();
            if (!keep && old.pending == null && old.time < since) it.remove();
        }
        if (boosted && luck.boostRaids > 0) luck.boostRaids--;
        if (line.qualified) {
            for (String id : jackpots) {
                if (!found.contains(id)) luck.jackpots.merge(id, 1, LuckRules::increment);
            }
            if (line.pending != null && !finalLoss(line)) {
                line.pending.wageDue = true;
                line.pending.seconds = seconds;
                line.pending.searches = searches;
                line.pending.shift = shift;
            } else credit(luck, income(line.tier, shift, seconds, searches, multiplier(luck)));
        }
        luck.playedAt = line.time;
        compensate(luck, line.time);
    }

    private void compensate(Luck luck, long now) {
        int length = count("compensation.raids", 3);
        if (luck.boostRaids == 0 && length > 0 && lossScore(luck, now) >= 1) {
            luck.boostRaids = length;
            for (var old : luck.raids) if (finalLoss(old) && old.time > now - window()) old.compensated = true;
        }
    }

    /** Recompute the capped credit from the original net, even for partial or multiple recoveries. */
    public void recovered(Luck luck, LuckRaid line, Set<String> claims, Set<String> awards, long now) {
        recovered(luck, line, claims, awards, now, "", 0);
    }

    public void recovered(Luck luck, LuckRaid line, Set<String> claims, Set<String> awards, long now,
                          String carrier, long credit) {
        var pending = line.pending;
        if (pending == null) return;
        pending.refunds.keySet().removeAll(awards);
        boolean changed = pending.returns.keySet().removeAll(claims);
        if (credit > 0 && pending.squadOpen && pending.squadCredits.putIfAbsent(carrier, credit) == null) changed = true;
        if (changed) {
            long net = pending.beforeInsurance;
            for (long value : pending.returns.values()) {
                if (net >= 0) break;
                net = Math.min(0, Math.addExact(net, value));
            }
            for (long value : pending.squadCredits.values()) {
                if (net >= 0) break;
                net = Math.min(0, Math.addExact(net, value));
            }
            line.net = net;
            if (finalLoss(line) && !line.compensated) compensate(luck, now);
        }
    }

    /** Closing or recovering the same raid twice must never add quota twice. */
    public boolean close(Luck luck, LuckRaid line, long now) {
        if (line.pending == null) return false;
        boolean unresolved = !finalLoss(line);
        var pending = line.pending;
        for (long amount : pending.refunds.values()) credit(luck, amount);
        line.pending = null;
        line.open = false;
        if (pending.wageDue && line.qualified) {
            credit(luck, income(line.tier, pending.shift, pending.seconds, pending.searches, multiplier(luck)));
        }
        if (unresolved && !line.compensated) compensate(luck, now);
        return true;
    }

    public static int increment(int previous, int delta) {
        return (int) Math.min(Integer.MAX_VALUE, (long) previous + delta);
    }
}
