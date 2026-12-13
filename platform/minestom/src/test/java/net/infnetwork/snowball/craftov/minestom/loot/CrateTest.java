package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

final class CrateTest {
    @Test void twoSearchersCannotTakeTheSameSlotOrTheNextItemAfterItMoves() {
        var rolls = new AtomicInteger();
        var box = new Crate(() -> {
            rolls.incrementAndGet();
            return List.of(new ItemRecord("tea", 1), new ItemRecord("clock", 1));
        });
        var first = new ArrayList<ItemRecord>();
        var second = new ArrayList<ItemRecord>();
        var displayed = box.search();
        int revision = box.revision();
        assertEquals(2, box.search().size());
        assertTrue(box.take(revision, 0, first));
        assertFalse(box.take(revision, 0, second));
        assertEquals(2, displayed.size());
        assertTrue(second.isEmpty());
        assertTrue(box.take(box.revision(), 0, second));
        assertEquals("tea", first.getFirst().id);
        assertEquals("clock", second.getFirst().id);
        assertFalse(box.take(box.revision(), 0, second));
        assertTrue(box.search().isEmpty());
        assertEquals(1, rolls.get());
    }
}
