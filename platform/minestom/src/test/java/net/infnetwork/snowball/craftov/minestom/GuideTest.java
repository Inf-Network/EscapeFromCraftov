package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.HashMap;

import static net.infnetwork.snowball.craftov.minestom.Guide.Step.*;
import static org.junit.jupiter.api.Assertions.*;

final class GuideTest {
    @Test void landingHintDependsOnExtractionRatherThanTheFirstMissingStep() {
        var p = new Profile();
        var guide = Guide.RULES;
        for (int mask = 0; mask < 64; mask++) {
            p.tutorialMask = mask;
            p.guideMuted = false;
            assertEquals((mask & EXTRACT.bit) == 0, guide.needsExitHint(p));
            p.guideMuted = true;
            assertFalse(guide.needsExitHint(p));
            assertEquals(mask, p.tutorialMask);
        }
        assertFalse(p.tutorialDone);
        assertFalse(p.briefed);
        assertEquals(0, p.money);
    }

    @Test void trainingExtractionAndDisabledOrFinishedGuidesSuppressTheHint() {
        var p = new Profile();
        var config = new HashMap<>(ContentTables.CONFIG);
        config.put("tutorial", java.util.Map.of("enabled", false, "briefing", true, "reward", 20000));
        assertFalse(new Guide(config).needsExitHint(p));
        p.tutorialDone = true;
        assertFalse(Guide.RULES.needsExitHint(p));
        p.tutorialDone = false;
        assertTrue(Guide.RULES.record(p, DEPLOY, EXTRACT));
        assertEquals(TERMINAL, Guide.RULES.next(p));
        assertFalse(Guide.RULES.needsExitHint(p));
    }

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
        assertFalse(Guide.RULES.needsExitHint(p));
        assertFalse(Guide.RULES.advance(p, TERMINAL));
    }
}
