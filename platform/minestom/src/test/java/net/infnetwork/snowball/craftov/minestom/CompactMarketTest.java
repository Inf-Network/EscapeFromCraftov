package net.infnetwork.snowball.craftov.minestom;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Moving between market sizes keeps a logical entry in view, even when the book shrinks. */
final class CompactMarketTest {
    @Test void everyListEntryIsReachableOnceInBothSizes() {
        for (boolean compact : new boolean[]{false, true}) {
            int capacity = compact ? 9 : 36;
            for (int count : new int[]{0, 1, 9, 10, 18, 35, 36, 37, 72, 73, 120}) {
                int seen = 0;
                for (int page = 0; page < Math.max(1, Math.ceilDiv(count, capacity)); page++) {
                    var slice = MarketMenu.Slice.of(count, page * capacity, compact);
                    assertEquals(capacity, slice.capacity());
                    assertEquals(seen, slice.start());
                    assertEquals(Math.max(1, Math.ceilDiv(count, capacity)), slice.pages());
                    seen += Math.min(capacity, count - seen);
                }
                assertEquals(count, seen);
            }
        }
    }

    @Test void compactTitlesKeepThePageNumberWithoutSplittingSurrogatePairs() {
        var slice = MarketMenu.Slice.of(37, 36, true);
        var title = MarketMenu.compactTitle("交易行 · " + "🧭".repeat(15), slice);
        assertTrue(title.endsWith("…  5/5"));
        assertTrue(title.codePoints().noneMatch(c -> c >= 0xd800 && c <= 0xdfff));
        assertEquals("交易行 · 全部  5/5", MarketMenu.compactTitle("交易行 · 全部", slice));
    }

    @Test void switchingKeepsTheAnchorAndClampsAfterRemoval() {
        for (int anchor = 0; anchor < 120; anchor++) {
            for (boolean compact : new boolean[]{true, false}) {
                var slice = MarketMenu.Slice.of(120, anchor, compact);
                assertTrue(slice.start() <= anchor && anchor < slice.start() + slice.capacity());
            }
        }
        assertEquals(36, MarketMenu.Slice.of(60, 54, false).start());
        assertEquals(54, MarketMenu.Slice.of(60, 54, true).start());
        assertEquals(27, MarketMenu.Slice.of(36, 36, true).start());
        assertEquals(0, MarketMenu.Slice.of(0, 99, false).start());
    }
}
