package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
final class ExitSettlementTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Exit PAID = new Exit("boat", "快艇", Pos.ZERO, 3, Type.PAID, 6, 5000, 0, 0, "", 0, 1);
    private static final Pool POOL = new Pool("proving", "NORMAL");
    private final UUID id = UUID.randomUUID();
    @TempDir Path root;
    private Accounts accounts;
    private ProfileStore store;
    private Profile p;

    @BeforeEach
    void open() throws IOException {
        store = ProfileStore.open(root, 1234);
        accounts = new Accounts(store, 1234, CATALOG);
        p = accounts.load(id, "runner").join();
        accounts.attach(p);
        TestContracts.prepare(p);
    }

    @AfterEach
    void close() { accounts.shutdown(); }

    @Test
    void debitIsAtomicWithLootAndAReplayCannotTouchTheNextRaid() throws IOException {
        p.money = 5000;
        int before = p.stash.size();
        accounts.begin(id, "r", POOL).join();
        Cargo bag = accounts.cargo(id, true);
        assertTrue(bag.accept(new ItemRecord("screws", 1), -1));
        assertTrue(bag.protect(4));
        var committed = accounts.settle(id, "r", PAID, false, false, bag);
        assertThrows(CompletionException.class, () -> accounts.settle(id, "r", PAID, false, false, bag).join());
        committed.join();
        assertEquals(before, p.stash.size());
        assertEquals("screws", p.loadout.get(18).id);
        assertEquals(CATALOG.value("screws"), p.stat("extracted_value"));
        assertEquals("medkit_s", p.secure.getFirst().id);
        assertFalse(p.loadout.containsKey(4));
        Cargo lobby = accounts.cargo(id, false);
        assertTrue(lobby.deposit(18));
        assertFalse(lobby.deposit(18));
        accounts.save(id, lobby).join();
        close();
        open();
        assertEquals(0, p.money);
        assertEquals(1, p.stat("extracts"));
        assertEquals(before + 1, p.stash.size());
        assertEquals("screws", p.stash.getLast().id);
        assertEquals(1, p.stash.getLast().amount);
        assertFalse(p.loadout.containsKey(18));
        assertEquals(1, p.secure.size());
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
        Cargo bag = accounts.cargo(id, true);
        assertNull(accounts.settle(id, "r", PAID, false, false, bag));
        assertNull(accounts.settle(id, "r", light, false, false, bag));
        // A profile change cannot remove the equipped pack from this live seat.
        p.loadout.remove(Cargo.PACK);
        assertTrue(accounts.access(id, bag, false).backpack());
        assertNull(accounts.settle(id, "r", light, false, false, bag));
        Cargo empty = accounts.cargo(id, true);
        p.loadout.put(Cargo.PACK, new ItemRecord("pack_1", 1));
        assertFalse(accounts.access(id, empty, false).backpack());
        assertNull(accounts.settle(id, "r", light, true, false, empty));
        assertEquals("r", p.activeRaid);
        assertEquals(0, p.stat("extracts"));
        accounts.settle(id, "r", light, false, false, empty).join();
        assertFalse(p.loadout.containsKey(Cargo.PACK));
        assertEquals(4999, p.money);
        assertEquals(1, p.stat("extracts"));
    }

    @Test
    void pickupBlocksLightExitAndAShutdownUndoesTheWholeLiveBag() throws IOException {
        var light = new Exit("path", "小道", Pos.ZERO, 3, Type.NO_BACKPACK, 5, 0, 0, 0, "", 0, 1);
        Cargo lobby = accounts.cargo(id, false);
        assertTrue(lobby.deposit(Cargo.PACK));
        accounts.save(id, lobby).join();
        int before = p.stash.size();
        long balance = p.money;
        accounts.begin(id, "r", POOL).join();
        Cargo bag = accounts.cargo(id, true);
        assertFalse(accounts.access(id, bag, false).backpack());
        assertTrue(bag.accept(new ItemRecord("pack_2", 1), -1));
        assertTrue(bag.protect(4));
        assertTrue(accounts.access(id, bag, false).backpack());
        assertNull(accounts.settle(id, "r", light, false, false, bag));
        close();
        open();
        assertFalse(p.loadout.containsKey(Cargo.PACK));
        assertEquals("medkit_s", p.loadout.get(4).id);
        assertTrue(p.secure.isEmpty());
        assertEquals(before, p.stash.size());
        assertEquals(balance, p.money);
        assertEquals(1, p.mail.size());
        assertEquals(0, p.stat("extracts"));
    }

    @Test
    void synchronousErrorsAndIneligibilityReleaseOnlyTheReservedPlace() {
        var tasks = new ArrayDeque<Runnable>();
        var settling = new Game.Settlements(tasks::add);
        var point = new Exit("last", "常驻", Pos.ZERO, 2, Type.ALWAYS, 2, 0, 0, 0, "", 1, 1);
        var gate = new RaidExits(new ExitLayout(List.of(point), Map.of()), 0, new Random(42)).gates.getFirst();
        assertThrows(IllegalStateException.class, () -> settling.start(id, gate,
                () -> { throw new IllegalStateException("snapshot failed"); }, error -> fail()));
        assertFalse(settling.contains(id));
        assertEquals(1, gate.remaining());
        assertFalse(settling.start(id, gate, () -> null, error -> fail()));
        assertFalse(settling.contains(id));
        assertEquals(1, gate.remaining());

        var save = new CompletableFuture<Void>();
        assertTrue(settling.start(id, gate, () -> save, error -> assertNotNull(error)));
        assertFalse(settling.start(id, gate, () -> fail(), error -> fail()));
        UUID other = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> settling.start(other, gate, () -> fail(), error -> fail()));
        assertFalse(settling.contains(other));
        assertTrue(settling.contains(id));
        assertTrue(gate.full());
        save.completeExceptionally(new IOException("disk"));
        tasks.remove().run();
        assertFalse(settling.contains(id));
        assertEquals(1, gate.remaining());
        assertTrue(settling.start(id, gate, () -> CompletableFuture.completedFuture(null), error -> assertNull(error)));
        tasks.remove().run();
        assertTrue(gate.full());
        assertFalse(settling.contains(id));
        assertTrue(tasks.isEmpty());
    }

    @Test
    void deathBlocksReconnectFromOutstandingCreditThroughTheTerminalCallback() {
        var ticks = new ArrayDeque<Runnable>();
        var settling = new Game.Settlements(ticks::add);
        var life = new SeatLifecycle();
        life.arrived();
        life.reserve();
        life.reserve();
        var saved = new CompletableFuture<Void>();
        var log = new java.util.ArrayList<String>();
        assertTrue(settling.startRaid(id, life, null, () -> {
            assertTrue(settling.contains(id));
            log.add("write");
            return saved;
        }, error -> {
            assertNull(error);
            assertFalse(settling.contains(id));
            log.add("resume login");
        }));
        life.disconnect(10, 60);
        assertTrue(life.reconnecting());
        assertTrue(life.waiting());
        assertTrue(settling.contains(id));
        assertFalse(settling.startRaid(id, life, null, () -> fail(), error -> fail()));
        life.confirm(true, () -> {
            assertTrue(life.waiting(), "a confirmed credit must still see the deferred departure");
            log.add("credit");
        });
        assertEquals(List.of("credit"), log);
        assertTrue(settling.contains(id));
        life.confirm(false, () -> fail());
        assertFalse(life.waiting());
        assertTrue(settling.contains(id));
        assertEquals(List.of("credit", "write"), log);
        saved.complete(null);
        assertTrue(settling.contains(id));
        ticks.remove().run();
        assertEquals(List.of("credit", "write", "resume login"), log);
        assertTrue(ticks.isEmpty());
    }

    @Test
    void failedDeferredDepartureReleasesItsPlaceAndPersonalExitsStillRecheck() {
        var lever = new ExitLayout.Lever("s", "电闸", new BlockVec(2, 65, 1));
        var home = new Exit("home", "常驻", Pos.ZERO, 2, Type.ALWAYS, 1, 0, 0, 0, "", 0, 1);
        var train = new Exit("train", "末班车", Pos.ZERO, 2, Type.SWITCH, 5, 0, 0, 0, "s", 1, 1);
        var raid = new RaidExits(new ExitLayout(List.of(home, PAID, train), Map.of(lever.block(), lever)), 0, new Random(1));
        var gate = raid.gates.getLast();
        var ticks = new ArrayDeque<Runnable>();
        var settling = new Game.Settlements(ticks::add);
        var life = new SeatLifecycle();
        life.reserve();
        life.reserve();
        assertFalse(settling.startRaid(id, life, raid.gates.get(1), () -> fail(), error -> fail()));
        assertFalse(life.waiting());
        assertFalse(settling.contains(id));
        assertTrue(settling.startRaid(id, life, gate, () -> {
            throw new IllegalStateException("snapshot failed");
        }, error -> assertNotNull(error)));
        life.confirm(false, () -> fail());
        assertTrue(ticks.isEmpty());
        assertTrue(gate.full());
        life.confirm(false, () -> fail());
        ticks.remove().run();
        assertFalse(life.waiting());
        assertFalse(settling.contains(id));
        assertEquals(1, gate.remaining());
        assertTrue(ticks.isEmpty());
    }

    @Test
    void shutdownDrainsAFailedSaveOutsideTheAccountLock() throws Exception {
        accounts.begin(id, "pending", POOL).join();
        var bag = accounts.cargo(id, true);
        assertTrue(bag.protect(4));
        long balance = p.money;
        var journal = Files.createFile(root.resolve("minestom-data/players/" + id + ".json.unsaved"));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // Block a different UUID ahead of the settlement so its rollback callback must run
        // while shutdown is waiting for the writer. No timing assumptions about disk speed.
        var blocker = store.load(UUID.randomUUID(), "other", ignored -> {
            started.countDown();
            try {
                if (!release.await(8, TimeUnit.SECONDS)) throw new IllegalStateException("writer timeout");
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        assertTrue(started.await(2, TimeUnit.SECONDS));
        var save = accounts.settle(id, "pending", PAID, false, false, bag);
        assertFalse(save.isDone());
        var closing = CompletableFuture.runAsync(accounts::shutdown);
        try {
            // The worker is blocked, so a rejected barrier confirms shutdown has begun.
            while (!store.flush().isCompletedExceptionally()) Thread.sleep(5);
            assertFalse(closing.isDone());
            assertNotNull(CompletableFuture.supplyAsync(() -> accounts.summary(id)).get(2, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        blocker.join();
        assertThrows(CompletionException.class, save::join);
        closing.get(3, TimeUnit.SECONDS);
        assertEquals(balance, p.money);
        assertTrue(p.secure.isEmpty());
        assertEquals("medkit_s", p.loadout.get(4).id);
        assertEquals("pending", p.activeRaid);
        Files.delete(journal);
        open();
        assertEquals(balance, p.money);
        assertTrue(p.secure.isEmpty());
        assertEquals("medkit_s", p.loadout.get(4).id);
        assertEquals(1, p.mail.size());
        assertNull(p.activeRaid);
    }

    @Test
    void failedPaymentLeavesDiskAndMemoryUnchangedAndRestartVoidsOnlyOnce() throws IOException {
        accounts.begin(id, "r", POOL).join();
        Cargo bag = accounts.cargo(id, true);
        assertTrue(bag.accept(new ItemRecord("screws", 1), -1));
        assertTrue(bag.protect(4));
        var loadout = p.loadout;
        var secure = p.secure;
        var mailbox = p.mailbox;
        var luck = p.luck.deployed;
        long before = p.money;
        int count = p.stash.size();
        Path file = root.resolve("minestom-data/players/" + id + ".json");
        byte[] saved = Files.readAllBytes(file);
        Path journal = Files.createFile(Path.of(file + ".unsaved"));
        assertThrows(CompletionException.class, () -> accounts.settle(id, "r", PAID, false, false, bag).join());
        assertArrayEquals(saved, Files.readAllBytes(file));
        assertSame(loadout, p.loadout);
        assertEquals("medkit_s", p.loadout.get(4).id);
        assertFalse(p.loadout.containsKey(18));
        assertSame(secure, p.secure);
        assertSame(mailbox, p.mailbox);
        assertSame(luck, p.luck.deployed);
        assertEquals(0, p.stat("extracted_value"));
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
