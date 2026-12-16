package net.infnetwork.snowball.craftov.core.match;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.ToIntFunction;

/**
 * Matchmaking for solo entrants and parties, driven by a server clock at 20 ticks per second. A launch takes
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

    public record Squad(List<UUID> members, boolean ranked, boolean fill) {
        /** Existing command clients keep their original party unless they explicitly opt in. */
        public Squad(List<UUID> members, boolean ranked) { this(members, ranked, false); }

        public Squad {
            members = List.copyOf(members);
        }
    }

    /** A deployed team may contain several signups, each with its own ranked eligibility. */
    public record Team(List<Squad> signups) {
        public Team { signups = List.copyOf(signups); }

        public List<UUID> members() {
            return signups.stream().flatMap(party -> party.members().stream()).toList();
        }

        public boolean ranked(UUID id) {
            return signups.stream().anyMatch(party -> party.ranked() && party.members().contains(id));
        }
    }

    public record Launch(Pool pool, List<Team> squads) {
        public Launch {
            squads = List.copyOf(squads);
        }
    }

    private final PartyQueue<Squad> queue = new PartyQueue<>(Squad::members, Squad::fill);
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

    /** A single entrant can opt into fill. Once polled or grouped, no ticket is available. */
    public synchronized long soloTicket(UUID member) {
        return queue.soloTicket(member);
    }

    /** Withdraw only the original solo registration, never another signup or an entire team. */
    public synchronized boolean cancelSolo(UUID member, long ticket) {
        return ticket >= 0 && queue.soloTicket(member) == ticket && queue.cancel(member).isPresent();
    }

    /** Look up a single live member without exposing the rest of their signup. */
    public synchronized Optional<Pool> poolOf(UUID member) {
        return queue.poolOf(member);
    }

    public synchronized boolean queued(UUID member) {
        return queue.queued(member).isPresent();
    }

    /** Waiting players across ranked and casual signups, before filling teams. */
    public synchronized int queuedCount(Pool pool) {
        return queue.queuedCount(pool);
    }

    public int capacity(int spawnGroups) {
        return PartyQueue.capacity(maxSquads, spawnGroups);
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
            capacities.computeIfAbsent(pool.map(), map -> capacity(spawnGroups.applyAsInt(map)));
        }
        List<Launch> launches = new ArrayList<>();
        for (Pool pool : pools) {
            var round = queue.poll(pool, nowTick, capacities.get(pool.map()), waitTicks);
            if (round.ready()) {
                launches.add(new Launch(pool, round.squads().stream().map(Team::new).toList()));
            }
        }
        return List.copyOf(launches);
    }
}
