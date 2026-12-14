package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
final class ArmorRepairTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Trader SHOP = new Trader(CATALOG);

    private static ItemRecord worn(String id, double current) {
        ItemRecord item = CATALOG.create(id, 1);
        item.dura = current;
        return item;
    }

    @Test void roundsEachPieceAndOnlyRepairsCarriedArmor() {
        var p = new Profile();
        p.money = 10000;
        var vest = worn("armor_2", 30);
        vest.uid = UUID.randomUUID().toString();
        vest.extraJson = "{\"extra\":true}";
        var helmet = worn("helmet_2", 0);
        helmet.kit = true;
        p.loadout.put(Cargo.ARMOR, vest);
        p.loadout.put(Cargo.HEAD, helmet);
        p.loadout.put(Cargo.PACK, CATALOG.create("pack_1", 1));
        p.loadout.put(18, worn("armor_1", 39.5));
        p.loadout.put(19, worn("armor_1", 39.5));
        var trial = worn("helmet_1", 0);
        trial.test = true;
        p.loadout.put(20, trial);
        p.loadout.put(21, new ItemRecord("helmet_1", 1));
        p.loadout.put(22, worn("medkit_s", 1));
        p.loadout.put(23, worn("armor_2", 59.999));
        p.stash.add(worn("armor_1", 0));
        p.mailbox.add(worn("helmet_2", 0));
        p.secure.add(worn("armor_1", 0));
        // 3000 + 4500 + 2 * round(23.4375)
        var quote = SHOP.repairQuote(p);
        assertEquals(new Trader.RepairQuote(4, 7546), quote);
        assertTrue(SHOP.repair(p, quote).changed());
        assertEquals(2454, p.money);
        assertEquals(60, p.loadout.get(Cargo.ARMOR).dura);
        assertEquals(vest.uid, p.loadout.get(Cargo.ARMOR).uid);
        assertEquals(vest.extraJson, p.loadout.get(Cargo.ARMOR).extraJson);
        assertTrue(p.loadout.get(Cargo.HEAD).isKit());
        assertEquals(30, p.loadout.get(Cargo.HEAD).dura);
        assertEquals(40, p.loadout.get(18).dura);
        assertEquals(40, p.loadout.get(19).dura);
        assertEquals(0, p.loadout.get(20).dura);
        assertNull(p.loadout.get(21).dura);
        assertEquals(1, p.loadout.get(22).dura);
        assertEquals(59.999, p.loadout.get(23).dura);
        for (var storage : List.of(p.stash, p.mailbox, p.secure)) assertEquals(0, storage.getFirst().dura);
        assertFalse(SHOP.repair(p, SHOP.repairQuote(p)).changed());
        assertEquals(2454, p.money);
    }

    @Test void refusesInsufficientFundsChangedPricesAndInvalidConditions() {
        var p = new Profile();
        p.money = 2999;
        p.loadout.put(Cargo.ARMOR, worn("armor_2", 30));
        var quote = SHOP.repairQuote(p);
        assertFalse(SHOP.repair(p, quote).changed());
        assertEquals(30, p.loadout.get(Cargo.ARMOR).dura);
        p.loadout.put(Cargo.HEAD, worn("helmet_2", 0));
        assertFalse(SHOP.repair(p, quote).changed());
        for (double invalid : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY, 31}) {
            p.loadout.get(Cargo.HEAD).dura = invalid;
            assertThrows(ArithmeticException.class, () -> SHOP.repair(p, quote));
        }
        assertEquals(2999, p.money);
        assertEquals(30, p.loadout.get(Cargo.ARMOR).dura);
    }

    @Test void writeFailureAndRepeatedSubmissionCannotSeparateMoneyAndArmor(@TempDir Path root) throws Exception {
        UUID id = UUID.randomUUID();
        var accounts = new Accounts(root, 5000, CATALOG);
        try {
            Profile p = accounts.load(id, "ArmorTest").join();
            accounts.attach(p);
            p.loadout.put(Cargo.ARMOR, worn("armor_2", 30));
            p.money = 3000;
            accounts.save(id, accounts.cargo(id, false)).join();
            var saved = root.resolve("minestom-data/players/" + id + ".json");
            byte[] original = Files.readAllBytes(saved);
            var before = p.loadout.get(Cargo.ARMOR);
            var quote = SHOP.repairQuote(p);
            var failed = new Trade(p, draft -> SHOP.repair(draft, quote));
            assertTrue(failed.result().changed());
            assertEquals(30, before.dura);
            var marker = Files.createFile(Path.of(saved + ".unsaved"));
            assertThrows(CompletionException.class, () -> accounts.trade(id, failed).join());
            assertArrayEquals(original, Files.readAllBytes(saved));
            assertSame(before, p.loadout.get(Cargo.ARMOR));
            assertEquals(30, before.dura);
            assertEquals(3000, p.money);
            Files.delete(marker);
            var first = new Trade(p, draft -> SHOP.repair(draft, quote));
            var stale = new Trade(p, draft -> SHOP.repair(draft, quote));
            accounts.trade(id, first).join();
            assertThrows(CompletionException.class, () -> accounts.trade(id, first).join());
            assertThrows(CompletionException.class, () -> accounts.trade(id, stale).join());
            assertEquals(0, p.money);
            assertEquals(60, p.loadout.get(Cargo.ARMOR).dura);
        } finally {
            accounts.shutdown();
        }
        var restarted = new Accounts(root, 5000, CATALOG);
        try {
            Profile after = restarted.load(id, "ArmorTest").join();
            assertEquals(0, after.money);
            assertEquals(60, after.loadout.get(Cargo.ARMOR).dura);
        } finally {
            restarted.shutdown();
        }
    }
}
