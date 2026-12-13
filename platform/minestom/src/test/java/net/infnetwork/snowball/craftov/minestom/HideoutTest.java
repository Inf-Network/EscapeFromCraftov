package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.economy.HideoutTable;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Hideout;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static net.infnetwork.snowball.craftov.economy.HideoutTable.facility;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
final class HideoutTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Hideout RULES = new Hideout(CATALOG);
    private static final long NOW = 1_800_000_000_000L;
    private final UUID id = UUID.randomUUID();
    private final Profile p = new Profile(id, "Builder");

    @Test void everyRecipeChargesOnceAndUsesItsOwnRealTimeAndStackSize() {
        var ids = new HashSet<String>();
        for (var f : HideoutTable.FACILITIES) for (var recipe : f.recipes()) {
            assertTrue(ids.add(recipe.id()));
            var owner = new Profile(id, "Builder");
            owner.money = recipe.cost().money();
            recipe.cost().items().forEach((key, amount) -> owner.stash.add(new ItemRecord(key, amount)));
            owner.hideout.put(f.id(), recipe.level() - 1);
            assertFalse(RULES.start(owner, f, recipe.id(), NOW).changed());
            owner.hideout.put(f.id(), recipe.level());
            assertTrue(RULES.start(owner, f, recipe.id(), NOW).changed());
            assertEquals(0, owner.money);
            assertTrue(owner.stash.isEmpty());
            long ready = NOW + recipe.minutes() * 60_000L;
            assertEquals(ready, owner.crafts.get(f.id()).endsAt);
            assertFalse(RULES.collect(owner, f, ready - 1).changed());
            assertFalse(RULES.start(owner, f, recipe.id(), ready).changed());
            assertTrue(RULES.collect(owner, f, ready).changed());
            assertFalse(RULES.collect(owner, f, ready).changed());
            assertTrue(owner.mailbox.stream().allMatch(i -> i.id.equals(recipe.output()) && i.amount > 0
                    && i.amount <= CATALOG.stack(i.id)));
            assertEquals(recipe.amount(), owner.mailbox.stream().mapToInt(i -> i.amount).sum());
        }
        assertEquals(19, ids.size());
    }

    @Test void upgradesNeedPowerAndEveryMaterialBeforeAnyDebit() {
        for (var f : HideoutTable.FACILITIES) {
            for (var cost : f.upgrades()) {
                p.money = cost.money();
                assertFalse(RULES.upgrade(p, f, NOW).changed());
                assertEquals(cost.money(), p.money);
                cost.items().forEach((key, n) -> p.stash.add(new ItemRecord(key, n)));
                if (!f.id().equals("generator")) {
                    int level = Hideout.level(p, f.id());
                    p.hideout.put("generator", level);
                    assertFalse(RULES.upgrade(p, f, NOW).changed());
                    p.hideout.put("generator", level + 1);
                }
                assertTrue(RULES.upgrade(p, f, NOW).changed());
                assertEquals(0, p.money);
                assertTrue(p.stash.isEmpty());
            }
            assertFalse(RULES.upgrade(p, f, NOW).changed());
            assertEquals(3, Hideout.level(p, f.id()));
        }
    }

    @Test void frequentIntelClaimsPayExactlyAsMuchAsOneClaim() {
        p.hideout.put("intel", 1);
        p.intelSince = NOW;
        long single = RULES.pending(p, NOW + 18_000);
        assertEquals(5, single);
        for (int i = 1; i <= 9; i++) RULES.claim(p, NOW + i * 2_000L);
        assertEquals(single, p.money);
    }

    @Test void intelIsCappedAndBankedAtThePreviousRateAfterPaying() {
        p.hideout.put("generator", 3);
        p.hideout.put("intel", 1);
        p.intelSince = NOW;
        assertEquals(0, RULES.pending(p, NOW - 1));
        assertEquals(1, RULES.pending(p, NOW + 1800));
        assertEquals(24_000, RULES.pending(p, NOW + 90_000_000));
        p.money = 79_999;
        p.stash.add(new ItemRecord("laptop", 1));
        p.stash.add(new ItemRecord("sat_phone", 1));
        long later = NOW + 5_400_000;
        assertFalse(RULES.upgrade(p, facility("intel"), later).changed());
        assertEquals(NOW, p.intelSince);
        p.money++;
        assertTrue(RULES.upgrade(p, facility("intel"), later).changed());
        assertEquals(1500, p.money);
        assertFalse(RULES.claim(p, later).changed());
        assertTrue(RULES.claim(p, later + 3_600_000).changed());
        assertEquals(3500, p.money);
        assertFalse(RULES.claim(p, later + 3_600_000).changed());
    }

    @Test void upgradeCarriesOldRateFractionsEvenWhenNoWholeCoinWasPaid() {
        p.money = 80_000;
        p.hideout.put("generator", 2);
        p.hideout.put("intel", 1);
        p.stash.add(new ItemRecord("laptop", 1));
        p.stash.add(new ItemRecord("sat_phone", 1));
        p.intelSince = NOW;
        assertTrue(RULES.upgrade(p, facility("intel"), NOW + 1000).changed());
        assertEquals(0, p.money);
        assertEquals(1_000_000, p.intelRemainder);
        assertFalse(RULES.claim(p, NOW + 1399).changed());
        assertTrue(RULES.claim(p, NOW + 1400).changed());
        assertEquals(1, p.money);
        assertEquals(-1_800_000, p.intelRemainder);
    }

    @Test void intelDebtSurvivesRestartAndFailedCreditRollsBack(@TempDir Path root) throws IOException {
        var accounts = new Accounts(root, 0, CATALOG);
        try {
            var owner = accounts.load(id, "Builder").join();
            accounts.attach(owner);
            owner.money = 0;
            owner.hideout.put("intel", 1);
            owner.intelSince = NOW;
            accounts.trade(id, new Trade(owner, d -> RULES.claim(d, NOW + 2000))).join();
            assertEquals(1, owner.money);
            assertEquals(-1_600_000, owner.intelRemainder);
        } finally { accounts.shutdown(); }
        var reopened = new Accounts(root, 0, CATALOG);
        try {
            var owner = reopened.load(id, "Builder").join();
            reopened.attach(owner);
            assertEquals(-1_600_000, owner.intelRemainder);
            assertFalse(new Trade(owner, d -> RULES.claim(d, NOW + 4000)).result().changed());
            var stale = new Trade(owner, d -> RULES.claim(d, NOW + 6000));
            owner.intelRemainder++;
            assertThrows(CompletionException.class, () -> reopened.trade(id, stale).join());
            owner.intelRemainder--;
            var file = root.resolve("minestom-data/players/" + id + ".json");
            byte[] before = Files.readAllBytes(file);
            Files.createFile(Path.of(file + ".unsaved"));
            var credit = new Trade(owner, d -> RULES.claim(d, NOW + 6000));
            assertTrue(credit.result().changed());
            assertThrows(CompletionException.class, () -> reopened.trade(id, credit).join());
            assertEquals(1, owner.money);
            assertEquals(NOW + 2000, owner.intelSince);
            assertEquals(-1_600_000, owner.intelRemainder);
            assertArrayEquals(before, Files.readAllBytes(file));
        } finally { reopened.shutdown(); }
    }

    @Test void capacityPricesAndLimitsReachTheLiveCargo() {
        assertFalse(Hideout.expand(p, true).changed());
        assertFalse(Hideout.expand(p, false).changed());
        for (long price : new long[]{180_000, 650_000, 1_800_000}) {
            p.money = price;
            assertTrue(Hideout.expand(p, true).changed());
            assertEquals(0, p.money);
        }
        for (int i = 0; i < 16; i++) {
            p.money = 40_000 + i * 45_000L;
            assertTrue(Hideout.expand(p, false).changed());
            assertEquals(0, p.money);
        }
        p.money = 10_000_000;
        assertFalse(Hideout.expand(p, true).changed());
        assertFalse(Hideout.expand(p, false).changed());
        assertEquals(9, new Cargo(CATALOG, p, true).secureLimit());
        assertEquals(600, new Cargo(CATALOG, p, false).stashLimit());
        assertEquals(10_000_000, p.money);
    }

    @Test void materialDebitUsesStashThenStorageSlotsAndNeverNestedOrTemporaryItems() {
        p.money = 20_000;
        var stash = new ItemRecord("battery", 1);
        var carried = new ItemRecord("battery", 4);
        carried.extraJson = "{\"future\":9}";
        p.stash.add(stash);
        p.loadout.put(6, carried);
        p.loadout.put(4, new ItemRecord("battery", 1));
        p.secure.add(new ItemRecord("copper_coil", 2));
        p.mailbox.add(new ItemRecord("copper_coil", 2));
        var sample = new ItemRecord("copper_coil", 2);
        sample.test = true;
        p.loadout.put(5, sample);
        p.loadout.put(36, new ItemRecord("pack_1", 1));
        p.loadout.get(36).contents = java.util.List.of(new ItemRecord("copper_coil", 2));
        assertFalse(RULES.upgrade(p, facility("generator"), NOW).changed());
        assertEquals(0, Hideout.have(p, "copper_coil"));
        p.stash.add(new ItemRecord("copper_coil", 2));
        assertTrue(RULES.upgrade(p, facility("generator"), NOW).changed());
        assertTrue(p.stash.isEmpty());
        assertFalse(p.loadout.containsKey(4));
        assertEquals(3, p.loadout.get(6).amount);
        assertEquals(carried.extraJson, p.loadout.get(6).extraJson);
        assertEquals(4, carried.amount);
    }

    @Test void restartKeepsJobAndRejectsDuplicateDrafts(@TempDir Path root) throws IOException {
        var f = facility("medstation");
        var accounts = new Accounts(root, 0, CATALOG);
        try {
            var owner = accounts.load(id, "Builder").join();
            accounts.attach(owner);
            owner.hideout.put(f.id(), 1);
            owner.stash.clear();
            owner.stash.add(new ItemRecord("tape", 2));
            var start = new Trade(owner, d -> RULES.start(d, f, "m_bandage", NOW));
            var stale = new Trade(owner, d -> RULES.start(d, f, "m_bandage", NOW));
            assertEquals(2, owner.stash.getFirst().amount);
            accounts.trade(id, start).join();
            assertThrows(CompletionException.class, () -> accounts.trade(id, stale).join());
        } finally { accounts.shutdown(); }
        var reopened = new Accounts(root, 0, CATALOG);
        try {
            var owner = reopened.load(id, "Builder").join();
            reopened.attach(owner);
            assertEquals(1, owner.stash.getFirst().amount);
            long ready = owner.crafts.get(f.id()).endsAt;
            var collect = new Trade(owner, d -> RULES.collect(d, f, ready));
            var duplicate = new Trade(owner, d -> RULES.collect(d, f, ready));
            reopened.trade(id, collect).join();
            assertThrows(CompletionException.class, () -> reopened.trade(id, duplicate).join());
            assertTrue(owner.crafts.isEmpty());
            assertEquals(3, owner.mailbox.stream().mapToInt(i -> i.amount).sum());
        } finally { reopened.shutdown(); }
    }

    @Test void failedWriteRestoresPartialStacksAndAllFacilityFields(@TempDir Path root) throws IOException {
        var accounts = new Accounts(root, 0, CATALOG);
        try {
            var owner = accounts.load(id, "Builder").join();
            accounts.attach(owner);
            owner.money = 500_000;
            owner.hideout.put("medstation", 1);
            owner.stash.add(new ItemRecord("tape", 2));
            var before = owner.stash;
            var levels = owner.hideout;
            var jobs = owner.crafts;
            var file = root.resolve("minestom-data/players/" + id + ".json");
            var bytes = Files.readAllBytes(file);
            Files.createFile(Path.of(file + ".unsaved"));
            var trade = new Trade(owner, draft -> RULES.start(draft, facility("medstation"), "m_bandage", NOW));
            assertTrue(trade.result().changed());
            assertThrows(CompletionException.class, () -> accounts.trade(id, trade).join());
            assertSame(levels, owner.hideout);
            assertSame(jobs, owner.crafts);
            assertSame(before, owner.stash);
            assertEquals(2, owner.stash.getLast().amount);
            assertEquals(500_000, owner.money);
            assertArrayEquals(bytes, Files.readAllBytes(file));
        } finally { accounts.shutdown(); }
    }
}
