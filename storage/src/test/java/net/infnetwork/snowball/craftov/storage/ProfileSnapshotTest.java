package net.infnetwork.snowball.craftov.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.*;

final class ProfileSnapshotTest {
    @TempDir Path root;
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    private Path data() { return root.resolve("minestom-data"); }
    private String name(UUID id) { return "players/" + id + ".json"; }
    private long balance(ProfileSnapshot image, UUID id) throws IOException {
        return ProfileJson.read(id, Files.readString(image.entries().get(name(id)))).money;
    }

    @Test @Timeout(10) void snapshotWaitsForAllPartiesButLaterWritesDoNotWaitForCompression() throws Exception {
        var halfway = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        try (var store = new ProfileStore(root, 0, step -> {
            if (step != 1) return;
            halfway.countDown();
            try { proceed.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
        })) {
            var payer = store.load(a, "a", p -> p.money = 50).join();
            store.load(b, "b", p -> p.money = 0).join();
            Files.writeString(data().resolve("players/ignored.json.tmp"), "partial");
            Files.createFile(data().resolve("players/.DS_Store"));
            payer.money = 100;
            var save = store.save(payer);
            var before = store.snapshot();
            var order = store.exchange(Set.of(a, b), Map.of(), (book, parties) -> {
                parties.get(a).money -= 30;
                parties.get(b).money += 30;
                return null;
            });
            try {
                halfway.await();
                assertTrue(save.isDone());
                var after = store.snapshot();
                assertFalse(after.isDone());
                proceed.countDown();
                order.join();
                try (var old = before.join(); var committed = after.join()) {
                    store.exchange(Set.of(a), Map.of(), (book, parties) -> {
                        parties.get(a).money += 7;
                        return null;
                    }).join();
                    assertEquals(2, store.market().join().revision);
                    assertEquals(77, store.load(a, "a").join().money);
                    assertEquals(Set.of(name(a), name(b)), old.entries().keySet());
                    assertEquals(100, balance(old, a));
                    assertEquals(0, balance(old, b));
                    assertEquals(70, balance(committed, a));
                    assertEquals(30, balance(committed, b));
                    assertEquals(1, MarketBook.decode(Files.readString(committed.entries().get("market.json"))).revision);
                }
            } finally { proceed.countDown(); }
            try (var files = Files.list(data().resolve("backups"))) { assertEquals(0, files.count()); }
        }
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2})
    void interruptedCommitRequiresReplayBeforeBackup(int phase) throws Exception {
        var store = new ProfileStore(root, 0, step -> { if (step == phase) throw new IllegalStateException(); });
        store.load(a, "a", p -> p.money = 20).join();
        assertThrows(CompletionException.class, () -> store.exchange(Set.of(a), Map.of(), (book, parties) -> {
            parties.get(a).money -= 10;
            return null;
        }).join());
        assertThrows(CompletionException.class, () -> store.snapshot().join());
        assertThrows(IOException.class, store::close);
        try (var recovered = ProfileStore.open(root, 0); var image = recovered.snapshot().join()) {
            assertEquals(10, balance(image, a));
            assertEquals(Set.of(name(a), "market.json"), image.entries().keySet());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void uncompressedSizeLimitAppliesBeforePinningEitherDocument(boolean market) throws IOException {
        long limit = 128L * 1024 * 1024;
        String entry = market ? "market.json" : name(a);
        Path path = data().resolve(entry);
        try (var store = ProfileStore.open(root, 0)) {
            // Sparse fixtures exercise size admission without parsing 128 MiB of synthetic JSON.
            try (var file = new RandomAccessFile(path.toFile(), "rw")) { file.setLength(limit); }
            try (var image = store.snapshot().join()) {
                assertEquals(limit, Files.size(image.entries().get(entry)));
            }
            try (var file = new RandomAccessFile(path.toFile(), "rw")) { file.setLength(limit + 1); }
            var error = assertThrows(CompletionException.class, () -> store.snapshot().join());
            assertInstanceOf(IOException.class, error.getCause());
            assertTrue(error.getCause().getMessage().contains(entry));
            try (var paths = Files.list(data().resolve("backups"))) { assertEquals(0, paths.count()); }
        }
    }

    @Test void pendingFailedAndLinkedFilesAreNotSilentlyLost() throws Exception {
        try (var store = ProfileStore.open(root, 0)) {
            var p = store.load(a, "a", player -> player.money = 50).join();
            var pending = Files.createFile(data().resolve(name(a) + ".unsaved"));
            assertThrows(CompletionException.class, () -> store.snapshot().join());
            assertThrows(CompletionException.class, () -> store.save(p).join());
            Files.delete(pending);
            assertThrows(CompletionException.class, () -> store.snapshot().join());
            store.save(p).join();
            pending = Files.createFile(data().resolve("market.pending"));
            assertThrows(CompletionException.class, () -> store.snapshot().join());
            Files.delete(pending);
            var link = Files.createSymbolicLink(data().resolve(name(b)), data().resolve(name(a)));
            assertThrows(CompletionException.class, () -> store.snapshot().join());
            Files.delete(link);
            try (var files = Files.list(data().resolve("backups"))) { assertEquals(0, files.count()); }
        }
    }
}
