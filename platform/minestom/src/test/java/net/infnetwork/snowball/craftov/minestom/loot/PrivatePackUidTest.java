package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** A private pack remains part of the seat's UID inventory even when the wear slot is empty. */
final class PrivatePackUidTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final Profile owner = new Profile(UUID.randomUUID(), "Owner");
    private final Cargo bag;
    private final GroundPack pack;

    PrivatePackUidTest() {
        owner.loadout.put(Cargo.PACK, numbered("pack_2", "shell"));
        owner.loadout.put(20, numbered("helmet_2", "child"));
        owner.loadout.put(23, numbered("pack_1", "inner"));
        bag = new Cargo(CATALOG, owner, true);
        bag.at(23).contents = List.of(numbered("pocket_watch", "nested"));
        for (int i : List.of(Cargo.PACK, 20)) {
            var item = bag.at(i);
            item.insuredAs = item.copy();
            item.insured = owner.uuid + ":r";
        }
        pack = bag.wornPack();
        assertFalse(pack.shared());
        assertTrue(pack.detach(bag));
    }

    private static ItemRecord numbered(String id, String uid) {
        var item = new ItemRecord(id, 1);
        item.uid = uid;
        return item;
    }

    enum Route { CARRY, HOTBAR, SECURE }

    private int collect(Route route, Crate box) {
        var view = box.view(null, "crate", 0, new Random(1), 0);
        return switch (route) {
            case CARRY -> view.collect(0, false, item -> bag.pickUp(item, -1));
            case HOTBAR -> new CrateKeys(bag, null).take(box, view, 0, 4, new LootPickups(), items -> {});
            case SECURE -> view.collect(0, false, bag::protectFromCrate);
        };
    }

    @ParameterizedTest @EnumSource(Route.class)
    void sameUidCannotBeTakenWhileAnInsuredPackIsOnTheGround(Route route) {
        for (String uid : List.of("child", "shell", "nested")) {
            // An old record can reuse an identifier even under a different item id.
            var duplicate = numbered("pocket_watch", uid);
            var box = new Crate(() -> List.of(duplicate));
            assertEquals(0, collect(route, box), uid);
            assertSame(duplicate, box.search().getFirst());
            assertEquals(0, box.revision());
            assertTrue(bag.secure().isEmpty());
            assertEquals(0, bag.used());
        }
        assertEquals(1, collect(route, new Crate(() -> List.of(numbered("pocket_watch", "unrelated")))));
        assertTrue(pack.equip(bag));
        assertEquals("child", bag.at(20).uid);
        assertEquals("shell", bag.at(Cargo.PACK).uid);
        assertTrue(bag.abandonedGear().isEmpty());
    }

    @Test void takeAllLeavesTheConflictInTheCrateAndRewearingKeepsTheReservation() {
        var duplicate = numbered("helmet_2", "child");
        var mixed = new Crate(() -> List.of(new ItemRecord("screws", 2), duplicate));
        assertEquals(1, mixed.view(null, "crate", 0, new Random(2), 0).collect(0, true, item -> bag.pickUp(item, -1)));
        assertEquals(List.of(duplicate), mixed.search());
        assertTrue(pack.equip(bag));
        assertEquals(0, collect(Route.CARRY, mixed));
        assertEquals("child", bag.at(20).insuredAs.uid);
    }
}
