package net.infnetwork.snowball.craftov.minestom.hud;

import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

final class ReticleTest {
    private static Component render(Reticle icon) {
        var layer = new OverlayAtlas();
        icon.draw(layer);
        return layer.build();
    }

    @Test void everyOriginalSpacingAndTheInteractionDotHaveDifferentArtwork() {
        var images = new HashSet<Component>();
        for (int pixels : new int[]{3, 4, 5, 6, 7, 8, 10, 12, 14, 16, 19, 22, 26, 30, 35, 40}) {
            assertTrue(images.add(render(Reticle.nearest(pixels))));
        }
        assertTrue(images.add(render(Reticle.DOT)));
        assertTrue(images.add(render(Reticle.HIDDEN)));
        assertSame(Reticle.nearest(8), Reticle.nearest(9));
        assertSame(Reticle.nearest(40), Reticle.nearest(120));
    }

    @Test void movementAndConfirmedInputSettleWithoutCarryingOverToAnotherHand() {
        var motion = new Reticle.Motion(8, 8);
        var idle = motion.frame(100, false, false, false, false, true);
        assertSame(Reticle.nearest(8), idle);
        assertNotSame(idle, motion.frame(101, false, false, false, true, true));
        assertNotSame(idle, motion.frame(102, false, false, false, false, false));
        assertNotSame(idle, motion.frame(103, false, true, false, false, true));
        assertNotSame(idle, motion.frame(104, false, true, true, false, true));
        for (int t = 105; t <= 110; t++) motion.frame(t, false, false, false, false, true);
        assertSame(idle, motion.frame(111, false, false, false, false, true));
        motion.confirm(111);
        assertNotSame(idle, motion.frame(112, false, false, false, false, true));
        motion.confirm(113);
        assertSame(Reticle.FOCUSED, motion.frame(114, true, false, false, false, true));
        assertSame(idle, new Reticle.Motion(8, 8).frame(114, false, false, false, false, true));
        assertSame(idle, motion.frame(130, false, false, false, false, true));
    }
}
