package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.core.luck.LuckRules;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class BountyWritesTest {
    @TempDir Path root;
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    private final Object monitor = new Object();

    private CompletableFuture<Void> collect(ProfileStore store, Profile payee) {
        RaidRecovery.begin(payee, "r", "proving", "NORMAL", false, 0, 0);
        store.save(payee).join();
        payee.leaveRaid();
        payee.money += 30000;
        return store.settle(payee, "r", Map.of(), Map.of(), Map.of(), new LuckRules(Map.of()), monitor,
                Map.of(b, new BountyDebit(10000, 5)));
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2})
    void placementReplaysWithoutRedebiting(int phase) throws IOException {
        var store = new ProfileStore(root, 0, step -> {
            if (step == phase) throw new IllegalStateException("crash");
        });
        var payer = store.load(a, "payer", p -> p.money = 11000).join();
        var target = store.load(b, "target", p -> p.bounty = 3000).join();
        assertThrows(CompletionException.class, () -> store.placeBounty(payer, target, 10000, monitor).join());
        assertThrows(IOException.class, store::close);
        for (int i = 0; i < 2; i++) try (var reopened = ProfileStore.open(root, 0)) {
            assertEquals(1000, reopened.load(a, "payer").join().money);
            assertEquals(13000, reopened.load(b, "target").join().bounty);
            assertFalse(Files.exists(root.resolve("minestom-data/market.json")));
        }
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2})
    void payoutAndDailyStampReplayTogether(int phase) throws IOException {
        var store = new ProfileStore(root, 0, step -> {
            if (step == phase) throw new IllegalStateException("crash");
        });
        var payee = store.load(a, "payee", p -> p.money = 100).join();
        store.load(b, "target", p -> p.bounty = 13000).join();
        assertThrows(CompletionException.class, () -> collect(store, payee).join());
        assertThrows(IOException.class, store::close);
        for (int i = 0; i < 2; i++) try (var reopened = ProfileStore.open(root, 0)) {
            assertEquals(30100, reopened.load(a, "payee").join().money);
            var target = reopened.load(b, "target").join();
            assertEquals(3000, target.bounty);
            assertEquals(5, target.houseBountyDay);
        }
    }

    @Test void interruptedPreflightAndOverflowsLeaveOriginalBalances() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            var payer = store.load(a, "payer", p -> p.money = 11000).join();
            var target = store.load(b, "target", p -> p.bounty = Long.MAX_VALUE).join();
            assertNotNull(store.placeBounty(payer, target, 10000, monitor).join());
            assertNotNull(store.placeBounty(payer, payer, 1, monitor).join());
            assertNotNull(store.placeBounty(payer, target, 11001, monitor).join());
            Files.createFile(root.resolve("minestom-data/players/" + b + ".json.unsaved"));
            assertThrows(CompletionException.class, () -> store.placeBounty(payer, target, 1, monitor).join());
            assertEquals(11000, payer.money);
            assertEquals(Long.MAX_VALUE, target.bounty);
            assertFalse(Files.exists(root.resolve("minestom-data/market.pending")));
        }
    }

    @Test void snapshotQueuedDuringPayoutCannotRestoreTheMark() throws Exception {
        var started = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        try (var store = new ProfileStore(root, 0, step -> {
            if (step != 0) return;
            started.countDown();
            try { assertTrue(proceed.await(5, TimeUnit.SECONDS)); }
            catch (InterruptedException e) { throw new IllegalStateException(e); }
        })) {
            var payee = store.load(a, "payee", p -> p.money = 0).join();
            var target = store.load(b, "target", p -> p.bounty = 10000).join();
            var payout = collect(store, payee);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            target.points = 11;
            var stale = store.save(target);
            proceed.countDown();
            CompletableFuture.allOf(payout, stale).join();
            var saved = store.load(b, "target").join();
            assertEquals(0, saved.bounty);
            assertEquals(5, saved.houseBountyDay);
            assertEquals(11, saved.points);
        }
    }
}
