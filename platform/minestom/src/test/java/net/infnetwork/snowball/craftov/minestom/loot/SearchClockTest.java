package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class SearchClockTest {
    @Test void aSharedSearchPausesWithoutViewersAndNeverStacks() {
        var clock = new SearchClock(600, 900);
        for (int i = 1; i <= 10; i++) {
            assertFalse(clock.advance(i, Operator.RECON));
            assertFalse(clock.advance(i, Operator.RECON));
        }
        assertEquals("搜索中 · 1/2", clock.status());
        for (int i = 501; i < 518; i++) assertFalse(clock.advance(i, Operator.MEDIC));
        assertTrue(clock.advance(518, Operator.MEDIC));
        assertTrue(clock.advance(519, null));
    }

    @Test void reopeningKeepsProgressAndTheSameRoll() {
        var rolls = new AtomicInteger();
        var crate = new Crate(() -> {
            rolls.incrementAndGet();
            return List.of(new ItemRecord("master_chip", 1));
        });
        var catalog = new LootCatalog();
        var clock = crate.clock(catalog, "crate");
        assertSame(clock, crate.clock(catalog, "crate"));
        assertEquals(1, rolls.get());
        assertEquals(3600, catalog.searchTime(crate.search().getFirst()));
        for (int i = 1; i < 60; i++) assertFalse(clock.advance(i, Operator.RECON));
        assertTrue(clock.advance(60, Operator.RECON));
        assertEquals(1, rolls.get());
        assertTrue(new Crate(List::of).clock(catalog, "test_valuables").ready());
    }
}
