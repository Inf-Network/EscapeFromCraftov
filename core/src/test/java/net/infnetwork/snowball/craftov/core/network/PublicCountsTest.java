package net.infnetwork.snowball.craftov.core.network;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class PublicCountsTest {
    @Test void cachedValuesExpireEvenWhenTheReaderStopsPolling(@TempDir Path dir) throws Exception {
        var fresh = new PublicCounts(1000, 4, 2, 3, 1, 2);
        fresh.publish(dir);
        if (dir.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-r-----", java.nio.file.attribute.PosixFilePermissions.toString(
                    Files.getPosixFilePermissions(dir.resolve(PublicCounts.FILE))));
        }
        var counts = PublicCounts.load(dir);
        assertEquals(fresh, counts);
        assertEquals("10", counts.value("ONLINE", 5999));
        assertEquals("3", counts.value("playing", 1000));
        assertEquals("1", counts.value("practice", 1000));
        assertEquals("2", counts.value("raids", 1000));
        assertNull(counts.value("money", 1000));
        for (long now : List.of(999L, 6000L, 50000L)) {
            assertEquals("false", counts.value("available", now));
            assertEquals("0", counts.value("online", now));
            assertNull(counts.value("unknown", now));
        }
        PublicCounts.OFFLINE.publish(dir);
        assertEquals("false", PublicCounts.load(dir).value("available", 1000));
        try (var files = Files.list(dir)) { assertEquals(1, files.count()); }
    }

    @Test void rejectMalformedAndOversizedInput(@TempDir Path dir) {
        assertThrows(IOException.class, () -> PublicCounts.load(dir));
        for (String text : List.of("", "v2 20 1 2 3 4 5", "v1 8 0 0 0 0", "v1 8 0 0 0 0 0 0", "x".repeat(500),
                "v1 8 2147483647 1 0 0 0", "v1 2 0 -1 0 0 0", "v1 8 0 0 0 0 ?")) {
            assertThrows(IOException.class, () -> {
                Files.writeString(dir.resolve(PublicCounts.FILE), text);
                PublicCounts.load(dir);
            });
        }
    }
}
