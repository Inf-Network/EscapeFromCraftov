package net.infnetwork.snowball.craftov.minestom.encounter;

import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class ActionCuesTest {
    @Test void fourCornersLeaveTheCenterClearEvenWhenLookingStraightUpOrDown() {
        for (float yaw : List.of(-135f, 0f, 60f, 180f)) {
            for (float pitch : List.of(-90f, -37f, 0f, 42f, 90f)) {
                var eye = new Pos(18.5, 66.6, -52.5, yaw, pitch);
                var center = eye.add(eye.direction().mul(1.6));
                var hit = ActionCues.marks(eye, true);
                assertEquals(4, Arrays.stream(hit).distinct().count());
                for (var point : hit) {
                    assertEquals(Math.sqrt(2) * .056, point.distance(center), 1e-6);
                    assertEquals(0, point.sub(center).asVec().dot(eye.direction()), 1e-6);
                }
                assertEquals(0, hit[0].sub(center).asVec().dot(hit[2].sub(center).asVec()), 1e-6);
            }
        }
    }

    @Test void acceptedActionIsDistinctFromAHit() {
        var eye = new Pos(8.5, 66.62, 4.5);
        var points = ActionCues.marks(eye, false);
        assertEquals(2, points.length);
        assertEquals(.11, points[0].distance(points[1]), 1e-6);
        for (var point : points) assertTrue(point.y() < eye.y());
    }
}
