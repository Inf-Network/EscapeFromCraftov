package net.infnetwork.snowball.craftov.minestom.escort;

import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class ContractsTest {
    private final Contracts book = new Contracts();
    private final UUID client = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
    private final Profile profile = new Profile(client, "Client");
    private final Contracts.Edit post = new Contracts.Edit(client, "Client", 50000, null);

    private String open() {
        profile.money = 150000;
        book.begin(profile, post);
        book.complete(profile, post, true);
        return book.current(client).id();
    }

    private void join(UUID guard, String id) {
        assertNull(book.accept(guard, id, (owner, who) -> null));
    }

    @Test void failedPublicationAndCancellationAreInvisibleAndRollbackTheWholeTransfer() {
        profile.money = 150000;
        book.begin(profile, post);
        assertTrue(book.listings().isEmpty());
        assertThrows(IllegalStateException.class, () -> book.begin(profile, post));
        assertEquals(100000, profile.money);
        book.complete(profile, post, false);
        assertNull(book.current(client));
        assertEquals(150000, profile.money);
        assertEquals(0, profile.escortEscrow);
        var id = open();
        var cancel = new Contracts.Edit(client, "Client", post.reward(), id);
        book.begin(profile, cancel);
        assertNotNull(book.accept(first, id, (owner, who) -> fail()));
        book.complete(profile, cancel, false);
        assertEquals(50000, profile.escortEscrow);
        assertEquals(100000, profile.money);
        book.begin(profile, cancel);
        book.complete(profile, cancel, true);
        assertEquals(150000, profile.money);
        open();
        assertNotNull(book.refusal(profile, cancel));
    }

    @Test void cannotJoinTwiceAndAFailedPartyJoinDoesNotReserveASlot() {
        String id = open();
        assertNotNull(book.accept(client, id, (owner, who) -> fail()));
        assertEquals("满员", book.accept(first, id, (owner, who) -> "满员"));
        assertNull(book.current(first));
        join(first, id);
        assertNotNull(book.accept(first, id, (owner, who) -> fail()));
        join(second, id);
        assertNotNull(book.accept(UUID.randomUUID(), id, (owner, who) -> fail()));
        book.leave(first);
        assertEquals(List.of(second), book.current(client).guards());
        book.leave(client);
        assertTrue(book.current(client).guards().isEmpty());
        assertNull(book.current(second));
        assertEquals(50000, profile.escortEscrow);
    }

    @Test void onlyConfirmedDeparturesFromTheOriginalTeamShareTheReward() {
        var id = open();
        join(first, id);
        join(second, id);
        book.lock("elsewhere", List.of(second));
        assertFalse(book.current(client).locked());
        book.lock("raid", List.of(client, first, UUID.randomUUID()));
        book.arrived(client, "raid");
        book.arrived(first, "raid");
        book.arrived(second, "elsewhere");
        book.finished(first, "raid", false);
        book.leave(first);
        assertTrue(book.current(first).locked());
        assertNull(book.payment(first, "raid", true));
        assertNull(book.payment(client, "elsewhere", true));
        assertEquals(Map.of(first, 50000L), book.payment(client, "raid", true).payouts());
        assertEquals(35000, book.payment(client, "raid", false).refund());
        book.finished(client, "raid", false);
        assertNull(book.current(first));
        assertNull(book.payment(client, "raid", true));
    }

    @Test void rejectedSignupRefundsOnlyAcceptedClientsEvenWhenTheGuardComesFirst() {
        var id = open();
        assertTrue(book.withdrawn(List.of(client)).isEmpty());
        join(first, id);
        assertTrue(book.withdrawn(List.of(first)).isEmpty());
        assertNull(book.current(first));
        join(first, id);
        var cancel = book.withdrawn(List.of(first, client)).getFirst();
        assertEquals(id, cancel.cancel());
        book.begin(profile, cancel);
        assertTrue(book.withdrawn(List.of(first, client)).isEmpty());
        book.complete(profile, cancel, true);
        assertEquals(150000, profile.money);
        assertNull(book.current(first));
    }

    @Test void launchExceptionBeforeTheClientSeatUnlocksOnlyThatRaidsIncompleteJobs() {
        join(first, open());
        var other = new Profile(UUID.randomUUID(), "Other");
        other.money = 100000;
        var order = new Contracts.Edit(other.uuid, other.name, 20000, null);
        book.begin(other, order);
        book.complete(other, order, true);
        join(second, book.current(other.uuid).id());
        book.lock("unrelated", List.of(other.uuid, second));
        book.lock("broken", List.of(first, client));
        book.arrived(first, "broken");
        book.abortLaunch("broken");
        book.abortLaunch("broken");
        assertFalse(book.current(client).locked());
        assertFalse(book.serving(first, "broken"));
        assertTrue(book.current(other.uuid).locked());
        assertNull(book.payment(client, "broken", true));
        assertEquals(50000, profile.escortEscrow);
        book.lock("next", List.of(client, first));
        book.arrived(client, "next");
        book.arrived(first, "next");
        book.abortLaunch("broken");
        assertEquals(50000, book.payment(client, "next", true).payouts().get(first));
    }

    @Test void neverArrivedGuardCannotEarnAShareByTimingOut() {
        join(first, open());
        join(second, book.current(client).id());
        book.lock("r", List.of(client, first, second));
        book.arrived(client, "r");
        book.arrived(first, "r");
        book.arrived(first, "r");
        book.finished(second, "r", false);
        book.arrived(second, "r"); // A late callback from the abandoned transfer.
        assertFalse(book.serving(second, "r"));
        assertEquals(Map.of(first, 50000L), book.payment(client, "r", true).payouts());
    }

    @Test void failedClientOutcomeReleasesBothGuardsWithoutIssuingARefund() {
        join(first, open());
        join(second, book.current(client).id());
        book.lock("r", List.of(first, second, client));
        for (var id : List.of(client, first, second)) book.arrived(id, "r");
        book.finished(first, "r", false);
        book.failed(client, "r");
        book.failed(client, "r");
        assertNull(book.current(first));
        assertNull(book.current(second));
        assertFalse(book.serving(second, "r"));
        assertNull(book.payment(client, "r", false));
        assertTrue(book.outstanding().isEmpty());
        assertEquals(100000, profile.money);
        assertEquals(50000, profile.escortEscrow);
        assertNotNull(book.refusal(profile, post));
    }

    @Test void lateArrivalCannotChangeACapturedShare() {
        String key = open();
        join(first, key);
        join(second, key);
        book.lock("r", List.of(client, first, second));
        book.arrived(client, "r");
        book.arrived(first, "r");
        var payment = book.payment(client, "r", false);
        book.arrived(second, "r");
        assertEquals(Map.of(first, 15000L), payment.payouts());
        assertEquals(35000, payment.refund());
    }

    @Test void voidingAClientReleasesDepartedGuardsOnly() {
        String key = open();
        join(first, key);
        join(second, key);
        book.lock("r", List.of(client, first, second));
        book.arrived(client, "r");
        book.arrived(first, "r");
        book.finished(first, "r", false);
        book.leave(first);
        assertEquals(Map.of(first, 50000L), book.payment(client, "r", true).payouts());
        book.finished(client, "r", true);
        assertNull(book.current(first));
        assertEquals(List.of(second), book.current(client).guards());
        assertFalse(book.current(second).locked());
        book.lock("next", List.of(client, second));
        book.leave(client);
        book.abortLaunch("next");
        assertNull(book.current(second));
        assertTrue(book.current(client).guards().isEmpty());
    }

    @Test void noEscortMeansAFullRefundAndALocalVoidUnlocksTheContract() {
        join(first, open());
        book.lock("r", List.of(client, first));
        book.arrived(client, "r");
        book.finished(first, "r", false);
        assertEquals(50000, book.payment(client, "r", true).refund());
        book.finished(client, "r", true);
        assertFalse(book.current(client).locked());
        assertNull(book.payment(client, "r", false));
        assertEquals(50000, profile.escortEscrow);
    }
}
