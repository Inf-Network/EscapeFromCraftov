package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Only the ordinary stash withdrawal owns both ends of a partial top-up. */
final class StashPartialTest {
    private static final LootCatalog ITEMS = new LootCatalog();

    private static Profile full(int held, int stored) {
        var p = new Profile(UUID.randomUUID(), "Partial");
        p.loadout.put(3, new ItemRecord("screws", held));
        for (int i = 4; i <= 7; i++) p.loadout.put(i, new ItemRecord("tape", 5));
        p.stash.add(new ItemRecord("screws", stored));
        return p;
    }

    @Test void oneFreeUnitMovesExactlyOneAndASecondClickCannotSpendMore() {
        var p = full(4, 5);
        var cargo = new Cargo(ITEMS, p, false);
        var old = cargo.stash().getFirst();
        assertTrue(cargo.withdraw(0, false));
        assertEquals(5, cargo.at(3).amount);
        assertEquals(4, cargo.stash().getFirst().amount);
        assertEquals(5, old.amount);
        assertNotSame(old, cargo.stash().getFirst());
        assertFalse(cargo.withdraw(0, false));
        cargo.saveLobby(p);
        assertEquals(9, p.loadout.get(3).amount + p.stash.getFirst().amount);
    }

    @Test void everyPocketShortfallConservesNormalAndLegacyQuantities() {
        for (int held = 1; held <= 5; held++) {
            for (int stock : List.of(1, 2, 4, 5, 12)) {
                var cargo = new Cargo(ITEMS, full(held, stock), false);
                int moved = Math.min(5 - held, stock);
                assertEquals(moved > 0, cargo.withdraw(0, true));
                assertEquals(held + moved, cargo.at(3).amount);
                if (stock == moved) assertTrue(cargo.stash().isEmpty());
                else assertEquals(stock - moved, cargo.stash().getFirst().amount);
            }
        }
    }

    @Test void topUpSeveralCellsBeforeUsingAnEmptyCellAndKeepTheOriginalIndex() {
        var p = full(3, 5);
        p.loadout.put(7, new ItemRecord("screws", 4));
        p.stash.addFirst(new ItemRecord("battery", 1));
        p.stash.add(new ItemRecord("screws", 5));
        var cargo = new Cargo(ITEMS, p, false);
        var other = cargo.stash().getLast();
        assertTrue(cargo.withdraw(1, false));
        assertEquals(5, cargo.at(3).amount);
        assertEquals(5, cargo.at(7).amount);
        assertEquals(2, cargo.stash().get(1).amount);
        assertSame(other, cargo.stash().getLast());
        assertTrue(cargo.consume(6, cargo.at(6), 5));
        assertTrue(cargo.withdraw(1, false));
        assertEquals(2, cargo.at(6).amount);
        assertSame(other, cargo.stash().get(1));
    }

    @Test void oldOverstackStopsAtOneLegalStackEvenWithSpareRoom() {
        var p = full(4, 12);
        p.loadout.remove(7);
        var cargo = new Cargo(ITEMS, p, false);
        assertTrue(cargo.withdraw(0, false));
        assertEquals(5, cargo.at(3).amount);
        assertEquals(4, cargo.at(7).amount);
        assertEquals(7, cargo.stash().getFirst().amount);
    }

    @Test void skipAnIncompatibleTargetAndKeepNumberedRecordsWhole() {
        var p = full(4, 5);
        p.loadout.get(3).uid = "untouched";
        p.loadout.put(4, new ItemRecord("screws", 3));
        var cargo = new Cargo(ITEMS, p, false);
        var bound = cargo.at(3);
        assertTrue(cargo.withdraw(0, false));
        assertSame(bound, cargo.at(3));
        assertEquals(4, bound.amount);
        assertEquals(5, cargo.at(4).amount);
        assertEquals(3, cargo.stash().getFirst().amount);
        var unique = cargo.stash().getFirst();
        unique.uid = "whole";
        assertFalse(cargo.withdraw(0, false));
        assertTrue(cargo.consume(7, cargo.at(7), 5));
        assertTrue(cargo.withdraw(0, false));
        assertEquals("whole", cargo.at(7).uid);
        assertEquals(3, cargo.at(7).amount);
        assertTrue(cargo.stash().isEmpty());
    }

    @Test void protectedStacksAndOtherReceiversKeepTheirOriginalRules() {
        for (var mark : List.<Consumer<ItemRecord>>of(item -> item.uid = "unique", item -> item.dura = 1.0,
                item -> item.extraJson = "{\"future\":1}", item -> item.kit = true, item -> item.test = true,
                item -> item.contents = List.of(new ItemRecord("tape", 1)), item -> item.insured = "tag")) {
            var cargo = new Cargo(ITEMS, full(4, 5), false);
            var source = cargo.stash().getFirst();
            mark.accept(source);
            mark.accept(cargo.at(3));
            assertFalse(cargo.withdraw(0, false));
            assertSame(source, cargo.stash().getFirst());
            assertEquals(5, source.amount);
            assertEquals(4, cargo.at(3).amount);
        }
        var p = full(4, 5);
        p.stashCapacity = 1;
        var cargo = new Cargo(ITEMS, p, false);
        assertFalse(cargo.accept(new ItemRecord("screws", 5), -1));
        assertFalse(cargo.deliver(new ItemRecord("screws", 5)));
        assertEquals(4, cargo.at(3).amount);
        assertFalse(new Cargo(ITEMS, p, true).withdraw(0, false));
    }
}
