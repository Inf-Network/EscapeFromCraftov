package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.storage.BackupPolicy;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class BackupConfigTest {
    @Test void packagedDefaultsAndIndependentLegacyFallbacks() throws IOException {
        assertEquals(new BackupPolicy(true, 10, 24, 7, 5), BackupConfig.read(Map.of()));
        assertEquals(new BackupPolicy(true, 10, 24, 9, 15),
                BackupConfig.from(Map.of("keep", 15, "keep-daily", 9), Map.of()));
        assertEquals(new BackupPolicy(false, 10, 24, 15, 6),
                BackupConfig.from(Map.of("enabled", false, "keep", 15, "keep-shutdown", 6), Map.of()));
    }

    @Test void hostOverridesAndInvalidSettingsAreExplicit() throws IOException {
        assertEquals(new BackupPolicy(false, 0, 8, 4, 0), BackupConfig.read(Map.of(
                "CRAFTOV_BACKUP_ENABLED", "false", "CRAFTOV_BACKUP_FIRST_DELAY_MINUTES", "0",
                "CRAFTOV_BACKUP_INTERVAL_HOURS", "8", "CRAFTOV_BACKUP_KEEP_DAILY", "4", "CRAFTOV_BACKUP_KEEP_SHUTDOWN", "0")));
        assertThrows(IllegalArgumentException.class, () -> BackupConfig.read(Map.of("CRAFTOV_BACKUP_KEEP_DAILY", "-1")));
        assertThrows(IllegalArgumentException.class, () -> BackupConfig.read(Map.of("CRAFTOV_BACKUP_ENABLED", "typo")));
    }
}
