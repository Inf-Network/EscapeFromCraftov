package net.infnetwork.snowball.craftov.minestom.bounty;

import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.BountyDebit;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Marks are reserved after a confirmed defeat and spent only with the collector's durable result. */
public final class Bounties {
    private static final Map<?, ?> RULES = (Map<?, ?>) ContentTables.CONFIG.get("bounty");
    public static final long STEP = amount("step", 10000);
    public static final long HOUSE = amount("champion", 20000);
    public static final long MINIMUM = amount("champion-min-value", 60000);

    private static long amount(String key, long fallback) {
        return RULES.get(key) instanceof Number n ? Math.max(0, n.longValue()) : fallback;
    }

    public record Mark(UUID id, long placed, boolean champion, boolean house, long day) {
        public long total() { return Math.addExact(placed, house ? HOUSE : 0); }
    }
    private record Seat(String raid, UUID owner) {}
    private record Ranked(int points, UUID id) {}
    private final Clock clock;
    private final Map<UUID, Ranked> index = new HashMap<>();
    private final TreeSet<Ranked> rank = new TreeSet<>(Comparator.comparingInt(Ranked::points).reversed().thenComparing(Ranked::id));
    private final Map<Seat, Map<UUID, BountyDebit>> pending = new HashMap<>();
    private final Map<UUID, Long> reserved = new HashMap<>();
    private record House(UUID target, long day) {}
    private final Set<House> houseDays = new HashSet<>();
    private final Set<Seat> claimed = new HashSet<>();

    public Bounties(Map<UUID, Integer> ranks, Clock clock) {
        this.clock = clock;
        ranks.forEach(this::update);
    }

    public void update(UUID id, int points) {
        var next = new Ranked(points, id);
        var old = index.put(id, next);
        if (old != null) rank.remove(old);
        rank.add(next);
    }

    /** Lobby totals include the standing offer. A raid tests the target's own queue and initial gear. */
    public Mark mark(Profile target, boolean lobby, boolean ranked, long gear) {
        UUID id = target.uuid;
        boolean champion = !rank.isEmpty() && rank.first().id.equals(id);
        long day = LocalDateTime.now(clock).minusHours(4).toLocalDate().toEpochDay();
        long placed = Math.max(0L, Math.max(0L, target.bounty) - reserved.getOrDefault(id, 0L));
        boolean house = champion && HOUSE > 0 && placed <= Long.MAX_VALUE - HOUSE && (lobby || ranked && gear >= MINIMUM
                && target.houseBountyDay != day && !houseDays.contains(new House(id, day)));
        return new Mark(id, placed, champion, house, day);
    }

    /** Called under the accounts monitor. A seat cannot claim the same victim twice. */
    public long collect(Profile scorer, String raid, Mark offer) {
        if (scorer.uuid.equals(offer.id) || scorer.deployment == null || !raid.equals(scorer.activeRaid)
                || !raid.equals(scorer.deployment.raid) || scorer.deployment.training) return 0;
        var seat = new Seat(raid, scorer.uuid);
        if (claimed.contains(new Seat(raid, offer.id))) return 0;
        long amount = offer.total();
        if (amount <= 0 || offer.placed < 0 || scorer.money > Long.MAX_VALUE - amount
                || scorer.deployment.earned > Long.MAX_VALUE - amount || offer.house && houseDays.contains(new House(offer.id, offer.day))) return 0;
        var debit = new BountyDebit(offer.placed, offer.house ? offer.day : -1);
        if (offer.placed > 0) reserved.merge(offer.id, offer.placed, Math::addExact);
        if (offer.house) houseDays.add(new House(offer.id, offer.day));
        claimed.add(new Seat(raid, offer.id));
        pending.computeIfAbsent(seat, ignored -> new HashMap<>()).put(offer.id, debit);
        scorer.money += amount;
        scorer.earnedInRaid(amount);
        return amount;
    }

    public Map<UUID, BountyDebit> debits(String raid, UUID scorer) {
        return Map.copyOf(pending.getOrDefault(new Seat(raid, scorer), Map.of()));
    }

    public void release(String raid, UUID scorer) {
        var marks = pending.remove(new Seat(raid, scorer));
        if (marks == null) return;
        marks.forEach((id, debit) -> {
            claimed.remove(new Seat(raid, id));
            if (debit.placed() > 0) reserved.computeIfPresent(id, (key, sum) -> sum == debit.placed() ? null : sum - debit.placed());
            if (debit.houseDay() >= 0) houseDays.remove(new House(id, debit.houseDay()));
        });
    }
}
