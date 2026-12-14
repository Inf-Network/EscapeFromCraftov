package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.minestom.escort.Contracts;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class EscortAccountsTest {
    private static final Pool POOL = new Pool("proving", "NORMAL");
    private static final ExitLayout.Exit HOME = new ExitLayout.Exit("home", "出口", Pos.ZERO, 2,
            ExitLayout.Type.ALWAYS, 3, 0, 0, 0, "", 0, 1);

    private Profile player(Accounts accounts) {
        var p = accounts.load(UUID.randomUUID(), "Fixture").join();
        accounts.attach(p);
        p.autoInsure = false;
        p.money = 150000;
        p.tutorialDone = true;
        p.level = 8;
        TestContracts.prepare(p);
        return p;
    }

    @Test void savedSnapshotsAndAMissingGuardDoNotProveArrival(@TempDir Path root) throws Exception {
        var accounts = new Accounts(root, 5000, new LootCatalog());
        try {
            var c = player(accounts);
            var g = player(accounts);
            var book = accounts.contracts();
            accounts.escrow(new Contracts.Edit(c.uuid, c.name, 20000, null)).join();
            assertNull(book.accept(g.uuid, book.current(c.uuid).id(), (owner, guard) -> null));
            book.lock("r", List.of(c.uuid, g.uuid));
            var first = accounts.cargo(g.uuid, true);
            var second = accounts.cargo(c.uuid, true);
            accounts.begin(g.uuid, "r", POOL, first, 1).join();
            accounts.begin(c.uuid, "r", POOL, second, 1).join();
            book.arrived(c.uuid, "r");
            assertFalse(book.serving(g.uuid, "r"));
            assertTrue(book.payment(c.uuid, "r", true).payouts().isEmpty());
            accounts.settle(g.uuid, "r", null, false, false, first).join();
            accounts.settle(c.uuid, "r", HOME, false, false, second).join();
            assertEquals(150000, c.money);
            assertEquals(0, c.escortEscrow);
            assertEquals(0, g.stat("escort_income"));
            assertNull(book.current(g.uuid));
        } finally { accounts.shutdown(); }
    }
}
