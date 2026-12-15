package net.infnetwork.snowball.craftov.minestom.encounter;

import net.minestom.server.collision.BoundingBox;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class InteractionViewTest {
    @Test void eyeRayUsesTheNearFaceRatherThanTheEntityOrigin() {
        var view = new InteractionView(new Pos(0, 1, 0, 0, 0));
        var large = new BoundingBox(2, 2, 2);
        var thin = new BoundingBox(.4, 2, .4);
        assertEquals(1.5, view.entry(new Pos(0, 0, 2.5), large), 1e-6);
        assertEquals(1.8, view.entry(new Pos(0, 0, 2), thin), 1e-6);
        assertEquals(3, view.entry(new Pos(0, 0, 4), large), 1e-6);
        for (var miss : new Pos[]{new Pos(0, 0, -2), new Pos(2, 0, 2), new Pos(0, 0, 4.1), new Pos(0, 2, 1)}) {
            assertFalse(Double.isFinite(view.entry(miss, large)));
        }
    }
}
