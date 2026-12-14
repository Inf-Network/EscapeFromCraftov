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
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

final class EscortPaymentTest {
    @TempDir Path root;
    private final UUID client = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
    private final EscortPayment pay = new EscortPayment(client, 20000, Map.of(a, 3000L, b, 3000L));

    private Profile start(ProfileStore store) {
        for (UUID guard : pay.payouts().keySet()) store.load(guard, "Guard", p -> p.money = 100).join();
        var p = store.load(client, "Client", x -> x.money = 80000).join();
        p.escortEscrow = 20000;
        RaidRecovery.begin(p, "raid", "map", "NORMAL", false, 0, 0);
        store.save(p).join();
        p.leaveRaid();
        pay.release(p);
        return p;
    }

    private void settle(ProfileStore store, Profile p) {
        store.settle(p, "raid", Map.of(), Map.of(), Map.of(), new LuckRules(Map.of()), this, Map.of(), pay).join();
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3})
    void restartInstallsTheExactSplitEvenAfterPartialReplacement(int phase) throws IOException {
        var store = new ProfileStore(root, 5000, step -> {
            if (step == phase) throw new IllegalStateException("interrupted");
        });
        var p = start(store);
        assertThrows(CompletionException.class, () -> settle(store, p));
        assertThrows(IOException.class, store::close);
        for (int i = 0; i < 2; i++) try (var back = ProfileStore.open(root, 5000)) {
            var saved = back.load(client, "Client").join();
            assertEquals(94000, saved.money);
            assertEquals(0, saved.escortEscrow);
            assertTrue(saved.mail.isEmpty());
            for (var guard : pay.payouts().keySet()) {
                var paid = back.load(guard, "Guard").join();
                assertEquals(3100, paid.money);
                assertEquals(3000, paid.stat("escort_income"));
            }
        }
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3, 4})
    void escortAndBountyUseOneRecoveryRecord(int phase) throws IOException {
        var store = new ProfileStore(root, 5000, step -> {
            if (step == phase) throw new IllegalStateException("interrupted");
        });
        UUID rival = UUID.randomUUID();
        var p = start(store);
        store.load(rival, "Rival", x -> x.bounty = 13000).join();
        p.money += 30000;
        assertThrows(CompletionException.class, () -> store.settle(p, "raid", Map.of(), Map.of(), Map.of(),
                new LuckRules(Map.of()), this, Map.of(rival, new BountyDebit(10000, 5)), pay).join());
        assertThrows(IOException.class, store::close);
        for (int restart = 0; restart < 2; restart++) try (var restored = ProfileStore.open(root, 5000)) {
            var owner = restored.load(client, "Client").join();
            assertEquals(124000, owner.money);
            assertEquals(0, owner.escortEscrow);
            assertNull(owner.activeRaid);
            assertTrue(owner.mail.isEmpty());
            var target = restored.load(rival, "Rival").join();
            assertEquals(3000, target.bounty);
            assertEquals(5, target.houseBountyDay);
            for (UUID guard : pay.payouts().keySet()) {
                var recipient = restored.load(guard, "Guard").join();
                assertEquals(3100, recipient.money);
                assertEquals(3000, recipient.stat("escort_income"));
            }
        }
    }

    @Test void beforePublicationFailurePaysNobodyAndRestartReturnsEscrow() throws IOException {
        var store = ProfileStore.open(root, 5000);
        var p = start(store);
        var marker = Files.createFile(root.resolve("minestom-data/players/" + b + ".json.unsaved"));
        assertThrows(CompletionException.class, () -> settle(store, p));
        assertThrows(IOException.class, store::close);
        Files.delete(marker);
        for (int i = 0; i < 2; i++) try (var back = ProfileStore.open(root, 5000)) {
            var saved = back.load(client, "Client").join();
            assertEquals(100000, saved.money);
            assertEquals(0, saved.escortEscrow);
            assertEquals(1, saved.mail.size());
            for (var guard : pay.payouts().keySet()) assertEquals(100, back.load(guard, "Guard").join().money);
        }
    }

    @Test void queuedSnapshotAndSubsequentVoidingKeepOneCredit() throws IOException {
        try (var store = ProfileStore.open(root, 5000)) {
            Profile p = start(store);
            Profile guard = store.load(a, "Guard").join();
            RaidRecovery.begin(guard, "raid", "map", "NORMAL", false, 0, 0);
            store.save(guard).join();
            synchronized (this) {
                store.settle(p, "raid", Map.of(), Map.of(), Map.of(), new LuckRules(Map.of()), this, Map.of(), pay);
                guard.money += 17;
                store.save(guard);
            }
            store.flush().join();
            assertEquals(3117, guard.money);
            assertThrows(CompletionException.class, () -> settle(store, p));
        } catch (IOException failure) {
            assertTrue(failure.getMessage().contains("Unsaved profiles"));
        }
        try (var back = ProfileStore.open(root, 5000)) {
            var paid = back.load(a, "Guard").join();
            assertEquals(3117, paid.money);
            assertEquals(3000, paid.stat("escort_income"));
            assertEquals(1, paid.mail.size());
        }
    }
}
