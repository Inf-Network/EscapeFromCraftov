package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.core.luck.LuckRules;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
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
                Map.of(b, new BountyDebit(10000, 5)), null);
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

    @ParameterizedTest @ValueSource(longs = {5, 6})
    void legacyRecoveryReturnsTheOriginalMarkButKeepsANewerHouseDay(long currentDay) throws IOException {
        try (var store = ProfileStore.open(root, 5000)) {
            var owner = store.load(a, "owner", p -> p.money = 1000).join();
            RaidRecovery.begin(owner, "old", "proving", "NORMAL", false, 0, 0);
            owner.money += 30000;
            owner.earnedInRaid(30000);
            var legacy = new Profile.BountyClaim();
            legacy.victim = b;
            legacy.placed = 10000;
            legacy.house = true;
            legacy.dayBefore = 3;
            legacy.day = 5;
            owner.deployment.bounties.add(legacy);
            store.save(owner).join();
            store.load(b, "victim", p -> { p.bounty = 2000; p.houseBountyDay = currentDay; }).join();
        }
        for (int i = 0; i < 2; i++) try (var store = ProfileStore.open(root, 5000)) {
            assertEquals(2, store.openBounties().join().size());
            var owner = store.load(a, "owner").join();
            var target = store.load(b, "victim").join();
            assertEquals(1000, owner.money);
            assertNull(owner.deployment);
            assertEquals(1, owner.mail.size());
            assertEquals(12000, target.bounty);
            assertEquals(currentDay == 5 ? 3 : 6, target.houseBountyDay);
        }
    }

    private UUID legacyPair(long earned, long balance, long first, long second) throws IOException {
        UUID other = UUID.randomUUID();
        try (var store = ProfileStore.open(root, 5000)) {
            var owner = store.load(a, "owner", p -> p.money = 1000).join();
            RaidRecovery.begin(owner, "old", "proving", "NORMAL", false, 50, 10);
            owner.money = balance;
            owner.deployment.earned = earned;
            for (var id : new UUID[]{b, other}) {
                var claim = new Profile.BountyClaim();
                claim.victim = id;
                claim.placed = id.equals(b) ? first : second;
                owner.deployment.bounties.add(claim);
                store.load(id, "target", p -> p.bounty = 0).join();
            }
            store.save(owner).join();
        }
        return other;
    }

    @ParameterizedTest @CsvSource({
            "0,1000,10,20", "-1,1000,10,20", "100,1100,101,1", "100,1100,60,60",
            "100,99,50,50", "9223372036854775807,9223372036854775807,9223372036854775807,1"})
    void unverifiedBatchIsRejectedWithoutEditingAnyParticipant(long earned, long balance, long first, long second) throws IOException {
        UUID other = legacyPair(earned, balance, first, second);
        var dir = root.resolve("minestom-data/players");
        var originals = new HashMap<Path, byte[]>();
        for (var id : new UUID[]{a, b, other}) {
            Path path = dir.resolve(id + ".json");
            originals.put(path, Files.readAllBytes(path));
        }
        for (int i = 0; i < 2; i++) try (var store = ProfileStore.open(root, 5000)) {
            assertEquals(Set.of(b, other), store.openBounties().join().keySet());
            assertThrows(CompletionException.class, () -> store.load(a, "owner").join());
            assertFalse(Files.exists(dir.getParent().resolve("market.pending")));
            for (var entry : originals.entrySet()) assertArrayEquals(entry.getValue(), Files.readAllBytes(entry.getKey()));
        }
    }

    @ParameterizedTest @ValueSource(longs = {100, 150})
    void exactOrAdditionalEarningsCoverAllClaimsOnlyOnce(long earned) throws IOException {
        UUID other = legacyPair(earned, 940 + earned, 40, 60);
        for (int i = 0; i < 2; i++) try (var store = ProfileStore.open(root, 5000)) {
            assertEquals(3, store.openBounties().join().size());
            var owner = store.load(a, "owner").join();
            assertNull(owner.deployment);
            assertEquals(1000, owner.money);
            assertEquals(1, owner.mail.size());
            assertEquals(40, store.load(b, "first").join().bounty);
            assertEquals(60, store.load(other, "second").join().bounty);
        }
    }

    @Test void unresolvedLegacyClaimPreservesTheOriginalAndCreatesNoPeer() throws Exception {
        try (var store = ProfileStore.open(root, 0)) {
            var owner = store.load(a, "owner", p -> p.money = 50).join();
            RaidRecovery.begin(owner, "old", "proving", "NORMAL", false, 0, 0);
            var claim = new Profile.BountyClaim();
            claim.victim = b;
            claim.placed = 10;
            owner.money += 10;
            owner.earnedInRaid(10);
            owner.deployment.bounties.add(claim);
            store.save(owner).join();
        }
        var dir = root.resolve("minestom-data/players");
        var original = Files.readAllBytes(dir.resolve(a + ".json"));
        try (var reopened = ProfileStore.open(root, 0)) {
            assertTrue(reopened.openBounties().join().isEmpty());
            assertThrows(CompletionException.class, () -> reopened.load(a, "owner").join());
        }
        assertArrayEquals(original, Files.readAllBytes(dir.resolve(a + ".json")));
        assertFalse(Files.exists(dir.resolve(b + ".json")));
    }
}
