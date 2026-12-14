package net.infnetwork.snowball.craftov.minestom;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

final class SeatLifecycleTest {
    @Test void aFailedTransferDoesNotRestartTheReconnectWindow() {
        var seat = new SeatLifecycle();
        assertFalse(seat.reconnecting());
        seat.arrived();
        seat.disconnect(10, 2);
        assertTrue(seat.reconnecting());
        seat.disconnect(48, 2);
        assertFalse(seat.expired(49));
        assertTrue(seat.expired(50));
    }

    @Test void onlyASuccessfulTransferStartsAFreshWindow() {
        var seat = new SeatLifecycle();
        seat.arrived();
        seat.disconnect(10, 2);
        seat.arrived();
        assertFalse(seat.reconnecting());
        seat.disconnect(32, 2);
        assertFalse(seat.expired(50));
        assertTrue(seat.expired(72));
    }

    @Test void failedWriteReleasesTheSeatWithoutGivingCredit() {
        var seat = new SeatLifecycle();
        var log = new ArrayList<String>();
        seat.reserve();
        seat.reserve();
        seat.defer(() -> log.add("settle"));
        assertTrue(seat.waiting());
        seat.confirm(false, () -> fail("victim save failed"));
        assertTrue(log.isEmpty());
        seat.confirm(true, () -> log.add("credit"));
        assertFalse(seat.waiting());
        assertEquals(List.of("credit", "settle"), log);
        assertThrows(IllegalStateException.class, () -> seat.confirm(true, () -> fail("duplicate")));
    }

    @Test void anArrivedViewClearsOnlyThePreLandingAbsence() {
        var seat = new SeatLifecycle();
        seat.disconnect(12, 3);
        assertTrue(seat.enteredView(71));
        assertFalse(seat.expired(134));
        assertFalse(seat.reconnecting());
        seat.disconnect(90, 3);
        seat.disconnect(140, 3);
        assertFalse(seat.expired(149));
        assertFalse(seat.enteredView(150));
        assertTrue(seat.expired(151));
    }

    @Test void anEntryCallbackCannotTakeOverAnActualRejoin() {
        var seat = new SeatLifecycle();
        seat.arrived();
        seat.disconnect(80, 3);
        assertFalse(seat.enteredView(90));
        assertTrue(seat.reconnecting());
        assertTrue(seat.expired(140));
    }
}
