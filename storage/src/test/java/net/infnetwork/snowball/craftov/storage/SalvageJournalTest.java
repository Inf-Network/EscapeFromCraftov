package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.item.ItemRecord;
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
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

final class SalvageJournalTest {
    @TempDir Path root;
    private final UUID player = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
    private final Map<UUID, Set<String>> taken = Map.of(a, Set.of("one"), b, Set.of("two"));

    private Profile prepare(ProfileStore store) {
        taken.forEach((owner, keys) -> store.load(owner, "Owner", p -> {
            for (String uid : keys) {
                ItemRecord item = new ItemRecord("pack_1", 1);
                item.uid = uid;
                var claim = new Profile.Claim(item, 0);
                claim.waitingFor = "raid";
                p.claims.add(claim);
                var older = new Profile.Claim(item.copy(), 0);
                older.waitingFor = "old";
                p.claims.add(older);
            }
        }).join());
        Profile p = store.load(player, "Buyer", profile -> {}).join();
        RaidRecovery.begin(p, "raid", "map", "NORMAL", false, 0, 0);
        store.save(p).join();
        p.leaveRaid();
        for (String uid : Set.of("one", "two")) {
            ItemRecord item = new ItemRecord("pack_1", 1);
            item.uid = uid;
            p.loadout.put(18 + p.loadout.size(), item);
        }
        return p;
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3})
    void replayAcrossTwoOwnersBeforeLoginAndNeverRewriteTheMarket(int stop) throws IOException {
        var broken = new ProfileStore(root, 0, step -> {
            if (step == stop) throw new IllegalStateException("interrupted");
        });
        Profile p = prepare(broken);
        assertThrows(CompletionException.class, () -> broken.settle(p, "raid", taken, this).join());
        assertThrows(CompletionException.class, () -> broken.market().join());
        assertThrows(IOException.class, broken::close);
        for (int i = 0; i < 2; i++) try (var store = ProfileStore.open(root, 0)) {
            assertFalse(Files.exists(root.resolve("minestom-data/market.pending")));
            assertFalse(Files.exists(root.resolve("minestom-data/market.json")));
            Profile saved = store.load(player, "Buyer").join();
            assertEquals(2, saved.loadout.size());
            assertNull(saved.activeRaid);
            assertTrue(saved.mail.isEmpty());
            for (UUID owner : taken.keySet()) {
                var returns = store.load(owner, "Owner").join().claims;
                assertEquals(1, returns.size());
                assertEquals("old", returns.getFirst().waitingFor);
            }
        }
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3})
    void recoveredAwardsAndRepricedLossSurviveEveryJournalBoundary(int stop) throws IOException {
        var broken = new ProfileStore(root, 0, step -> {
            if (step == stop) throw new IllegalStateException("interrupted");
        });
        var receiver = prepare(broken);
        var owner = broken.load(a, "Owner").join();
        var line = new Profile.LuckRaid();
        line.raid = "raid";
        line.time = System.currentTimeMillis();
        line.tier = "NORMAL";
        line.net = -35200;
        line.open = true;
        line.pending = new Profile.PendingLuck();
        line.pending.beforeInsurance = -255200;
        line.pending.returns.put("one", 220000L);
        line.pending.refunds.put("payout", 900000L);
        line.pending.refunds.put("left", 123L);
        owner.luck.raids.add(line);
        broken.save(owner).join();
        var item = new ItemRecord("master_chip", 1);
        item.uid = "payout";
        receiver.secure.add(item);
        assertThrows(CompletionException.class, () -> broken.settle(receiver, "raid", taken,
                Map.of(a, Set.of("payout")), new LuckRules(Map.of()), this).join());
        assertThrows(IOException.class, broken::close);
        for (int i = 0; i < 2; i++) try (var store = ProfileStore.open(root, 0)) {
            var restored = store.load(a, "Owner").join();
            assertEquals(123, restored.luck.quota);
            assertEquals(3, restored.luck.boostRaids);
            assertEquals(-255200, restored.luck.raids.getFirst().net);
            assertTrue(restored.luck.raids.getFirst().compensated);
            assertNull(restored.luck.raids.getFirst().pending);
            assertEquals("payout", store.load(player, "Buyer").join().secure.getFirst().uid);
        }
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3})
    void squadWithdrawalAndFinalWageAreRecoveredTogether(int stop) throws IOException {
        var broken = new ProfileStore(root, 0, step -> {
            if (step == stop) throw new IllegalStateException("interrupted");
        });
        var receiver = prepare(broken);
        var owner = broken.load(a, "Owner").join();
        var rules = new LuckRules(Map.of());
        var line = new Profile.LuckRaid();
        line.raid = "raid";
        line.time = System.currentTimeMillis();
        line.tier = "NORMAL";
        line.net = -35200;
        line.open = true;
        line.pending = new Profile.PendingLuck();
        line.pending.squadOpen = true;
        line.pending.beforeInsurance = -255200;
        line.pending.returns.put("one", 220000L);
        rules.finish(owner.luck, line, 0, 240, 3, false, List.of(), Set.of());
        assertEquals(0, owner.luck.quota);
        broken.save(owner).join();
        assertThrows(CompletionException.class, () -> broken.settle(receiver, "raid", taken,
                Map.of(), Map.of(a, 220000L), rules, this).join());
        assertThrows(IOException.class, broken::close);
        for (int i = 0; i < 2; i++) try (var store = ProfileStore.open(root, 0)) {
            var restored = store.load(a, "Owner").join();
            var history = restored.luck.raids.getFirst();
            assertEquals(-35200, history.net);
            assertEquals(0, restored.luck.boostRaids);
            assertFalse(history.compensated);
            assertNull(history.pending);
            assertEquals(rules.income("NORMAL", 0, 240, 3, rules.multiplier(restored.luck)), restored.luck.quota);
            assertEquals(1, restored.claims.size());
        }
    }

    @Test void queuedOwnerSnapshotCannotResurrectAnExtractedItem() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            Profile p = prepare(store);
            Profile owner = store.load(a, "Owner").join();
            synchronized (this) {
                store.settle(p, "raid", taken, this);
                owner.money = 123;
                store.save(owner);
            }
            store.flush().join();
            assertEquals(1, owner.claims.size());
            Profile saved = store.load(a, "Owner").join();
            assertEquals(123, saved.money);
            assertEquals(1, saved.claims.size());
            assertEquals("old", saved.claims.getFirst().waitingFor);
        }
    }

    @Test void unreadableOwnerRejectsTheWholeSettlementBeforePublication() throws IOException {
        var store = ProfileStore.open(root, 0);
        Profile p = prepare(store);
        Path marker = root.resolve("minestom-data/players/" + b + ".json.unsaved");
        Files.createFile(marker);
        assertThrows(CompletionException.class, () -> store.settle(p, "raid", taken, this).join());
        assertFalse(Files.exists(root.resolve("minestom-data/market.pending")));
        Files.delete(marker);
        assertThrows(CompletionException.class, () -> store.load(player, "Buyer").join());
        assertThrows(IOException.class, store::close);
        try (var restart = ProfileStore.open(root, 0)) {
            var saved = restart.load(player, "Buyer").join();
            assertTrue(saved.loadout.isEmpty());
            assertEquals(1, saved.mail.size());
            for (UUID owner : taken.keySet()) assertEquals(2, restart.load(owner, "Owner").join().claims.size());
        }
    }
}
