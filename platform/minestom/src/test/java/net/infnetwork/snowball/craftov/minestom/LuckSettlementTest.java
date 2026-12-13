package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.Crate;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.PersonalLuck;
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
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
final class LuckSettlementTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Pool POOL = new Pool("rustport", "NORMAL");
    private static final Exit PAID = new Exit("boat", "码头", Pos.ZERO, 3, Type.PAID, 8, 12000, 0, 0, "", 0, 1);
    private final UUID id = UUID.randomUUID();
    @TempDir Path root;
    private Accounts accounts;
    private Profile p;
    private Cargo bag;
    private PersonalLuck session;

    @BeforeEach void open() throws IOException {
        accounts = new Accounts(root, 5000, CATALOG);
        p = accounts.load(id, "Ada").join();
        accounts.attach(p);
        TestContracts.prepare(p);
    }

    @AfterEach void close() { accounts.shutdown(); }

    private void start() {
        bag = accounts.cargo(id, true);
        session = accounts.personal(id, "r", POOL, false, 10);
        accounts.begin(id, "r", POOL).join();
    }

    private Crate.View search() {
        return new Crate(List::of).view(session, "crate", 0, new Random(77), System.currentTimeMillis());
    }

    @Test void oneSnapshotIncludesFeeIncomeStatsAndUnknownFields() throws IOException {
        p.luck.extraJson = "{\"next\":42}";
        var old = new Profile.LuckRaid();
        old.raid = "old";
        old.extraJson = "{\"x\":null}";
        old.time = System.currentTimeMillis();
        p.luck.raids.add(old);
        start();
        for (int i = 0; i < 3; i++) search();
        accounts.score(id, "revives");
        accounts.score(id, "kills");
        accounts.score(id, "ai_kills");
        assertSame(p, accounts.load(id, "Ada").join());
        assertEquals(3, session.searches());
        accounts.settle(id, "r", PAID, false, false, bag, null, session, 1, 4810).join();
        assertThrows(CompletionException.class,
                () -> accounts.settle(id, "r", PAID, false, false, bag, null, session, 1, 4810).join());
        close();
        open();
        assertEquals(2, p.luck.raids.size());
        var line = p.luck.raids.getFirst();
        assertTrue(line.qualified);
        assertFalse(line.open);
        assertEquals(-12000, line.net);
        assertEquals(1, line.kills);
        assertEquals(2, line.coop);
        assertEquals(CATALOG.luck().income("NORMAL", 0, 240, 3, CATALOG.luck().multiplier(p.luck)), p.luck.quota);
        assertEquals(1, p.luck.jackpots.get("master_chip"));
        assertEquals("{\"next\":42}", p.luck.extraJson);
        assertEquals("{\"x\":null}", p.luck.raids.getLast().extraJson);
    }

    @Test void deathWithProtectedAwardNeverAlsoReceivesRefund() {
        p.luck.jackpots.put("master_chip", 1000);
        start();
        var view = search();
        assertTrue(view.transfer(0, item -> bag.accept(item, -1)));
        int slot = java.util.stream.IntStream.range(0, Cargo.PACK)
                .filter(i -> bag.at(i) != null && bag.at(i).id.equals("master_chip")).findFirst().orElseThrow();
        assertTrue(bag.protect(slot));
        accounts.settle(id, "r", null, false, false, bag, null, session, 0, 100).join();
        assertEquals("master_chip", p.secure.getFirst().id);
        assertEquals(0, p.luck.quota);
        assertFalse(p.luck.raids.getFirst().red);
        assertTrue(p.luck.raids.getFirst().net > 0);
    }

    @Test void testMapAndCancellationLeaveNoProgress() {
        assertNull(accounts.personal(id, "test", POOL, true, 10));
        p.luck.pity.put("RED", 239);
        p.luck.boostRaids = 2;
        start();
        assertFalse(search().items().isEmpty());
        accounts.settle(id, "r", null, false, true, bag, null, session, 0, 5000).join();
        assertEquals(239, p.luck.pity.get("RED"));
        assertEquals(2, p.luck.boostRaids);
        assertTrue(p.luck.raids.isEmpty());
        assertEquals(0, p.luck.quota);
        assertEquals(1, p.mail.size());
    }

    @Test void failedSaveCannotCommitOrMutateTheOriginalLedger() throws IOException {
        p.luck.jackpots.put("master_chip", 1000);
        p.loadout.put(18, new ItemRecord("lion_statue", 1));
        var old = new Profile.LuckRaid();
        old.time = System.currentTimeMillis();
        old.raid = "old";
        p.luck.raids.add(old);
        start();
        search();
        var original = p.luck;
        Path save = root.resolve("minestom-data/players/" + id + ".json");
        var bytes = Files.readAllBytes(save);
        var journal = Files.createFile(Path.of(save + ".unsaved"));
        assertThrows(CompletionException.class,
                () -> accounts.settle(id, "r", null, false, false, bag, null, session, 0, 99).join());
        assertSame(original, p.luck);
        assertFalse(old.compensated);
        assertEquals(1000, original.jackpots.get("master_chip"));
        assertEquals(0, original.boostRaids);
        assertEquals(0, original.quota);
        assertEquals("r", original.deployed.raid);
        assertArrayEquals(bytes, Files.readAllBytes(save));
        Files.delete(journal);
        accounts.settle(id, "r", null, false, true, bag, null, session, 0, 100).join();
        assertEquals(1, p.luck.raids.size());
    }
}
