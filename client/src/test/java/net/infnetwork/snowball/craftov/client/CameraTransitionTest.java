package net.infnetwork.snowball.craftov.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The rendered view should track the local camera, not the age of the last server packet. */
final class CameraTransitionTest {
    private static InfSession playing() {
        var session = new InfSession();
        assertTrue(session.hello(1));
        session.state(2);
        return session;
    }

    @Test void ignoreUnconfirmedSamplesAndForgetPriorBackend() {
        var session = new InfSession();
        session.cameraTick(.6f, true, 1);
        assertEquals(.9f, session.cameraFrame(.9f, true, 2));
        session.hello(1);
        session.cameraTick(.6f, true, 3);
        session.state(0);
        assertEquals(.8f, session.cameraFrame(.8f, true, 4));
        session.cameraTick(.6f, true, 5);
        assertEquals(.6f, session.cameraFrame(.8f, true, 6));
        session.state(4);
        session.state(2);
        assertEquals(.85f, session.cameraFrame(.85f, true, 7));
        session.cameraTick(.6f, true, 8);
        session.hello(1);
        session.state(0);
        assertEquals(.95f, session.cameraFrame(.95f, true, 9));
    }

    @Test void noExtraTickFilterAtThirtyThroughTwoHundredFortyFramesPerSecond() {
        for (int fps : new int[]{30, 60, 120, 240}) {
            var session = playing();
            session.cameraTick(1, true, 1);
            session.cameraTick(.6f, true, 50_000_001);
            float last = 1;
            for (int frame = 0; frame <= fps/10; frame++) {
                long elapsed = Math.round(frame * 1e9 / fps);
                long now = 50_000_001L + elapsed;
                if (elapsed >= 50_000_000) session.cameraTick(.6f, true, now);
                // Give the renderer a deliberately lagging vanilla sample.
                float shown = session.cameraFrame(.94f, true, now);
                double t = elapsed * 66e-9;
                assertEquals(.6 + .4 * (1 + t) * Math.exp(-t), shown, 1e-5);
                assertTrue(.6f <= shown && shown <= last);
                assertEquals(shown, session.cameraFrame(.8f, true, now));
                last = shown;
            }
        }
    }

    @Test void lateFrameNeverBackdatesTheNewTarget() {
        var session = playing();
        session.cameraTick(1, true, 1);
        session.cameraTick(.5f, true, 100_000_001);
        assertEquals(1f, session.cameraFrame(.8f, true, 100_000_001));
        assertTrue(session.cameraFrame(.8f, true, 101_000_001) > .998f);
        float turning = session.cameraFrame(.8f, true, 118_000_001);
        session.cameraTick(1, true, 118_000_001);
        assertEquals(turning, session.cameraFrame(.7f, true, 118_000_001));
        assertTrue(session.cameraFrame(.7f, true, 130_000_001) > turning);
    }

    @Test void accessibilityThirdPersonSpectatingAndStaleSamplesUseVanilla() {
        var session = playing();
        session.cameraTick(.5f, true, 1);
        assertEquals(1f, session.cameraFrame(1, false, 2));
        assertEquals(.9f, session.cameraFrame(.9f, true, 3));
        session.cameraTick(.55f, false, 4);
        assertEquals(.9f, session.cameraFrame(.9f, true, 5));
        session.cameraTick(.5f, true, 6);
        assertEquals(.87f, session.cameraFrame(.87f, true, 300_000_007));
        session.cameraTick(.75f, true, 400_000_000);
        assertEquals(.75f, session.cameraFrame(.83f, true, 400_000_001));
        assertEquals(.9f, session.cameraFrame(.9f, true, 399_999_999));
    }

    @Test void playerOrWorldReplacementNeedsAFreshSampleEvenWithoutARenderFrame() {
        for (boolean sameLevel : new boolean[]{false, true}) {
            var session = playing();
            var player = new Object();
            var level = new Object();
            assertTrue(session.cameraOwner(player, level, true));
            session.cameraTick(.6f, true, 1);
            assertTrue(session.cameraOwner(player, level, true));
            assertEquals(.6f, session.cameraFrame(1, true, 2));
            session.cameraTick(.95f, true, 3);
            assertTrue(session.cameraOwner(sameLevel ? new Object() : player, sameLevel ? level : new Object(), true));
            assertEquals(1, session.cameraFrame(1, true, 4));
            session.cameraTick(.76f, true, 5);
            assertEquals(.76f, session.cameraFrame(1, true, 6));
        }
    }

    @Test void temporaryNonPlayerCameraInvalidatesEvenWhenNoFovIsRendered() {
        var session = playing();
        var player = new Object();
        var level = new Object();
        assertTrue(session.cameraOwner(player, level, true));
        session.cameraTick(.6f, true, 1);
        assertFalse(session.cameraOwner(player, level, false));
        assertTrue(session.cameraOwner(player, level, true));
        assertEquals(1, session.cameraFrame(1, true, 2));
        assertFalse(session.cameraOwner(null, level, true));
        assertFalse(session.cameraOwner(player, null, true));
        session.reset();
        assertFalse(session.cameraOwner(player, level, true));
    }

    @Test void extremeTargetsRespectVanillaBoundsAndNonfiniteTargetsExpire() {
        var session = playing();
        session.cameraTick(20f, true, 1);
        assertEquals(1.5f, session.cameraFrame(1f, true, 2));
        session.cameraTick(Float.NaN, true, 3);
        assertEquals(1.12f, session.cameraFrame(1.12f, true, 4));
        session.cameraTick(-4f, true, 5);
        assertEquals(.1f, session.cameraFrame(1f, true, 6));
    }
}
