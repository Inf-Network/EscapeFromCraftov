package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ArrivalSceneTest {
    @Test void viewsDescendWithoutAHeadingJumpOrOvershootingTheSpawn() {
        var end = new Pos(13.5, 65, 95.5, 179, 0);
        for (var high : new Pos[]{new Pos(60, 112, 70), end, end.add(.5, 200, 60), end.add(-.5, -10, 60)}) {
            var path = ArrivalScene.Path.approach(high, end);
            var previous = path.frame(-1);
            assertTrue(previous.y() > end.y() && previous.y() <= end.y() + 58);
            for (long tick = 1; tick <= ArrivalScene.LAND; ++tick) {
                var next = path.frame(tick);
                assertTrue(next.y() >= end.y() && next.y() <= previous.y());
                assertTrue(Math.hypot(next.x() - end.x(), next.z() - end.z()) <= 22.00001);
                assertTrue(Double.isFinite(next.pitch()) && Math.abs(next.pitch()) <= 90);
                assertTrue(Math.abs(Math.IEEEremainder(next.yaw() - previous.yaw(), 360)) < 3);
                previous = next;
            }
            assertEquals(end, path.frame(ArrivalScene.DURATION));
            assertEquals(end, path.frame(Long.MAX_VALUE));
        }
    }

    @Test void aFailedPresentationCleanupDoesNotCancelTheNextRestore() {
        boolean[] restored = {false};
        ArrivalScene.cleanup(() -> { throw new IllegalStateException("closed viewer"); });
        ArrivalScene.cleanup(() -> restored[0] = true);
        assertTrue(restored[0]);
    }
}
