package net.infnetwork.snowball.craftov.core.match;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Launch;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Squad;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Team;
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

    private static Launch fixed(Pool pool, List<Squad> entries) {
        return new Launch(pool, entries.stream().map(s -> new Team(List.of(s))).toList());
    }

    @Test void aPoolLookupFollowsEachPartyMemberUntilCancellationOrLaunch() {
        var queue = new MatchQueue(4, 10);
        assertTrue(queue.enqueue(OTHER, new Squad(List.of(A, B), true), 0));
        assertTrue(queue.enqueue(HARD, solo(C), 0));
        assertEquals(OTHER, queue.poolOf(B).orElseThrow());
        assertEquals(HARD, queue.poolOf(C).orElseThrow());
        assertTrue(queue.poolOf(D).isEmpty());
        assertTrue(queue.cancel(B));
        assertTrue(queue.poolOf(A).isEmpty());
        assertTrue(queue.poolOf(B).isEmpty());
        assertEquals(1, queue.poll(200, ignored -> 4).size());
        assertTrue(queue.poolOf(C).isEmpty());
    }

    @Test void onlyTheExactWaitingSoloCanWithdrawBeforePoll() {
        var queue = new MatchQueue(4, 10);
        var solo = solo(A);
        var pair = new Squad(List.of(B, C), true, true);
        var fill = new Squad(List.of(D), true, true);
        assertTrue(queue.enqueue(NORMAL, solo, 0));
        long old = queue.soloTicket(A);
        assertTrue(queue.cancel(A));
        assertTrue(queue.enqueue(NORMAL, solo, 2));
        long replacement = queue.soloTicket(A);
        assertTrue(queue.enqueue(NORMAL, pair, 2));
        assertTrue(queue.enqueue(NORMAL, fill, 2));
        assertFalse(queue.cancelSolo(A, old));
        assertFalse(queue.cancelSolo(B, -1));
        assertFalse(queue.cancelSolo(C, replacement));
        assertEquals(-1, queue.soloTicket(B));
        assertTrue(queue.cancelSolo(D, queue.soloTicket(D)));
        assertEquals(3, queue.queuedCount(NORMAL));
        assertTrue(queue.poll(201, ignored -> 4).isEmpty());
        var launch = queue.poll(202, ignored -> 4).getFirst();
        assertFalse(queue.cancelSolo(A, replacement));
        assertEquals(List.of(A, B, C), launch.squads().stream().flatMap(t -> t.members().stream()).sorted().toList());
    }

    @Test void poolCountsAreReadOnlyAndFollowWholePartiesUntilCancellationOrLaunch() {
        var queue = new MatchQueue(4, 10);
        assertEquals(4, queue.capacity(6));
        assertEquals(2, queue.capacity(2));
        assertEquals(1, queue.capacity(0));
        assertEquals(0, queue.queuedCount(NORMAL));
        assertTrue(queue.enqueue(NORMAL, new Squad(List.of(A, B), true, true), 0));
        assertTrue(queue.enqueue(NORMAL, new Squad(List.of(C), false, true), 1));
        assertTrue(queue.enqueue(HARD, solo(D), 2));
        assertEquals(3, queue.queuedCount(NORMAL));
        assertEquals(1, queue.queuedCount(HARD));
        assertEquals(0, queue.queuedCount(OTHER));
        assertTrue(queue.cancel(B));
        assertEquals(1, queue.queuedCount(NORMAL));
        assertTrue(queue.poll(200, ignored -> 2).isEmpty());
        assertEquals(1, queue.poll(201, ignored -> 2).size());
        assertEquals(0, queue.queuedCount(NORMAL));
        assertEquals(1, queue.queuedCount(HARD));
    }

    @Test void rankedDuoAndCasualSoloKeepTheirOwnSignups() {
        var queue = new MatchQueue(2, 10);
        var duo = new Squad(List.of(A, B), true, true);
        var single = new Squad(List.of(C), false, true);
        assertTrue(queue.enqueue(NORMAL, single, 1));
        assertTrue(queue.enqueue(NORMAL, duo, 2));
        assertTrue(queue.poll(3, map -> 4).isEmpty());
        assertTrue(queue.enqueue(NORMAL, solo(D), 4));
        var match = queue.poll(4, map -> 4).getFirst();
        assertEquals(2, match.squads().size());
        var group = match.squads().getFirst();
        assertEquals(List.of(duo, single), group.signups());
        assertEquals(List.of(A, B, C), group.members());
        assertTrue(group.ranked(A));
        assertTrue(group.ranked(B));
        assertFalse(group.ranked(C));
        assertEquals(List.of(D), match.squads().getLast().members());
        assertThrows(UnsupportedOperationException.class, () -> group.signups().clear());
        assertFalse(queue.cancel(C));
    }

    @Test void partialFillCancellationRemovesOnlyTheOriginalSignup() {
        var queue = new MatchQueue(3, 3);
        queue.enqueue(NORMAL, new Squad(List.of(A, B), false, true), 1);
        queue.enqueue(NORMAL, new Squad(List.of(C), true, true), 10);
        queue.enqueue(HARD, new Squad(List.of(D), false, true), 15);
        assertTrue(queue.cancel(B));
        assertFalse(queue.queued(A));
        assertTrue(queue.queued(C));
        assertTrue(queue.poll(69, map -> 3).isEmpty());
        var team = queue.poll(70, map -> 3).getFirst().squads().getFirst();
        assertEquals(List.of(C), team.members());
        assertTrue(team.ranked(C));
        assertTrue(queue.queued(D));
    }

    @Test void willingSinglesFillInOrderAndNeverAppendAfterLaunch() {
        var queue = new MatchQueue(1, 30);
        for (UUID id : List.of(A, B, C, D)) queue.enqueue(NORMAL, new Squad(List.of(id), id.equals(B), true), 1);
        var first = queue.poll(2, map -> 3).getFirst().squads().getFirst();
        assertEquals(List.of(A, B, C), first.members());
        assertTrue(first.ranked(B));
        assertFalse(first.ranked(A));
        assertTrue(queue.queued(D));
        assertEquals(List.of(D), queue.poll(3, map -> 3).getFirst().squads().getFirst().members());
    }

    @Test
    void oldestSignupStartsEveryoneAtExactlyTwentyTicksPerSecond() {
        MatchQueue queue = new MatchQueue(4, 30);
        Squad duo = new Squad(List.of(A, B), true);
        assertTrue(queue.enqueue(NORMAL, duo, 7));
        assertTrue(queue.enqueue(new Pool("proving", "NORMAL"), solo(C), 606));
        assertTrue(queue.poll(606, map -> 4).isEmpty());
        assertEquals(List.of(fixed(NORMAL, List.of(duo, solo(C)))), queue.poll(607, map -> 4));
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
        assertEquals(List.of(fixed(NORMAL, List.of(solo(A), solo(D))),
                fixed(OTHER, List.of(solo(C)))), launches);
        assertTrue(queue.queued(B));
        assertEquals(List.of(fixed(HARD, List.of(solo(B)))), queue.poll(601, map -> 6));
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
        assertEquals(List.of(fixed(NORMAL, List.of(solo(A))), fixed(OTHER, List.of(solo(B)))),
                queue.poll(2, map -> 1));
    }

    @Test
    void noExplicitGroupsUsesOneWorldSpawnAsOnPaper() {
        MatchQueue queue = new MatchQueue(4, 30);
        queue.enqueue(NORMAL, solo(A), 0);
        queue.enqueue(NORMAL, solo(B), 0);
        assertEquals(List.of(fixed(NORMAL, List.of(solo(A)))), queue.poll(1, map -> 0));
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
        assertEquals(List.of(fixed(NORMAL, List.of(solo(C)))), queue.poll(230, map -> 4));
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
        assertEquals(List.of(fixed(NORMAL, List.of(trio))), queue.poll(0, map -> 4));
    }

    @Test
    void overflowKeepsItsPlaceAndOriginalClockAcrossPolls() {
        MatchQueue queue = new MatchQueue(6, 5);
        queue.enqueue(NORMAL, solo(A), 10);
        queue.enqueue(NORMAL, solo(B), 10);
        queue.enqueue(NORMAL, solo(C), 10);
        assertEquals(List.of(fixed(NORMAL, List.of(solo(A), solo(B)))), queue.poll(30, map -> 2));
        assertTrue(queue.queued(C));
        assertTrue(queue.poll(109, map -> 2).isEmpty());
        assertEquals(List.of(fixed(NORMAL, List.of(solo(C)))), queue.poll(110, map -> 2));
    }

    @Test
    void alreadyExpiredOverflowLeavesOnNextPollInSignupOrder() {
        MatchQueue queue = new MatchQueue(2, 1);
        queue.enqueue(NORMAL, solo(C), 3);
        queue.enqueue(NORMAL, solo(A), 1);
        queue.enqueue(NORMAL, solo(B), 2);
        assertEquals(List.of(fixed(NORMAL, List.of(solo(A), solo(B)))), queue.poll(23, map -> 4));
        assertEquals(List.of(fixed(NORMAL, List.of(solo(C)))), queue.poll(24, map -> 4));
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
        assertEquals(List.of(fixed(NORMAL, List.of(solo(B)))), queue.poll(40, map -> 4));
        assertEquals(List.of(fixed(NORMAL, List.of(solo(A)))), first);
        assertThrows(UnsupportedOperationException.class, () -> first.getFirst().squads().add(new Team(List.of(solo(B)))));
        assertThrows(UnsupportedOperationException.class, () -> first.getFirst().squads().getFirst().members().add(B));
    }
}
