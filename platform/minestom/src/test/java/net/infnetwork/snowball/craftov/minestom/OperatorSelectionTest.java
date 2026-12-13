package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

final class OperatorSelectionTest {
    @Test void fallbackNeverGrantsAnUnlockOrReplacesUnknownData() {
        var p = new Profile();
        p.operator = "future";
        assertEquals(Operator.VANGUARD, Operator.chosen(p));
        p.unlockedOperators = Set.of("future", "recon");
        assertEquals(Operator.RECON, Operator.chosen(p));
        p.unlockedOperators = Set.of("future");
        assertNull(Operator.chosen(p));
        assertEquals("future", p.operator);
        assertNull(Operator.find("other"));
        assertEquals(Operator.MEDIC, Operator.find("白鸮"));
        assertTrue(new PanelLayout("operator").width() > 0);
    }

    @Test void selectionIsLobbyOnlyDurableAndReversibleOnFailure(@TempDir Path root) throws Exception {
        var accounts = new Accounts(root, 5000, new LootCatalog());
        var id = UUID.randomUUID();
        try {
            var p = accounts.load(id, "Example").join();
            accounts.attach(p);
            p.unlockedOperators = Set.of("future", "recon", "medic");
            p.operator = "future";
            assertThrows(CompletionException.class, () -> accounts.select(id, Operator.VANGUARD).join());
            p.activeRaid = "raid";
            assertThrows(CompletionException.class, () -> accounts.select(id, Operator.MEDIC).join());
            p.activeRaid = null;
            assertEquals("future", p.operator);
            accounts.select(id, Operator.RECON).join();
            var file = root.resolve("minestom-data/players/" + id + ".json");
            var bytes = Files.readAllBytes(file);
            var journal = Files.createFile(Path.of(file + ".unsaved"));
            assertThrows(CompletionException.class, () -> accounts.select(id, Operator.MEDIC).join());
            assertEquals("recon", p.operator);
            assertArrayEquals(bytes, Files.readAllBytes(file));
            Files.delete(journal);
            accounts.select(id, Operator.RECON).join();
            accounts.release(id);
            var reopened = accounts.load(id, "Example").join();
            assertEquals("recon", reopened.operator);
            assertEquals(p.unlockedOperators, reopened.unlockedOperators);
        } finally {
            accounts.shutdown();
        }
    }
}
