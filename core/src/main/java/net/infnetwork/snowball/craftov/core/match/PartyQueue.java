package net.infnetwork.snowball.craftov.core.match;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Shared matchmaking for immutable signups. Keeping each signup intact even in a filled squad lets
 * the server recheck eligibility and award rank points per original party. Use on one server thread
 * or serialize access as {@link MatchQueue} does. Times and durations must use the same unit.
 */
public final class PartyQueue<T> {
    private record Entry<T>(Pool pool, T party, long since, long sequence) {}
    private long sequence;
    private final Comparator<Entry<T>> order = Comparator.comparingLong(Entry<T>::since).thenComparingLong(Entry::sequence);

    /** Teams are provisional while waiting. A ready round has already left the queue. */
    public record Round<T>(List<List<T>> squads, long remaining) {
        public boolean ready() {
            return !squads.isEmpty() && remaining == 0;
        }
    }

    private final Function<T, List<UUID>> members;
    private final Predicate<T> fillable;
    private final Map<Pool, LinkedHashSet<Entry<T>>> pools = new LinkedHashMap<>();
    private final Map<UUID, Entry<T>> byMember = new HashMap<>();

    public PartyQueue(Function<T, List<UUID>> members, Predicate<T> fillable) {
        this.members = members;
        this.fillable = fillable;
    }

    /** A map without explicit spawn groups falls back to the world spawn for one squad. */
    public static int capacity(int maxSquads, int spawnGroups) {
        return Math.max(1, Math.min(maxSquads, spawnGroups));
    }

    public boolean enqueue(Pool pool, T party, long now) {
        Objects.requireNonNull(pool);
        List<UUID> ids = members.apply(party);
        if (ids.isEmpty() || ids.size() > 3 || new HashSet<>(ids).size() != ids.size()
                || ids.stream().anyMatch(id -> id == null || byMember.containsKey(id))) {
            return false;
        }
        Entry<T> entry = new Entry<>(pool, party, now, sequence++);
        pools.computeIfAbsent(pool, key -> new LinkedHashSet<>()).add(entry);
        ids.forEach(id -> byMember.put(id, entry));
        return true;
    }

    Optional<Pool> poolOf(UUID member) {
        return Optional.ofNullable(byMember.get(member)).map(Entry::pool);
    }

    public Optional<T> queued(UUID member) {
        return Optional.ofNullable(byMember.get(member)).map(Entry::party);
    }

    // Use the queue entry's generation, even when a caller reuses its immutable signup.
    long soloTicket(UUID member) {
        var entry = byMember.get(member);
        return entry != null && members.apply(entry.party()).size() == 1 ? entry.sequence() : -1;
    }

    public Optional<T> cancel(UUID member) {
        Entry<T> entry = byMember.get(member);
        if (entry == null) {
            return Optional.empty();
        }
        remove(entry);
        return Optional.of(entry.party());
    }

    private void remove(Entry<T> entry) {
        members.apply(entry.party()).forEach(byMember::remove);
        var pool = pools.get(entry.pool());
        pool.remove(entry);
        if (pool.isEmpty()) {
            pools.remove(entry.pool());
        }
    }

    public List<Pool> pools() {
        return List.copyOf(pools.keySet());
    }

    public List<T> entries(Pool pool) {
        var entries = pools.get(pool);
        return entries == null ? List.of() : entries.stream().map(Entry::party).toList();
    }

    public int queuedCount(Pool pool) {
        var entries = pools.get(pool);
        return entries == null ? 0 : entries.stream().mapToInt(e -> members.apply(e.party()).size()).sum();
    }

    /** Launch when full or when the oldest remaining signup reaches the current wait limit. */
    public Round<T> poll(Pool pool, long now, int capacity, long wait) {
        var entries = pools.get(pool);
        if (entries == null) {
            return new Round<>(List.of(), 0);
        }
        List<Entry<T>> ordered = entries.stream().sorted(order).toList();
        List<List<Entry<T>>> squads = formSquads(ordered);
        long elapsed = Math.max(0, now - ordered.getFirst().since());
        long remaining = squads.size() >= capacity ? 0 : Math.max(0, wait - elapsed);
        if (remaining == 0) {
            squads = squads.subList(0, Math.min(capacity, squads.size()));
            squads.forEach(team -> team.forEach(this::remove));
        }
        return new Round<>(squads.stream().map(team -> team.stream().map(Entry::party).toList()).toList(), remaining);
    }

    /** Each willing duo takes the earliest willing solo, then remaining solos go in threes. */
    private List<List<Entry<T>>> formSquads(List<Entry<T>> ordered) {
        List<List<Entry<T>>> squads = new ArrayList<>();
        ArrayDeque<Entry<T>> solos = new ArrayDeque<>();
        List<Entry<T>> duos = new ArrayList<>();
        for (Entry<T> entry : ordered) {
            int size = members.apply(entry.party()).size();
            if (size == 3 || !fillable.test(entry.party())) {
                squads.add(List.of(entry));
            } else if (size == 2) {
                duos.add(entry);
            } else {
                solos.add(entry);
            }
        }
        if (duos.isEmpty() && solos.isEmpty()) {
            return squads;
        }
        for (Entry<T> duo : duos) {
            squads.add(solos.isEmpty() ? List.of(duo) : List.of(duo, solos.removeFirst()));
        }
        while (!solos.isEmpty()) {
            List<Entry<T>> team = new ArrayList<>(3);
            while (team.size() < 3 && !solos.isEmpty()) {
                team.add(solos.removeFirst());
            }
            squads.add(team);
        }
        // A solo may have been waiting longer than the duo they just joined.
        squads.sort(Comparator.comparing(team -> java.util.Collections.min(team, order), order));
        return squads;
    }
}
