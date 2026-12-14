package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/** Drive real deployment and reconnect callbacks on a deterministic clock, without a socket or export. */
final class RejoinGraceTest {
    private static final class Visitor extends Player {
        private Instance world;
        private Pos position;
        private boolean reject;
        private boolean attempted;
        private String status = "";

        Visitor(Worlds worlds, UUID id, String name) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(id, name));
            world = worlds.lobby();
            position = worlds.home();
        }

        @Override public Instance getInstance() { return world; }
        @Override public Pos getPosition() { return position; }
        @Override public CompletableFuture<Void> setInstance(Instance next, Pos spawn) {
            attempted = true;
            if (reject) return CompletableFuture.failedFuture(new IllegalStateException("Test load failure"));
            world = next;
            position = spawn;
            return CompletableFuture.completedFuture(null);
        }
        @Override public void sendMessage(Component line) {
            if (line.toString().contains("生命 ")) status = line.toString();
        }
        void expectHealth(Game game, int value) {
            status = "";
            game.command(this, new String[]{"vitals"});
            assertTrue(status.contains("生命 " + value + "/100"), status);
        }
    }

    private static void awaitTransfer(Game game, Visitor player) throws InterruptedException {
        for (int i = 0; !player.attempted && i < 500; i++) {
            game.tick();
            MinecraftServer.getSchedulerManager().processTick();
            if (!player.attempted) Thread.sleep(2);
        }
        assertTrue(player.attempted, game.summary());
    }

    @Test void scheduledEventsUseOnlyTheCurrentReturnWindow() {
        var grace = new RejoinGrace();
        grace.start(120);
        assertFalse(grace.active(119));
        assertTrue(grace.active(120));
        assertTrue(grace.active(159));
        assertFalse(grace.active(160));
        grace.clear();
        assertFalse(grace.active(130));
        grace.start(145);
        assertFalse(grace.active(130));
        assertTrue(grace.active(160));
    }

    @Test @Timeout(20) void onlySuccessfulReturnsProtectAnActiveSeatForExactlyFortyTicks(@TempDir Path root) throws Exception {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var worlds = new Worlds(root);
        worlds.lobby().viewDistance(2);
        var env = Map.of("CRAFTOV_AUTH", "local", "CRAFTOV_PORT", "26419", "CRAFTOV_WAIT_SECONDS", "1",
                "CRAFTOV_CONTENT", root.toString());
        var catalog = new LootCatalog();
        var accounts = new Accounts(root, 5000, catalog);
        var game = new Game(Settings.read(env), worlds, new PackService(), accounts, catalog, env);
        var id = UUID.randomUUID();
        var player = new Visitor(worlds, id, "Returner");
        var other = new Visitor(worlds, UUID.randomUUID(), "Other");
        try {
            for (Visitor visitor : new Visitor[]{player, other}) {
                accounts.attach(accounts.load(visitor.getUuid(), visitor.getUsername()).join());
                game.join(visitor);
                MinecraftServer.getSchedulerManager().processTick();
                game.command(visitor, new String[]{"queue", "proving", "NORMAL"});
            }
            // Interrupt the other seat after assignment, before its first transfer callback.
            for (int i = 0; i < 40 && game.raidAccess(id) == null; i++) game.tick();
            assertNotNull(game.raidAccess(other.getUuid()));
            assertFalse(other.attempted);
            game.quit(other);
            other = new Visitor(worlds, other.getUuid(), "Other");
            game.join(other);
            awaitTransfer(game, player);
            awaitTransfer(game, other);
            RaidAccess raid = game.raidAccess(id);
            assertNotNull(raid);
            assertTrue(raid.active(player) && raid.active(other));
            assertFalse(raid.allies(id, other.getUuid()));
            assertFalse(raid.rejoinProtected(id));
            assertFalse(raid.rejoinProtected(other.getUuid()));
            var bag = raid.inventory(id);
            assertNotNull(bag);
            double before = bag.at(Cargo.ARMOR).dura;
            game.quit(player);
            player = new Visitor(worlds, id, "Returner");
            player.reject = true;
            game.join(player);
            awaitTransfer(game, player);
            assertFalse(raid.active(player));
            assertFalse(raid.rejoinProtected(id));
            game.quit(player);

            for (int attempt = 0; attempt < 3; attempt++) {
                if (attempt > 0) {
                    if (attempt == 1) assertTrue(raid.rejoinProtected(id), "disconnect at tick 39");
                    game.quit(player);
                    assertFalse(raid.rejoinProtected(id), "a detached avatar must not inherit grace");
                }
                player = new Visitor(worlds, id, "Returner");
                game.join(player);
                assertFalse(raid.rejoinProtected(id));
                awaitTransfer(game, player);
                assertSame(raid.world(), player.getInstance());
                assertTrue(raid.active(player));
                assertTrue(raid.rejoinProtected(id));
                assertFalse(raid.rejoinProtected(other.getUuid()));
                assertSame(bag, raid.inventory(id));
                raid.hit(player, other.getUuid(), 20, "交战");
                raid.hit(other, id, 20, "交战");
                raid.guardHit(player, other, 20, "守卫");
                raid.guardContact(player);
                for (int tick = 1; tick < 40; tick++) game.tick();
                assertTrue(raid.rejoinProtected(id));
                raid.hit(player, null, 20, "区域事件");
                player.expectHealth(game, 100);
                other.expectHealth(game, 100);
                assertEquals(before, bag.at(Cargo.ARMOR).dura);
                if (attempt == 1) {
                    // Grace must still block outgoing events when the other seat is detached.
                    UUID away = other.getUuid();
                    var gear = raid.inventory(away);
                    assertNotNull(gear);
                    double initial = gear.at(Cargo.ARMOR).dura;
                    raid.world().loadChunk(other.getPosition()).join();
                    game.quit(other);
                    var model = raid.world().getEntities().stream()
                            .filter(entity -> away.equals(raid.detachedOwner(entity))).findFirst().orElseThrow();
                    raid.detachedHit(model, player, 20);
                    assertEquals(initial, gear.at(Cargo.ARMOR).dura);
                    other = new Visitor(worlds, away, "Other");
                    game.join(other);
                    awaitTransfer(game, other);
                    assertNull(raid.detachedOwner(model));
                    other.expectHealth(game, 100);
                    for (int tick = 0; tick < 40; tick++) game.tick();
                    assertFalse(raid.rejoinProtected(away));
                    raid.detachedHit(model, player, 20);
                    other.expectHealth(game, 100);
                }
            }
            game.tick();
            assertFalse(raid.rejoinProtected(id));
            raid.guardHit(player, other, 20, "守卫");
            raid.hit(other, id, 20, "交战");
            player.expectHealth(game, 80);
            other.expectHealth(game, 80);
            assertTrue(bag.at(Cargo.ARMOR).dura < before);
        } finally {
            game.shutdown();
            MinecraftServer.getSchedulerManager().processTick();
            worlds.close(other.getInstance());
        }
    }
}
