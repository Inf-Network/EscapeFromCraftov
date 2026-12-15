package net.infnetwork.snowball.craftov.client;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class CrateRevealTest {
    private static final Identifier ACTIVE = Identifier.parse("craftov_enhancement:ui/search_active");
    private static final Identifier HIDDEN = Identifier.parse("craftov_enhancement:ui/search_hidden");
    private static final Identifier ALL = Identifier.parse("craftov_enhancement:ui/info_take_all");
    private static final Identifier TAPE = Identifier.parse("craftov_enhancement:tape");
    private static final Identifier GOLD = Identifier.parse("craftov:gold_bar");
    private static final Identifier FALLBACK = Identifier.parse("minecraft:copper_ingot");
    private static final long SESSION = 7;
    private static final long MS = 1_000_000L;

    private static CrateReveal searching(int size, int button, int slot) {
        var page = new CrateReveal(size, SESSION);
        page.receive(slot, ACTIVE, false, 0);
        page.receive(button, ALL, false, 0);
        assertTrue(page.visible(SESSION, ALL, ACTIVE));
        return page;
    }

    @Test void oneToSixRowsAndBothPagedMenusAcceptPackedBundledAndFallbackLoot() {
        for (int size : List.of(9, 18, 27, 36, 45, 54)) {
            for (var loot : List.of(TAPE, GOLD, FALLBACK)) {
                var page = searching(size, size - 1, size - 2);
                page.receive(size - 2, loot, true, 100 * MS);
                assertEquals(0xFF39F5FF, page.color(size - 2, loot, 100 * MS));
            }
        }
        for (int size : List.of(27, 54)) {
            var page = searching(size, size - 5, size - 10);
            page.receive(size - 10, GOLD, true, 0);
            assertNotEquals(0, page.color(size - 10, GOLD, 0));
            // The previous/next controls and the player's inventory are outside the search grid.
            for (int i : List.of(size - 9, size - 1, size, size + 35, -1)) {
                page.receive(i, ACTIVE, false, 0);
                page.visible(SESSION, ALL, ACTIVE);
                page.receive(i, TAPE, true, 0);
                if (i >= 0 && i < size) assertEquals(0, page.color(i, TAPE, 0));
            }
        }
    }

    @Test void consecutiveRevealsFadeIndependentlyAndFullResyncDoesNotRestartEither() {
        var page = searching(27, 22, 0);
        page.receive(0, TAPE, true, 0);
        page.receive(1, ACTIVE, false, 0);
        page.receive(22, ALL, false, 0);
        assertTrue(page.visible(SESSION, ALL, ACTIVE));
        page.receive(0, TAPE, true, 350 * MS);
        page.receive(1, TAPE, true, 350 * MS);
        page.receive(22, ALL, false, 350 * MS);
        assertEquals(0x8039F5FF, page.color(0, TAPE, 350 * MS));
        assertEquals(0xFF39F5FF, page.color(1, TAPE, 350 * MS));
        assertEquals(0x0139F5FF, page.color(0, TAPE, 700 * MS - 1));
        assertEquals(0, page.color(0, TAPE, 700 * MS));
        assertEquals(0x8039F5FF, page.color(1, TAPE, 700 * MS));
        assertEquals(0, page.color(1, TAPE, 1050 * MS));
    }

    @Test void nextClockArrivingFirstDoesNotMoveTheMarkOrArmAnUnseenSlot() {
        var page = searching(27, 22, 2);
        page.receive(3, ACTIVE, false, 0);
        page.receive(2, GOLD, true, 1);
        assertEquals(0xFF39F5FF, page.color(2, GOLD, 1));
        assertEquals(0, page.color(3, ACTIVE, 1));
        page.receive(3, TAPE, true, 2);
        assertEquals(0, page.color(3, TAPE, 2));
    }

    @Test void firstFrameNewPageAndReopenedWindowNeverInheritAnActiveCell() {
        var previous = searching(27, 22, 0);
        for (int i = 0; i < 2; i++) {
            var page = new CrateReveal(27, SESSION);
            page.receive(0, TAPE, true, 0);
            page.receive(1, ACTIVE, false, 0);
            page.receive(22, ALL, false, 0);
            page.receive(1, GOLD, true, 1); // the clock was never drawn
            assertTrue(page.visible(SESSION, ALL, null));
            assertEquals(0, page.color(0, TAPE, 2));
            assertEquals(0, page.color(1, GOLD, 2));
        }
        previous.receive(0, GOLD, true, 3);
        assertNotEquals(0, previous.color(0, GOLD, 3));
    }

    @Test void confirmationAndExactButtonMustBePresentWhenTheClockIsSeenAndWhenDrawing() {
        for (long session : List.of(-1L, SESSION + 1)) {
            var page = searching(9, 8, 0);
            assertFalse(page.visible(session, ALL, ACTIVE));
            page.receive(0, TAPE, true, 0);
            assertEquals(0, page.color(0, TAPE, 0));
        }
        var page = new CrateReveal(9, SESSION);
        page.receive(0, ACTIVE, false, 0);
        page.receive(9, ALL, false, 0);
        page.receive(8, Identifier.parse("craftov:ui/info_take_all"), false, 0);
        assertFalse(page.visible(SESSION, ALL, ACTIVE));
        page.receive(0, GOLD, true, 1);
        page.receive(8, ALL, false, 1);
        assertTrue(page.visible(SESSION, ALL, null));
        assertEquals(0, page.color(0, GOLD, 1));
        page = searching(9, 8, 0);
        page.receive(0, TAPE, true, 1);
        assertFalse(page.visible(SESSION + 1, ALL, null));
        assertFalse(page.visible(SESSION, null, null));
        page.receive(8, null, false, 2);
        page.receive(8, ALL, false, 3);
        assertEquals(0, page.color(0, TAPE, 3));
    }

    @Test void predictedMovementHiddenCellsAndReplacementsAreNeverReveals() {
        var page = searching(9, 8, 0);
        // Local prediction can put paper in the clock's slot, or move that clock elsewhere.
        page.visible(SESSION, ALL, TAPE);
        assertEquals(0, page.color(0, TAPE, 0));
        page.receive(1, HIDDEN, false, 0);
        page.receive(1, TAPE, true, 1);
        assertEquals(0, page.color(1, TAPE, 1));
        page.receive(2, Identifier.parse("craftov:ui/search_active"), false, 0);
        page.visible(SESSION, ALL, ACTIVE);
        page.receive(2, TAPE, true, 1);
        assertEquals(0, page.color(2, TAPE, 1));
        for (var other : List.of(HIDDEN, ALL, Identifier.parse("craftov:ui/arrow_left"))) {
            page = searching(9, 8, 0);
            page.receive(0, other, true, 1);
            assertEquals(0, page.color(0, other, 1));
            page.receive(0, TAPE, true, 2);
            assertEquals(0, page.color(0, TAPE, 2));
        }
        page = searching(9, 8, 0);
        page.receive(0, TAPE, false, 1);
        assertEquals(0, page.color(0, TAPE, 1));
        page = searching(9, 8, 0);
        page.receive(0, null, false, 1);
        page.receive(0, TAPE, true, 2);
        assertEquals(0, page.color(0, TAPE, 2));
    }

    @Test void aMarkerCannotFollowOrReappearAfterMovingTheItem() {
        var page = searching(9, 8, 0);
        page.receive(0, TAPE, true, 0);
        assertNotEquals(0, page.color(0, TAPE, 0));
        assertEquals(0, page.color(0, GOLD, 1));
        page.receive(1, TAPE, true, 2);
        page.receive(0, TAPE, true, 3);
        assertEquals(0, page.color(1, TAPE, 3));
        assertEquals(0, page.color(0, TAPE, 3));
    }

    @Test void fourPixelCornersStayOnePixelOutsideTheIconWithNoDoubleBlending() {
        record Pixel(int x, int y) {}
        var expected = new HashSet<Pixel>();
        for (int edge : List.of(-1, 16)) {
            for (int along : List.of(-1, 0, 1, 2, 13, 14, 15, 16)) {
                expected.add(new Pixel(edge, along));
                expected.add(new Pixel(along, edge));
            }
        }
        for (var origin : List.of(new Pixel(8, 18), new Pixel(152, 108), new Pixel(301, -3))) {
            var actual = new HashSet<Pixel>();
            CrateReveal.corners((left, top, right, bottom, color) -> {
                assertEquals(0x8039F5FF, color);
                for (int x = left; x < right; x++) for (int y = top; y < bottom; y++) {
                    assertTrue(actual.add(new Pixel(x - origin.x, y - origin.y)));
                }
            }, origin.x, origin.y, 0x8039F5FF);
            assertEquals(expected, actual);
        }
    }
}
