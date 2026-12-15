package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Partial pickups use the actual carry capacity and never expose timed records early. */
final class ProgressiveLootTest {
    private static final LootCatalog CATALOG = new LootCatalog();

    @Test void readingThePromptNeverStartsAClockOrRollsContents() {
        var rolls = new java.util.concurrent.atomic.AtomicInteger();
        var box = new Crate(() -> {
            rolls.incrementAndGet();
            return List.of(new ItemRecord("screws", 1));
        });
        assertFalse(box.searched());
        assertFalse(box.searched());
        assertEquals(0, rolls.get());
        var clock = box.clock(CATALOG, "crate");
        assertFalse(box.searched());
        for (int t = 1; !clock.ready(); t++) clock.advance(t, null);
        assertTrue(box.searched());
        assertEquals(1, rolls.get());
        assertTrue(box.view(null, "crate", 0, new Random(1), 40).firstDisplay());
    }

    @Test void onlyTheRevealedPrefixIsSelectableAndStaleClicksNeverFollowAShift() {
        var box = new Crate(() -> List.of(new ItemRecord("screws", 4), new ItemRecord("master_chip", 1)));
        var clock = box.clock(CATALOG, "crate");
        var empty = box.preview(null, v -> true);
        assertEquals(2, empty.hidden());
        assertTrue(empty.items().isEmpty());
        int tick = 0;
        while (clock.revealed() == 0) assertFalse(clock.advance(++tick, null));
        assertNull(box.preview(null, view -> {
            assertEquals(0, view.collect(0, true, item -> fail()));
            return false;
        }));
        var first = box.preview(null, v -> true);
        var other = box.preview(null, v -> true);
        assertTrue(first.firstDisplay());
        assertFalse(other.firstDisplay());
        assertEquals(1, first.hidden());
        assertEquals(1, first.items().size());
        assertEquals(0, first.collect(1, false, item -> fail()));
        assertEquals(1, first.collect(0, true, item -> item.amount));
        assertEquals(0, other.collect(0, false, item -> fail()));
        assertTrue(box.preview(null, v -> true).items().isEmpty());
        assertEquals(1, clock.hidden());
        assertEquals(0, clock.revealed());
        while (!clock.ready()) clock.advance(++tick, null);
        assertNull(box.preview(null, v -> fail()));
        var complete = box.view(null, "crate", 0, new Random(1), tick);
        assertFalse(complete.firstDisplay());
        assertEquals("master_chip", complete.items().getFirst().id);
        assertFalse(box.view(null, "crate", 0, new Random(1), tick).firstDisplay());
    }

    @Test void oneFreeUnitLeavesAnIndependentRemainderAndNoRoomDoesNotAdvanceRevision() {
        var profile = new Profile(UUID.randomUUID(), "Partial");
        for (int i = 3; i < 8; i++) profile.loadout.put(i, new ItemRecord("screws", i == 3 ? 4 : 5));
        var bag = new Cargo(CATALOG, profile, true);
        var box = new Crate(() -> List.of(new ItemRecord("screws", 3)));
        var view = box.view(null, "crate", 0, new Random(2), 0);
        assertEquals(1, view.collect(0, false, item -> bag.pickUp(item, 0)));
        assertEquals(5, bag.at(3).amount);
        assertEquals(2, box.search().getFirst().amount);
        assertEquals(3, view.items().getFirst().amount);
        assertTrue(view.stale());
        var next = box.view(null, "crate", 0, new Random(2), 0);
        assertEquals(0, next.collect(0, false, item -> bag.pickUp(item, 0)));
        assertFalse(next.stale());
        assertEquals(2, box.search().getFirst().amount);
        var single = new ItemRecord("screws", 2);
        single.uid = "single-record";
        profile.loadout.get(3).amount = 4;
        var onlyOneUnit = new Cargo(CATALOG, profile, true);
        assertEquals(0, onlyOneUnit.pickUp(single, 0));
        assertEquals(4, onlyOneUnit.at(3).amount);
    }

    @Test void collectAllPreservesOrderAndSkipsUnmovableEntries() {
        var box = new Crate(() -> List.of(new ItemRecord("screws", 4), new ItemRecord("tea", 1),
                new ItemRecord("tape", 2), new ItemRecord("bandage", 1)));
        var view = box.view(null, "crate", 0, new Random(1), 0);
        var visited = new ArrayList<String>();
        assertEquals(3, view.collect(0, true, item -> {
            visited.add(item.id);
            return switch (item.id) { case "screws" -> 2; case "tea" -> 0; default -> item.amount; };
        }));
        assertEquals(List.of("screws", "tea", "tape", "bandage"), visited);
        assertEquals(List.of("screws", "tea"), box.search().stream().map(item -> item.id).toList());
        assertEquals(2, box.search().getFirst().amount);
        assertEquals(0, view.collect(0, true, item -> fail()));
    }
}
