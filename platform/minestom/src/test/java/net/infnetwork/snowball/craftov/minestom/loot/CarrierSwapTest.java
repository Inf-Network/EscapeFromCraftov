package net.infnetwork.snowball.craftov.minestom.loot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise both sides of a carrier replacement, including opaque legacy fields. */
final class CarrierSwapTest {
    private static final LootCatalog ITEMS = new LootCatalog();
    private static final Gson JSON = new GsonBuilder().excludeFieldsWithModifiers(Modifier.STATIC).create();

    private static ItemRecord item(String id, String uid, ItemRecord... inside) {
        var item = new ItemRecord(id, 1);
        item.uid = uid;
        item.extraJson = "{\"future\":\"" + uid + "\"}";
        if (inside.length > 0) item.contents = List.of(inside);
        return item;
    }

    private static Profile owner() {
        var p = new Profile(UUID.randomUUID(), "Carrier");
        p.loadout.put(Cargo.PACK, item("pack_2", "old"));
        p.loadout.put(18, item("rig_1", "oldRig", item("battery", "oldBattery")));
        p.loadout.put(29, item("tape", "last"));
        p.loadout.put(7, item("screws", "pocket"));
        p.secure.add(item("copper_coil", "safe"));
        p.mailbox.add(item("tape", "mail"));
        p.stash.add(item("pack_1", "new", item("rig_2", "newRig", item("screws", "bolt")), item("battery", "newBattery")));
        p.stashCapacity = 4;
        return p;
    }

    private static void rejected(Profile p) {
        var c = new Cargo(ITEMS, p, false);
        c.saveLobby(p);
        var before = JSON.toJsonTree(p);
        var worn = c.at(Cargo.PACK);
        var incoming = c.stash().getFirst();
        assertFalse(c.withdraw(0, true));
        assertSame(worn, c.at(Cargo.PACK));
        assertSame(incoming, c.stash().getFirst());
        c.saveLobby(p);
        assertEquals(before, JSON.toJsonTree(p));
    }

    @Test void exactFootprintPreservesBothTreesAndReopensOnlyTheNewCells() {
        var p = owner();
        var before = JSON.toJsonTree(p.stash);
        var old = JSON.toJsonTree(List.of(p.loadout.get(18), p.loadout.get(29)));
        var c = new Cargo(ITEMS, p, false);
        assertTrue(c.withdraw(0, false));
        assertEquals(4, c.stashUsed());
        assertEquals(old, JSON.toJsonTree(c.stash().getFirst().contents));
        assertEquals("old", c.stash().getFirst().uid);
        assertEquals("new", c.at(Cargo.PACK).uid);
        assertNull(c.at(29));
        assertFalse(c.unlocked(24));
        assertEquals("newRig", c.at(18).uid);
        assertEquals("newBattery", c.at(19).uid);
        assertTrue(c.withdraw(0, true));
        assertEquals(before, JSON.toJsonTree(c.stash()));
        assertEquals(old, JSON.toJsonTree(List.of(c.at(18), c.at(19))));
        assertFalse(c.move(Cargo.PACK, 18));
        assertFalse(c.move(18, Cargo.PACK));
    }

    @Test void rejectDuplicateIdentitiesInsideEitherTreeOrAnotherStore() {
        for (var uid : List.of("new", "newRig", "newBattery", "old", "oldBattery", "pocket", "safe", "mail", " ")) {
            var p = owner();
            p.stash.getFirst().contents.getFirst().contents.getFirst().uid = uid;
            rejected(p);
        }
        var p = owner();
        p.loadout.get(29).uid = "oldBattery";
        rejected(p);
        assertFalse(new Cargo(ITEMS, p, false).deposit(Cargo.PACK));
    }

    @Test void rejectMalformedNestedCarriersWithoutSpillingToOtherZones() {
        for (var nested : List.of(item("rig_1", "rig", item("pack_1", "bulk")),
                item("rig_1", "rig", item("tape", "1"), item("tape", "2"), item("tape", "3"),
                        item("tape", "4"), item("tape", "5")), item("tape", "t", item("battery", "x")))) {
            var p = owner();
            p.stash.set(0, item("pack_1", "in", nested));
            p.stashCapacity = 20;
            rejected(p);
        }
    }

    @Test void refuseInsufficientRecursiveSpaceAndInvalidDirectChildren() {
        var p = owner();
        p.stash.set(0, item("pack_1", "in", item("screws", "s")));
        p.stashCapacity = 3;
        rejected(p);
        p = owner();
        p.stash.getFirst().contents.getLast().amount = 6;
        rejected(p);
        assertFalse(new Cargo(ITEMS, p, true).withdraw(0, true));
    }
}
