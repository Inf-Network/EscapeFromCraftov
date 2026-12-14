package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.inventory.PlayerInventory;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Exercise the tick-to-commit boundary with a local player and no server socket. */
final class ExitHudTest {
    private static final class Runner extends Player {
        private Instance world;
        private Pos position;
        private Profile profile;
        private boolean armed;
        private int reads;
        private boolean rejected;
        private int clears;

        Runner(Worlds worlds) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(UUID.randomUUID(), "HudRunner"));
            world = worlds.lobby();
            position = worlds.exits("proving").points().stream().filter(e -> e.type() == Type.PAID)
                    .findFirst().orElseThrow().center();
        }

        @Override public Instance getInstance() { return world; }
        @Override public Pos getPosition() { return position; }
        @Override public CompletableFuture<Void> setInstance(Instance next, Pos spawn) {
            world = next;
            return CompletableFuture.completedFuture(null);
        }
        @Override public PlayerInventory getInventory() {
            // The second cursor read in the same tick is the final account recheck.
            if (armed && ++reads == 2) profile.money = 0;
            return super.getInventory();
        }
        @Override public void sendActionBar(Component line) {
            if (line.equals(Component.empty())) clears++;
        }
        @Override public void sendMessage(Component line) {
            if (line.toString().contains("撤离条件已变化")) rejected = true;
        }
    }

    @Test @Timeout(20)
    void losingEligibilityAtCommitKeepsTheSameHudAndSeat(@TempDir Path root) throws Exception {
        Path content = Path.of("../../build/world-content");
        assumeTrue(Files.isDirectory(content));
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var worlds = new Worlds(content);
        var player = new Runner(worlds);
        var settings = Settings.read(Map.of("CRAFTOV_AUTH", "local", "CRAFTOV_WAIT_SECONDS", "1"));
        var catalog = new LootCatalog();
        var accounts = new Accounts(root, 5000, catalog);
        var game = new Game(settings, worlds, new PackService(), accounts, catalog);
        var scheduler = MinecraftServer.getSchedulerManager();
        var bars = MinecraftServer.getBossBarManager();
        try {
            player.profile = accounts.load(player.getUuid(), player.getUsername()).join();
            accounts.attach(player.profile);
            game.join(player);
            scheduler.processTick();
            game.command(player, new String[]{"queue", "proving", "NORMAL"});
            BossBar original = null;
            for (int tick = 0; tick < 2000 && !player.rejected; tick++) {
                player.reads = 0;
                scheduler.processTick();
                game.tick();
                if (original == null) {
                    original = bars.getPlayerBossBars(player).stream().findFirst().orElse(null);
                    // Inventory setup also reads the cursor. Only intervene after the first HUD frame.
                    player.armed = original != null;
                    Thread.sleep(2);
                }
            }
            assertTrue(player.rejected, game.summary());
            assertNotNull(original);
            assertNotNull(player.profile.activeRaid);
            assertEquals(0, player.profile.stat("extracts"));
            assertEquals(0, player.clears);
            for (int i = 0; i < 5; i++) game.tick();
            assertSame(original, bars.getPlayerBossBars(player).iterator().next());
            assertTrue(original.name().toString().contains("余额不足"));
            game.command(player, new String[]{"leave"});
            assertNotNull(player.profile.activeRaid);
            assertEquals(0, player.clears);
            game.command(player, new String[]{"leave", "confirm"});
            assertEquals(1, player.clears);
            assertTrue(bars.getPlayerBossBars(player).isEmpty());
        } finally {
            game.quit(player);
            game.shutdown();
            scheduler.processTick();
            if (player.world != worlds.lobby()) worlds.close(player.world);
        }
    }
}
