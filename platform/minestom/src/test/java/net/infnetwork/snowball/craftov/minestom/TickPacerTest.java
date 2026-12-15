package net.infnetwork.snowball.craftov.minestom;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class TickPacerTest {
    private static final long MS = 1_000_000L;

    @Test void onlyMacDefaultsToPacingAndLinuxRequiresExplicitOptIn() {
        assertTrue(TickPacer.usePacing("Mac OS X", false, null));
        assertFalse(TickPacer.usePacing("Mac OS X", false, "false"));
        assertFalse(TickPacer.usePacing("Linux", false, null));
        assertFalse(TickPacer.usePacing("Linux", false, "1"));
        assertTrue(TickPacer.usePacing("Linux", false, "true"));
        assertFalse(TickPacer.usePacing("Windows 11", false, "true"));
        assertFalse(TickPacer.usePacing("", false, null));
    }

    @Test void stockOverrideWinsOnBothSupportedSystems() {
        for (String os : List.of("Mac OS X", "Linux")) {
            assertFalse(TickPacer.usePacing(os, true, null));
            assertFalse(TickPacer.usePacing(os, true, "true"));
            assertFalse(TickPacer.usePacing(os, true, "false"));
        }
    }

    private static final class Clock {
        long now;
        long extra;
        boolean early;
        final List<Long> waits = new ArrayList<>();
        long read() {
            // Advance during the short spin too. All assertions use the last observed time.
            long value = now;
            now += 1_000;
            return value;
        }
        void park(long nanos) {
            assertTrue(nanos > 0);
            waits.add(nanos);
            if (!early) now += nanos + extra;
            early = false;
        }
        long observed() { return now - 1_000; }
    }

    @Test void deadlinesStayAbsoluteAcrossEarlyWakesAndChangingWork() {
        Clock clock = new Clock();
        var loop = new TickPacer(20, 5, clock::read, clock::park);
        for (int i = 1; i <= 200; i++) {
            clock.early = i % 3 == 0;
            clock.now += i % 45 * MS;
            loop.awaitNext();
            assertTrue(clock.observed() >= i * 50 * MS);
            assertTrue(clock.observed() - i * 50 * MS < 2_000);
        }
        assertTrue(clock.waits.stream().anyMatch(wait -> wait > 40 * MS));
        assertTrue(clock.waits.stream().anyMatch(wait -> wait < MS));
    }

    @Test void overrunAtTheLimitIsRepaidWithoutDroppingATick() {
        Clock clock = new Clock();
        var loop = new TickPacer(20, 2, clock::read, clock::park);
        clock.now = 150 * MS;
        for (int i = 0; i < 3; i++) loop.awaitNext();
        assertTrue(clock.waits.isEmpty());
        loop.awaitNext();
        assertEquals(200 * MS, clock.observed(), 2_000);
    }

    @Test void excessiveLagRebasesInsteadOfRunningAnUnboundedBurst() {
        Clock clock = new Clock();
        var loop = new TickPacer(20, 2, clock::read, clock::park);
        clock.now = 151 * MS;
        loop.awaitNext();
        assertTrue(clock.waits.isEmpty());
        loop.awaitNext();
        assertEquals(201 * MS, clock.observed(), 2_000);
    }

    @Test void oversleepDoesNotAddDriftAtAcceleratedTestRateOrAcrossClockWrap() {
        Clock clock = new Clock();
        long start = Long.MAX_VALUE - 5 * MS;
        clock.now = start;
        clock.extra = 2 * MS;
        var loop = new TickPacer(100, 5, clock::read, clock::park);
        loop.awaitNext();
        assertTrue(clock.observed() - start > 10 * MS);
        clock.extra = 0;
        loop.awaitNext();
        assertEquals(20 * MS, clock.observed() - start, 2_000);
    }
}
