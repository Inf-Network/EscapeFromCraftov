package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rewards.SeasonPass;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static net.infnetwork.snowball.craftov.minestom.rewards.DailyTasks.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

final class RewardSettlementTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Pool POOL = new Pool("proving", "NORMAL");
    private static final ExitLayout.Exit EXIT = new ExitLayout.Exit("home", "出口", Pos.ZERO, 2,
            ExitLayout.Type.ALWAYS, 3, 0, 0, 0, "", 0, 1);
    private final UUID id = UUID.randomUUID();
    @TempDir Path root;
    private Accounts accounts;
    private Profile p;

    @BeforeEach void open() throws IOException {
        accounts = new Accounts(root, 5000, CATALOG);
        p = accounts.load(id, "Tester").join();
        accounts.attach(p);
        accounts.prepareRewards(id);
    }

    @AfterEach void close() { accounts.shutdown(); }

    private void contracts() {
        TestContracts.prepare(p);
        p.tasks.getLast().kind = EXTRACT.name();
        for (var task : p.tasks) {
            task.target = 1;
            task.reward = 1000;
            task.xp = 10;
        }
    }

    private Trade claim(int tier) { return new Trade(p, draft -> SeasonPass.claim(draft, CATALOG, tier)); }
    private Path journal() { return root.resolve("minestom-data/players/" + id + ".json.unsaved"); }

    @Test void twoClaimsAndAnOlderTradeCannotOverwriteEachOther() throws IOException {
        p.seasonXp = 3000;
        var old = new Trade(p, draft -> new Trader(CATALOG).buy(draft, "bandage", false));
        var first = claim(3);
        var stale = claim(3);
        var write = accounts.trade(id, first);
        assertThrows(CompletionException.class, () -> accounts.trade(id, stale).join());
        assertThrows(CompletionException.class, () -> accounts.trade(id, first).join());
        write.join();
        assertThrows(CompletionException.class, () -> accounts.trade(id, old).join());
        assertFalse(claim(3).result().changed());
        accounts.trade(id, claim(1)).join();
        var cargo = accounts.cargo(id, false);
        assertTrue(cargo.claim(0));
        accounts.save(id, cargo).join();
        close();
        open();
        assertEquals(153400, p.money);
        assertEquals(1, p.mailbox.size());
        assertEquals(2, p.seasonClaimed.size());
        assertFalse(claim(1).result().changed());
    }

    @Test void claimFailureRejectsReloadUntilRestartAndPreservesTheLastCommit() throws IOException {
        p.seasonXp = 3000;
        accounts.save(id, accounts.cargo(id, false)).join();
        Files.createFile(journal());
        assertThrows(CompletionException.class, () -> accounts.trade(id, claim(3)).join());
        assertTrue(p.seasonClaimed.isEmpty());
        assertTrue(p.mailbox.isEmpty());
        // A kick releases the lobby profile. The player cannot retry using that object.
        accounts.release(id);
        Files.delete(journal());
        var rejected = assertThrows(CompletionException.class, () -> accounts.load(id, "Tester").join());
        assertTrue(rejected.getCause().getMessage().contains("Unsaved profile"));
        assertNull(accounts.lobbyProfile(id));
        close();
        open();
        assertTrue(p.seasonClaimed.isEmpty());
        assertTrue(p.mailbox.isEmpty());
        accounts.trade(id, claim(3)).join();
        assertEquals(2, p.mailbox.size());
        assertFalse(claim(3).result().changed());
    }

    @Test void searchAndKillSurviveDeathButCollectionAndExitDoNot() throws IOException {
        contracts();
        accounts.begin(id, "r", POOL).join();
        var bag = accounts.cargo(id, true);
        assertTrue(bag.accept(new ItemRecord("pocket_watch", 1), -1));
        accounts.task(id, SEARCH);
        accounts.task(id, SEARCH);
        accounts.task(id, AI_KILL);
        accounts.settle(id, "r", null, false, false, bag).join();
        close();
        open();
        assertEquals(152000, p.money);
        assertEquals(2, p.stat("tasks_done"));
        assertEquals(60, p.seasonXp);
        assertFalse(p.tasks.getLast().done);
        assertTrue(p.collected.isEmpty());
    }

    @Test void oneExtractionCreditsNewCollectiblesAndTheLastTaskOnce() throws IOException {
        contracts();
        p.collected.addAll(List.of("quantum_cpu", "star_crystal", "gramophone"));
        accounts.begin(id, "r", POOL).join();
        var bag = accounts.cargo(id, true);
        accounts.task(id, SEARCH);
        accounts.task(id, AI_KILL);
        assertTrue(bag.accept(new ItemRecord("pocket_watch", 1), -1));
        accounts.settle(id, "r", EXIT, false, false, bag).join();
        assertThrows(CompletionException.class, () -> accounts.settle(id, "r", EXIT, false, false, bag).join());
        close();
        open();
        assertEquals(273000, p.money);
        assertEquals(3, p.stat("tasks_done"));
        assertEquals(4, p.collected.size());
        assertTrue(p.collectionRewards.contains(25));
        assertEquals(274, p.seasonXp);
        assertNull(p.reports.getFirst().levelReward);
    }

    @Test void failedExitDoesNotCommitTaskOrMilestone() throws IOException {
        contracts();
        p.collected.addAll(List.of("quantum_cpu", "star_crystal", "gramophone"));
        accounts.begin(id, "r", POOL).join();
        var bag = accounts.cargo(id, true);
        assertTrue(bag.accept(new ItemRecord("pocket_watch", 1), -1));
        Files.createFile(journal());
        assertThrows(CompletionException.class, () -> accounts.settle(id, "r", EXIT, false, false, bag).join());
        assertEquals(150000, p.money);
        assertEquals(3, p.collected.size());
        assertTrue(p.collectionRewards.isEmpty());
        assertEquals(0, p.stat("tasks_done"));
        assertFalse(p.tasks.getLast().done);
        assertEquals("r", p.activeRaid);
        Files.delete(journal());
    }

    @Test void stopUndoesProgressRerollAndLevelReward() throws IOException {
        contracts();
        p.xp = 799;
        accounts.begin(id, "r", POOL).join();
        accounts.task(id, SEARCH);
        assertEquals(2, p.level);
        assertTrue(accounts.rerollInRaid(id, 1, p.taskDay, AI_KILL.name()).changed());
        assertEquals(158000, p.money);
        close();
        open();
        assertEquals(150000, p.money);
        assertEquals(1, p.level);
        assertEquals(799, p.xp);
        assertEquals(0, p.stat("tasks_done"));
        assertEquals(0, p.seasonXp);
        assertEquals(AI_KILL.name(), p.tasks.get(1).kind);
        assertEquals(1, p.mail.size());
    }
}
