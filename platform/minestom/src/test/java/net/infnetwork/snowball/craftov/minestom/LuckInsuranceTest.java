package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.Crate;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.PersonalLuck;
import net.infnetwork.snowball.craftov.minestom.rank.RaidProgress;
import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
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

/** Exercise the actual claim batch and the luck ledger through one atomic account settlement. */
@Timeout(15)
final class LuckInsuranceTest {
    private static final LootCatalog ITEMS = new LootCatalog();
    private static final Pool NORMAL = new Pool("rustport", "NORMAL");
    private static final Pool HARD = new Pool("rustport", "CONFIDENTIAL");
    private static final Exit PAID = new Exit("boat", "码头", Pos.ZERO, 3, Type.PAID, 8, 12000, 0, 0, "", 0, 1);
    private static final RaidProgress LOSS = new RaidProgress("锈港", "行动失败", true, false, 240);
    private static final RaidProgress WIN = new RaidProgress("锈港", "撤离成功 · 码头", true, false, 240);
    private final UUID id = UUID.randomUUID();
    @TempDir Path root;
    private ProfileStore store;
    private Accounts accounts;
    private Profile p;
    private Cargo bag;
    private PersonalLuck luck;

    private void deploy(Pool pool, double loss, long balance) throws IOException {
        deploy(pool, loss, balance, 0);
    }

    private void deploy(Pool pool, double loss, long balance, long xp) throws IOException {
        // Only the roll and wait are deterministic here. The bot uses all the shipped settings.
        var policy = new DeploymentPolicy(ITEMS, Map.of("tiers", Map.of("NORMAL", Map.of(),
                "CONFIDENTIAL", Map.of("entry-fee", 32000, "min-value", 60000)),
                "insurance", Map.of("loss-chance", loss, "return-minutes", 0)));
        store = ProfileStore.open(root, 5000);
        accounts = new Accounts(store, 5000, ITEMS, policy);
        p = accounts.load(id, "Fixture").join();
        accounts.attach(p);
        TestContracts.prepare(p);
        p.loadout.clear();
        var helmet = new ItemRecord("helmet_6", 1);
        helmet.uid = "current";
        helmet.dura = 60.0;
        p.loadout.put(Cargo.HEAD, helmet);
        p.claims.add(new Profile.Claim(new ItemRecord("armor_6", 1), Long.MAX_VALUE));
        p.level = 3;
        p.xp = xp;
        p.money = balance;
        p.autoInsure = true;
        assertEquals(35200, accounts.quote(id, pool.tier()).premium());
        bag = accounts.cargo(id, true);
        luck = accounts.personal(id, "r", pool, false, 10);
        accounts.begin(id, "r", pool, bag).join();
        for (int i = 0; i < 3; i++) new Crate(List::of).view(luck, "crate", 0, new Random(1), System.currentTimeMillis());
    }

    @AfterEach void close() { if (accounts != null) accounts.shutdown(); }

    private void lose() {
        accounts.settle(id, "r", null, false, false, bag, LOSS, luck, 0, 4810).join();
    }

    @Test void returnedConditionReducesLossBeforeWagesAndNeverAgainOnDelivery() throws IOException {
        deploy(NORMAL, 0, 150000);
        assertEquals(id + ":r", bag.at(Cargo.HEAD).insured);
        bag.at(Cargo.HEAD).dura = 30.0;
        lose();
        assertEquals(2, p.claims.size());
        var pending = p.claims.getLast();
        assertEquals("r", pending.waitingFor);
        assertEquals(137500, ITEMS.gearValue(pending.item));
        assertEquals(-117700, p.luck.raids.getFirst().net); // -220000 -35200 +137500
        assertTrue(p.luck.raids.getFirst().qualified);
        assertEquals(0, p.luck.boostRaids);
        assertEquals(0, p.luck.quota);
        assertTrue(p.luck.raids.getFirst().pending.wageDue);
        assertThrows(CompletionException.class, this::lose);
        assertEquals(0, accounts.deliver(id, accounts.cargo(id, false)));
        accounts.closeRaid("r");
        accounts.closeRaid("r");
        store.flush().join();
        long quota = p.luck.quota;
        assertEquals(ITEMS.luck().income("NORMAL", 0, 240, 3, ITEMS.luck().multiplier(p.luck)), quota);
        var lobby = accounts.cargo(id, false);
        assertEquals(1, accounts.deliver(id, lobby));
        assertEquals(0, accounts.deliver(id, lobby));
        accounts.save(id, lobby).join();
        accounts.shutdown();
        accounts = new Accounts(root, 5000, ITEMS);
        var after = accounts.load(id, "Fixture").join();
        assertEquals(1, after.claims.size());
        assertEquals(1, after.mailbox.size());
        assertEquals(1, after.luck.raids.size());
        assertEquals(-117700, after.luck.raids.getFirst().net);
        assertEquals(quota, after.luck.quota);
        assertEquals(114800, after.money);
        assertEquals(1, after.stat("deaths"));
        assertEquals(1, after.reports.size());
        var report = after.reports.getFirst();
        assertEquals(137500, report.lostValue);
        assertEquals(-14, report.rankDelta);
        assertEquals(986, after.rankPoints);
        assertEquals(40, after.xp);
        assertEquals(40, after.seasonXp);
    }

    @Test void rankedExtractionPaysOnceAcrossReplaysAndRestart() throws IOException {
        deploy(NORMAL, 0, 150000, RankRules.nextLevel(3) - 1);
        assertTrue(bag.accept(new ItemRecord("gold_bar", 1), -1));
        accounts.score(id, "kills");
        accounts.score(id, "ai_kills");
        accounts.score(id, "revives");
        var save = accounts.settle(id, "r", PAID, false, false, bag, WIN, luck, 1, 4810);
        assertThrows(CompletionException.class, () ->
                accounts.settle(id, "r", PAID, false, false, bag, WIN, luck, 1, 4810).join());
        save.join();
        accounts.shutdown();
        accounts = new Accounts(root, 5000, ITEMS);
        var after = accounts.load(id, "Fixture").join();
        accounts.attach(after);
        assertThrows(CompletionException.class, this::lose);
        assertEquals(1, after.stat("raids"));
        assertEquals(1, after.stat("extracts"));
        assertEquals(1, after.stat("kills"));
        assertEquals(1, after.stat("ai_kills"));
        assertEquals(0, after.stat("deaths"));
        assertEquals(68000, after.stat("extracted_value"));
        assertEquals(1, after.loadout.values().stream().filter(item -> item.id.equals("gold_bar")).count());
        assertEquals(1, after.claims.size()); // Only the old claim.
        assertEquals(1, after.reports.size());
        var report = after.reports.getFirst();
        assertEquals(68000, report.profit);
        assertEquals(18, report.rankDelta);
        assertEquals(1018, after.rankPoints);
        assertEquals(315, report.xp);
        assertEquals(315, after.seasonXp);
        assertEquals(314, after.xp);
        assertEquals(4, after.level);
        assertEquals(20000, report.levelReward);
        assertEquals(122800, after.money); // 150000 - 35200 - 12000 + 20000
        assertEquals(1, after.luck.raids.size());
        var line = after.luck.raids.getFirst();
        assertEquals(20800, line.net); // Profit less both charges, excluding the level reward.
        assertEquals(1, line.kills);
        assertEquals(2, line.coop);
        assertEquals(1, after.luck.jackpots.get("master_chip"));
        assertEquals(ITEMS.luck().income("NORMAL", 0, 240, 3, ITEMS.luck().multiplier(after.luck)), after.luck.quota);
    }

    @Test void lostClaimAndEarlierClaimsGiveNoCredit() throws IOException {
        deploy(NORMAL, 1, 150000);
        lose();
        assertEquals(1, p.claims.size());
        assertEquals(-255200, p.luck.raids.getFirst().net);
        assertEquals(3, p.luck.boostRaids);
        assertTrue(p.luck.raids.getFirst().compensated);
    }

    @Test void exactAdmissionBalanceSkipsPremiumAndInsuranceCredit() throws IOException {
        deploy(HARD, 0, 32000);
        assertEquals(0, p.money);
        assertNull(bag.at(Cargo.HEAD).insured);
        lose();
        assertEquals(-252000, p.luck.raids.getFirst().net);
        assertEquals(1, p.claims.size());
    }

    @Test void successfulPaidExitDeductsAllFeesOnceAndCreatesNoClaim() throws IOException {
        deploy(HARD, 0, 150000);
        accounts.settle(id, "r", PAID, false, false, bag, null, luck, 0, 4810).join();
        assertEquals(70800, p.money);
        assertEquals(-79200, p.luck.raids.getFirst().net);
        assertEquals(1, p.claims.size());
        assertNull(p.loadout.get(Cargo.HEAD).insured);
        assertFalse(p.luck.raids.getFirst().red);
    }

    @Test void failedSaveRestoresBothLedgersAndVoidingRefundsWithoutAClaim() throws IOException {
        deploy(HARD, 0, 150000, RankRules.nextLevel(3) - 1);
        var claims = p.claims;
        var ledger = p.luck;
        Path path = root.resolve("minestom-data/players/" + id + ".json");
        var bytes = Files.readAllBytes(path);
        var journal = Files.createFile(Path.of(path + ".unsaved"));
        assertThrows(CompletionException.class, this::lose);
        assertEquals(3, p.level);
        assertEquals(RankRules.nextLevel(3) - 1, p.xp);
        assertEquals(0, p.seasonXp);
        assertEquals(1000, p.rankPoints);
        assertTrue(p.reports.isEmpty());
        assertEquals(0, p.stat("deaths"));
        assertSame(ledger, p.luck);
        assertSame(claims, p.claims);
        assertEquals("r", p.luck.deployed.raid);
        assertEquals(82800, p.money);
        assertArrayEquals(bytes, Files.readAllBytes(path));
        Files.delete(journal);
        accounts.settle(id, "r", null, false, true, bag, null, luck, 0, 4810).join();
        accounts.closeRaid("r");
        store.flush().join();
        assertEquals(150000, p.money);
        assertEquals(1, p.claims.size());
        assertTrue(p.luck.raids.isEmpty());
        assertEquals(0, p.luck.quota);
        assertTrue(p.reports.isEmpty());
        assertEquals(1000, p.rankPoints);
        assertEquals(1, p.mail.size());
    }
}
