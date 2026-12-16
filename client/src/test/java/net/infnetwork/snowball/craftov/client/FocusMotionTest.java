package net.infnetwork.snowball.craftov.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the same tick and render ordering used by the local first-person camera. */
final class FocusMotionTest {
    private static final long MS = 1_000_000L;
    private static final float ZOOM = .62f;

    private static InfSession session(int phase) {
        var session = new InfSession();
        assertTrue(session.hello(1));
        session.state(phase);
        return session;
    }

    private static void sample(InfSession session, boolean raised, int ticks, long time) {
        float previous = session.previousView(time);
        session.cameraTick(raised ? ZOOM : 1f, true, time);
        session.focus.sample(raised, ticks, previous, time);
    }

    @Test void oneTimelineForBothDirectionsEvenWithRepeatedSamples() {
        var session = session(2);
        sample(session, false, 0, 1);
        for (int time = 50; time <= 450; time += 5) {
            boolean raised = time < 300;
            if (time % 50 == 0) sample(session, raised, (300 - time) / 50, time * MS);
            float progress = session.focus.pose(time * MS);
            float view = session.cameraFrame(.8f, true, time * MS);
            assertEquals(1 - progress * (1 - ZOOM), view, 1e-6);
            if (time == 125) assertEquals(.5f, progress, 1e-6);
            if (time >= 200 && time <= 300) assertEquals(1f, progress);
            if (time >= 405) assertEquals(0f, progress);
        }
    }

    @Test void changingTheViewTargetMidPoseDoesNotStepOrRestartTheHand() {
        var session = session(2);
        sample(session, false, 0, 1);
        sample(session, true, 5, 50 * MS);
        for (long tick : new long[]{100, 150, 199}) {
            long now = tick * MS;
            float before = session.previousView(now);
            float pose = session.focus.pose(now);
            session.cameraTick(tick == 150 ? .75f : .55f, true, now);
            session.focus.sample(true, 5, before, now);
            assertEquals(before, session.cameraFrame(1, true, now), 1e-6f);
            assertEquals(pose, session.focus.pose(now));
        }
        assertEquals(1, session.focus.pose(200 * MS));
        assertEquals(.55f, session.cameraFrame(1, true, 250 * MS), 1e-6f);
        assertEquals(.55f, session.cameraFrame(1, true, 265 * MS), 1e-6f);
    }

    @Test void shortReversalsHandOffToTheFilterWithoutAnyBounce() {
        for (int frameMs : new int[]{4, 9, 16, 33, 49}) {
            var session = session(2);
            sample(session, false, 0, 1);
            float last = 1;
            for (int tick = 1; tick <= 12; tick++) {
                boolean raised = (tick & 1) == 1;
                long start = tick * 50 * MS;
                sample(session, raised, 5, start);
                for (long t = start; t < start + 50 * MS; t += frameMs * MS) {
                    float frame = session.cameraFrame(.85f, true, t);
                    assertTrue(frame >= ZOOM && frame <= 1);
                    assertEquals(1 - session.focus.pose(t) * (1 - ZOOM), frame, 1e-6);
                    if (t != start) assertTrue(raised ? last >= frame : last <= frame);
                    last = frame;
                }
            }
            for (int t = 640; t <= 800; t += 10) assertEquals(1, session.cameraFrame(.85f, true, t * MS));
        }
    }

    @Test void clockResetAndLateFirstSampleBindDirectlyToTheConfirmedPose() {
        var motion = new FocusMotion();
        motion.sample(true, 4, Float.NaN, 100 * MS);
        assertEquals(1, motion.pose(100 * MS));
        assertFalse(motion.moving(100 * MS));
        motion.sample(false, 0, ZOOM, 150 * MS);
        assertTrue(motion.moving(155 * MS));
        motion.sample(false, 0, 1, 10 * MS);
        assertFalse(motion.moving(10 * MS));
        assertEquals(0, motion.pose(10 * MS));
        assertTrue(Float.isNaN(motion.frame(1, 11 * MS)));
    }

    @Test void durationsPreserveItemOrderAndAreBounded() {
        var motion = new FocusMotion();
        for (int[] expected : new int[][]{{0, 95}, {5, 150}, {7, 225}, {Integer.MAX_VALUE, 340}}) {
            motion.clear();
            motion.sample(false, 0, 1, 1);
            motion.sample(true, expected[0], 1, 2);
            assertTrue(motion.moving(1 + expected[1] * MS));
            assertFalse(motion.moving(2 + expected[1] * MS));
        }
    }

    @Test void releaseRequiresConfirmedPhaseOfferAndMatchingPressedSlot() {
        var session = new InfSession();
        session.offerRelease(1);
        session.hello(1);
        session.offerRelease(1);
        session.state(2);
        for (int version : new int[]{0, -1, 2, 255}) {
            assertEquals(-1, session.releaseEdge(0, true));
            assertEquals(-1, session.releaseEdge(0, false));
            session.offerRelease(version);
        }
        session.offerRelease(1);
        for (int slot : new int[]{0, 1}) {
            assertEquals(-1, session.releaseEdge(slot, true));
            assertEquals(-1, session.releaseEdge(slot, true));
            assertEquals(slot, session.releaseEdge(slot, false));
            assertEquals(-1, session.releaseEdge(slot, false));
            session.releaseEdge(slot, true);
            assertEquals(-1, session.releaseEdge(1 - slot, false));
            assertEquals(-1, session.releaseEdge(slot, false));
        }
        for (int invalid : new int[]{-1, 2, 8, 255}) {
            session.releaseEdge(0, true);
            assertEquals(-1, session.releaseEdge(invalid, true));
            assertEquals(-1, session.releaseEdge(0, false));
        }
        session.releaseEdge(0, true);
        session.offerRelease(-1);
        session.offerRelease(1);
        assertEquals(-1, session.releaseEdge(0, false));
    }

    @Test void extractionAndRepeatedPracticeUpdatesKeepTheActivePose() {
        var session = session(2);
        session.offerRelease(1);
        sample(session, false, 0, 1);
        sample(session, true, 5, 50 * MS);
        session.releaseEdge(1, true);
        for (int id : new int[]{2, 3, 3, 2}) {
            session.state(id);
            assertTrue(session.focus.moving(60 * MS));
        }
        assertEquals(1, session.releaseEdge(1, false));
        for (int id : new int[]{1, 0}) {
            session.state(id);
            assertFalse(session.hasHandView());
            assertFalse(session.focus.moving(60 * MS));
            session.releaseEdge(0, true);
            assertEquals(-1, session.releaseEdge(0, false));
        }
        for (int mode : new int[]{1, 2}) {
            session.practice(mode);
            assertTrue(session.hasHandView());
            session.releaseEdge(0, true);
            session.state(0);
            session.practice(mode);
            assertEquals(0, session.releaseEdge(0, false));
            session.releaseEdge(0, true);
            session.practice(0);
            session.practice(mode);
            assertEquals(-1, session.releaseEdge(0, false));
        }
    }

    @Test void noPendingPressOrMotionSurvivesCameraOrBackendReplacement() {
        Object player = new Object(), world = new Object();
        var session = session(2);
        session.offerRelease(1);
        for (int change = 0; change < 4; change++) {
            assertTrue(session.cameraOwner(player, world, true));
            sample(session, false, 0, 1);
            sample(session, true, 5, 50 * MS);
            session.releaseEdge(0, true);
            switch (change) {
                case 0 -> session.cameraOwner(player, new Object(), true);
                case 1 -> session.cameraOwner(new Object(), world, true);
                case 2 -> session.cameraOwner(player, world, false);
                case 3 -> { session.reset(); session.hello(1); session.state(2); }
            }
            assertFalse(session.focus.moving(60 * MS));
            assertEquals(-1, session.releaseEdge(0, false));
            assertEquals(.9f, session.cameraFrame(.9f, true, 60 * MS));
        }
        session.releaseEdge(0, true);
        assertEquals(-1, session.releaseEdge(0, false));
    }
}
