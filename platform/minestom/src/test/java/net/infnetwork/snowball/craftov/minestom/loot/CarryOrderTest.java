package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class CarryOrderTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final Profile p = new Profile(UUID.randomUUID(), "Order");

    CarryOrderTest() {
        put(Cargo.PACK, "pack_1", 1);
        put(Cargo.RIG, "rig_1", 1);
    }

    private ItemRecord put(int slot, String id, int amount) {
        var item = new ItemRecord(id, amount);
        p.loadout.put(slot, item);
        return item;
    }

    @Test void onlyOpenStorageCellsAreRepackedAndMergesAreCopyOnWrite() {
        put(3, "screws", 1);
        put(9, "screws", 3);
        put(11, "tape", 1);
        put(18, "screws", 2);
        put(19, "bandage", 1);
        put(20, "hemostat", 1);
        put(21, "bandage", 1);
        put(23, "gold_bar", 1);
        p.secure.add(new ItemRecord("screws", 1));
        var bag = new Cargo(CATALOG, p, false);
        var old = bag.at(18);
        var pocket = bag.at(3);
        var pack = bag.at(Cargo.PACK);
        assertEquals(2, bag.tidy());
        assertSame(pocket, bag.at(3));
        assertSame(pack, bag.at(Cargo.PACK));
        assertEquals(1, bag.secure().getFirst().amount);
        assertEquals("hemostat", bag.at(9).id);
        assertEquals(2, bag.at(10).amount);
        assertNull(bag.at(11));
        assertEquals("gold_bar", bag.at(18).id);
        assertEquals("screws", bag.at(19).id);
        assertEquals(5, bag.at(19).amount);
        assertEquals("tape", bag.at(20).id);
        assertEquals(2, old.amount);
        assertEquals(0, bag.tidy());
        bag.saveLobby(p);
        assertEquals(5, new Cargo(CATALOG, p, false).at(19).amount);
    }

    @Test void equalRecordsRemainStableWhenBackpackOverflowsIntoRig() {
        for (int i = 18; i < 24; i++) put(i, "screws", 1).uid = "item" + i;
        put(9, "screws", 1).uid = "seventh";
        var bag = new Cargo(CATALOG, p, false);
        for (int i = 0; i < 3; i++) {
            assertEquals(0, bag.tidy());
            assertEquals("seventh", bag.at(9).uid);
            for (int j = 18; j < 24; j++) assertEquals("item" + j, bag.at(j).uid);
        }
    }

    @Test void opaqueValuesKitsAndNestedCarriersKeepTheirOwnRecords() {
        put(9, "tape", 1).kit = true;
        put(10, "tape", 1);
        put(11, "tape", 1).extraJson = "{\"tag\":7}";
        put(12, "tape", 1).extraJson = "{\"tag\":7}";
        put(19, "tape", 1).dura = 2.0;
        put(20, "tape", 1).uid = "only";
        var nested = put(22, "pack_1", 1);
        nested.contents = List.of(new ItemRecord("tape", 2));
        var bag = new Cargo(CATALOG, p, false);
        assertEquals(0, bag.tidy());
        assertEquals("pack_1", bag.at(18).id);
        assertEquals(new Cargo.Deposit(6, 0), bag.depositCarry(19, true));
        assertEquals(6, bag.stashUsed());
        assertEquals(1, bag.stash().stream().filter(ItemRecord::isKit).count());
        assertEquals(2, bag.stash().stream().filter(i -> i.extraJson != null).count());
        assertEquals(1, bag.stash().stream().filter(i -> "only".equals(i.uid)).count());
        assertEquals(1, bag.stash().stream().filter(i -> i.dura != null).count());
        assertEquals(2, bag.at(18).contents.getFirst().amount);
    }

    @Test void fullStashTopsUpThenStopsAtFirstRemainderWithoutMutatingOldOffer() {
        p.stashCapacity = 2;
        p.stash.add(new ItemRecord("screws", 4));
        put(3, "screws", 2);
        put(9, "screws", 5);
        put(18, "screws", 2);
        var bag = new Cargo(CATALOG, p, false);
        var original = bag.stash().getFirst();
        var source = bag.at(9);
        assertEquals(new Cargo.Deposit(6, 3), bag.depositCarry(18, true));
        assertNull(bag.at(3));
        assertEquals(1, bag.at(9).amount);
        assertEquals(2, bag.at(18).amount);
        assertEquals(4, original.amount);
        assertEquals(5, source.amount);
        assertEquals(List.of(5, 5), bag.stash().stream().map(i -> i.amount).toList());
        assertEquals(new Cargo.Deposit(0, 3), bag.depositCarry(18, true));
        assertFalse(bag.deposit(9));
        bag.saveLobby(p);
        var again = new Cargo(CATALOG, p, false);
        assertEquals(2, again.stashUsed());
        assertEquals(1, again.at(9).amount);
    }

    @Test void singleStackMayTopUpWithoutConsumingOtherCellsOrSplittingMetadata() {
        p.stashCapacity = 1;
        p.stash.add(new ItemRecord("tape", 3));
        put(3, "tape", 3);
        put(4, "tape", 2).uid = "unique";
        var bag = new Cargo(CATALOG, p, false);
        assertFalse(bag.deposit(4));
        assertEquals(2, bag.at(4).amount);
        assertTrue(bag.deposit(3));
        assertEquals(1, bag.at(3).amount);
        assertEquals(5, bag.stash().getFirst().amount);
        assertEquals("unique", bag.at(4).uid);
    }

    @Test void packedItemIsIndivisibleAndWornPackIsExcluded() {
        var child = new ItemRecord("gold_bar", 1);
        child.uid = "child";
        put(18, "pack_1", 1).contents = List.of(child);
        put(19, "pack_1", 1);
        p.stashCapacity = 1;
        var bag = new Cargo(CATALOG, p, false);
        assertEquals(new Cargo.Deposit(0, 2), bag.depositCarry(19, true));
        assertEquals("child", bag.at(18).contents.getFirst().uid);
        p.stashCapacity = 2;
        bag = new Cargo(CATALOG, p, false);
        assertEquals(new Cargo.Deposit(1, 1), bag.depositCarry(19, true));
        assertEquals(2, bag.stashUsed());
        assertEquals("child", bag.stash().getFirst().contents.getFirst().uid);
        assertNotNull(bag.at(Cargo.PACK));
        assertNotNull(bag.at(19));
    }

    @Test void duplicateNestedUidBlocksWholeBatchBeforeAnyTopUp() {
        put(3, "tape", 1);
        put(9, "tape", 1).uid = "dup";
        var pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(p.loadout.get(9).copy());
        p.mailbox.add(pack);
        p.stash.add(new ItemRecord("tape", 2));
        var bag = new Cargo(CATALOG, p, false);
        assertEquals(new Cargo.Deposit(0, 0), bag.depositCarry(3, true));
        assertEquals(2, bag.stash().getFirst().amount);
        assertNotNull(bag.at(3));
        assertNotNull(bag.at(9));
    }

    @Test void raidTidyPreservesDepartureReservationAndDoesNotLeakTrialsOrAlterSnapshot() {
        put(9, "screws", 2);
        put(18, "screws", 2);
        put(19, "tape", 1);
        RaidRecovery.begin(p, "r", "proving", "NORMAL", false, 0, 0);
        var bag = new Cargo(CATALOG, p, true);
        bag.at(19).insured = "owner:r";
        var trial = new ItemRecord("screws", 1);
        trial.test = true;
        assertTrue(bag.accept(trial, -1));
        assertTrue(bag.at(20).isTest());
        assertEquals(1, bag.tidy());
        assertEquals(4, bag.at(18).amount);
        assertFalse(bag.shareable(18, bag.at(18)));
        assertEquals("owner:r", bag.at(19).insured);
        assertTrue(bag.at(20).isTest());
        assertEquals(new Cargo.Deposit(0, 0), bag.depositCarry(18, true));
        assertEquals(2, p.loadout.get(9).amount);
        assertEquals(2, p.loadout.get(18).amount);
        assertTrue(p.stash.isEmpty());
    }
}
