package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

final class RestoreDrillTest {
    @TempDir Path root;
    private final UUID seller = UUID.randomUUID();
    private final String player = "players/" + seller + ".json";
    private Path archive() { return root.resolve("backup.zip"); }
    private Path target() { return root.resolve("drill"); }
    private Path data() { return root.resolve("minestom-data"); }

    private void prepare() throws IOException {
        try (var store = ProfileStore.open(root, 0)) {
            store.load(seller, "seller", p -> {
                p.money = 100;
                p.extraJson = "{\"future\":9007199254740993}";
                p.stash.add(new ItemRecord("screws", 2));
            }).join();
            store.exchange(Set.of(seller), Map.of(), (market, parties) -> {
                var l = new MarketBook.Listing();
                l.id = "a";
                l.seller = seller;
                l.sellerName = "seller";
                l.item = parties.get(seller).stash.removeFirst();
                l.item.extraJson = "{\"quality\":10}";
                l.price = 50;
                l.expires = 100;
                market.listings.put(l.id, l);
                return null;
            }).join();
            try (var image = store.snapshot().join()) { ProfileArchive.write(image, archive()); }
        }
    }

    @Test void oversizedMarketIsRejectedByUncompressedSizeAndLeavesNoDrillRoot() throws Exception {
        try (var out = new ZipOutputStream(Files.newOutputStream(archive()))) {
            out.putNextEntry(new ZipEntry("market.json"));
            byte[] block = new byte[64 * 1024];
            for (int i = 0; i < 2048; i++) out.write(block);
            out.write(0);
            out.closeEntry();
        }
        var error = assertThrows(IOException.class, () -> RestoreDrill.restore(archive(), target()));
        assertTrue(error.getMessage().contains("market.json"));
        assertTrue(error.getMessage().contains("134217729"));
        assertFalse(Files.exists(target()));
    }

    @Test void originalBytesAndOrdersSurviveAnIndependentRestore() throws Exception {
        prepare();
        assertEquals(new ProfileArchive.Summary(1, 1, 1), RestoreDrill.restore(archive(), target()));
        for (String name : Set.of(player, "market.json")) {
            assertEquals(-1, Files.mismatch(data().resolve(name), target().resolve("minestom-data").resolve(name)));
        }
        assertThrows(FileAlreadyExistsException.class, () -> RestoreDrill.restore(archive(), target()));
        assertThrows(FileAlreadyExistsException.class, () -> RestoreDrill.restore(archive(), root));
        try (var copy = ProfileStore.open(target(), 0); var original = ProfileStore.open(root, 0)) {
            var p = copy.load(seller, "seller").join();
            assertTrue(p.stash.isEmpty());
            assertTrue(p.extraJson.contains("9007199254740993"));
            assertEquals("{\"quality\":10}", copy.market().join().listings.get("a").item.extraJson);
            p.money = 0;
            copy.save(p).join();
            assertEquals(100, original.load(seller, "seller").join().money);
        }
    }

    @Test void aNewDirectoryInsideLiveDataIsNotAnIndependentDrill() throws Exception {
        prepare();
        Path link = Files.createSymbolicLink(root.resolve("alias"), data().resolve("players"));
        assertThrows(IOException.class, () -> RestoreDrill.restore(archive(), link.resolve("drill")));
        assertFalse(Files.exists(data().resolve("players/drill")));
    }

    @ParameterizedTest @ValueSource(strings = {"missing", "corrupt", "../escape", "market.pending", "players/../escape", "nomarket"})
    void rejectDamagedOrUnexpectedEntriesWithoutLeavingADestination(String defect) throws Exception {
        prepare();
        Path broken = root.resolve("broken.zip");
        try (var zip = new ZipFile(archive().toFile()); var out = new ZipOutputStream(Files.newOutputStream(broken))) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var e = entries.nextElement();
                String name = e.getName();
                if (name.equals("SHA256SUMS") && defect.equals("missing")) continue;
                if (name.equals("market.json") && defect.equals("nomarket")) continue;
                if (name.equals(player) && defect.contains(".")) name = defect;
                out.putNextEntry(new ZipEntry(name));
                try (var in = zip.getInputStream(e)) { in.transferTo(out); }
                if (name.equals(player) && defect.equals("corrupt")) out.write(' ');
                out.closeEntry();
            }
        }
        assertThrows(IOException.class, () -> RestoreDrill.restore(broken, target()));
        assertFalse(Files.exists(target()));
        assertFalse(Files.exists(root.resolve("escape")));
    }

    @ParameterizedTest @ValueSource(strings = {"missing seller", "bad player", "bad market"})
    void checksRecordsEvenWithMatchingChecksums(String defect) throws Exception {
        prepare();
        Files.delete(archive());
        switch (defect) {
            case "missing seller" -> Files.delete(data().resolve(player));
            case "bad player" -> Files.writeString(data().resolve(player), "{\"uuid\":\"" + UUID.randomUUID() + "\"}");
            case "bad market" -> Files.writeString(data().resolve("market.json"), "{}");
        }
        try (var store = ProfileStore.open(root, 0); var image = store.snapshot().join()) {
            ProfileArchive.write(image, archive());
        }
        assertThrows(IOException.class, () -> RestoreDrill.restore(archive(), target()));
        assertFalse(Files.exists(target()));
    }
}
