package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class RivalLootTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final Random random = new Random(21);
    private final Profile.Luck luck = new Profile.Luck();

    private PersonalLuck player() {
        luck.jackpots.put("master_chip", 1000);
        return new PersonalLuck(CATALOG, UUID.randomUUID(), "raid", "NORMAL", 0, luck);
    }

    @Test void ranksWholeStacksWithStableTiesWithoutReorderingTheRemainingSearch() {
        var rolls = new AtomicInteger();
        var items = List.of(new ItemRecord("tape", 1), new ItemRecord("screws", 5), new ItemRecord("lighter", 1),
                new ItemRecord("master_chip", 1), new ItemRecord("tape", 1), new ItemRecord("tape", 1));
        var box = new Crate(() -> { rolls.incrementAndGet(); return items; });
        assertFalse(box.depleted());
        assertEquals(0, rolls.get());
        var clock = box.clock(CATALOG, "crate");
        for (int i = 1; i <= CATALOG.searchTime(items.get(0)) * 2 / 50 + 2; i++) clock.advance(i, null);
        assertEquals("搜索中 · 2/6", clock.status());
        assertEquals(List.of(items.get(3), items.get(1), items.get(0)), box.takeBest(CATALOG));
        assertEquals(List.of(items.get(2), items.get(4), items.get(5)), box.search());
        assertEquals("搜索中 · 0/3", clock.status());
        int remaining = 3 * CATALOG.searchTime(items.get(2)) / 50 - 2;
        for (int i = 1; i < remaining; i++) assertFalse(clock.advance(100 + i, null));
        assertTrue(clock.advance(100 + remaining, null));
        var owner = player();
        var first = box.view(owner, "crate", 0, random, 100);
        assertTrue(first.firstDisplay());
        assertEquals(1, owner.searches());
        assertEquals("master_chip", first.items().getLast().id);
        assertEquals(1, rolls.get());
    }

    @Test void staleMenuCannotTakeShiftedItemsAndThePrivateAwardSurvives() {
        var items = List.of(new ItemRecord("tea", 1), new ItemRecord("screws", 1),
                new ItemRecord("tape", 2), new ItemRecord("lighter", 1));
        var box = new Crate(() -> items);
        var owner = player();
        var first = box.view(owner, "crate", 0, random, 100);
        var award = first.items().getLast();
        assertTrue(first.transfer(2, stack -> true));
        var second = box.view(owner, "crate", 0, random, 101);
        assertEquals(List.of(items.get(1), items.get(3), items.get(0)), box.takeBest(CATALOG));
        assertFalse(second.transfer(0, stack -> fail()));
        assertTrue(box.takeBest(CATALOG).isEmpty());
        assertTrue(box.depleted());
        var refreshed = box.view(owner, "crate", 0, random, 102);
        assertEquals(List.of(award), refreshed.items());
        assertTrue(refreshed.transfer(0, stack -> stack == award));
        assertFalse(refreshed.transfer(0, stack -> fail()));
        assertEquals(1, owner.searches());
    }

    @Test void strippedCrateIsNotANaturallyEmptyRollAndNeverGrantsPity() {
        var owner = player();
        var box = new Crate(() -> List.of(new ItemRecord("master_chip", 1)));
        assertEquals(1, box.takeBest(CATALOG).size());
        var empty = box.view(owner, "crate", 0, random, 100);
        assertTrue(empty.items().isEmpty());
        assertFalse(empty.firstDisplay());
        assertEquals(0, owner.searches());
        assertEquals("master_chip", new Crate(List::of).view(owner, "crate", 0, random, 101).items().getFirst().id);
    }
}
