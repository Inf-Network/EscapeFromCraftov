package net.infnetwork.snowball.craftov.storage;

import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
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

    enum Conflict { PROFILE, MARKET }

    @ParameterizedTest @EnumSource(Conflict.class)
    void publicationDoesNotWaiveTheSecondDiskCheck(Conflict conflict) throws IOException {
        try (var store = ProfileStore.open(root, 0)) { prepare(store); }
        Path market = pending().resolveSibling("market.json");
        String oldSeller = Files.readString(file(seller));
        String oldBuyer = Files.readString(file(buyer));
        String oldMarket = Files.readString(market);
        var writer = new ProfileStore(root, 0, step -> {
            assertEquals(0, step, "No profile may be installed after a conflict");
            try {
                Files.writeString(conflict == Conflict.PROFILE ? file(buyer) : market, "changed");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        var error = assertThrows(CompletionException.class,
                () -> writer.exchange(Set.of(seller, buyer), Map.of(), purchase()).join());
        assertInstanceOf(IOException.class, error.getCause());
        assertThrows(IOException.class, writer::close);
        assertEquals(oldSeller, Files.readString(file(seller)));
        assertEquals(conflict == Conflict.PROFILE ? "changed" : oldBuyer, Files.readString(file(buyer)));
        assertEquals(conflict == Conflict.MARKET ? "changed" : oldMarket, Files.readString(market));
        assertTrue(Files.exists(pending()));
        assertThrows(IOException.class, () -> ProfileStore.open(root, 0));
    }

    @ParameterizedTest @EnumSource(Conflict.class)
    void validChecksumDoesNotBypassImageValidationOnRecovery(Conflict invalid) throws Exception {
        try (var store = ProfileStore.open(root, 0)) { prepare(store); }
        var writer = new ProfileStore(root, 0, step -> { throw new IllegalStateException("stop after publish"); });
        assertThrows(CompletionException.class,
                () -> writer.exchange(Set.of(seller, buyer), Map.of(), purchase()).join());
        assertThrows(IOException.class, writer::close);
        var original = Files.readString(pending());
        var batch = JsonParser.parseString(original.substring(65)).getAsJsonObject();
        if (invalid == Conflict.PROFILE) {
            batch.getAsJsonObject("after").addProperty(buyer.toString(),
                    "{\"uuid\":\"" + buyer + "\",\"money\":9223372036854775808}");
        } else batch.addProperty("book", "{\"revision\":2}");
        String body = batch.toString();
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(body.getBytes(StandardCharsets.UTF_8)));
        String modified = checksum + "\n" + body;
        Files.writeString(pending(), modified);
        var sellerFile = Files.readString(file(seller));
        var buyerFile = Files.readString(file(buyer));
        var market = pending().resolveSibling("market.json");
        var book = Files.readString(market);
        assertThrows(IOException.class, () -> ProfileStore.open(root, 0));
        assertEquals(sellerFile, Files.readString(file(seller)));
        assertEquals(buyerFile, Files.readString(file(buyer)));
        assertEquals(book, Files.readString(market));
        assertEquals(modified, Files.readString(pending()));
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
