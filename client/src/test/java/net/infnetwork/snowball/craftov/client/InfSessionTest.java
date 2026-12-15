package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.client.InfSession.Phase;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class InfSessionTest {
    private final InfSession session = new InfSession();

    @Test void practiceOnlyRefinesAConfirmedLobbyAndKeepsTheCameraStream() {
        session.practice(1);
        assertNull(session.phase());
        session.hello(1);
        session.practice(2);
        session.state(0);
        assertEquals("大厅", session.badgeLabel());
        session.cameraTick(.75f, true, 10);
        session.practice(1);
        for (int invalid : new int[]{-1, 3, 255}) session.practice(invalid);
        assertEquals("靶场", session.badgeLabel());
        assertEquals(Phase.LOBBY, session.phase());
        assertEquals(.75f, session.cameraFrame(1f, true, 11));
        session.practice(0);
        assertEquals("大厅", session.badgeLabel());
        session.practice(2);
        assertEquals("训练", session.badgeLabel());
        assertEquals(.75f, session.cameraFrame(1f, true, 12));
        for (int state : new int[]{1, 2, 3, 4, 255}) {
            session.state(state);
            var phase = session.phase();
            session.practice(1);
            assertSame(phase, session.phase());
            assertEquals(phase == null ? "" : phase.label, session.badgeLabel());
            session.state(0);
            assertEquals("大厅", session.badgeLabel());
            session.practice(2);
        }
        session.hello(1);
        assertEquals("", session.badgeLabel());
        session.state(0);
        assertEquals("大厅", session.badgeLabel());
    }

    @Test void layoutRequiresHelloThenAKnownPhaseThenAVersionOneOffer() {
        session.state(0);
        session.offerLayout(1);
        assertEquals(-1, session.layoutHint(180));
        assertFalse(session.hello(2));
        session.state(0);
        session.offerLayout(1);
        assertEquals(-1, session.layoutHint(180));
        assertTrue(session.hello(1));
        session.offerLayout(1);
        session.state(0);
        assertEquals(-1, session.layoutHint(180));
        session.state(4);
        session.offerLayout(1);
        session.state(2);
        assertEquals(-1, session.layoutHint(180));
        for (int version : new int[]{-1, 0, 2, 255}) {
            session.offerLayout(version);
            assertEquals(-1, session.layoutHint(180));
        }
        session.offerLayout(1);
        assertEquals(1, session.layoutHint(180));
        assertEquals(Phase.RAID, session.phase());
    }

    @Test void layoutOnlyReportsCrossingsOfTheSixRowHeight() {
        session.hello(1);
        session.state(0);
        session.offerLayout(1);
        assertEquals(-1, session.layoutHint(0));
        assertEquals(0, session.layoutHint(222));
        assertEquals(-1, session.layoutHint(240));
        assertEquals(1, session.layoutHint(221));
        for (int phase : new int[]{0, 1, 2, 3, 0}) {
            session.state(phase);
            session.offerLayout(1);
            assertEquals(-1, session.layoutHint(180));
        }
        session.state(4);
        assertEquals(-1, session.layoutHint(222));
        session.state(2);
        assertEquals(0, session.layoutHint(222));
        assertEquals(-1, session.layoutHint(222));
    }

    @Test void disconnectAndNewHelloEachRequireFreshLayoutNegotiation() {
        session.hello(1);
        session.state(0);
        session.offerLayout(1);
        assertEquals(1, session.layoutHint(221));
        session.reset();
        session.state(0);
        session.offerLayout(1);
        assertEquals(-1, session.layoutHint(222));
        for (int i = 0; i < 2; i++) {
            session.hello(1);
            session.state(0);
            assertEquals(-1, session.layoutHint(222));
            session.offerLayout(1);
            assertEquals(1, session.layoutHint(221));
        }
    }

    @Test void aReversalNeverCarriesTheCameraPastEitherTarget() {
        session.hello(1);
        session.state(2);
        float last = session.smooth(1, true, 1);
        for (int i = 1; i <= 10; i++) {
            float current = session.smooth(.5f, true, i * 4_000_000L + 1);
            assertTrue(current >= .5f && current < last);
            last = current;
        }
        for (int i = 11; i <= 70; i++) {
            float current = session.smooth(1, true, i * 4_000_000L + 1);
            assertTrue(current <= 1 && current >= last);
            last = current;
        }
        assertEquals(1, last, .0001);
    }

    @Test void stableTimeAcrossThirtySixtyAndHighRefreshDisplays() {
        for (int hz : new int[]{30, 60, 120, 240}) {
            session.hello(1);
            session.state(2);
            session.smooth(1, true, 1);
            for (int step = 1; step <= hz / 10; step++) {
                float shown = session.smooth(.6f, true, 1 + Math.round(1e9 * step / hz));
                if (step == hz / 10) assertEquals(.6 + .4 * (1 + 6.6) * Math.exp(-6.6), shown, .00001);
            }
        }
    }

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
