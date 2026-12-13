package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class MarketJournalTest {
    @TempDir Path root;
    private final UUID seller = UUID.randomUUID();
    private final UUID buyer = UUID.randomUUID();
    private Path pending() { return root.resolve("minestom-data/market.pending"); }
    private Path file(UUID id) { return root.resolve("minestom-data/players/" + id + ".json"); }

    private void prepare(ProfileStore store) {
        Profile a = store.load(seller, "seller", p -> p.stash.add(new ItemRecord("screws", 2))).join();
        store.load(buyer, "buyer", p -> p.money = 1000).join();
        store.exchange(Set.of(seller), Map.of(seller, a), (book, parties) -> {
            var l = new MarketBook.Listing();
            l.id = "order";
            l.item = parties.get(seller).stash.removeFirst();
            l.item.extraJson = "{\"keep\":42}";
            l.seller = seller;
            l.sellerName = "seller";
            l.price = 200;
            l.expires = 100;
            book.listings.put(l.id, l);
            return null;
        }).join();
        assertThrows(CompletionException.class, () -> store.save(a).join());
    }

    private MarketBook.Order purchase() {
        return (book, parties) -> {
            var l = book.listings.remove("order");
            if (l == null) return "已售出";
            parties.get(buyer).money -= l.price;
            parties.get(buyer).stash.add(l.item);
            parties.get(seller).money += 190;
            return null;
        };
    }

    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3})
    void replayOnlyTheFinalImagesAfterEveryInterruption(int phase) throws IOException {
        try (var store = ProfileStore.open(root, 0)) { prepare(store); }
        ProfileStore broken = new ProfileStore(root, 0, step -> {
            if (step == phase) throw new IllegalStateException("simulated interruption");
        });
        assertThrows(CompletionException.class, () -> broken.exchange(Set.of(seller, buyer), Map.of(), purchase()).join());
        assertTrue(Files.exists(pending()));
        assertThrows(CompletionException.class, () -> broken.load(seller, "seller").join());
        assertThrows(IOException.class, broken::close);
        for (int attempt = 0; attempt < 2; attempt++) {
            try (var store = ProfileStore.open(root, 0)) {
                assertFalse(Files.exists(pending()));
                var a = store.load(seller, "seller").join();
                var b = store.load(buyer, "buyer").join();
                assertEquals(190, a.money);
                assertEquals(800, b.money);
                assertTrue(a.stash.isEmpty());
                assertEquals(1, b.stash.size());
                assertEquals("{\"keep\":42}", b.stash.getFirst().extraJson);
                assertEquals("已售出", store.exchange(Set.of(seller, buyer), Map.of(), purchase()).join().refusal());
                assertEquals(2, store.market().join().revision);
            }
        }
    }

    @Test void aSnapshotQueuedBeforeTheLiveMergeCannotEraseThePayout() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            prepare(store);
            var session = store.load(seller, "seller").join();
            var stale = new AtomicReference<CompletableFuture<Void>>();
            store.exchange(Set.of(seller, buyer), Map.of(seller, session), (book, drafts) -> {
                // Queue a pre-credit snapshot behind this write without waiting on the writer.
                stale.set(store.save(session));
                return purchase().apply(book, drafts);
            }, committed -> session.money += 190).join();
            assertThrows(CompletionException.class, () -> stale.get().join());
            assertEquals(190, ProfileJson.read(seller, Files.readString(file(seller))).money);
            session.xp = 50;
            store.save(session).join();
            var saved = store.load(seller, "seller").join();
            assertEquals(190, saved.money);
            assertEquals(50, saved.xp);
        }
    }

    @Test void failedPreflightCannotRemoveAnOrderOrDebitTheBuyer() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            prepare(store);
            var original = Files.readString(file(buyer));
            Files.createFile(Path.of(file(seller) + ".unsaved"));
            assertThrows(CompletionException.class, () -> store.exchange(Set.of(seller, buyer), Map.of(), purchase()).join());
            assertEquals(original, Files.readString(file(buyer)));
            assertTrue(store.market().join().listings.containsKey("order"));
            assertFalse(Files.exists(pending()));
        }
    }

    @Test void corruptedJournalAndConflictingProfileRemainLocked() throws IOException {
        try (var store = ProfileStore.open(root, 0)) { prepare(store); }
        ProfileStore broken = new ProfileStore(root, 0, step -> { throw new IllegalStateException(); });
        assertThrows(CompletionException.class, () -> broken.exchange(Set.of(seller, buyer), Map.of(), purchase()).join());
        assertThrows(IOException.class, broken::close);
        String valid = Files.readString(pending());
        Files.writeString(pending(), valid + "x");
        assertThrows(IOException.class, () -> ProfileStore.open(root, 0));
        Files.writeString(pending(), valid);
        Files.writeString(file(seller), "conflict");
        String original = Files.readString(file(buyer));
        assertThrows(IOException.class, () -> ProfileStore.open(root, 0));
        assertEquals("conflict", Files.readString(file(seller)));
        assertEquals(original, Files.readString(file(buyer)));
        assertEquals(valid, Files.readString(pending()));
    }
}
