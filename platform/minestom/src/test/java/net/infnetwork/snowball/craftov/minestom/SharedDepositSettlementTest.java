package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.Crate;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.SharedDeposit;
import net.infnetwork.snowball.craftov.minestom.rank.RaidProgress;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

/** Real detach, ownership, settlement and recovery paths without opening a server. */
final class SharedDepositSettlementTest {
    private static final LootCatalog ITEMS = new LootCatalog();
    private static final Pool POOL = new Pool("proving", "NORMAL");
    private static final ExitLayout.Exit HOME = new ExitLayout.Exit("home", "出口", Pos.ZERO, 2,
            ExitLayout.Type.ALWAYS, 3, 0, 0, 0, "", 0, 1);
    private final Random random = new Random(13);
    private final Crate crate = new Crate(List::of);
    private final SharedDeposit box = new SharedDeposit(crate, 9);
    @TempDir Path root;
    private Accounts accounts;

    @BeforeEach void open() throws IOException {
        var policy = new DeploymentPolicy(ITEMS, Map.of("tiers", Map.of("NORMAL", Map.of()),
                "insurance", Map.of("loss-chance", 0, "return-minutes", 0)));
        accounts = new Accounts(ProfileStore.open(root, 5000), 5000, ITEMS, policy);
        crate.view(null, "crate", 0, random, 1);
    }

    @AfterEach void close() { accounts.shutdown(); }

    private Profile player() {
        var p = accounts.load(UUID.randomUUID(), "Player").join();
        accounts.attach(p);
        p.autoInsure = false;
        p.loadout.clear();
        p.secure.clear();
        return p;
    }

    private Cargo join(Profile p, int squad) {
        var bag = accounts.cargo(p.uuid, true);
        accounts.begin(p.uuid, "r", POOL, bag, squad).join();
        return bag;
    }

    private void give(Cargo from, int slot, Cargo to) {
        var snap = box.snapshot(from);
        assertTrue(crate.deposit(snap, from, slot));
        assertFalse(crate.deposit(snap, from, slot));
        assertNull(from.at(slot));
        var view = crate.view(null, "crate", 0, random, 2);
        assertTrue(view.transfer(0, item -> to.accept(item, -1)));
        assertFalse(view.transfer(0, item -> fail()));
        assertTrue(crate.search().isEmpty());
    }

    @Test void onlyTheFinalCarrierEarnsTheWorldFindAfterSeveralHandoffs() {
        var a = player();
        var b = player();
        var source = join(a, 1);
        var carrier = join(b, 1);
        var rolled = new Crate(() -> List.of(ITEMS.create("gold_bar", 1)));
        assertTrue(rolled.view(null, "crate", 0, random, 0).transfer(0, item -> source.accept(item, -1)));
        give(source, 3, carrier);
        give(carrier, 3, source);
        give(source, 3, carrier);
        var result = new RaidProgress("map", "out", true, false, 10);
        accounts.settle(b.uuid, "r", HOME, false, false, carrier, result,
                accounts.personal(b.uuid, "r", POOL, false, 0), 0, 10).join();
        accounts.settle(a.uuid, "r", HOME, false, false, source, result,
                accounts.personal(a.uuid, "r", POOL, false, 0), 0, 10).join();
        assertTrue(a.loadout.isEmpty());
        assertEquals(0, a.reports.getFirst().profit);
        assertEquals(0, a.luck.raids.getFirst().net);
        assertEquals(0, a.reports.getFirst().rankDelta);
        assertEquals(1, b.loadout.get(3).amount);
        assertEquals(68000, b.reports.getFirst().profit);
        assertEquals(68000, b.luck.raids.getFirst().net);
        assertEquals(68000, a.stat("extracted_value") + b.stat("extracted_value"));
        assertThrows(CompletionException.class, () -> accounts.settle(b.uuid, "r", HOME, false, false, carrier).join());
    }

    @Test void teammateExitsFirstThenVoidingTheDonorCannotDuplicateAStartingStack() throws IOException {
        var a = player();
        var b = player();
        a.loadout.put(3, ITEMS.create("gold_bar", 2));
        a.secure.add(ITEMS.create("screws", 1));
        var source = join(a, 1);
        var carrier = join(b, 1);
        assertTrue(source.unprotect(0));
        assertFalse(crate.deposit(box.snapshot(source), source, 3));
        assertFalse(crate.deposit(box.snapshot(source), source, 4));
        assertTrue(source.accept(ITEMS.create("gold_bar", 1), -1));
        give(source, 5, carrier);
        accounts.settle(b.uuid, "r", HOME, false, false, carrier).join();
        close(); open();
        var restored = accounts.load(a.uuid, "Owner").join();
        var extracted = accounts.load(b.uuid, "Mate").join();
        assertNull(restored.activeRaid);
        assertEquals(2, restored.loadout.get(3).amount);
        assertEquals(1, restored.secure.getFirst().amount);
        assertEquals(1, extracted.loadout.get(3).amount);
        assertEquals(1, extracted.stat("extracts"));
        assertEquals(68000, extracted.stat("extracted_value"));
        assertTrue(restored.reports.isEmpty());
        assertEquals(1, restored.mail.size());
    }

    @Test void anInsuredItemStaysInTheBagAndOnlyItsRealLossPublishesAClaim() {
        var owner = player();
        owner.autoInsure = true;
        owner.loadout.put(Cargo.PACK, ITEMS.create("pack_1", 1));
        owner.loadout.put(18, ITEMS.create("helmet_1", 1));
        var source = join(owner, 1);
        var insured = source.at(18);
        assertNotNull(insured.insured);
        assertNotNull(insured.insuredAs);
        assertFalse(crate.deposit(box.snapshot(source), source, 18));
        assertSame(insured, source.at(18));
        assertTrue(crate.search().isEmpty());
        var receipt = new Accounts.Receipt();
        accounts.settle(owner.uuid, "r", null, false, false, source, null, null, 0, 20, receipt).join();
        assertEquals(1, owner.claims.stream().filter(c -> insured.uid.equals(c.item.uid)).count());
        assertEquals(1, receipt.remains.stream().filter(i -> insured.uid.equals(i.uid)).count());
    }

    @Test void recoveredStacksKeepTheirOriginalSquadAccountingAcrossASharedCrate() {
        var owner = player();
        var middle = player();
        var mate = player();
        owner.loadout.put(3, ITEMS.create("gold_bar", 1));
        var a = join(owner, 1);
        var b = join(middle, 2);
        var c = join(mate, 1);
        var receipt = new Accounts.Receipt();
        accounts.settle(owner.uuid, "r", null, false, false, a, null,
                accounts.personal(owner.uuid, "r", POOL, false, 0), 0, 10, receipt).join();
        assertTrue(b.accept(receipt.remains.getFirst(), -1));
        give(b, 3, c);
        assertTrue(c.protect(3));
        accounts.settle(mate.uuid, "r", HOME, false, false, c, new RaidProgress("map", "out", true, false, 15),
                accounts.personal(mate.uuid, "r", POOL, false, 0), 0, 20).join();
        assertEquals(0, owner.luck.raids.getFirst().net);
        assertEquals(0, mate.luck.raids.getFirst().net);
        assertEquals(0, mate.reports.getFirst().profit);
        assertEquals(0, mate.reports.getFirst().rankDelta);
        assertEquals("gold_bar", mate.secure.getFirst().id);
    }

    @Test void aFailedExtractionAndVoidedCarrierNeverPersistTheTransferredStack() throws IOException {
        var a = player();
        var b = player();
        var source = join(a, 1);
        var carrier = join(b, 1);
        assertTrue(source.accept(ITEMS.create("tape", 2), -1));
        give(source, 3, carrier);
        assertTrue(carrier.protect(3));
        var file = root.resolve("minestom-data/players/" + b.uuid + ".json");
        byte[] before = Files.readAllBytes(file);
        var journal = Files.createFile(Path.of(file + ".unsaved"));
        assertThrows(CompletionException.class, () -> accounts.settle(b.uuid, "r", HOME, false, false, carrier).join());
        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals("r", b.activeRaid);
        assertTrue(b.secure.isEmpty());
        assertEquals(0, b.stat("extracted_value"));
        Files.delete(journal);
        close(); open();
        for (var beforeRaid : List.of(a, b)) {
            var p = accounts.load(beforeRaid.uuid, "AfterRestart").join();
            assertTrue(p.secure.isEmpty());
            assertTrue(p.loadout.isEmpty());
            assertTrue(p.reports.isEmpty());
            assertEquals(1, p.mail.size());
        }
    }
}
