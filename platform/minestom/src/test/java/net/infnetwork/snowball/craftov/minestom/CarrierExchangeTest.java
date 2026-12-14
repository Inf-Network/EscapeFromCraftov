package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

/** Verify the actual account write, including the live profile references on rollback. */
final class CarrierExchangeTest {
    private static final LootCatalog ITEMS = new LootCatalog();

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void swapOrFailAsOneWrite(boolean fail, @TempDir Path root) throws Exception {
        var id = UUID.randomUUID();
        var file = root.resolve("minestom-data/players/" + id + ".json");
        var blocked = file.resolveSibling(file.getFileName() + ".unsaved");
        var accounts = new Accounts(root, 5000, ITEMS);
        try {
            var p = accounts.load(id, "Swap").join();
            p.loadout.clear();
            p.loadout.put(Cargo.RIG, new ItemRecord("rig_2", 1));
            var child = new ItemRecord("tape", 2);
            child.uid = "old-child";
            child.extraJson = "{\"legacy\":7}";
            p.loadout.put(14, child);
            var replacement = new ItemRecord("rig_1", 1);
            replacement.contents = List.of(new ItemRecord("screws", 3));
            p.stash.clear();
            p.stash.add(replacement);
            accounts.attach(p);
            accounts.save(id, accounts.cargo(id, false)).join();
            var original = Files.readAllBytes(file);
            var loadout = p.loadout;
            var stash = p.stash;
            var displayed = accounts.cargo(id, false);
            var page = new CarrierExchange(p, ITEMS, displayed.stash(), List.of(0));
            var snapshot = new CarrySnapshot(displayed);
            assertTrue(page.matches(p, displayed, snapshot, 0));
            var order = page.order(0, Cargo.RIG, true);
            assertTrue(order.result().changed());
            if (fail) {
                Files.createFile(blocked);
                assertThrows(CompletionException.class, () -> accounts.trade(id, order).join());
                assertSame(loadout, p.loadout);
                assertSame(stash, p.stash);
                assertArrayEquals(original, Files.readAllBytes(file));
            } else {
                accounts.trade(id, order).join();
                assertFalse(page.matches(p, displayed, snapshot, 0));
            }
            assertThrows(CompletionException.class, () -> accounts.trade(id, order).join());
            assertTrue(snapshot.matches(displayed));
            assertEquals("rig_1", displayed.stash().getFirst().id);
        } finally {
            accounts.shutdown();
        }
        if (fail) Files.delete(blocked);
        var reopened = new Accounts(root, 5000, ITEMS);
        try {
            var p = reopened.load(id, "Swap").join();
            assertEquals(fail ? "rig_2" : "rig_1", p.loadout.get(Cargo.RIG).id);
            assertEquals(fail ? "rig_1" : "rig_2", p.stash.getFirst().id);
            assertEquals(1, p.stash.size());
            assertEquals(2, p.loadout.size());
            var old = fail ? p.loadout.get(14) : p.stash.getFirst().contents.getFirst();
            var next = fail ? p.stash.getFirst().contents.getFirst() : p.loadout.get(9);
            assertEquals("old-child", old.uid);
            assertEquals("{\"legacy\":7}", old.extraJson);
            assertEquals(2, old.amount);
            assertEquals(3, next.amount);
            assertTrue(p.mailbox.isEmpty());
        } finally {
            reopened.shutdown();
        }
    }
}
