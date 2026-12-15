package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import static org.junit.jupiter.api.Assertions.*;

final class DeploymentPolicyTest {
    private static final LootCatalog ITEMS = new LootCatalog();
    private static final Pool POOL = new Pool("rustport", "CONFIDENTIAL");
    private final UUID id = UUID.randomUUID();
    private final Profile profile = new Profile(id, "Fixture");
    private final DeploymentPolicy policy = new DeploymentPolicy(ITEMS);

    private DeploymentPolicy immediate(double loss) {
        return new DeploymentPolicy(ITEMS, Map.of("tiers", Map.of("CONFIDENTIAL", Map.of(
                "entry-fee", 32000, "min-value", 60000)), "insurance", Map.of("loss-chance", loss, "return-minutes", 0)));
    }

    @Test void termsComeFromTheSamePolicyAsTheQuote() {
        assertTrue(policy.terms().contains("普通 8% · 金色 12% · 红色 16%"));
        assertTrue(policy.terms().contains("找回率 70%"));
        assertTrue(policy.terms().contains("关局后 30 分钟"));
        assertTrue(immediate(1).terms().contains("找回率 0%"));
        assertTrue(immediate(0).terms().contains("关局后即可到账"));
        var custom = new DeploymentPolicy(ITEMS, Map.of("tiers", Map.of("NORMAL", Map.of()),
                "insurance", Map.of("rate", .085, "loss-chance", .3333, "return-minutes", 12,
                        "rarity-rate", Map.of("GOLD", .123, "RED", .19))));
        assertTrue(custom.terms().contains("普通 8.5% · 金色 12.3% · 红色 19%"));
        assertTrue(custom.terms().contains("找回率 66.67%"));
        assertTrue(custom.terms().contains("关局后 12 分钟"));
    }

    @Test void countOnlyWhatIsAtRisk() {
        profile.money = 200000;
        profile.secure.add(new ItemRecord("gold_crown", 1));
        profile.stash.add(new ItemRecord("master_chip", 1));
        profile.loadout.put(Cargo.KNIFE, new ItemRecord("gold_crown", 1));
        ItemRecord trial = new ItemRecord("master_chip", 1);
        trial.test = true;
        profile.loadout.put(7, trial);
        profile.loadout.put(3, new ItemRecord("knife_starter", 1));
        assertEquals(0, policy.quote(profile, "SECRET").gear());
        assertNotNull(policy.quote(profile, "SECRET").rejection());
        profile.loadout.put(5, new ItemRecord("gramophone", 1));
        assertEquals(320000, policy.quote(profile, "SECRET").gear());
        assertNull(policy.quote(profile, "SECRET").rejection());
        profile.money = 42999;
        assertNotNull(policy.quote(profile, "SECRET").rejection());
    }

    @Test void insuranceIsOptionalAfterPayingAdmission() {
        ITEMS.starter(profile);
        profile.loadout.put(5, new ItemRecord("gramophone", 1));
        profile.autoInsure = true;
        var quote = policy.quote(profile, "CONFIDENTIAL");
        assertTrue(quote.charged() > 0);
        assertEquals(32000, quote.entry());
        profile.money = quote.entry() + quote.premium() - 1;
        assertNull(policy.quote(profile, "CONFIDENTIAL").rejection());
        assertEquals(0, policy.quote(profile, "CONFIDENTIAL").charged());
        profile.money++;
        assertEquals(quote.premium(), policy.quote(profile, "CONFIDENTIAL").charged());
        profile.autoInsure = false;
        assertEquals(0, policy.quote(profile, "CONFIDENTIAL").charged());
    }

    private Profile load(Accounts accounts) {
        Profile p = accounts.load(id, "Fixture").join();
        accounts.attach(p);
        TestContracts.prepare(p);
        p.loadout.put(5, new ItemRecord("gramophone", 1));
        p.autoInsure = true;
        return p;
    }

    @Test void insuredLossIsReturnedOnceOnlyAfterClosingAndSurvivesLogout(@TempDir Path root) throws Exception {
        var accounts = new Accounts(ProfileStore.open(root, 5000), 5000, ITEMS, immediate(0));
        try {
            Profile p = load(accounts);
            var quote = accounts.quote(id, POOL.tier());
            var bag = accounts.cargo(id, true);
            accounts.begin(id, "r1", POOL, bag).join();
            assertEquals(150000 - quote.entry() - quote.charged(), p.money);
            assertNull(p.deployment.loadout.get(Cargo.PACK).insured);
            assertNotNull(bag.at(Cargo.PACK).insured);
            bag.at(Cargo.PACK).contents = java.util.List.of(new ItemRecord("master_chip", 1));
            accounts.settle(id, "r1", null, false, false, bag).join();
            assertFalse(p.claims.isEmpty());
            assertTrue(p.claims.stream().noneMatch(c -> c.item.insured != null || c.item.hasContents()));
            int count = p.claims.size();
            assertEquals(0, accounts.deliver(id, accounts.cargo(id, false)));
            assertTrue(accounts.insuranceHistory(id).isEmpty());
            accounts.release(id);
            accounts.closeRaid("r1");
            accounts.closeRaid("r1");
            Profile rejoined = accounts.load(id, "Fixture").join();
            accounts.attach(rejoined);
            Cargo lobby = accounts.cargo(id, false);
            assertEquals(count, accounts.deliver(id, lobby));
            assertEquals(0, accounts.deliver(id, lobby));
            assertEquals(count, lobby.mailbox().size());
            var notices = new ArrayList<String>();
            accounts.announceInsurance(id, notices::add);
            accounts.announceInsurance(id, notices::add);
            assertEquals(1, notices.size());
            assertTrue(notices.getFirst().contains("找回 " + count + " 件，未找回 0 件"));
            assertEquals(notices, accounts.insuranceHistory(id));
            accounts.save(id, lobby).join();
            assertEquals(count, rejoined.mailbox.size());
            assertThrows(CompletionException.class, () -> accounts.settle(id, "r1", null, false, false, bag).join());
        } finally { accounts.shutdown(); }
    }

    @Test void reconnectLoadedBeforeRaidCloseAttachesWithTheCommittedDeadline(@TempDir Path root) throws Exception {
        var store = ProfileStore.open(root, 5000);
        var policy = new DeploymentPolicy(ITEMS, Map.of("tiers", Map.of("CONFIDENTIAL", Map.of()),
                "insurance", Map.of("loss-chance", 0, "return-minutes", 30)));
        var accounts = new Accounts(store, 5000, ITEMS, policy);
        try {
            load(accounts);
            Cargo bag = accounts.cargo(id, true);
            accounts.begin(id, "old", POOL, bag).join();
            var luck = accounts.personal(id, "old", POOL, false, 0);
            accounts.settle(id, "old", null, false, false, bag, null, luck, 0, 10).join();
            accounts.release(id);
            var joining = accounts.load(id, "Fixture").join();
            assertEquals("old", joining.claims.getFirst().waitingFor);
            long earliest = policy.deadline(System.currentTimeMillis());
            accounts.closeRaid("old");
            store.flush().join();
            accounts.attach(joining);
            var claim = joining.claims.getFirst();
            assertNull(claim.waitingFor);
            assertTrue(claim.readyAt >= earliest);
            assertNull(joining.luck.raids.getFirst().pending);
            var lobby = accounts.cargo(id, false);
            assertEquals(0, accounts.deliver(id, lobby));
            accounts.save(id, lobby).join();
            accounts.release(id);
            var saved = accounts.load(id, "Fixture").join().claims.getFirst();
            assertNull(saved.waitingFor);
            assertEquals(claim.readyAt, saved.readyAt);
        } finally { accounts.shutdown(); }
    }

    @Test void delayedReturnWaitsForSuccessfulRetry(@TempDir Path root) throws Exception {
        var store = ProfileStore.open(root, 5000);
        var accounts = new Accounts(store, 5000, ITEMS, immediate(0));
        try {
            Profile p = load(accounts);
            Cargo bag = accounts.cargo(id, true);
            accounts.begin(id, "temporary", POOL, bag).join();
            accounts.settle(id, "temporary", null, false, false, bag).join();
            int count = p.claims.size();
            assertTrue(count > 0);
            var marker = root.resolve("minestom-data/players/" + id + ".json.unsaved");
            Files.createFile(marker);
            accounts.closeRaid("temporary");
            store.flush().join();
            Cargo lobby = accounts.cargo(id, false);
            assertEquals(0, accounts.deliver(id, lobby));
            accounts.announceInsurance(id, line -> fail("Uncommitted notice"));
            assertTrue(accounts.insuranceHistory(id).isEmpty());
            Files.delete(marker);
            accounts.retryClaims();
            store.flush().join();
            assertEquals(1, accounts.insuranceHistory(id).size());
            assertEquals(count, accounts.deliver(id, lobby));
            assertEquals(0, accounts.deliver(id, lobby));
            assertEquals(count, lobby.mailbox().size());
            var notices = new ArrayList<String>();
            accounts.announceInsurance(id, notices::add);
            accounts.announceInsurance(id, notices::add);
            assertEquals(1, notices.size());
            assertTrue(notices.getFirst().contains("找回 " + count + " 件，未找回 0 件"));
            assertEquals(notices, accounts.insuranceHistory(id));
        } finally { accounts.shutdown(); }
    }

    @Test void allLostStillClosesAndStaleSaveCannotReviveNotice(@TempDir Path root) throws Exception {
        var store = ProfileStore.open(root, 5000);
        var accounts = new Accounts(store, 5000, ITEMS, immediate(1));
        try {
            var p = load(accounts);
            var bag = accounts.cargo(id, true);
            accounts.begin(id, "lost", POOL, bag).join();
            accounts.settle(id, "lost", null, false, false, bag).join();
            int count = p.insuranceResults.getFirst().eligible;
            assertTrue(count > 0);
            assertTrue(p.claims.isEmpty());
            assertTrue(accounts.insuranceHistory(id).isEmpty());
            accounts.closeRaid("lost");
            store.flush().join();
            var messages = new ArrayList<String>();
            accounts.announceInsurance(id, messages::add);
            assertEquals(1, messages.size());
            assertTrue(messages.getFirst().contains("找回 0 件，未找回 " + count + " 件"));
            store.flush().join();
            p.insuranceResults.getFirst().announced = false;
            store.save(p).join();
            accounts.release(id);
            var rejoined = accounts.load(id, "Fixture").join();
            accounts.attach(rejoined);
            accounts.announceInsurance(id, line -> fail("Replayed notice"));
            assertEquals(messages, accounts.insuranceHistory(id));
            assertTrue(rejoined.mailbox.isEmpty());
        } finally { accounts.shutdown(); }
    }

    @Test void aPreviousLossClosesWithoutModifyingANewerDeployment(@TempDir Path root) throws Exception {
        var store = ProfileStore.open(root, 5000);
        var accounts = new Accounts(store, 5000, ITEMS, immediate(0));
        try {
            var p = load(accounts);
            var bag = accounts.cargo(id, true);
            accounts.begin(id, "old", POOL, bag).join();
            accounts.settle(id, "old", null, false, false, bag).join();
            int count = p.claims.size();
            p.loadout.put(5, new ItemRecord("gramophone", 1));
            var next = accounts.cargo(id, true);
            accounts.begin(id, "new", POOL, next).join();
            long balance = p.money;
            accounts.closeRaid("old");
            store.flush().join();
            assertEquals("new", p.activeRaid);
            assertEquals(balance, p.money);
            accounts.announceInsurance(id, line -> fail("Not in the lobby"));
            accounts.settle(id, "new", null, false, true, next).join();
            accounts.closeRaid("new");
            accounts.release(id);
            var restored = accounts.load(id, "Fixture").join();
            accounts.attach(restored);
            assertEquals(1, restored.insuranceResults.size());
            assertEquals(count, restored.insuranceResults.getFirst().returned);
            assertEquals(count, restored.claims.size());
            assertEquals(balance + 32000, restored.money);
        } finally { accounts.shutdown(); }
    }

    private void loss(Accounts accounts, Profile p, String raid) {
        p.loadout.clear();
        p.loadout.put(Cargo.PACK, ITEMS.create("pack_1", 1));
        p.loadout.put(5, new ItemRecord("gramophone", 1));
        var bag = accounts.cargo(id, true);
        accounts.begin(id, raid, new Pool(raid, POOL.tier()), bag).join();
        accounts.settle(id, raid, null, false, false, bag).join();
    }

    private List<String> historyMaps(Accounts accounts) {
        return accounts.insuranceHistory(id).stream().map(line -> line.split(" · ")[1]).toList();
    }

    @Test void lateCloseBecomesNewestEvenAfterPruningAndReload(@TempDir Path root) throws Exception {
        var store = ProfileStore.open(root, 5000);
        var accounts = new Accounts(store, 5000, ITEMS, immediate(0));
        try {
            var p = load(accounts);
            p.money = 500000;
            var sent = new ArrayList<String>();
            loss(accounts, p, "A");
            for (String raid : List.of("B", "C", "D")) {
                loss(accounts, p, raid);
                accounts.closeRaid(raid);
                store.flush().join();
                accounts.announceInsurance(id, sent::add);
            }
            assertEquals(List.of("D", "C", "B"), historyMaps(accounts));
            accounts.release(id);
            accounts.closeRaid("A");
            store.flush().join();
            p = accounts.load(id, "Fixture").join();
            accounts.attach(p);
            accounts.announceInsurance(id, sent::add);
            assertEquals(4, sent.size());
            assertEquals(List.of("A", "D", "C"), historyMaps(accounts));
            store.closeClaims(id, "B", 100).join(); // A repeated close must not reorder history.
            assertEquals(List.of("A", "D", "C"), historyMaps(accounts));
            loss(accounts, p, "E"); // Prune previously announced receipts while E is pending.
            accounts.release(id);
            accounts.attach(accounts.load(id, "Fixture").join());
            assertEquals(List.of("A", "D", "C"), historyMaps(accounts));
            assertEquals(4, accounts.lobbyProfile(id).insuranceResults.size());
            accounts.closeRaid("E");
            store.flush().join();
            assertEquals(List.of("E", "A", "D"), historyMaps(accounts));
        } finally { accounts.shutdown(); }
    }

    @Test void retryingAnEarlierClosePreservesOrderOnDiskAndDuringPruning(@TempDir Path root) throws Exception {
        var store = ProfileStore.open(root, 5000);
        var accounts = new Accounts(store, 5000, ITEMS, immediate(0));
        try {
            var p = load(accounts);
            p.money = 500000;
            loss(accounts, p, "A");
            loss(accounts, p, "B");
            var marker = root.resolve("minestom-data/players/" + id + ".json.unsaved");
            Files.createFile(marker);
            accounts.closeRaid("A");
            store.flush().join();
            long firstDeadline = p.claims.getFirst().readyAt;
            Files.delete(marker);
            accounts.closeRaid("B");
            store.flush().join();
            assertEquals(List.of("B"), historyMaps(accounts));
            accounts.retryClaims();
            store.flush().join();
            assertEquals(List.of("B", "A"), historyMaps(accounts));
            accounts.release(id);
            p = accounts.load(id, "Fixture").join();
            accounts.attach(p);
            assertEquals(List.of("B", "A"), historyMaps(accounts));
            assertEquals(firstDeadline, p.claims.getFirst().readyAt);
            var messages = new ArrayList<String>();
            accounts.announceInsurance(id, messages::add);
            for (String raid : List.of("C", "D")) {
                loss(accounts, p, raid);
                accounts.closeRaid(raid);
                store.flush().join();
                accounts.announceInsurance(id, messages::add);
            }
            assertEquals(4, messages.size());
            loss(accounts, p, "E");
            accounts.release(id);
            p = accounts.load(id, "Fixture").join();
            accounts.attach(p);
            assertEquals(List.of("D", "C", "B"), historyMaps(accounts));
            assertEquals(4, p.insuranceResults.size());
            assertTrue(p.insuranceResults.stream().noneMatch(r -> r.raid.equals("A")));
            assertEquals(5, p.claims.size());
            accounts.closeRaid("E");
            store.flush().join();
            var lobby = accounts.cargo(id, false);
            assertEquals(5, accounts.deliver(id, lobby));
            assertEquals(0, accounts.deliver(id, lobby));
        } finally { accounts.shutdown(); }
    }

    @Test void failedAcknowledgementThenImmediateDisconnectDoesNotReplayChat(@TempDir Path root) throws Exception {
        var store = ProfileStore.open(root, 5000);
        var accounts = new Accounts(store, 5000, ITEMS, immediate(0));
        try {
            var p = load(accounts);
            loss(accounts, p, "A");
            accounts.closeRaid("A");
            store.flush().join();
            var marker = root.resolve("minestom-data/players/" + id + ".json.unsaved");
            Files.createFile(marker);
            var sent = new ArrayList<String>();
            accounts.announceInsurance(id, sent::add);
            accounts.release(id); // No ordinary save to persist the in-memory flag.
            store.flush().join();
            Files.delete(marker);
            var next = accounts.load(id, "Fixture").join();
            assertFalse(next.insuranceResults.getFirst().announced);
            accounts.attach(next);
            accounts.announceInsurance(id, sent::add);
            assertEquals(1, sent.size());
            accounts.retryClaims();
            accounts.retryClaims();
            store.flush().join();
            accounts.release(id);
            var saved = accounts.load(id, "Fixture").join();
            assertTrue(saved.insuranceResults.getFirst().announced);
            assertEquals(1, saved.claims.size());
            assertTrue(saved.mailbox.isEmpty());
            accounts.attach(saved);
            var lobby = accounts.cargo(id, false);
            assertEquals(1, accounts.deliver(id, lobby));
            assertEquals(0, accounts.deliver(id, lobby));
        } finally { accounts.shutdown(); }
    }

    @Test void offlineRetryAcknowledgesOnlyTheNoticeThatWasSent(@TempDir Path root) throws Exception {
        var store = ProfileStore.open(root, 5000);
        var accounts = new Accounts(store, 5000, ITEMS, immediate(0));
        try {
            var p = load(accounts);
            loss(accounts, p, "A");
            loss(accounts, p, "B");
            accounts.closeRaid("A");
            store.flush().join();
            var marker = root.resolve("minestom-data/players/" + id + ".json.unsaved");
            Files.createFile(marker);
            var sent = new ArrayList<String>();
            accounts.announceInsurance(id, sent::add);
            store.flush().join();
            accounts.release(id);
            Files.delete(marker);
            accounts.closeRaid("B");
            accounts.retryClaims();
            store.flush().join();
            var saved = accounts.load(id, "Fixture").join();
            assertEquals(2, saved.claims.size());
            assertTrue(saved.insuranceResults.getFirst().announced);
            assertFalse(saved.insuranceResults.getLast().announced);
            accounts.attach(saved);
            accounts.announceInsurance(id, sent::add);
            assertEquals(2, sent.size());
            assertTrue(sent.getFirst().contains(" · A · "));
            assertTrue(sent.getLast().contains(" · B · "));
        } finally { accounts.shutdown(); }
    }

    @Test void failedChatOrReceiptWriteCannotSpendOrDuplicateAClaim(@TempDir Path root) throws Exception {
        var store = ProfileStore.open(root, 5000);
        var accounts = new Accounts(store, 5000, ITEMS, immediate(0));
        try {
            var p = load(accounts);
            var bag = accounts.cargo(id, true);
            accounts.begin(id, "receipt", POOL, bag).join();
            accounts.settle(id, "receipt", null, false, false, bag).join();
            accounts.closeRaid("receipt");
            store.flush().join();
            var lines = new ArrayList<String>();
            accounts.announceInsurance(id, line -> { throw new IllegalStateException("Disconnected"); });
            assertFalse(p.insuranceResults.getFirst().announced);
            var marker = root.resolve("minestom-data/players/" + id + ".json.unsaved");
            Files.createFile(marker);
            accounts.announceInsurance(id, lines::add);
            store.flush().join();
            accounts.announceInsurance(id, lines::add);
            assertEquals(1, lines.size());
            Files.delete(marker);
            var lobby = accounts.cargo(id, false);
            int count = p.claims.size();
            assertTrue(count > 0);
            assertEquals(count, accounts.deliver(id, lobby));
            accounts.save(id, lobby).join();
            accounts.release(id);
            var rejoined = accounts.load(id, "Fixture").join();
            accounts.attach(rejoined);
            accounts.announceInsurance(id, lines::add);
            assertEquals(1, lines.size());
            assertEquals(count, rejoined.mailbox.size());
            assertTrue(rejoined.claims.isEmpty());
        } finally { accounts.shutdown(); }
    }

    @Test void failedDeathDoesNotRegisterOrRetainAClaim(@TempDir Path root) throws Exception {
        var store = ProfileStore.open(root, 5000);
        var accounts = new Accounts(store, 5000, ITEMS, immediate(0));
        try {
            Profile p = load(accounts);
            Cargo bag = accounts.cargo(id, true);
            accounts.begin(id, "broken", POOL, bag).join();
            var marker = root.resolve("minestom-data/players/" + id + ".json.unsaved");
            Files.createFile(marker);
            assertThrows(CompletionException.class,
                    () -> accounts.settle(id, "broken", null, false, false, bag).join());
            assertTrue(p.claims.isEmpty());
            assertTrue(p.insuranceResults.isEmpty());
            accounts.release(id);
            Files.delete(marker);
            accounts.closeRaid("broken");
            assertThrows(CompletionException.class, () -> accounts.load(id, "again").join());
        } finally { accounts.shutdown(); }
    }

    @Test void extractionConsumesInsuranceWithoutAnyClaim(@TempDir Path root) throws Exception {
        var accounts = new Accounts(ProfileStore.open(root, 5000), 5000, ITEMS, immediate(0));
        try {
            Profile p = load(accounts);
            Cargo bag = accounts.cargo(id, true);
            accounts.begin(id, "r2", POOL, bag).join();
            var exit = new ExitLayout.Exit("e", "常驻", Pos.ZERO, 2, ExitLayout.Type.ALWAYS, 2, 0, 0, 0, "", 0, 1);
            accounts.settle(id, "r2", exit, false, false, bag).join();
            assertTrue(p.claims.isEmpty());
            assertTrue(p.insuranceResults.isEmpty());
            assertNull(p.loadout.get(Cargo.PACK).insured);
            assertNull(p.loadout.get(Cargo.PACK).insuredAs);
            assertTrue(p.money < 118000);
        } finally { accounts.shutdown(); }
    }

    @Test void voidRefundsBothChargesWithoutClaims(@TempDir Path root) throws Exception {
        var accounts = new Accounts(ProfileStore.open(root, 5000), 5000, ITEMS, immediate(0));
        try {
            Profile p = load(accounts);
            Cargo bag = accounts.cargo(id, true);
            accounts.begin(id, "r3", POOL, bag).join();
            assertTrue(p.deployment.premium > 0);
            accounts.settle(id, "r3", null, false, true, bag).join();
            assertEquals(150000, p.money);
            assertEquals(1, p.mail.size());
            assertEquals(5000, p.mail.getFirst().money);
            assertTrue(p.claims.isEmpty());
            assertTrue(p.insuranceResults.isEmpty());
            assertNull(p.loadout.get(Cargo.PACK).insured);
        } finally { accounts.shutdown(); }
    }
}
