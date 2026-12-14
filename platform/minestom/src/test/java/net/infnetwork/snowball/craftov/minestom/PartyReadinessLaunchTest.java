package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/** Drive the actual queue poll and deployment writes without exposing a balance editor to players. */
final class PartyReadinessLaunchTest {
    private static final long BALANCE = 100_000, ENTRY = 32_000;

    private static final class Visitor extends Player {
        private final Profile profile;
        private Instance world;
        private Pos position;
        private int withdrawals, charges;

        Visitor(Worlds worlds, ProfileStore store, String name) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(UUID.randomUUID(), name));
            world = worlds.lobby();
            position = worlds.home();
            profile = store.load(getUuid(), name).join();
            profile.tutorialDone = profile.receivedStarter = true;
            profile.money = BALANCE;
            profile.loadout.put(3, new ItemRecord("gold_bar", 1));
        }

        @Override public Instance getInstance() { return world; }
        @Override public Pos getPosition() { return position; }
        @Override public CompletableFuture<Void> setInstance(Instance next, Pos spawn) {
            world = next;
            position = spawn;
            return CompletableFuture.completedFuture(null);
        }
        @Override public void sendMessage(Component line) {
            if (line.toString().contains("队员状态或费用条件已变化")) withdrawals++;
            if (line.toString().contains("本局入场费")) charges++;
        }

        JsonObject saved(Path root) throws IOException {
            var file = root.resolve("minestom-data/players/" + getUuid() + ".json");
            return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        }
    }

    @Test @Timeout(20) void failedDuoLeavesItsIndependentFillInTheSameLaunch(@TempDir Path root) throws Exception {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var scheduler = MinecraftServer.getSchedulerManager();
        var worlds = new Worlds(root);
        worlds.lobby().viewDistance(2);
        // One team per poll: both signups must be in the first team for the solo to get a seat on tick five.
        var env = Map.of("CRAFTOV_AUTH", "local", "CRAFTOV_PORT", "26457", "CRAFTOV_CONTENT", root.toString(),
                "CRAFTOV_MAX_SQUADS", "1");
        var catalog = new LootCatalog();
        var store = ProfileStore.open(root, 5000);
        var accounts = new Accounts(store, 5000, catalog);
        var game = new Game(Settings.read(env), worlds, new PackService(), accounts, catalog, env);
        var leader = new Visitor(worlds, store, "Leader");
        var mate = new Visitor(worlds, store, "Mate");
        var fill = new Visitor(worlds, store, "Fill");
        var players = List.of(leader, mate, fill);
        try {
            for (var player : players) {
                accounts.attach(player.profile);
                game.join(player);
                scheduler.processTick();
            }
            game.party(leader, new String[]{"invite", mate.getUsername()});
            game.party(mate, new String[]{"accept"});
            assertEquals(List.of(leader.getUuid(), mate.getUuid()), game.terminalRoster(leader));
            for (var applicant : List.of(leader, fill)) {
                game.command(applicant, new String[]{"queue", "proving", "CONFIDENTIAL", "trio", "casual", "fill"});
            }
            for (int tick = 0; tick < 4; tick++) game.tick();
            for (var player : players) {
                assertTrue(game.queued(player));
                assertEquals(BALANCE, player.profile.money);
                assertNull(player.profile.deployment);
            }

            // Only the non-leader falls short, after both registrations and just before the first poll.
            mate.profile.money = ENTRY - 1;
            for (var player : players) store.save(player.profile).join();
            game.tick();
            var raid = game.raidAccess(fill.getUuid());
            assertNotNull(raid, game.summary());
            assertTrue(players.stream().noneMatch(game::queued));
            for (int i = 0; i < 500 && !raid.active(fill); i++) {
                scheduler.processTick();
                if (!raid.active(fill)) Thread.sleep(2);
            }
            assertTrue(raid.active(fill), game.summary());
            for (int tick = 0; tick < 10; tick++) {
                game.tick();
                scheduler.processTick();
            }
            for (var player : List.of(leader, mate)) {
                assertEquals(1, player.withdrawals);
                assertEquals(0, player.charges);
                assertSame(worlds.lobby(), player.getInstance());
                assertNull(game.raidAccess(player.getUuid()));
                assertNull(player.profile.activeRaid);
                assertNull(player.profile.deployment);
                assertEquals(player == leader ? BALANCE : ENTRY - 1, player.profile.money);
                var saved = player.saved(root);
                assertEquals(player.profile.money, saved.get("money").getAsLong());
                assertFalse(saved.has("deployment") || saved.has("activeRaid"));
            }
            assertEquals(0, fill.withdrawals);
            assertEquals(1, fill.charges);
            assertEquals(BALANCE - ENTRY, fill.profile.money);
            var saved = fill.saved(root);
            assertEquals(fill.profile.money, saved.get("money").getAsLong());
            assertEquals(raid.world().getUuid().toString(), saved.get("activeRaid").getAsString());
            assertEquals(ENTRY, saved.getAsJsonObject("deployment").get("entryFee").getAsLong());
        } finally {
            var raid = game.raidAccess(fill.getUuid());
            game.shutdown();
            scheduler.processTick();
            if (raid != null) worlds.close(raid.world());
        }
    }
}
