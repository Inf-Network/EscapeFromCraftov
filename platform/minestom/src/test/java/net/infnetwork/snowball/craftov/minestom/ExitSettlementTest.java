package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
final class ExitSettlementTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Exit PAID = new Exit("boat", "快艇", Pos.ZERO, 3, Type.PAID, 6, 5000, 0, 0, "", 0, 1);
    private static final Pool POOL = new Pool("proving", "NORMAL");
    private final UUID id = UUID.randomUUID();
    private final List<ItemRecord> bag = List.of(new ItemRecord("screws", 1));
    @TempDir Path root;
    private Accounts accounts;
    private Profile p;

    @BeforeEach
    void open() throws IOException {
        accounts = new Accounts(root, 1234, CATALOG);
        p = accounts.load(id, "runner").join();
        accounts.attach(p);
    }

    @AfterEach
    void close() { accounts.shutdown(); }

    @Test
    void debitIsAtomicWithLootAndAReplayCannotTouchTheNextRaid() throws IOException {
        p.money = 5000;
        int before = p.stash.size();
        accounts.begin(id, "r", POOL).join();
        accounts.settle(id, "r", PAID, false, false, bag).join();
        assertThrows(CompletionException.class, () -> accounts.settle(id, "r", PAID, false, false, bag).join());
        close();
        open();
        assertEquals(0, p.money);
        assertEquals(1, p.stat("extracts"));
        assertEquals(before + 1, p.stash.size());
        assertTrue(p.mail.isEmpty());
        assertNull(p.activeRaid);
        accounts.begin(id, "next", POOL).join();
        assertThrows(CompletionException.class, () -> accounts.settle(id, "r", null, false, true, bag).join());
        assertEquals("next", p.activeRaid);
    }

    @Test
    void insufficientBalanceAndBothBackpackChecksLeaveDeploymentUntouched() {
        var light = new Exit("path", "小道", Pos.ZERO, 3, Type.NO_BACKPACK, 5, 0, 0, 0, "", 0, 1);
        p.money = 4999;
        accounts.begin(id, "r", POOL).join();
        assertNull(accounts.settle(id, "r", PAID, false, false, bag));
        assertNull(accounts.settle(id, "r", light, false, false, bag));
        p.loadout.remove(36);
        assertNull(accounts.settle(id, "r", light, true, false, bag));
        assertEquals("r", p.activeRaid);
        assertEquals(0, p.stat("extracts"));
        accounts.settle(id, "r", light, false, false, bag).join();
        assertEquals(4999, p.money);
        assertEquals(1, p.stat("extracts"));
    }

    @Test
    void failedPaymentLeavesDiskAndMemoryUnchangedAndRestartVoidsOnlyOnce() throws IOException {
        accounts.begin(id, "r", POOL).join();
        long before = p.money;
        int count = p.stash.size();
        Path file = root.resolve("minestom-data/players/" + id + ".json");
        byte[] saved = Files.readAllBytes(file);
        Path journal = Files.createFile(Path.of(file + ".unsaved"));
        assertThrows(CompletionException.class, () -> accounts.settle(id, "r", PAID, false, false, bag).join());
        assertArrayEquals(saved, Files.readAllBytes(file));
        assertEquals(before, p.money);
        assertEquals(count, p.stash.size());
        assertEquals(0, p.stat("extracts"));
        assertEquals("r", p.activeRaid);
        accounts.release(id);
        close();
        Files.delete(journal);
        for (int i = 0; i < 2; i++) {
            open();
            assertNull(p.activeRaid);
            assertEquals(1, p.mail.size());
            assertEquals(1234, p.mail.getFirst().money);
            assertEquals(before, p.money);
            assertEquals(count, p.stash.size());
            assertEquals(0, p.stat("extracts"));
            close();
        }
    }
}
