package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import static net.infnetwork.snowball.craftov.minestom.Guide.Step.*;
import static org.junit.jupiter.api.Assertions.*;

final class GuideTest {
    @Test void skippingMutesButStillPaysOnceInAnyOrder() {
        var p = new Profile();
        var guide = Guide.RULES;
        assertEquals(TERMINAL, guide.next(p));
        assertTrue(guide.advance(p, EXTRACT, DEPLOY));
        assertEquals(24, p.tutorialMask);
        assertTrue(guide.advance(p, TERMINAL, RANGE));
        assertEquals(FOV, guide.next(p));
        p.guideMuted = true;
        assertNull(guide.next(p));
        assertTrue(guide.advance(p, MODULE));
        assertEquals(31, p.tutorialMask);
        assertEquals(0, p.money);
        assertTrue(guide.advance(p, FOV));
        assertTrue(p.tutorialDone);
        assertFalse(guide.advance(p, FOV, EXTRACT));
        assertEquals(20000, p.money);
    }

    @Test void veteranDoesNotRestart() {
        var p = new Profile();
        p.addStat("extracts", 1);
        assertFalse(Guide.RULES.active(p));
        assertFalse(Guide.RULES.advance(p, TERMINAL));
    }
}
