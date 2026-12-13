package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.client.InfSession.Phase;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class InfSessionTest {
    private final InfSession session = new InfSession();

    @Test
    void requiresTheCurrentServersHelloAndConfirmation() {
        for (int version : new int[] {-1, 0, 2, 255}) {
            assertFalse(session.hello(version));
            session.state(2);
            assertNull(session.phase());
        }
        assertTrue(session.hello(1));
        assertNull(session.phase());
        session.state(0);
        assertEquals(Phase.LOBBY, session.phase());
        session.state(1);
        assertEquals(Phase.QUEUE, session.phase());
        session.state(2);
        assertEquals(Phase.RAID, session.phase());
        session.state(3);
        assertEquals(Phase.EXTRACTING, session.phase());
        session.state(255);
        assertNull(session.phase());
        session.state(0);
        assertEquals(Phase.LOBBY, session.phase());
        assertTrue(session.hello(1));
        assertNull(session.phase());
        session.reset();
        session.state(1);
        assertNull(session.phase());
    }

    @Test
    void onlyTheConfirmedFirstPersonViewIsSmoothed() {
        session.hello(1);
        assertEquals(1f, session.smooth(1f, true, 1));
        assertEquals(.8f, session.smooth(.8f, true, 10_000_001));
        session.state(2);
        assertEquals(1f, session.smooth(1f, true, 20_000_001));
        float eased = session.smooth(.8f, true, 30_000_001);
        assertTrue(eased > .8f && eased < 1f);
        assertEquals(1.1f, session.smooth(1.1f, false, 40_000_001));
        assertEquals(.7f, session.smooth(.7f, true, 50_000_001));
        assertEquals(1.2f, session.smooth(1.2f, true, 500_000_001));
        session.reset();
        assertEquals(.5f, session.smooth(.5f, true, 510_000_001));
    }

    @Test
    void sameElapsedTimeProducesTheSameTransitionAtDifferentFrameRates() {
        session.hello(1);
        session.state(0);
        session.smooth(1f, true, 1);
        float singleFrame = session.smooth(1.2f, true, 32_000_001);
        session.hello(1);
        session.state(0);
        session.smooth(1f, true, 1);
        session.smooth(1.2f, true, 16_000_001);
        assertEquals(singleFrame, session.smooth(1.2f, true, 32_000_001), 0.000001f);
    }
}
