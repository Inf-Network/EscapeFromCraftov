package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.market.MarketRules;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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

    @Test void shutdownWaitsForThePayoutBeforeVoidingTheRaid() throws Exception {
        accounts.begin(seller, "raid", pool).join();
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var sale = accounts.exchange(Set.of(seller, buyer), (book, parties) -> {
            entered.countDown();
            try {
                if (!proceed.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return RULES.buy(book, parties.get(buyer), parties.get(seller), id, NOW);
        });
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
