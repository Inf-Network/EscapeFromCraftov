package net.infnetwork.snowball.craftov.core.match;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Launch;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Squad;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MatchQueueTest {
    private static final Pool NORMAL = new Pool("proving", "NORMAL");
    private static final Pool HARD = new Pool("proving", "CONFIDENTIAL");
    private static final Pool OTHER = new Pool("rustport", "NORMAL");
    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);
    private static final UUID C = new UUID(0, 3);
    private static final UUID D = new UUID(0, 4);

    private static Squad solo(UUID member) {
        return new Squad(List.of(member), false);
    }

    @Test
    void oldestSignupStartsEveryoneAtExactlyTwentyTicksPerSecond() {
        MatchQueue queue = new MatchQueue(4, 30);
        Squad duo = new Squad(List.of(A, B), true);
        assertTrue(queue.enqueue(NORMAL, duo, 7));
        assertTrue(queue.enqueue(new Pool("proving", "NORMAL"), solo(C), 606));
        assertTrue(queue.poll(606, map -> 4).isEmpty());
        assertEquals(List.of(new Launch(NORMAL, List.of(duo, solo(C)))), queue.poll(607, map -> 4));
        assertFalse(queue.queued(A));
        assertFalse(queue.queued(B));
        assertFalse(queue.queued(C));
        assertTrue(queue.poll(608, map -> 4).isEmpty());
    }

    @Test
    void mapAndTierSeparatePoolsAndOnlyMapIdGoesToSpawnLookup() {
        MatchQueue queue = new MatchQueue(2, 30);
        queue.enqueue(NORMAL, solo(A), 0);
        queue.enqueue(HARD, solo(B), 1);
        queue.enqueue(OTHER, solo(C), 2);
        queue.enqueue(NORMAL, solo(D), 3);
        List<Launch> launches = queue.poll(3, map -> switch (map) {
            case "proving" -> 6;
            case "rustport" -> 1;
            default -> throw new AssertionError(map);
        });
        assertEquals(List.of(new Launch(NORMAL, List.of(solo(A), solo(D))),
                new Launch(OTHER, List.of(solo(C)))), launches);
        assertTrue(queue.queued(B));
        assertEquals(List.of(new Launch(HARD, List.of(solo(B)))), queue.poll(601, map -> 6));
    }

    @Test
    void failedMapLookupCannotLoseAnotherPoolsLaunch() {
        MatchQueue queue = new MatchQueue(1, 30);
        queue.enqueue(NORMAL, solo(A), 0);
        queue.enqueue(OTHER, solo(B), 0);
        assertThrows(IllegalStateException.class, () -> queue.poll(1, map -> {
            if (map.equals(OTHER.map())) {
                throw new IllegalStateException("Map registry unavailable");
            }
            return 1;
        }));
        assertEquals(List.of(new Launch(NORMAL, List.of(solo(A))), new Launch(OTHER, List.of(solo(B)))),
                queue.poll(2, map -> 1));
    }

    @Test
    void noExplicitGroupsUsesOneWorldSpawnAsOnPaper() {
        MatchQueue queue = new MatchQueue(4, 30);
        queue.enqueue(NORMAL, solo(A), 0);
        queue.enqueue(NORMAL, solo(B), 0);
        assertEquals(List.of(new Launch(NORMAL, List.of(solo(A)))), queue.poll(1, map -> 0));
        assertTrue(queue.queued(B));
    }

    @Test
    void rejectOverlapAtomicallyAndCancelWholeSignupByAnyMember() {
        MatchQueue queue = new MatchQueue(4, 10);
        assertTrue(queue.enqueue(NORMAL, new Squad(List.of(A, B), false), 0));
        assertFalse(queue.enqueue(OTHER, new Squad(List.of(C, B), true), 10));
        assertFalse(queue.enqueue(NORMAL, solo(A), 20));
        assertFalse(queue.queued(C));
        assertTrue(queue.queued(A));
        assertTrue(queue.queued(B));
        assertTrue(queue.enqueue(NORMAL, solo(C), 30));
        assertTrue(queue.cancel(B));
        assertFalse(queue.cancel(A));
        assertFalse(queue.queued(A));
        assertFalse(queue.queued(B));
        assertTrue(queue.poll(200, map -> 4).isEmpty());
        assertEquals(List.of(new Launch(NORMAL, List.of(solo(C)))), queue.poll(230, map -> 4));
        assertTrue(queue.enqueue(OTHER, new Squad(List.of(A, B), false), 240));
    }

    @Test
    void invalidRosterNeverReservesMembers() {
        MatchQueue queue = new MatchQueue(4, 0);
        assertFalse(queue.enqueue(NORMAL, new Squad(List.of(), false), 0));
        assertFalse(queue.enqueue(NORMAL, new Squad(List.of(A, B, A), false), 0));
        assertFalse(queue.enqueue(NORMAL, new Squad(List.of(A, B, C, D), false), 0));
        Squad trio = new Squad(List.of(A, B, C), true);
        assertTrue(queue.enqueue(NORMAL, trio, 0));
        assertEquals(List.of(new Launch(NORMAL, List.of(trio))), queue.poll(0, map -> 4));
    }

    @Test
    void overflowKeepsItsPlaceAndOriginalClockAcrossPolls() {
        MatchQueue queue = new MatchQueue(6, 5);
        queue.enqueue(NORMAL, solo(A), 10);
        queue.enqueue(NORMAL, solo(B), 10);
        queue.enqueue(NORMAL, solo(C), 10);
        assertEquals(List.of(new Launch(NORMAL, List.of(solo(A), solo(B)))), queue.poll(30, map -> 2));
        assertTrue(queue.queued(C));
        assertTrue(queue.poll(109, map -> 2).isEmpty());
        assertEquals(List.of(new Launch(NORMAL, List.of(solo(C)))), queue.poll(110, map -> 2));
    }

    @Test
    void alreadyExpiredOverflowLeavesOnNextPollInSignupOrder() {
        MatchQueue queue = new MatchQueue(2, 1);
        queue.enqueue(NORMAL, solo(C), 3);
        queue.enqueue(NORMAL, solo(A), 1);
        queue.enqueue(NORMAL, solo(B), 2);
        assertEquals(List.of(new Launch(NORMAL, List.of(solo(A), solo(B)))), queue.poll(23, map -> 4));
        assertEquals(List.of(new Launch(NORMAL, List.of(solo(C)))), queue.poll(24, map -> 4));
    }

    @Test
    void latePlayersCannotChangeAnIssuedRoster() {
        MatchQueue queue = new MatchQueue(4, 1);
        List<UUID> members = new ArrayList<>(List.of(A));
        queue.enqueue(NORMAL, new Squad(members, false), 0);
        members.add(B);
        List<Launch> first = queue.poll(20, map -> 4);
        assertTrue(queue.enqueue(NORMAL, solo(B), 20));
        assertTrue(queue.poll(39, map -> 4).isEmpty());
        assertEquals(List.of(new Launch(NORMAL, List.of(solo(B)))), queue.poll(40, map -> 4));
        assertEquals(List.of(new Launch(NORMAL, List.of(solo(A)))), first);
        assertThrows(UnsupportedOperationException.class, () -> first.getFirst().squads().add(solo(B)));
        assertThrows(UnsupportedOperationException.class, () -> first.getFirst().squads().getFirst().members().add(B));
    }
}
