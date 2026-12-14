package net.infnetwork.snowball.craftov.client;

import org.junit.jupiter.api.Test;

import static net.infnetwork.snowball.craftov.client.InfSession.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

final class MenuKeysTest {
    private final MenuKeys keys = new MenuKeys();

    @Test void cargoFollowsOnlyConfirmedPhases() {
        var session = new InfSession();
        session.state(0);
        assertNull(keys.poll(session.phase(), true, true, false, false));
        session.hello(1);
        assertNull(keys.poll(session.phase(), true, false, true, false));
        session.state(0);
        assertEquals("cv stash", keys.poll(session.phase(), true, false, true, false));
        assertNull(keys.poll(QUEUE, true, false, true, false));
        assertEquals("cv bag", keys.poll(RAID, true, false, true, false));
        assertEquals("cv bag", keys.poll(EXTRACTING, true, false, true, false));
        for (var phase : InfSession.Phase.values()) {
            assertEquals("cv menu", keys.poll(phase, true, true, false, false));
        }
        session.reset();
        assertNull(keys.poll(session.phase(), true, false, true, false));
    }

    @Test void holdingThroughAWindowDoesNotReopenItOnKeyboardRepeat() {
        assertEquals("cv stash", keys.poll(LOBBY, true, false, true, true));
        assertNull(keys.poll(LOBBY, false, false, false, true));
        assertNull(keys.poll(LOBBY, true, false, true, true));
        assertNull(keys.poll(LOBBY, true, false, false, false));
        assertEquals("cv stash", keys.poll(LOBBY, true, false, true, false));
    }

    @Test void discardHeldAndOverlappingInputAcrossScreensAndConnections() {
        assertNull(keys.poll(LOBBY, false, true, false, true));
        assertNull(keys.poll(LOBBY, true, true, false, true));
        assertNull(keys.poll(LOBBY, true, false, false, false));
        assertNull(keys.poll(LOBBY, true, true, true, false));
        assertEquals("cv menu", keys.poll(QUEUE, true, true, false, true));
        assertNull(keys.poll(null, false, false, false, true));
        assertNull(keys.poll(RAID, true, true, false, true));
        assertNull(keys.poll(RAID, true, false, false, false));
        assertEquals("cv bag", keys.poll(RAID, true, false, true, false));
    }
}
