package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
final class RankIndexTest {
    @TempDir Path root;

    private Path save(Profile p) throws IOException {
        Path path = root.resolve("minestom-data/players/" + p.uuid + ".json");
        Files.createDirectories(path.getParent());
        return Files.writeString(path, ProfileJson.write(p));
    }

    private RankIndex.Board ready(RankIndex index) throws InterruptedException {
        index.start();
        while (index.board().loading()) Thread.sleep(2);
        return index.board();
    }

    @Test void aRejoiningSellerUsesTheDepartureLevelUntilTheOutcomeIsCommitted() throws Exception {
        var seller = new Profile(UUID.randomUUID(), "Seller");
        seller.activeRaid = "proving-1";
        seller.deployment = new Profile.Deployment();
        seller.deployment.raid = seller.activeRaid;
        seller.deployment.level = 2;
        seller.level = 3;
        save(seller);
        try (var index = new RankIndex(root)) {
            ready(index);
            assertEquals(2, index.level(seller.uuid).orElseThrow());
            seller.level = 4;
            index.update(seller);
            assertEquals(2, index.level(seller.uuid).orElseThrow());
            seller.activeRaid = null;
            seller.deployment = null;
            assertEquals(2, index.level(seller.uuid).orElseThrow());
            index.update(seller);
            assertEquals(4, index.level(seller.uuid).orElseThrow());
        }
    }

    @Test void liveScoresWinEitherSideOfTheScanAndAClosedSessionKeepsItsPlace() throws Exception {
        for (int i = 1; i <= 12; i++) {
            var p = new Profile(new UUID(0, i), "Player" + i);
            p.rankPoints = 1000 + i;
            p.level = 10 + i;
            p.stats.put("extracted_value", 100L - i);
            save(p);
        }
        var live = new Profile(new UUID(0, 1), "Renamed");
        live.rankPoints = 2000;
        live.level = 42;
        live.stats.put("extracted_value", 98L);
        try (var index = new RankIndex(root)) {
            index.update(live);
            var first = ready(index);
            assertFalse(first.incomplete());
            assertEquals(42, index.level(live.uuid).orElseThrow());
            assertEquals(12, index.level(new UUID(0, 2)).orElseThrow());
            assertTrue(index.level(new UUID(0, 13)).isEmpty());
            live.level = 43;
            assertEquals(42, index.level(live.uuid).orElseThrow());
            assertEquals(8, first.points().size());
            assertEquals(8, first.extracted().size());
            assertEquals("Renamed", first.points().getFirst().name());
            assertEquals("Renamed", first.extracted().getFirst().name());
            assertEquals(98, first.extracted().getFirst().extracted());
            assertEquals("Player2", first.extracted().get(1).name());
            live.rankPoints = 900;
            live.stats.put("extracted_value", 1000L);
            assertEquals(first, index.board());
            index.update(live);
            var after = index.board();
            assertEquals(43, index.level(live.uuid).orElseThrow());
            assertEquals("Player12", after.points().getFirst().name());
            assertEquals("Player5", after.points().getLast().name());
            assertEquals(1000, after.extracted().getFirst().extracted());
            assertEquals(1, after.extracted().stream().filter(r -> r.id().equals(live.uuid)).count());
            assertEquals(2000, first.points().getFirst().points());
        }
    }

    @Test void ignoresBrokenMismatchedPendingAndLinkedProfilesWithoutRepairingThem() throws Exception {
        var valid = new Profile(UUID.randomUUID(), "Offline");
        valid.activeRaid = "unchanged";
        Path original = save(valid);
        var bytes = Files.readAllBytes(original);
        var directory = original.getParent();
        Files.writeString(directory.resolve(UUID.randomUUID() + ".json"), "{");
        Files.copy(original, directory.resolve(UUID.randomUUID() + ".json"));
        var pending = save(new Profile(UUID.randomUUID(), "Pending"));
        Files.createFile(Path.of(pending + ".unsaved"));
        var linked = new Profile(UUID.randomUUID(), "Linked");
        var file = Files.move(save(linked), root.resolve("linked.json"));
        Files.createSymbolicLink(directory.resolve(linked.uuid + ".json"), file);
        try (var index = new RankIndex(root)) {
            var board = ready(index);
            assertTrue(board.incomplete());
            assertEquals(1, board.points().size());
            assertEquals("Offline", board.points().getFirst().name());
            assertArrayEquals(bytes, Files.readAllBytes(original));
        }
    }
}
