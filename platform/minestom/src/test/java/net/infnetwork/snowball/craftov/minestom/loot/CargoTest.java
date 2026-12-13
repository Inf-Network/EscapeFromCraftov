package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class CargoTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final Profile p = new Profile(UUID.randomUUID(), "cargo");

    private Cargo start() {
        RaidRecovery.begin(p, "id", "proving", "NORMAL", false, 0, 0);
        return new Cargo(CATALOG, p, true);
    }

    @Test void oldLoadoutRehomesReservedAndUnknownItemsOnce() {
        CATALOG.starter(p);
        p.loadout.put(40, new ItemRecord("retired", 1));
        Cargo c = new Cargo(CATALOG, p, false);
        assertEquals(17, c.capacity());
        assertEquals(4, c.capacity(37));
        assertEquals(6, c.capacity(36));
        assertNull(c.at(2));
        assertEquals("medkit_s", c.at(4).id);
        for (int blocked : List.of(2, 8, 13, 17, 24, 35, 40)) assertFalse(c.move(3, blocked));
        assertFalse(c.move(3, 0));
        assertTrue(c.move(0, 18));
        assertFalse(c.move(18, 11));
        c.saveLobby(p);
        new Cargo(CATALOG, p, false).saveLobby(p);
        assertEquals(1, p.mailbox.size());
        assertEquals("retired", p.mailbox.getFirst().id);
        assertEquals(10, p.loadout.size());
    }

    @Test void packedCarrierFitsExactlyOrRollsBackAllItsCells() {
        p.stashCapacity = 2;
        p.loadout.put(37, new ItemRecord("rig_1", 1));
        p.loadout.put(9, new ItemRecord("bandage", 2));
        p.loadout.put(11, new ItemRecord("screws", 3));
        var c = new Cargo(CATALOG, p, false);
        assertFalse(c.deposit(37));
        assertNotNull(c.at(9));
        assertNotNull(c.at(11));
        assertTrue(c.stash().isEmpty());
        assertTrue(c.move(11, 3));
        assertTrue(c.deposit(37));
        assertEquals(2, c.stashUsed());
        assertNull(c.at(9));
        assertFalse(c.unlocked(9));
        assertTrue(c.withdraw(0, false));
        assertFalse(c.at(37).hasContents());
        assertEquals(2, c.at(9).amount);
        assertTrue(c.stash().isEmpty());
    }

    @Test void swapUsesReleasedSpaceButCannotHideItemsInLockedCells() {
        p.stashCapacity = 1;
        p.stash.add(new ItemRecord("pack_2", 1));
        p.loadout.put(36, new ItemRecord("pack_1", 1));
        p.loadout.put(18, new ItemRecord("water_tabs", 1));
        var c = new Cargo(CATALOG, p, false);
        assertFalse(c.withdraw(0, true));
        assertEquals("pack_1", c.at(36).id);
        assertEquals("water_tabs", c.at(18).id);
        assertEquals(1, c.stashUsed());
        assertTrue(c.move(18, 3));
        assertTrue(c.withdraw(0, true));
        assertEquals("pack_1", c.stash().getFirst().id);
        assertEquals(12, c.capacity(36));
        assertFalse(c.move(36, 18));
    }

    @Test void failedPartialMergeLeavesCrateAndInventoryUnchanged() {
        for (int i = 3; i <= 7; i++) p.loadout.put(i, new ItemRecord("screws", i == 3 ? 4 : 5));
        Cargo c = start();
        Crate box = new Crate(() -> List.of(new ItemRecord("screws", 2)));
        box.search();
        assertFalse(box.transfer(0, 0, item -> c.accept(item, 0)));
        assertEquals(4, c.at(3).amount);
        assertEquals(2, box.search().getFirst().amount);
        assertTrue(c.protect(4));
        assertTrue(box.transfer(0, 0, item -> c.accept(item, 0)));
        assertEquals(5, c.at(3).amount);
        assertEquals(1, c.at(4).amount);
        assertFalse(box.transfer(0, 0, item -> c.accept(item, 0)));
        assertFalse(c.deposit(3));
    }

    @Test void deathKeepsOnlySecureAndVoidRestoresTheOriginal() {
        CATALOG.starter(p);
        new Cargo(CATALOG, p, false).saveLobby(p);
        var first = start();
        assertTrue(first.protect(9));
        assertEquals(2, first.secureUsed());
        assertTrue(first.protect(10));
        assertEquals(4, first.at(10).amount);
        assertFalse(first.protect(10));
        assertFalse(first.protect(36));
        assertTrue(p.secure.isEmpty());
        assertTrue(RaidRecovery.voidRaid(p, 1));
        assertTrue(p.secure.isEmpty());
        assertEquals(60, p.loadout.get(9).amount);
        var second = start();
        assertTrue(second.protect(9));
        second.settle(p, false);
        assertTrue(p.loadout.isEmpty());
        assertEquals(List.of(30, 30), p.secure.stream().map(x -> x.amount).toList());
        assertEquals(1, p.stat("deaths"));
        assertThrows(IllegalStateException.class, () -> second.settle(p, true));
    }

    @Test void borrowedCarrierNeverEscapesAndItsRealCargoIsRetained() {
        var c = start();
        var loan = new ItemRecord("pack_2", 1);
        loan.test = true;
        assertTrue(c.accept(loan, 0));
        var sample = new ItemRecord("bandage", 1);
        sample.test = true;
        assertTrue(c.accept(sample, 0));
        assertFalse(c.protect(3));
        for (int i = 0; i < 8; i++) assertTrue(c.accept(new ItemRecord("laptop", 1), 0));
        assertTrue(p.loadout.isEmpty());
        c.settle(p, true);
        assertEquals(5, p.loadout.size());
        assertEquals(3, p.mailbox.size());
        assertTrue(p.loadout.values().stream().allMatch(x -> x.id.equals("laptop")));
        assertTrue(p.mailbox.stream().allMatch(x -> x.id.equals("laptop")));
        assertEquals(8 * CATALOG.value("laptop"), p.stat("extracted_value"));
    }

    @Test void legacyPackedGearKeepsUnknownDataAndRemovesNestedTrialsExactlyOnce() {
        ItemRecord legacy = new ItemRecord("pack_1", 1);
        ItemRecord nested = new ItemRecord("rig_1", 1);
        ItemRecord sample = new ItemRecord("bandage", 2);
        sample.test = true;
        ItemRecord kept = new ItemRecord("hemostat", 1);
        kept.extraJson = "{\"future\":true}";
        nested.contents = List.of(sample, kept);
        legacy.contents = List.of(nested, new ItemRecord("knife_tactical", 1));
        p.stash.add(legacy);
        for (int i = 0; i < 2; i++) new Cargo(CATALOG, p, false).saveLobby(p);
        assertTrue(p.knives.contains("knife_tactical"));
        assertEquals(3, p.stashUsed());
        var rig = p.stash.getFirst().contents.getFirst();
        assertEquals(1, rig.contents.size());
        assertEquals("hemostat", rig.contents.getFirst().id);
        assertEquals(kept.extraJson, rig.contents.getFirst().extraJson);
    }

    @Test void stashMergeAndOverflowClaimsAreAtomic() {
        p.stashCapacity = 1;
        p.stash.add(new ItemRecord("screws", 4));
        p.mailbox.add(new ItemRecord("screws", 2));
        p.mailbox.add(new ItemRecord("screws", 1));
        var c = new Cargo(CATALOG, p, false);
        assertFalse(c.claim(0));
        assertEquals(4, c.stash().getFirst().amount);
        assertTrue(c.claim(1));
        assertEquals(5, c.stash().getFirst().amount);
        assertFalse(c.claim(1));
        assertEquals(2, c.mailbox().getFirst().amount);
    }
}
