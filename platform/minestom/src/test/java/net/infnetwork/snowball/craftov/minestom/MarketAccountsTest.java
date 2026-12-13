package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.market.MarketRules;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
final class MarketAccountsTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final MarketRules RULES = new MarketRules(CATALOG);
    private static final long NOW = 1_800_000_000_000L;
    private final UUID seller = UUID.randomUUID();
    private final UUID buyer = UUID.randomUUID();
    private final Pool pool = new Pool("proving", "NORMAL");
    private Accounts accounts;
    private String id;
    @TempDir Path root;

    @BeforeEach void prepare() throws IOException {
        accounts = new Accounts(root, 5000, CATALOG);
        for (UUID uuid : Set.of(seller, buyer)) {
            Profile p = accounts.load(uuid, "player").join();
            accounts.attach(p);
            p.level = 4;
            p.money = 1000;
            // Keep contract refresh and random extraction rewards out of exact balance checks.
            p.taskDay = LocalDateTime.now().minusHours(4).toLocalDate().toEpochDay();
            for (String kind : List.of("SEARCH", "AI_KILL", "PLAYER_KILL")) {
                var task = new Profile.TaskState();
                task.kind = kind;
                task.target = 1;
                p.tasks.add(task);
            }
            p.seasonId = ((Map<?, ?>) ContentTables.CONFIG.get("season")).get("id").toString();
            p.stash.clear();
            p.stash.add(new ItemRecord("screws", 2));
            accounts.save(uuid, accounts.cargo(uuid, false)).join();
        }
        var result = accounts.exchange(Set.of(seller), (book, profiles) -> RULES.list(book, profiles.get(seller),
                0, new ItemRecord("screws", 2), 500, NOW)).join();
        assertNull(result.refusal());
        id = result.book().listings.keySet().iterator().next();
    }

    @AfterEach void stop() { accounts.shutdown(); }

    private CompletableFuture<MarketBook.Result> purchase() {
        return accounts.exchange(Set.of(seller, buyer), (book, profiles) ->
                RULES.buy(book, profiles.get(buyer), profiles.get(seller), id, NOW + 100));
    }

    @Test void creditDoesNotOverwriteANewerRaidScoreOrReturnTheSoldItem() {
        accounts.begin(seller, "raid", pool).join();
        accounts.score(seller, "kills");
        assertNull(purchase().join().refusal());
        assertEquals(1465, accounts.access(seller, accounts.cargo(seller, true), false).balance());
        accounts.settle(seller, "raid", null, false, true, accounts.cargo(seller, true)).join();
        Profile owner = accounts.lobbyProfile(seller);
        assertEquals(0, owner.stat("kills"));
        assertEquals(1, owner.stat("market_sales"));
        assertEquals(1465, owner.money);
        assertTrue(owner.stash.isEmpty());
        assertTrue(owner.mailbox.isEmpty());
        assertEquals(2, accounts.lobbyProfile(buyer).stash.size());
    }

    private CompletableFuture<MarketBook.Result> heldPurchase(CountDownLatch entered, CountDownLatch proceed) {
        return accounts.exchange(Set.of(seller, buyer), (book, parties) -> {
            entered.countDown();
            try {
                if (!proceed.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return RULES.buy(book, parties.get(buyer), parties.get(seller), id, NOW);
        });
    }

    private static void earnedRewards(Profile owner) {
        owner.seasonXp = 3000;
        owner.seasonClaimed.add(3);
        owner.mailbox.add(CATALOG.create("medkit_s", 1));
        owner.mailbox.add(CATALOG.create("medkit_s", 1));
        owner.collected.add("pocket_watch");
        owner.collectionRewards.add(25);
    }

    private static void assertEarnedRewards(Profile owner) {
        assertEquals(Set.of(3), owner.seasonClaimed);
        assertEquals(2, owner.mailbox.size());
        for (var item : owner.mailbox) {
            assertEquals("medkit_s", item.id);
            assertEquals(1, item.amount);
        }
        assertTrue(owner.collected.contains("pocket_watch"));
        assertEquals(Set.of(25), owner.collectionRewards);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void taskRewardsSurviveASaleAndAreReversedOnlyOnVoid(boolean voided) throws Exception {
        Profile owner = accounts.lobbyProfile(seller);
        var task = owner.tasks.getFirst();
        long day = owner.taskDay;
        earnedRewards(owner);
        accounts.begin(seller, "raid", pool).join();
        var bag = accounts.cargo(seller, true);
        var deployment = owner.deployment;
        owner.money += 100;
        owner.earnedInRaid(100);
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var sale = heldPurchase(entered, proceed);
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            // Simulate a task finishing while the durable seller draft is already detached.
            owner.money += 200;
            owner.earnedInRaid(200);
            task.done = true;
            task.progress = 1;
            task.extraJson = "{\"futureTask\":42}";
            owner.level++;
            owner.xp = 70;
            owner.seasonXp += 70;
            owner.extraJson = "{\"futureProfile\":1}";
            owner.statInRaid("tasks_done", 1);
        } finally {
            proceed.countDown();
        }
        assertNull(sale.join().refusal());
        assertEquals(1765, accounts.access(seller, bag, false).balance());
        assertSame(owner, accounts.load(seller, "reconnect").join());
        assertSame(deployment, owner.deployment);
        assertEquals(300, deployment.earned);
        assertSame(task, owner.tasks.getFirst());
        assertEquals(475, owner.marketIncome);
        assertEquals(475, owner.stat("market_income"));
        assertNotNull(purchase().join().refusal());
        if (!voided) {
            var exit = new ExitLayout.Exit("home", "常驻", Pos.ZERO, 2, ExitLayout.Type.ALWAYS, 1, 0, 0, 0, "", 0, 1);
            accounts.settle(seller, "raid", exit, false, false, bag).join();
        }
        accounts.shutdown();
        accounts = new Accounts(root, 5000, CATALOG);
        Profile after = accounts.load(seller, "seller").join();
        assertNull(after.activeRaid);
        assertEquals(voided ? 1465 : 1765, after.money);
        assertEquals(1, after.stat("market_sales"));
        assertEquals(voided ? 0 : 1, after.stat("tasks_done"));
        assertEquals(day, after.taskDay);
        assertEquals(!voided, after.tasks.getFirst().done);
        assertEquals(voided ? 4 : 5, after.level);
        assertTrue(voided ? after.xp == 0 : after.xp >= 70);
        assertTrue(voided ? after.seasonXp == 3000 : after.seasonXp >= 3070);
        assertEarnedRewards(after);
        assertEquals(voided ? null : task.extraJson, after.tasks.getFirst().extraJson);
        assertEquals(owner.extraJson, after.extraJson);
        assertEquals(voided ? 1 : 0, after.mail.size());
    }

    @Test void oldListingSoldBeforeFirstLoginPreservesEarnedRewardsAndVoidsOnlyOnce() throws IOException {
        accounts.shutdown();
        // Leave a durable, interrupted deployment without running the normal shutdown hook.
        try (var store = ProfileStore.open(root, 5000)) {
            Profile owner = store.load(seller, "seller").join();
            owner.tasks.getFirst().progress = 1;
            owner.tasks.getFirst().done = true;
            owner.addStat("tasks_done", 1);
            earnedRewards(owner);
            RaidRecovery.begin(owner, "interrupted", pool.map(), pool.tier(), false, 100, 10);
            owner.money += 200;
            owner.earnedInRaid(200);
            owner.seasonXp += 70;
            owner.statInRaid("tasks_done", 1);
            owner.tasks.getLast().done = true;
            store.save(owner).join();
        }
        accounts = new Accounts(root, 5000, CATALOG);
        accounts.attach(accounts.load(buyer, "buyer").join());
        assertNull(purchase().join().refusal());
        for (int login = 0; login < 2; login++) {
            var owner = accounts.load(seller, "seller").join();
            assertNull(owner.activeRaid);
            assertEquals(1465, owner.money);
            assertEquals(1, owner.stat("market_sales"));
            assertEquals(1, owner.stat("tasks_done"));
            assertTrue(owner.tasks.getFirst().done);
            assertEquals(1, owner.tasks.getFirst().progress);
            assertFalse(owner.tasks.getLast().done);
            assertEquals(3000, owner.seasonXp);
            assertEarnedRewards(owner);
            assertEquals(1, owner.mail.size());
            assertEquals(5000, owner.mail.getFirst().money);
            assertTrue(accounts.market().join().listings.isEmpty());
            if (login == 0) {
                accounts.shutdown();
                accounts = new Accounts(root, 5000, CATALOG);
            }
        }
    }

    @Test void expiryAppendsOnlyTheReturnAndKeepsLiveMailAndExtensions() {
        Profile owner = accounts.lobbyProfile(seller);
        var older = new ItemRecord("screws", 1);
        owner.mailbox.add(older);
        accounts.begin(seller, "raid", pool).join();
        older.extraJson = "{\"futureItem\":true}";
        var reward = new ItemRecord("screws", 3);
        owner.mailbox.add(reward);
        owner.deployment.mailed.add(reward.copy());
        var previousMailbox = owner.mailbox;
        var expired = accounts.exchange(Set.of(seller), (book, drafts) ->
                RULES.process(book, drafts.get(seller), id, Long.MAX_VALUE, 1)).join();
        assertNull(expired.refusal());
        assertNotSame(previousMailbox, owner.mailbox);
        assertEquals(2, previousMailbox.size());
        assertEquals(3, owner.mailbox.size());
        assertSame(older, owner.mailbox.getFirst());
        assertSame(reward, owner.mailbox.get(1));
        accounts.settle(seller, "raid", null, false, true, accounts.cargo(seller, true)).join();
        assertEquals(2, owner.mailbox.size());
        assertEquals(older.extraJson, owner.mailbox.getFirst().extraJson);
        assertEquals(2, owner.mailbox.getLast().amount);
    }

    @Test void sharedDepartureKeepsItsLastPlaceAcrossASaleAndDisconnect() throws Exception {
        var lever = new ExitLayout.Lever("s", "电闸", new BlockVec(2, 65, 1));
        var home = new ExitLayout.Exit("home", "常驻", Pos.ZERO, 2, ExitLayout.Type.ALWAYS, 1, 0, 0, 0, "", 0, 1);
        var train = new ExitLayout.Exit("train", "末班车", Pos.ZERO, 2, ExitLayout.Type.SWITCH, 5, 0, 0, 2, "s", 1, 1);
        var raid = new RaidExits(new ExitLayout(List.of(home, train), Map.of(lever.block(), lever)), 0, new Random(1));
        var ticks = new LinkedBlockingQueue<Runnable>();
        var settling = new Game.Settlements(ticks::add);
        var life = new SeatLifecycle();
        var writes = new AtomicInteger();
        accounts.begin(seller, "raid", pool).join();
        var bag = accounts.cargo(seller, true);
        assertTrue(raid.pull(lever, 0, 1));
        life.reserve();
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var sale = heldPurchase(entered, proceed);
        var gate = raid.gates.getLast();
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var access = accounts.access(seller, bag, false);
            var step = raid.advance(new RaidExits.Hold(), Pos.ZERO, 20, access).step();
            assertTrue(step.ready());
            assertSame(gate, step.gate());
            assertTrue(settling.startRaid(seller, life, step.gate(), () -> {
                writes.incrementAndGet();
                return accounts.settle(seller, "raid", step.gate().exit, false, false, bag);
            }, error -> assertNull(error)));
            assertTrue(settling.contains(seller));
            assertTrue(life.waiting());
            assertTrue(gate.full());
            assertNotNull(raid.option(gate, 20, access).blocked());
            assertFalse(settling.startRaid(seller, life, gate, () -> fail(), error -> fail()));
            raid.endTick(20);
            life.disconnect(21, 1);
            assertNull(raid.departure(lever));
            assertTrue(life.expired(50));
            assertEquals(0, writes.get());
        } finally {
            proceed.countDown();
        }
        assertNull(sale.join().refusal());
        life.confirm(false, () -> fail());
        assertEquals(1, writes.get());
        assertThrows(IllegalStateException.class, () -> life.confirm(false, () -> fail()));
        assertFalse(settling.startRaid(seller, life, gate, () -> fail(), error -> fail()));
        ticks.poll(3, TimeUnit.SECONDS).run();
        assertFalse(settling.contains(seller));
        assertEquals(0, gate.remaining());
        assertTrue(ticks.isEmpty());
        accounts.shutdown();
        accounts = new Accounts(root, 5000, CATALOG);
        var after = accounts.load(seller, "seller").join();
        assertEquals(1465, after.money);
        assertEquals(1, after.stat("extracts"));
        assertEquals(1, after.stat("market_sales"));
        assertEquals(1, after.reports.size());
        assertEquals("撤离成功 · 末班车", after.reports.getFirst().outcome);
        assertTrue(after.mail.isEmpty());
    }

    @Test void shutdownWaitsForThePayoutBeforeVoidingTheRaid() throws Exception {
        accounts.begin(seller, "raid", pool).join();
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var sale = heldPurchase(entered, proceed);
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        var stopping = CompletableFuture.runAsync(accounts::shutdown);
        proceed.countDown();
        assertNull(sale.join().refusal());
        stopping.get(5, TimeUnit.SECONDS);
        accounts = new Accounts(root, 5000, CATALOG);
        Profile after = accounts.load(seller, "seller").join();
        assertEquals(1465, after.money);
        assertEquals(1, after.mail.size());
        assertEquals(1, after.stat("market_sales"));
        assertNull(after.activeRaid);
        assertEquals(500, accounts.load(buyer, "buyer").join().money);
        assertTrue(accounts.market().join().listings.isEmpty());
    }

    @Test void listedAssetsStillCountAgainstFreeSupplies() {
        MarketBook book = accounts.market().join();
        var trader = new Trader(CATALOG, uuid -> RULES.listedValue(book, uuid));
        var p = new Profile(seller, "seller");
        p.money = trader.maxAssets - 599;
        assertEquals(trader.maxAssets + 1, trader.assets(p));
        assertFalse(trader.kit(p, NOW).changed());
    }
}
