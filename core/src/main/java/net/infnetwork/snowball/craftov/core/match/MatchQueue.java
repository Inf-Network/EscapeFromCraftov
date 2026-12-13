package net.infnetwork.snowball.craftov.core.match;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.ToIntFunction;

/**
 * Matchmaking for fixed squads, driven by a server clock at 20 ticks per second. A launch takes
 * its roster out of the queue permanently. The server owns deployment, active raids and reconnects
 * and must keep those players from signing up again until they are free.
 */
public final class MatchQueue {
    /** Ranked and casual players share a pool. */
    public record Pool(String map, String tier) {
        public Pool {
            Objects.requireNonNull(map);
            Objects.requireNonNull(tier);
        }
    }

    public record Squad(List<UUID> members, boolean ranked) {
        public Squad {
            members = List.copyOf(members);
        }
    }

    public record Launch(Pool pool, List<Squad> squads) {
        public Launch {
            squads = List.copyOf(squads);
        }
    }

    private final PartyQueue<Squad> queue = new PartyQueue<>(Squad::members, squad -> false);
    private final int maxSquads;
    private final long waitTicks;

    public MatchQueue(int maxSquads, int waitSeconds) {
        this.maxSquads = maxSquads;
        this.waitTicks = Math.max(0, waitSeconds) * 20L;
    }

    /** Rejects invalid sizes, duplicate members and overlaps with any pool without changing the queue. */
    public synchronized boolean enqueue(Pool pool, Squad squad, long nowTick) {
        return queue.enqueue(pool, squad, nowTick);
    }

    /** Any member can withdraw their entire squad. */
    public synchronized boolean cancel(UUID member) {
        return queue.cancel(member).isPresent();
    }

    public synchronized boolean queued(UUID member) {
        return queue.queued(member).isPresent();
    }

    /**
     * Takes at most one raid per pool per call. Extra squads keep their original wait time.
     * The lookup receives a map id and should only read its distinct spawn group count.
     */
    public synchronized List<Launch> poll(long nowTick, ToIntFunction<String> spawnGroups) {
        List<Pool> pools = queue.pools();
        // Resolve every map before taking anyone out of the queue. A failed lookup can then be retried.
        Map<String, Integer> capacities = new HashMap<>();
        for (Pool pool : pools) {
            capacities.computeIfAbsent(pool.map(), map -> PartyQueue.capacity(maxSquads, spawnGroups.applyAsInt(map)));
        }
        List<Launch> launches = new ArrayList<>();
        for (Pool pool : pools) {
            var round = queue.poll(pool, nowTick, capacities.get(pool.map()), waitTicks);
            if (round.ready()) {
                // Fixed squads never opt into filling, so each team has exactly one signup.
                launches.add(new Launch(pool, round.squads().stream().map(List::getFirst).toList()));
            }
        }
        return List.copyOf(launches);
    }
}
