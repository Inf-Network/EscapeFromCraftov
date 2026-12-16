package net.infnetwork.snowball.craftov.core.network;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class PublicQueuesTest {
    private static final PublicCounts TOTALS = new PublicCounts(1000, 1, 5, 2, 1, 1);

    @Test void readOnlySidecarDoesNotChangeTheLegacyFile(@TempDir Path dir) throws Exception {
        var pools = new HashMap<>(Map.of("rustport_normal", 2, "my_site_confidential", 1));
        var snapshot = new PublicQueues(TOTALS, pools);
        pools.clear();
        snapshot.publish(dir);
        assertEquals("v1 1000 1 5 2 1 1\n", Files.readString(dir.resolve(PublicCounts.FILE)));
        assertEquals(TOTALS, PublicCounts.load(dir));
        var loaded = PublicQueues.load(dir);
        assertEquals(snapshot, loaded);
        assertEquals("9", loaded.value("online", 1000));
        assertEquals("5", loaded.value("QUEUED", 1000));
        assertEquals("1", loaded.value("queued_MY_SITE_confidential", 1000));
        assertEquals("2", loaded.value("queued_rustport_normal", 5999));
        assertEquals("0", loaded.value("queued_rustport_normal", 6000));
        assertEquals("0", loaded.value("queued_rustport_normal", 999));
        assertEquals("0", loaded.value("queued_private_secret", 1000));
        assertNull(loaded.value("queued_rustport", 1000));
        assertNull(loaded.value("queued_../test_normal", 1000));
        assertNull(loaded.value("identity", 1000));
        assertThrows(UnsupportedOperationException.class, () -> loaded.pools().clear());
        if (dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals(Files.getPosixFilePermissions(dir.resolve(PublicCounts.FILE)),
                    Files.getPosixFilePermissions(dir.resolve(PublicQueues.FILE)));
        }
    }

    @Test void unavailableOrMismatchedDetailsNeverReplaceTheLobbyTotals(@TempDir Path dir) throws Exception {
        assertThrows(IOException.class, () -> PublicQueues.load(dir));
        var legacy = new PublicQueues(TOTALS, Map.of());
        legacy.publish(dir);
        assertFalse(Files.exists(dir.resolve(PublicQueues.FILE)));
        assertEquals(legacy, PublicQueues.load(dir));
        for (String file : List.of("", "v2 1000\na_normal 1\n", "v1 999\na_normal 1\n", "v1 1000\na_normal 2",
                "v1 1000\na_normal 1\na_normal 2\n", "v1 1000\na_normal 1\nb_hard 2\n",
                "v1 1000\na_normal -1\n", "v1 1000\na_normal 2147483648\n", "v1 1000\na_normal 3\nb_normal 3\n",
                "v1 1000\na_normal 1\n" + "0".repeat(33000) + "\n")) {
            Files.writeString(dir.resolve(PublicQueues.FILE), file);
            assertEquals(legacy, PublicQueues.load(dir));
        }
        new PublicQueues(TOTALS, Map.of("rustport_normal", 2)).publish(dir);
        var later = new PublicCounts(1001, 1, 3, 4, 1, 1);
        later.publish(dir);
        assertEquals(new PublicQueues(later, Map.of()), PublicQueues.load(dir));
        Files.writeString(dir.resolve(PublicCounts.FILE), "bad");
        assertThrows(IOException.class, () -> PublicQueues.load(dir));
    }

    @Test void withdrawingTheLastMapAlsoRevokesTheStoredBreakdown(@TempDir Path dir) throws Exception {
        var detail = dir.resolve(PublicQueues.FILE);
        var current = new PublicQueues(TOTALS, Map.of("rustport_normal", 2));
        current.publish(dir);
        assertTrue(Files.isRegularFile(detail));
        var legacy = new PublicQueues(TOTALS, Map.of());
        legacy.publish(dir);
        assertFalse(Files.exists(detail));
        assertEquals(legacy, PublicQueues.load(dir));
        Files.createDirectory(detail);
        assertEquals(legacy, PublicQueues.load(dir));
        assertThrows(IOException.class, () -> current.publish(dir));
        assertEquals(TOTALS, PublicCounts.load(dir));
    }

    @Test void neverFollowAQueueFileLink(@TempDir Path dir) throws Exception {
        if (!dir.getFileSystem().supportedFileAttributeViews().contains("posix")) return;
        var detail = dir.resolve(PublicQueues.FILE);
        new PublicQueues(TOTALS, Map.of("rustport_normal", 2)).publish(dir);
        var other = Files.move(detail, dir.resolve("other"));
        Files.createSymbolicLink(detail, other);
        assertTrue(PublicQueues.load(dir).pools().isEmpty());
        new PublicQueues(TOTALS, Map.of()).publish(dir);
        assertTrue(Files.isSymbolicLink(detail));
        assertTrue(Files.readString(other).contains("rustport_normal 2"));
    }

    @Test void aFullAllowListFitsTheBoundedReader(@TempDir Path dir) throws Exception {
        var pools = new HashMap<String, Integer>();
        for (int i = 0; i < 64; i++) {
            for (String tier : List.of("normal", "secret", "confidential")) pools.put("x".repeat(62) + i + "_" + tier, 0);
        }
        var snapshot = new PublicQueues(TOTALS, pools);
        snapshot.publish(dir);
        assertEquals(snapshot, PublicQueues.load(dir));
        pools.put("another_normal", 0);
        assertThrows(IllegalArgumentException.class, () -> new PublicQueues(TOTALS, pools));
    }
}
