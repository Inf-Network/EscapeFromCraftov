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
            accounts.release(id);
            accounts.closeRaid("r1");
            accounts.closeRaid("r1");
            Profile rejoined = accounts.load(id, "Fixture").join();
            accounts.attach(rejoined);
            Cargo lobby = accounts.cargo(id, false);
            assertEquals(count, accounts.deliver(id, lobby));
            assertEquals(0, accounts.deliver(id, lobby));
            assertEquals(count, lobby.mailbox().size());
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
            Files.delete(marker);
            accounts.retryClaims();
            store.flush().join();
            assertEquals(count, accounts.deliver(id, lobby));
            assertEquals(0, accounts.deliver(id, lobby));
            assertEquals(count, lobby.mailbox().size());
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
            assertNull(p.loadout.get(Cargo.PACK).insured);
        } finally { accounts.shutdown(); }
    }
}
