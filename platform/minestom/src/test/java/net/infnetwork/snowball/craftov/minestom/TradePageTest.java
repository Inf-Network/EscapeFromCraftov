package net.infnetwork.snowball.craftov.minestom;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** Every offered entry must be reachable once, including the cells displaced by controls. */
final class TradePageTest {
    @Test void allItemsAndLettersAreReachableAndNeverShareAControl() {
        for (boolean mail : List.of(true, false)) {
            for (boolean compact : List.of(true, false)) {
                for (int count = 0; count <= 145; count++) {
                    var seen = new ArrayList<Integer>();
                    var first = new TradePage(compact, mail, count, -1);
                    assertEquals(0, first.first());
                    assertEquals(compact ? 12 : mail ? 44 : 42, first.size());
                    for (int i = 0; i < first.pages(); i++) {
                        var page = new TradePage(compact, mail, count, i * first.size());
                        assertEquals(i, page.page());
                        for (int slot : List.of(-1, page.previous(), page.next(), page.toggleSlot(), page.bar(), page.bar() + 9)) {
                            assertEquals(-1, page.index(slot));
                        }
                        for (int slot = 0; slot < page.bar(); slot++) {
                            if (page.index(slot) >= 0) seen.add(page.index(slot));
                        }
                    }
                    assertEquals(IntStream.range(0, count).boxed().toList(), seen);
                    assertEquals(first.pages() - 1, new TradePage(compact, mail, count, count + 50).page());
                }
            }
        }
    }

    @Test void togglesPreserveTheAbsoluteAnchorEvenAcrossUnevenPageBoundaries() {
        for (boolean mail : List.of(true, false)) {
            for (int offset = 0; offset < 130; offset++) {
                var shortPage = new TradePage(true, mail, 130, offset);
                var large = new TradePage(false, mail, 130, shortPage.anchor());
                assertTrue(large.first() <= offset && offset < large.first() + large.size());
                assertEquals(shortPage, new TradePage(true, mail, 130, large.anchor()));
            }
        }
        assertEquals(0, new TradePage(true, true, 12, 12).page());
    }
}
