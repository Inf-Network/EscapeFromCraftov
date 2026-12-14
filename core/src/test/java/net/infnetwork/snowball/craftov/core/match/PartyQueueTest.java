package net.infnetwork.snowball.craftov.core.match;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PartyQueueTest {
    private static final Pool POOL = new Pool("proving", "NORMAL");
    private record Party(List<UUID> members, boolean fillable, boolean ranked) {}

    private final PartyQueue<Party> queue = new PartyQueue<>(Party::members, Party::fillable);

    private Party join(long time, boolean fillable, boolean ranked, int... ids) {
        Party party = new Party(IntStream.of(ids).mapToObj(id -> new UUID(0, id)).toList(), fillable, ranked);
        assertTrue(queue.enqueue(POOL, party, time));
        return party;
    }

    @Test
    void fillKeepsOriginalRankFlagsAndCountsTeamsAfterPacking() {
        Party first = join(0, true, true, 1);
        Party privateSolo = join(1, false, false, 2);
        Party second = join(2, true, false, 3);
        Party third = join(3, true, false, 4);
        Party fourth = join(4, true, false, 5);
        Party duo = join(5, true, false, 6, 7);
        Party privateDuo = join(6, false, true, 8, 9);
        var waiting = queue.poll(POOL, 10, 5, 30);
        assertFalse(waiting.ready());
        assertEquals(20, waiting.remaining());
        assertEquals(9, queue.queuedCount(POOL));
        assertEquals(List.of(List.of(duo, first), List.of(privateSolo), List.of(second, third, fourth),
                List.of(privateDuo)), waiting.squads());
        var full = queue.poll(POOL, 11, 4, 30);
        assertTrue(full.ready());
        assertEquals(waiting.squads(), full.squads());
        assertTrue(queue.pools().isEmpty());
        assertEquals(0, queue.queuedCount(POOL));
    }

    @Test
    void cancelOnlyWithdrawsTheOriginalPartyAndRecomputesWait() {
        Party duo = join(0, true, true, 1, 2);
        Party solo = join(100, true, false, 3);
        assertEquals(List.of(List.of(duo, solo)), queue.poll(POOL, 200, 2, 1000).squads());
        assertEquals(duo, queue.cancel(duo.members().getLast()).orElseThrow());
        assertTrue(queue.queued(duo.members().getFirst()).isEmpty());
        assertEquals(List.of(solo), queue.entries(POOL));
        assertEquals(100, queue.poll(POOL, 1000, 2, 1000).remaining());
        // A wait-seconds change on reload must also apply to people already in the queue.
        assertTrue(queue.poll(POOL, 1000, 2, 900).ready());
    }

    @Test
    void sameTickTiesUseTheFirstSignupsArrivalEvenWhenAPrivateTeamFormsFirst() {
        Party solo = join(5, true, false, 1);
        Party fixed = join(5, false, true, 2);
        Party duo = join(5, true, true, 3, 4);
        assertEquals(List.of(List.of(duo, solo)), queue.poll(POOL, 5, 1, 30).squads());
        assertEquals(List.of(fixed), queue.entries(POOL));
    }

    @Test
    void earliestWillingSoloCanTakeTheirDuoIntoTheFirstRaid() {
        Party first = join(0, true, false, 1);
        Party privateTrio = join(1, false, true, 2, 3, 4);
        Party duo = join(2, true, true, 5, 6);
        assertEquals(List.of(List.of(duo, first)), queue.poll(POOL, 3, 1, 30).squads());
        assertEquals(List.of(privateTrio), queue.entries(POOL));
        assertEquals(List.of(List.of(privateTrio)), queue.poll(POOL, 4, 1, 30).squads());
        assertFalse(queue.poll(POOL, 5, 1, 0).ready());
    }
}
