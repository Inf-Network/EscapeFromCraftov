package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class AccountsStartupTest {
    @ParameterizedTest @ValueSource(booleans = {false, true}) @Timeout(10)
    void failedBountyIndexReleasesWriterAndDirectoryBeforeRethrowing(boolean unsaved, @TempDir Path root) throws Exception {
        var writer = new AtomicReference<Thread>();
        var store = ProfileStore.open(root, 5000);
        try {
            var player = store.load(UUID.randomUUID(), "probe", p -> writer.set(Thread.currentThread())).join();
            assertTrue(writer.get().isAlive());
            var players = root.resolve("minestom-data/players");
            if (unsaved) {
                // A failed save makes close report a second error after draining the writer.
                var pending = Files.createFile(players.resolve(player.uuid + ".json.unsaved"));
                assertThrows(CompletionException.class, () -> store.save(player).join());
                Files.delete(pending);
            }
            // Lose the players directory between lock acquisition and the first index scan.
            var saved = Files.move(players, players.resolveSibling("saved"));
            var error = assertThrows(CompletionException.class, () -> new Accounts(store, 5000, new LootCatalog()));
            assertInstanceOf(NoSuchFileException.class, error.getCause());
            assertTrue(writer.get().join(Duration.ofSeconds(1)), "profile writer still running");
            assertEquals(unsaved ? 1 : 0, error.getSuppressed().length);
            if (unsaved) {
                var cleanup = assertInstanceOf(IOException.class, error.getSuppressed()[0]);
                assertTrue(cleanup.getMessage().contains(player.uuid.toString()));
            }
            Files.move(saved, players);
            try (var reopened = ProfileStore.open(root, 5000)) {
                assertEquals(1, reopened.openBounties().join().size());
            }
        } finally {
            // Clean up a leaked worker even on the pre-fix failure path.
            if (writer.get() == null || writer.get().isAlive()) store.close();
        }
    }
}
