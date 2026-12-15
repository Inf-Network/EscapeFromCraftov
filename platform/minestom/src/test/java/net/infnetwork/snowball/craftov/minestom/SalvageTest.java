package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.Crate;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.minestom.rank.RaidProgress;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

final class SalvageTest {
    private static final Pool POOL = new Pool("proving", "NORMAL");
    private static final ExitLayout.Exit HOME = new ExitLayout.Exit("home", "出口", Pos.ZERO, 2,
            ExitLayout.Type.ALWAYS, 3, 0, 0, 0, "", 0, 1);
    private static final LootCatalog ITEMS = new LootCatalog();
    @TempDir Path root;
    private Accounts accounts;
    private Profile owner, carrier;

    private void open() throws IOException {
        var policy = new DeploymentPolicy(ITEMS, Map.of("tiers", Map.of("NORMAL", Map.of()),
                "insurance", Map.of("loss-chance", 0, "return-minutes", 0)));
        accounts = new Accounts(ProfileStore.open(root, 5000), 5000, ITEMS, policy);
    }

    private Profile player() {
        Profile p = accounts.load(UUID.randomUUID(), "Player").join();
        accounts.attach(p);
        p.loadout.clear();
        p.secure.clear();
        p.autoInsure = true;
        return p;
    }

    @BeforeEach void start() throws IOException {
        open();
        owner = player();
        owner.loadout.put(Cargo.PACK, ITEMS.create("pack_1", 1));
        owner.secure.add(ITEMS.create("pocket_watch", 1));
        carrier = player();
    }
    @AfterEach void close() { accounts.shutdown(); }

    private Cargo deploy(Profile p) {
        Cargo bag = accounts.cargo(p.uuid, true);
        accounts.begin(p.uuid, "r", POOL, bag).join();
        return bag;
    }
    private List<ItemRecord> lose(Profile p, Cargo bag) {
        var receipt = new Accounts.Receipt();
        accounts.settle(p.uuid, "r", null, false, false, bag, null, null, 0, 0, receipt).join();
        return receipt.remains;
    }
    private Cargo take() {
        var bag = deploy(owner);
        var sample = ITEMS.create("bandage", 1);
        sample.test = true;
        assertTrue(bag.accept(sample, -1));
        var result = lose(owner, bag);
        assertEquals(1, result.size());
        assertEquals("pack_1", result.getFirst().id);
        assertEquals("pocket_watch", owner.secure.getFirst().id);
        assertEquals(1, owner.claims.size());
        assertTrue(owner.loadout.isEmpty());
        var carried = deploy(carrier);
        assertTrue(carried.accept(result.getFirst(), -1));
        return carried;
    }

    @Test void anotherLossKeepsTheTicketAndThirdPlayerCanExtractItOnce() throws IOException {
        var carried = take();
        String uid = owner.claims.getFirst().item.uid;
        var second = lose(carrier, carried);
        assertTrue(carrier.claims.isEmpty());
        var third = player();
        var bag = deploy(third);
        assertTrue(bag.accept(second.getFirst(), -1));
        accounts.settle(third.uuid, "r", HOME, false, false, bag).join();
        assertTrue(owner.claims.isEmpty());
        assertNull(third.loadout.get(Cargo.PACK).insured);
        assertEquals(uid, third.loadout.get(Cargo.PACK).uid);
        assertThrows(CompletionException.class, () -> accounts.settle(third.uuid, "r", HOME, false, false, bag).join());
        accounts.closeRaid("r");
        assertEquals(0, accounts.deliver(owner.uuid, accounts.cargo(owner.uuid, false)));
        close(); open();
        assertTrue(accounts.load(owner.uuid, "Owner").join().claims.isEmpty());
        assertEquals(uid, accounts.load(third.uuid, "Third").join().loadout.get(Cargo.PACK).uid);
    }

    @Test void offlineOwnerOnlySeesTheFinalSplitAfterOneItemWasCarriedOut() throws IOException {
        owner.loadout.put(Cargo.HEAD, ITEMS.create("helmet_2", 1));
        var remains = lose(owner, deploy(owner));
        assertEquals(2, owner.claims.size());
        accounts.release(owner.uuid);
        var bag = deploy(carrier);
        assertTrue(bag.accept(remains.getFirst(), -1));
        accounts.settle(carrier.uuid, "r", HOME, false, false, bag).join();
        accounts.closeRaid("r");
        close(); open();
        var restored = accounts.load(owner.uuid, "Owner").join();
        accounts.attach(restored);
        var messages = new java.util.ArrayList<String>();
        accounts.announceInsurance(owner.uuid, messages::add);
        assertEquals(1, messages.size());
        assertTrue(messages.getFirst().contains("找回 1 件，未找回 1 件（其中 1 件因被带出撤销理赔）"));
        assertEquals(1, restored.claims.size());
        assertNotEquals(remains.getFirst().uid, restored.claims.getFirst().item.uid);
        close(); open();
        accounts.attach(accounts.load(owner.uuid, "Owner").join());
        accounts.announceInsurance(owner.uuid, line -> fail("Replayed notice"));
        assertEquals(messages, accounts.insuranceHistory(owner.uuid));
        assertEquals(1, accounts.deliver(owner.uuid, accounts.cargo(owner.uuid, false)));
    }

    @Test void voidedCarrierLosesTheFindAndOwnerRecoversExactlyOnce() throws IOException {
        take();
        close(); open();
        Profile a = accounts.load(owner.uuid, "Owner").join();
        accounts.attach(a);
        var lobby = accounts.cargo(a.uuid, false);
        assertEquals(1, accounts.deliver(a.uuid, lobby));
        assertEquals(0, accounts.deliver(a.uuid, lobby));
        var b = accounts.load(carrier.uuid, "Other").join();
        assertTrue(b.loadout.isEmpty());
        assertEquals(1, b.mail.size());
    }

    @Test void voidingTheOwnersNextRaidDoesNotRestoreTheAlreadyExtractedReturn() throws IOException {
        Cargo carried = take();
        owner.loadout.put(3, ITEMS.create("bandage", 1));
        accounts.begin(owner.uuid, "later", POOL).join();
        var write = accounts.settle(carrier.uuid, "r", HOME, false, false, carried);
        close();
        write.join();
        open();
        var saved = accounts.load(owner.uuid, "Owner").join();
        assertEquals("bandage", saved.loadout.get(3).id);
        assertEquals(1, saved.mail.size());
        assertTrue(saved.claims.isEmpty());
        assertTrue(saved.mailbox.isEmpty());
        assertEquals("pack_1", accounts.load(carrier.uuid, "Other").join().loadout.get(Cargo.PACK).id);
    }

    @Test void onlyRealInventoryCellsCanMoveToTheSharedBag() {
        var bag = deploy(owner);
        var mixed = bag.at(Cargo.PACK);
        var trial = ITEMS.create("bandage", 1);
        trial.test = true;
        mixed.contents = List.of(trial, ITEMS.create("screws", 2), ITEMS.create("knife_starter", 1));
        var drops = lose(owner, bag);
        assertEquals(List.of("pack_1", "screws"), drops.stream().map(item -> item.id).toList());
        assertNull(drops.getFirst().contents);
        assertEquals(2, drops.getLast().amount);
        assertNull(owner.claims.getFirst().item.contents);
    }

    @Test void foreignSingletonAndMergedGoldCannotBuyRankXpOrAnExtractionTask() {
        owner.autoInsure = false;
        owner.loadout.put(3, ITEMS.create("gold_bar", 1));
        owner.loadout.put(4, ITEMS.create("lion_statue", 1));
        carrier.loadout.put(3, ITEMS.create("gold_bar", 1));
        TestContracts.prepare(carrier);
        var task = carrier.tasks.getFirst();
        task.kind = "EXTRACT_VALUE";
        task.target = 30000;
        var receiver = deploy(carrier);
        var drops = lose(owner, deploy(owner));
        for (var item : drops) assertTrue(receiver.accept(item, -1));
        assertEquals(2, receiver.at(3).amount);
        var result = new RaidProgress("map", "out", true, false, 10);
        accounts.settle(carrier.uuid, "r", HOME, false, false, receiver, result, null, 0, 10).join();
        var report = carrier.reports.getFirst();
        assertEquals(0, report.profit);
        assertEquals(0, report.rankDelta);
        assertEquals(150, report.xp); // Only the base exit credit from the receiver's own gear.
        assertEquals(0, carrier.stat("extracted_value"));
        assertFalse(carrier.tasks.getFirst().done);
        assertEquals(2, carrier.loadout.get(3).amount);
    }

    @Test void onlyMissingUnitsAreExcludedAndNewFindsRemainProfitable() {
        owner.loadout.clear();
        owner.loadout.put(3, ITEMS.create("gold_bar", 1));
        owner.secure.add(ITEMS.create("gold_bar", 1));
        var receiver = deploy(carrier);
        assertTrue(receiver.accept(lose(owner, deploy(owner)).getFirst(), -1));
        assertTrue(receiver.accept(ITEMS.create("gold_bar", 1), -1));
        assertTrue(receiver.protect(3));
        accounts.settle(carrier.uuid, "r", HOME, false, false, receiver).join();
        assertEquals(68000, carrier.reports.getFirst().profit);
        assertEquals(68000, carrier.stat("extracted_value"));
    }

    private ItemRecord dropAward() {
        owner.loadout.clear();
        owner.luck.jackpots.put("master_chip", 1000);
        var session = accounts.personal(owner.uuid, "r", POOL, false, 0);
        var bag = deploy(owner);
        var view = new Crate(List::of).view(session, "crate", 0, new java.util.Random(31), System.currentTimeMillis());
        assertTrue(view.transfer(0, item -> bag.accept(item, -1)));
        var receipt = new Accounts.Receipt();
        accounts.settle(owner.uuid, "r", null, false, false, bag, null, session, 0, 10, receipt).join();
        assertEquals(0, owner.luck.quota);
        var award = receipt.remains.getFirst();
        assertEquals(900000, owner.luck.raids.getFirst().pending.refunds.get(award.uid));
        return award;
    }

    @Test void payoutKeepsItsOriginThroughTwoLossesAndASecureReturn() throws IOException {
        var item = dropAward();
        var middle = deploy(carrier);
        assertTrue(middle.accept(item, -1));
        var again = lose(carrier, middle).getFirst();
        assertEquals(item.uid, again.uid);
        var last = player();
        var bag = deploy(last);
        assertTrue(bag.accept(again, -1));
        assertTrue(bag.protect(3));
        assertTrue(lose(last, bag).isEmpty());
        assertEquals(item.uid, last.secure.getFirst().uid);
        assertTrue(owner.luck.raids.getFirst().pending.refunds.isEmpty());
        accounts.closeRaid("r");
        close(); open();
        var original = accounts.load(owner.uuid, "Owner").join();
        assertEquals(0, original.luck.quota);
        assertNull(original.luck.raids.getFirst().pending);
    }

    @Test void unkeptPayoutIsRefundedOnceWhenTheCarrierIsVoided() throws IOException {
        var item = dropAward();
        assertTrue(deploy(carrier).accept(item, -1));
        for (int i = 0; i < 2; i++) {
            close(); open();
            var original = accounts.load(owner.uuid, "Owner").join();
            assertEquals(900000, original.luck.quota);
            assertNull(original.luck.raids.getFirst().pending);
            assertTrue(accounts.load(carrier.uuid, "Other").join().loadout.isEmpty());
        }
    }

    @Test void revokingInsuranceCorrectsHistoryEvenWhenTheOwnerIsInAnotherRaid() throws IOException {
        owner.loadout.clear();
        owner.loadout.put(Cargo.HEAD, ITEMS.create("helmet_6", 1));
        var session = accounts.personal(owner.uuid, "r", POOL, false, 0);
        var bag = deploy(owner);
        var receipt = new Accounts.Receipt();
        accounts.settle(owner.uuid, "r", null, false, false, bag, null, session, 0, 10, receipt).join();
        assertEquals(-35200, owner.luck.raids.getFirst().net);
        assertEquals(0, owner.luck.boostRaids);
        var later = accounts.personal(owner.uuid, "later", POOL, false, 0);
        var next = accounts.cargo(owner.uuid, true);
        accounts.begin(owner.uuid, "later", POOL, next).join();
        var other = deploy(carrier);
        assertTrue(other.accept(receipt.remains.getFirst(), -1));
        accounts.settle(carrier.uuid, "r", HOME, false, false, other).join();
        assertEquals(-255200, owner.luck.raids.getFirst().net);
        assertEquals(3, owner.luck.boostRaids);
        assertTrue(owner.luck.raids.getFirst().compensated);
        accounts.closeRaid("r");
        accounts.settle(owner.uuid, "later", HOME, false, false, next, null, later, 0, 10).join();
        close(); open();
        var saved = accounts.load(owner.uuid, "Owner").join();
        assertTrue(saved.claims.isEmpty());
        assertEquals(3, saved.luck.boostRaids);
        assertEquals(2, saved.luck.raids.size());
        assertEquals(-255200, saved.luck.raids.getLast().net);
        assertFalse(saved.luck.raids.getLast().open);
        assertTrue(saved.luck.raids.getLast().compensated);
    }

    @Test void assigningAnInstanceIdDoesNotMakeOwnGearANewRedFind() {
        owner.loadout.put(3, ITEMS.create("lion_statue", 1));
        assertNull(owner.loadout.get(3).uid);
        var session = accounts.personal(owner.uuid, "r", POOL, false, 0);
        var bag = deploy(owner);
        assertNotNull(bag.at(3).uid);
        accounts.settle(owner.uuid, "r", HOME, false, false, bag, null, session, 0, 10).join();
        assertFalse(owner.luck.raids.getFirst().red);
        assertEquals(0, owner.reports.getFirst().profit);
    }

    private Cargo join(Profile p, int squad) {
        var bag = accounts.cargo(p.uuid, true);
        accounts.begin(p.uuid, "r", POOL, bag, squad).join();
        return bag;
    }

    @Test void teammateRecoversUninsuredUidThroughAnEnemyWithoutCreatingALoss() throws IOException {
        owner.autoInsure = false;
        owner.loadout.clear();
        owner.loadout.put(3, ITEMS.create("lion_statue", 1));
        var middle = player();
        var a = join(owner, 1);
        var b = join(middle, 2);
        var c = join(carrier, 1);
        var receipt = new Accounts.Receipt();
        accounts.settle(owner.uuid, "r", null, false, false, a, null,
                accounts.personal(owner.uuid, "r", POOL, false, 0), 0, 10, receipt).join();
        assertEquals(0, owner.luck.boostRaids);
        assertTrue(b.accept(receipt.remains.getFirst(), -1));
        var item = lose(middle, b).getFirst();
        assertTrue(c.accept(item, -1));
        accounts.settle(carrier.uuid, "r", HOME, false, false, c, null,
                accounts.personal(carrier.uuid, "r", POOL, false, 0), 0, 10).join();
        assertEquals(0, carrier.luck.raids.getFirst().net);
        assertEquals(0, carrier.reports.getFirst().profit);
        assertEquals(0, owner.luck.raids.getFirst().net);
        close(); open();
        var saved = accounts.load(owner.uuid, "Owner").join();
        assertEquals(0, saved.luck.boostRaids);
        assertFalse(saved.luck.raids.getFirst().compensated);
        assertNull(saved.luck.raids.getFirst().pending);
    }

    @Test void twoConcurrentExtractionsCannotSpendTheSameMissingUnit() {
        owner.loadout.clear();
        owner.loadout.put(3, ITEMS.create("gold_bar", 1));
        var other = player();
        var a = join(owner, 1);
        var b = join(carrier, 2);
        var c = join(other, 3);
        assertTrue(b.accept(lose(owner, a).getFirst(), -1));
        assertTrue(c.accept(ITEMS.create("gold_bar", 1), -1));
        var first = accounts.settle(carrier.uuid, "r", HOME, false, false, b);
        var next = accounts.settle(other.uuid, "r", HOME, false, false, c);
        first.join(); next.join();
        assertEquals(0, carrier.reports.getFirst().profit);
        assertEquals(68000, other.reports.getFirst().profit);
    }

    @Test void failedSquadCreditReleasesTheQuantityAndDoesNotChangeTheOwnersLoss() throws IOException {
        owner.loadout.clear();
        owner.loadout.put(3, ITEMS.create("gold_bar", 1));
        var other = player();
        var a = join(owner, 1);
        var b = join(carrier, 1);
        var c = join(other, 1);
        var receipt = new Accounts.Receipt();
        accounts.settle(owner.uuid, "r", null, false, false, a, null,
                accounts.personal(owner.uuid, "r", POOL, false, 0), 0, 10, receipt).join();
        assertTrue(b.accept(receipt.remains.getFirst(), -1));
        Path marker = Files.createFile(root.resolve("minestom-data/players/" + owner.uuid + ".json.unsaved"));
        assertThrows(CompletionException.class, () -> accounts.settle(carrier.uuid, "r", HOME, false, false, b).join());
        assertEquals(-68000, owner.luck.raids.getFirst().net);
        Files.delete(marker);
        assertTrue(c.accept(ITEMS.create("gold_bar", 1), -1));
        accounts.settle(other.uuid, "r", HOME, false, false, c, null,
                accounts.personal(other.uuid, "r", POOL, false, 0), 0, 10).join();
        assertEquals(0, other.reports.getFirst().profit);
        assertEquals(0, owner.luck.raids.getFirst().net);
    }

    @Test void consumedStackDoesNotReduceATeammatesIndependentFind() {
        verifyConsumedStack(1, 0);
    }

    @Test void onlyTheOneRemainingUnitCanBeDeductedAfterPartialConsumption() {
        verifyConsumedStack(2, 1);
    }

    private void verifyConsumedStack(int initial, int left) {
        owner.autoInsure = false;
        owner.loadout.clear();
        owner.loadout.put(3, ITEMS.create("painkiller", initial));
        owner.loadout.put(4, ITEMS.create("screws", 1)); // Keep a body even after consuming the entire stack.
        var a = join(owner, 1);
        var b = join(carrier, 1);
        assertTrue(a.consume(3, a.at(3), 1));
        var receipt = new Accounts.Receipt();
        accounts.settle(owner.uuid, "r", null, false, false, a, null,
                accounts.personal(owner.uuid, "r", POOL, false, 0), 0, 10, receipt).join();
        assertEquals(left, receipt.remains.stream().filter(i -> i.id.equals("painkiller")).mapToInt(i -> i.amount).sum());
        for (var item : receipt.remains) if (item.id.equals("painkiller")) assertTrue(b.accept(item, -1));
        assertTrue(b.accept(ITEMS.create("painkiller", 1), -1));
        accounts.settle(carrier.uuid, "r", HOME, false, false, b, null,
                accounts.personal(carrier.uuid, "r", POOL, false, 0), 0, 10).join();
        long price = ITEMS.value("painkiller");
        assertEquals(price, carrier.reports.getFirst().profit);
        assertEquals(price, carrier.luck.raids.getFirst().net);
        assertEquals(-price - ITEMS.value("screws"), owner.luck.raids.getFirst().net);
    }

    @Test void failedDeathCannotExposeASearchableCopy() throws IOException {
        var bag = deploy(owner);
        var receipt = new Accounts.Receipt();
        var marker = Files.createFile(root.resolve("minestom-data/players/" + owner.uuid + ".json.unsaved"));
        assertThrows(CompletionException.class, () -> accounts.settle(owner.uuid, "r", null, false, false, bag,
                null, null, 0, 0, receipt).join());
        assertTrue(receipt.remains.isEmpty());
        assertEquals("r", owner.activeRaid);
        assertTrue(owner.claims.isEmpty());
        Files.delete(marker);
    }
}
