package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class CrateKeysTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final Profile player = new Profile(UUID.randomUUID(), "Picker");
    private final LootPickups pickups = new LootPickups();
    private final List<LootPickups.Find> finds = new ArrayList<>();

    private Cargo bag() { return new Cargo(CATALOG, player, true); }
    private Crate.View open(Crate box) { return box.view(null, "crate", 0, new Random(1), 1); }
    private CrateKeys keys(Cargo bag, Crate box) {
        return new CrateKeys(bag, new SharedDeposit(box, 1).snapshot(bag));
    }

    private int take(Crate box, Cargo bag, int key) {
        return keys(bag, box).take(box, open(box), 0, key, pickups, finds::addAll);
    }

    @Test void onlyRequestedLegalCellIsUsedAndPersonalDataIsNeverSplit() {
        var item = new ItemRecord("tape", 1);
        item.uid = "first";
        item.extraJson = "{\"legacy\":7}";
        var box = new Crate(() -> List.of(item));
        var bag = bag();
        for (int key : new int[]{-1, 0, 1, 2, 8, 9, 40}) assertEquals(0, take(box, bag, key));
        assertEquals(0, box.revision());
        assertEquals(1, take(box, bag, 7));
        assertEquals(1, bag.used());
        assertNotSame(item, bag.at(7));
        assertEquals(item.extraJson, bag.at(7).extraJson);
        assertEquals("first", bag.at(7).uid);
        var duplicate = new Crate(() -> List.of(item.copy()));
        assertEquals(0, take(duplicate, bag, 3));
        item.uid = "other";
        item.amount = 2;
        assertEquals(0, take(new Crate(() -> List.of(item)), bag, 3));
        assertNull(bag.at(3));
    }

    @Test void partialMergeUsesOneDiscoveryAndStaleViewCannotTakeTheRemainder() {
        player.loadout.put(4, new ItemRecord("gold_bar", 1));
        var a = bag();
        var b = bag();
        var box = new Crate(() -> List.of(new ItemRecord("gold_bar", 2)));
        var early = open(box);
        var other = keys(b, box);
        assertEquals(1, take(box, a, 4));
        assertEquals(2, a.at(4).amount);
        assertEquals(1, box.search().getFirst().amount);
        assertEquals(0, other.take(box, early, 0, 3, pickups, events -> fail()));
        assertNull(b.at(3));
        assertEquals(1, take(box, b, 3));
        assertEquals(2, finds.size());
        assertEquals(finds.getFirst(), finds.getLast());
        assertTrue(box.search().isEmpty());
    }

    @Test void exactExchangeInFullBoxKeepsHiddenClockAndMarksHandoff() {
        var bag = bag();
        for (int i = 3; i < 8; i++) assertTrue(bag.accept(new ItemRecord("tape", 5), -1));
        var box = new Crate(() -> List.of(new ItemRecord("gold_bar", 1), new ItemRecord("screws", 2)));
        var clock = box.clock(CATALOG, "crate");
        int tick = 0;
        while (clock.revealed() == 0) clock.advance(++tick, null);
        var view = box.preview(null, ignored -> true);
        var keys = new CrateKeys(bag, new SharedDeposit(box, 2).snapshot(bag));
        assertEquals(0, keys.take(box, view, 1, 5, pickups, events -> fail()));
        assertEquals(1, keys.take(box, view, 0, 5, pickups, finds::addAll));
        assertEquals(0, keys.take(box, view, 0, 5, pickups, events -> fail()));
        assertEquals(1, box.revision());
        assertEquals(1, clock.hidden());
        assertEquals(1, clock.revealed());
        assertEquals("gold_bar", bag.at(5).id);
        assertEquals(5, box.search().getFirst().amount);
        assertEquals("tape", box.search().getFirst().id);
        assertEquals("screws", box.search().getLast().id);
        assertTrue(new SharedDeposit(box, 2).deposited(box.search().getFirst()));
        while (!clock.ready()) clock.advance(++tick, null);
        assertEquals(5, take(box, bag(), 7));
        assertEquals(1, finds.size());
        assertEquals(1, box.search().size());
    }

    @Test void onlyShareableItemsCanGoBackAndOnlyToSharedCells() {
        player.loadout.put(3, new ItemRecord("screws", 1));
        var bag = bag();
        var box = new Crate(() -> List.of(new ItemRecord("gold_bar", 1)));
        assertEquals(0, take(box, bag, 3));
        for (int i = 4; i <= 7; i++) assertTrue(bag.accept(new ItemRecord("tape", 5), -1));
        bag.at(4).test = true;
        bag.at(5).kit = true;
        bag.at(6).insured = "origin";
        bag.at(7).extraJson = "{}";
        for (int i = 4; i <= 7; i++) assertEquals(0, take(box, bag, i));
        bag.at(7).extraJson = null;
        assertEquals(0, new CrateKeys(bag, null).take(box, open(box), 0, 7, pickups, events -> fail()));
        assertEquals(0, box.revision());
        assertEquals(1, take(box, bag, 7));
        assertEquals(1, finds.size());
    }

    @Test void privateOfferCannotBeExchangedOrTakenTwice() {
        player.luck.jackpots.put("master_chip", 1000);
        var owner = new PersonalLuck(CATALOG, player.uuid, "r", "NORMAL", 1, player.luck);
        var box = new Crate(List::of);
        var view = box.view(owner, "crate", 0, new Random(1), 1);
        var bag = bag();
        assertTrue(bag.accept(new ItemRecord("screws", 1), -1));
        var keys = keys(bag, box);
        assertEquals(0, keys.take(box, view, 0, 3, pickups, events -> fail()));
        assertEquals(1, keys.take(box, view, 0, 4, pickups, finds::addAll));
        assertEquals(0, keys.take(box, view, 0, 5, pickups, events -> fail()));
        assertEquals("screws", bag.at(3).id);
        assertEquals(view.items().getFirst().uid, bag.at(4).uid);
        assertNull(bag.at(5));
        assertEquals(1, finds.size());
        assertEquals(1, owner.searches());
        assertTrue(box.search().isEmpty());
    }

    @Test void bothCarryCellsMustStillMatchAndInternalSwapDoesNotMerge() {
        player.loadout.put(3, new ItemRecord("screws", 1));
        player.loadout.put(4, new ItemRecord("screws", 2));
        var bag = bag();
        var box = new Crate(() -> List.of(new ItemRecord("screws", 1)));
        var view = open(box);
        var keys = keys(bag, box);
        assertFalse(keys.swap(view, 3, 8));
        assertFalse(keys.swap(view, 18, 4));
        assertTrue(keys.swap(view, 3, 4));
        assertEquals(2, bag.at(3).amount);
        assertEquals(1, bag.at(4).amount);
        assertFalse(keys.swap(view, 3, 4));
        assertEquals(0, keys.take(box, view, 0, 3, pickups, events -> fail()));
        var fresh = keys(bag, box);
        bag.at(4).extraJson = "{\"change\":true}";
        assertEquals(0, fresh.take(box, view, 0, 4, pickups, events -> fail()));
        assertEquals(0, box.revision());
    }
}
