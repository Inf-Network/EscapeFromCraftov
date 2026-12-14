package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class ProfileBackupsTest {
    @TempDir Path root;
    private final UUID id = UUID.randomUUID();
    private final BackupPolicy policy = new BackupPolicy(true, 10, 24, 2, 1);
    private Path data() { return root.resolve("minestom-data"); }
    private Path folder() { return data().resolve("backups"); }
    private ProfileBackups service(ProfileStore store, long hours) {
        return new ProfileBackups(store, data(), policy, Clock.fixed(Instant.EPOCH.plusSeconds(3600 * hours), ZoneOffset.UTC));
    }
    private List<String> files() throws IOException {
        try (var paths = Files.list(folder())) { return paths.map(p -> p.getFileName().toString()).sorted().toList(); }
    }

    @Test void futureCopiesCannotSuppressDailyChecksOrDisplaceRecentHistory() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            store.load(id, "p", p -> p.money = 100).join();
            service(store, 876000).daily();
            service(store, 876000).shutdown();
        }
        try (var store = ProfileStore.open(root, 0)) {
            service(store, 0).daily();
            assertTrue(files().contains("craftov-19700101-000000-000-auto.zip"));
            service(store, 0).shutdown();
            assertTrue(files().contains("craftov-19700101-000000-000-shutdown.zip"));
            var afterRollback = files();
            service(store, 23).daily();
            assertEquals(afterRollback, files());
            service(store, 24).daily();
            assertEquals(List.of("craftov-19700101-000000-000-auto.zip", "craftov-19700101-000000-000-shutdown.zip",
                    "craftov-19700102-000000-000-auto.zip"), files());
        }
    }

    @Test void aFutureCopyCannotHidePopulatedHistoryOrBePrunedBeforePublication() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            store.load(id, "p", p -> p.money = 100).join();
            service(store, 876000).daily();
            var old = folder().resolve(files().getFirst());
            var bytes = Files.readAllBytes(old);
            Files.delete(data().resolve("players/" + id + ".json"));
            assertThrows(IOException.class, () -> service(store, 0).daily());
            assertEquals(List.of(old.getFileName().toString()), files());
            assertArrayEquals(bytes, Files.readAllBytes(old));
        }
    }

    @Test void intervalUsesNameAcrossRestartsAndRotationSeparatesReasons() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            store.load(id, "p", p -> p.money = 100).join();
            service(store, 0).daily();
            Files.setLastModifiedTime(folder().resolve(files().getFirst()), FileTime.from(Instant.now()));
        }
        try (var store = ProfileStore.open(root, 0)) {
            service(store, 23).daily();
            assertEquals(1, files().size());
            service(store, 24).daily();
            service(store, 24).daily();
            assertEquals(2, files().size());
            Files.createFile(folder().resolve("craftov-manual-auto.zip"));
            service(store, 48).daily();
            service(store, 48).shutdown();
            service(store, 48).shutdown();
            assertEquals(List.of("craftov-19700102-000000-000-auto.zip", "craftov-19700103-000000-000-auto.zip",
                    "craftov-19700103-000000-001-shutdown.zip", "craftov-manual-auto.zip"), files());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void losingAllPlayersRejectsBothCategoriesEvenIfMarketRemains(boolean market) throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            store.load(id, "p", p -> p.money = 100).join();
            if (market) store.exchange(Set.of(id), Map.of(), (book, parties) -> null).join();
            service(store, 0).shutdown();
        }
        var old = folder().resolve(files().getFirst());
        var bytes = Files.readAllBytes(old);
        // Simulate a fresh empty players directory on restart. Only the shutdown history has data.
        Path players = data().resolve("players");
        Path saved = Files.move(players, root.resolve("saved"));
        try (var store = ProfileStore.open(root, 0)) {
            var error = assertThrows(IOException.class, () -> service(store, 24).daily());
            assertTrue(error.getMessage().contains(old.getFileName().toString()));
            store.startBackups(policy);
            assertThrows(IOException.class, store::close);
        }
        assertEquals(List.of(old.getFileName().toString()), files());
        assertArrayEquals(bytes, Files.readAllBytes(old));
        Files.delete(players);
        Files.move(saved, players);
        try (var store = ProfileStore.open(root, 0)) {
            service(store, 24).daily();
            assertEquals(2, files().size());
        }
    }

    private void listItem(ProfileStore store) {
        store.load(id, "seller", player -> player.stash.add(new ItemRecord("screws", 2))).join();
        listItem(store, id, "sale");
    }

    private void listItem(ProfileStore store, UUID owner, String order) {
        store.exchange(Set.of(owner), Map.of(), (market, parties) -> {
            var listing = new MarketBook.Listing();
            listing.id = order;
            listing.seller = owner;
            listing.sellerName = parties.get(owner).name;
            listing.price = 500;
            listing.expires = 100;
            listing.item = parties.get(owner).stash.removeFirst();
            market.listings.put(listing.id, listing);
            return null;
        }).join();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void missingMarketBlocksRelistingBeforeTheFirstBackupUntilRestored(boolean daily) throws IOException {
        var second = UUID.randomUUID();
        try (var store = ProfileStore.open(root, 0)) {
            listItem(store);
            store.load(second, "new seller", p -> p.stash.add(new ItemRecord("screws", 3))).join();
            if (daily) service(store, 0).daily();
            else service(store, 0).shutdown();
        }
        var old = folder().resolve(files().getFirst());
        var archive = Files.readAllBytes(old);
        var seller = data().resolve("players/" + second + ".json");
        var before = Files.readAllBytes(seller);
        var market = data().resolve("market.json");
        Files.delete(market);
        for (int attempt = 0; attempt < 2; attempt++) {
            var error = assertThrows(IOException.class, () -> {
                try (var store = ProfileStore.open(root, 0)) {
                    store.startBackups(new BackupPolicy(true, 10, 24, 1, 1));
                    listItem(store, second, "replacement");
                    assertEquals(Set.of("replacement"), store.market().join().listings.keySet());
                }
            });
            assertTrue(error.getMessage().contains("market.json"));
            assertTrue(error.getMessage().contains(old.getFileName().toString()));
            assertFalse(Files.exists(market));
            assertFalse(Files.exists(data().resolve("market.pending")));
            assertArrayEquals(before, Files.readAllBytes(seller));
            assertEquals(List.of(old.getFileName().toString()), files());
            assertArrayEquals(archive, Files.readAllBytes(old));
        }
        var restored = root.resolve("recovered");
        assertEquals(new ProfileArchive.Summary(2, 1, 1), RestoreDrill.restore(old, restored));
        // Both profile images are still the exact peers of this recovered book.
        for (var owner : Set.of(id, second)) {
            String name = "minestom-data/players/" + owner + ".json";
            assertEquals(-1, Files.mismatch(root.resolve(name), restored.resolve(name)));
        }
        Files.copy(restored.resolve("minestom-data/market.json"), market);
        try (var store = ProfileStore.open(root, 0)) {
            assertEquals(Set.of("sale"), store.market().join().listings.keySet());
            assertEquals(3, store.load(second, "new seller").join().stash.getFirst().amount);
            store.exchange(Set.of(id), Map.of(), (book, parties) -> {
                parties.get(id).stash.add(book.listings.remove("sale").item);
                return null;
            }).join();
        }
        try (var store = ProfileStore.open(root, 0)) {
            assertEquals(2, store.market().join().revision);
            assertTrue(store.market().join().listings.isEmpty());
            assertEquals(2, store.load(id, "seller").join().stash.getFirst().amount);
        }
    }

    @Test void firstMarketCommitStillReplaysWithPlayerOnlyHistory() throws IOException {
        var store = new ProfileStore(root, 0, step -> {
            if (step == 0) throw new IllegalStateException("interrupted first order");
        });
        store.load(id, "seller", p -> p.stash.add(new ItemRecord("screws", 2))).join();
        service(store, 0).daily();
        assertThrows(CompletionException.class, () -> listItem(store, id, "sale"));
        assertThrows(IOException.class, store::close);
        assertFalse(Files.exists(data().resolve("market.json")));
        assertTrue(Files.exists(data().resolve("market.pending")));
        try (var recovered = ProfileStore.open(root, 0)) {
            assertEquals(Set.of("sale"), recovered.market().join().listings.keySet());
            assertTrue(recovered.load(id, "seller").join().stash.isEmpty());
            assertFalse(Files.exists(data().resolve("market.pending")));
            Files.delete(data().resolve("market.json"));
            assertThrows(CompletionException.class, () -> recovered.exchange(Set.of(id), Map.of(), (book, parties) -> null).join());
        }
    }

    @Test void missingMarketCannotReplaceTheOnlyShutdownCopyWhilePlayersRemain() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            listItem(store);
            service(store, 0).shutdown();
        }
        var old = folder().resolve(files().getFirst());
        var bytes = Files.readAllBytes(old);
        try (var store = ProfileStore.open(root, 0)) {
            Files.delete(data().resolve("market.json"));
            assertTrue(store.load(id, "seller").join().stash.isEmpty());
            assertThrows(CompletionException.class, () -> store.exchange(Set.of(id), Map.of(), (book, parties) -> null).join());
            assertFalse(Files.exists(data().resolve("market.json")));
            store.startBackups(policy);
            var error = assertThrows(IOException.class, store::close);
            assertTrue(error.getMessage().contains("market.json"));
            assertTrue(error.getMessage().contains(old.getFileName().toString()));
        }
        assertEquals(List.of(old.getFileName().toString()), files());
        assertArrayEquals(bytes, Files.readAllBytes(old));
        assertEquals(new ProfileArchive.Summary(1, 1, 1), RestoreDrill.restore(old, root.resolve("restored")));
    }

    @Test void emptyListingsMayRotateButADeletedMarketStillBlocksBothSeries() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            listItem(store);
            service(store, 0).shutdown();
            var first = folder().resolve(files().getFirst());
            store.exchange(Set.of(id), Map.of(), (market, parties) -> {
                parties.get(id).stash.add(market.listings.remove("sale").item);
                return null;
            }).join();
            service(store, 1).shutdown();
            assertFalse(Files.exists(first));
        }
        var old = folder().resolve(files().getFirst());
        assertEquals(new ProfileArchive.Summary(1, 2, 0), ProfileArchive.check(old, null));
        try (var store = ProfileStore.open(root, 0)) {
            Files.delete(data().resolve("market.json"));
            assertThrows(IOException.class, () -> service(store, 24).daily());
            assertThrows(IOException.class, () -> service(store, 24).shutdown());
            assertEquals(List.of(old.getFileName().toString()), files());
        }
        assertThrows(IOException.class, () -> ProfileStore.open(root, 0));
    }

    @Test void emptyHistoryIsAllowedButCannotHideAnOlderPopulatedDailyCopy() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            service(store, 0).daily();
            service(store, 1).shutdown();
            var empty = folder().resolve(files().getFirst());
            store.load(id, "p", p -> p.money = 100).join();
            service(store, 24).daily();
            // Model a later empty archive produced by an older version.
            Files.move(empty, folder().resolve("craftov-19700103-000000-000-auto.zip"));
            Files.delete(data().resolve("players/" + id + ".json"));
            var original = files();
            assertThrows(IOException.class, () -> service(store, 72).daily());
            assertThrows(IOException.class, () -> service(store, 72).shutdown());
            assertEquals(original, files());
        }
    }

    @Test void invalidReplacementPreservesHistoryAndCleansOnlyOwnedTemporaryFiles() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            store.load(id, "p", p -> p.money = 10).join();
            service(store, 0).shutdown();
            Path old = folder().resolve(files().getFirst());
            byte[] original = Files.readAllBytes(old);
            Path abandoned = Files.createDirectory(folder().resolve(".snapshot-" + UUID.randomUUID()));
            Files.createFile(abandoned.resolve(id + ".json"));
            Files.createFile(folder().resolve(".writing-" + UUID.randomUUID() + ".tmp"));
            Files.createFile(folder().resolve("keep.tmp"));
            Files.writeString(data().resolve("players/" + id + ".json"), "{}");
            assertThrows(IOException.class, () -> service(store, 1).shutdown());
            assertEquals(List.of(old.getFileName().toString(), "keep.tmp"), files());
            assertArrayEquals(original, Files.readAllBytes(old));
        }
    }

    @Test @Timeout(10) void onlineCheckDoesNotWaitOnTickAndShutdownDrainsAllSaves() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var store = ProfileStore.open(root, 0)) {
            var load = store.load(id, "p", p -> {
                entered.countDown();
                try { release.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                store.startBackups(new BackupPolicy(true, 0, 1, 1, 1));
                while (!Files.isDirectory(folder())) Thread.sleep(10);
            } finally { release.countDown(); }
            var player = load.join();
            while (files().stream().noneMatch(name -> name.endsWith("-auto.zip"))) Thread.sleep(10);
            player.money = 100;
            store.save(player);
        }
        assertEquals(2, files().size());
        Path copy = root.resolve("copy");
        var last = files().stream().filter(name -> name.endsWith("-shutdown.zip")).findFirst().orElseThrow();
        RestoreDrill.restore(folder().resolve(last), copy);
        try (var reopened = ProfileStore.open(root, 0); var drill = ProfileStore.open(copy, 0)) {
            assertEquals(100, drill.load(id, "p").join().money);
            assertEquals(100, reopened.load(id, "p").join().money);
        }
    }

    @Test @Timeout(10) void shutdownDuringDailyCheckKeepsTheLockUntilTheLastOrderIsArchived() throws Exception {
        var halfway = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        try (var store = new ProfileStore(root, 0, step -> {
            if (step != 1) return;
            halfway.countDown();
            try { proceed.await(); } catch (InterruptedException error) { throw new AssertionError(error); }
        })) {
            store.load(id, "seller", p -> p.money = 1).join();
            var sale = store.exchange(Set.of(id), Map.of(), (book, parties) -> {
                parties.get(id).money += 30;
                return null;
            });
            CompletableFuture<Void> closing;
            try {
                assertTrue(halfway.await(3, TimeUnit.SECONDS));
                store.startBackups(new BackupPolicy(true, 0, 1, 1, 1));
                while (!Files.isDirectory(folder())) Thread.sleep(10);
                closing = CompletableFuture.runAsync(() -> {
                    try { store.close(); } catch (IOException error) { throw new CompletionException(error); }
                });
                while (!store.flush().isCompletedExceptionally()) Thread.sleep(10);
                assertFalse(closing.isDone());
                assertThrows(IOException.class, () -> ProfileStore.open(root, 0));
                assertTrue(files().isEmpty());
            } finally { proceed.countDown(); }
            sale.join();
            closing.join();
        }
        assertTrue(files().stream().allMatch(name -> name.endsWith(".zip")));
        assertEquals(1, files().stream().filter(name -> name.endsWith("-shutdown.zip")).count());
        for (String name : files()) {
            var restored = root.resolve("copy-" + name);
            assertEquals(1, RestoreDrill.restore(folder().resolve(name), restored).revision());
            try (var copy = ProfileStore.open(restored, 0)) { assertEquals(31, copy.load(id, "seller").join().money); }
        }
    }

    @Test void failedSaveBlocksShutdownPublicationButReleasesLock() throws IOException {
        var store = ProfileStore.open(root, 0);
        store.startBackups(policy);
        var p = store.load(id, "p", player -> player.money = 5).join();
        Files.createFile(data().resolve("players/" + id + ".json.unsaved"));
        assertThrows(CompletionException.class, () -> store.save(p).join());
        assertThrows(IOException.class, store::close);
        assertFalse(Files.exists(folder()));
        try (var ignored = ProfileStore.open(root, 0)) { assertFalse(Files.exists(folder())); }
    }

    @Test void disabledOrLinkedBackupFolderNeverReceivesPlayerData() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            store.startBackups(new BackupPolicy(false, 0, 1, 7, 5));
        }
        assertFalse(Files.exists(folder()));
        var external = Files.createDirectory(root.resolve("other"));
        var store = ProfileStore.open(root, 0);
        Files.createSymbolicLink(folder(), external);
        store.startBackups(policy);
        assertThrows(IOException.class, store::close);
        try (var files = Files.list(external)) { assertEquals(0, files.count()); }
        assertThrows(IOException.class, () -> ProfileStore.open(root, 0));
        Files.delete(folder());
        try (var reopened = ProfileStore.open(root, 0)) { reopened.flush().join(); }
    }
}
