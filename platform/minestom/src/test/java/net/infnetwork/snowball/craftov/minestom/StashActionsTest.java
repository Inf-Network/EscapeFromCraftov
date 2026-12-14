package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

final class StashActionsTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Trader TRADER = new Trader(CATALOG);
    private final StashActions actions = new StashActions(CATALOG, TRADER);
    private final Profile p = new Profile(UUID.randomUUID(), "Collector");

    @Test void sortingOnlyChangesTheProjectionAndNeverLosesSelection() {
        var rows = List.of(new ItemRecord("screws", 5), new ItemRecord("bandage", 1),
                new ItemRecord("pocket_watch", 1), new ItemRecord("bandage", 1));
        actions.toggle(rows.get(3));
        for (var expected : List.of(List.of(2, 0, 1, 3), List.of(2, 0, 1, 3), List.of(1, 3, 0, 2), List.of(3, 2, 1, 0))) {
            var indices = new ArrayList<>(List.of(0, 1, 2, 3));
            actions.cycle();
            actions.sort(indices, rows);
            assertEquals(expected, indices, actions.label());
            assertFalse(actions.picked(rows.get(1)));
            assertTrue(actions.picked(rows.get(3)));
        }
    }

    @Test void changedAmountsOrEvenAnEqualPriceReplacementInvalidateTheWholeOffer() {
        var pack = new ItemRecord("pack_1", 1);
        pack.kit = true;
        pack.contents = List.of(new ItemRecord("tape", 2));
        p.stash.add(pack);
        var rows = new Cargo(CATALOG, p, false).stash();
        actions.toggle(rows.getFirst());
        assertEquals(TRADER.quote(pack.contents.getFirst()), actions.arm(p, rows).total());
        pack.contents.getFirst().amount++;
        assertNull(actions.confirm(p, rows));
        assertNull(actions.arm(p, rows));
        pack.contents.getFirst().amount--;
        assertNotNull(actions.arm(p, rows));
        pack.contents.getFirst().extraJson = "{\"other\":5}";
        assertNull(actions.confirm(p, rows));
        pack.contents.getFirst().extraJson = null;
        assertNotNull(actions.arm(p, rows));
        p.stash.set(0, pack.copy());
        assertNull(actions.confirm(p, rows));
        assertEquals(1, p.stash.size());
    }

    @Test void toppingUpAStackDisarmsTheSaleWithoutSelectingItsReplacement() {
        p.stash.add(new ItemRecord("tape", 1));
        p.stash.add(new ItemRecord("screws", 1));
        p.loadout.put(3, new ItemRecord("tape", 2));
        var cargo = new Cargo(CATALOG, p, false);
        cargo.stash().forEach(actions::toggle);
        assertEquals(413, actions.arm(p, cargo.stash()).total());
        assertTrue(cargo.deposit(3));
        cargo.saveLobby(p);
        actions.changed(cargo.stash());
        assertEquals(3, p.stash.getFirst().amount);
        assertNull(actions.armed());
        assertNull(actions.confirm(p, cargo.stash()));
        assertEquals(1, actions.count());
        assertTrue(actions.picked(cargo.stash().getLast()));
        assertEquals(165, actions.total());
    }

    @Test void rejectedLinesDoNotSellOrRemoveTheRestAndOverflowNeverCredits() {
        var ok = new ItemRecord("tape", 1);
        var pack = new ItemRecord("pack_1", 1);
        p.stash.addAll(List.of(ok, pack));
        for (var item : p.stash) actions.toggle(item);
        pack.contents = List.of(new ItemRecord("no_such_item", 1));
        assertNull(actions.arm(p, p.stash));
        pack.contents = List.of(new ItemRecord("screws", 1));
        pack.contents.getFirst().test = true;
        assertNull(actions.arm(p, p.stash));
        pack.contents = null;
        pack.kit = true;
        assertNull(actions.arm(p, p.stash));
        pack.kit = null;
        p.money = Long.MAX_VALUE;
        assertNotNull(actions.arm(p, p.stash));
        assertThrows(ArithmeticException.class, () -> actions.confirm(p, p.stash));
        assertNull(actions.confirm(p, p.stash));
        assertEquals(Long.MAX_VALUE, p.money);
        assertEquals(0, p.stat("sold_value"));
        assertEquals(List.of(ok, pack), p.stash);
    }

    @Test void malformedLegacyStacksCannotBeCashedOutOrSoldInsideContainers() {
        var legacy = new ItemRecord("screws", CATALOG.stack("screws") + 1);
        legacy.uid = "retained";
        assertEquals(0, actions.price(legacy));
        legacy.amount = 1;
        legacy.uid = null;
        legacy.attach = java.util.Map.of("legacy", "gold_bar");
        var pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(legacy);
        assertEquals(0, actions.price(legacy));
        assertEquals(0, actions.price(pack));
        legacy.attach = null;
        legacy.contents = List.of(new ItemRecord("gold_bar", 1));
        assertEquals(0, actions.price(legacy));
        assertEquals(0, actions.price(pack));
    }

    @Test void failedWriteRollsBackEveryLineAndRetryPersistsExactlyOnce(@TempDir Path root) throws Exception {
        var accounts = new Accounts(root, 5000, CATALOG);
        try {
            var owner = accounts.load(p.uuid, p.name).join();
            accounts.attach(owner);
            owner.stash.clear();
            var kept = new ItemRecord("tape", 1);
            kept.extraJson = "{\"opaque\":5}";
            owner.stash.addAll(List.of(new ItemRecord("tape", 1), kept, new ItemRecord("tape", 1)));
            var cargo = accounts.cargo(p.uuid, false);
            accounts.save(p.uuid, cargo).join();
            var stash = owner.stash;
            var stats = owner.stats;
            var money = owner.money;
            var file = root.resolve("minestom-data/players/" + p.uuid + ".json");
            var original = Files.readAllBytes(file);
            var rows = cargo.stash();
            actions.toggle(rows.get(2));
            actions.toggle(rows.get(0));
            assertEquals(496, actions.arm(owner, rows).total()); // Round each 450 * 0.55 separately.
            var failed = actions.confirm(owner, rows);
            assertNull(actions.confirm(owner, rows));
            var journal = Files.createFile(Path.of(file + ".unsaved"));
            assertThrows(CompletionException.class, () -> accounts.trade(p.uuid, failed).join());
            assertSame(stash, owner.stash);
            assertSame(stats, owner.stats);
            assertEquals(3, owner.stash.size());
            assertEquals(money, owner.money);
            assertArrayEquals(original, Files.readAllBytes(file));
            Files.delete(journal);
            assertNotNull(actions.arm(owner, rows));
            var retry = actions.confirm(owner, rows);
            accounts.trade(p.uuid, retry).join();
            assertThrows(CompletionException.class, () -> accounts.trade(p.uuid, retry).join());
            var saved = accounts.load(p.uuid, p.name).join();
            assertEquals(money + 496, saved.money);
            assertEquals(496, saved.stat("sold_value"));
            assertEquals(1, saved.stash.size());
            assertEquals(kept.extraJson, saved.stash.getFirst().extraJson);
        } finally {
            accounts.shutdown();
        }
    }
}
