package net.infnetwork.snowball.craftov.minestom;

import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

final class StashPageTest {
    @Test void storageGearAndControlsNeverSharePhysicalCells() {
        for (boolean compact : new boolean[]{false, true}) {
            var range = StashPage.of(compact, 100, 0);
            int bar = compact ? 18 : 45;
            var cells = new HashSet<Integer>();
            if (compact) cells.add(StashPage.CATEGORIES);
            else {
                for (int slot = 0; slot < 9; slot++) cells.add(slot);
                cells.addAll(java.util.List.of(16, 17, 26, 34, 35, 43, 44));
            }
            assertTrue(cells.add(range.switchSlot()));
            for (int i = 0; i < range.size(); i++) assertTrue(cells.add(range.cell(i)));
            for (int i = 0; i < 4; i++) assertTrue(cells.add(range.gear(i)));
            assertEquals(bar, cells.size());
            assertTrue(cells.stream().allMatch(i -> i >= 0 && i < bar));
        }
    }

    @Test void everyFilteredIndexSurvivesRoundTripsAndShrinkingListsClampToTheLastPage() {
        for (int count : new int[]{0, 1, 11, 12, 13, 23, 24, 25, 120, 480}) {
            for (int index = 0; index < count; index++) {
                var shortView = StashPage.of(true, count, index);
                var large = StashPage.of(false, count, shortView.anchor());
                assertEquals(index / 12, shortView.page());
                assertEquals(index / 24, large.page());
                assertEquals(shortView, StashPage.of(true, count, large.anchor()));
            }
            for (boolean compact : new boolean[]{false, true}) {
                var last = StashPage.of(compact, count, Integer.MAX_VALUE);
                assertEquals(last.pages() - 1, last.page());
                assertEquals(0, StashPage.of(compact, count, -1).first());
            }
        }
    }
}
