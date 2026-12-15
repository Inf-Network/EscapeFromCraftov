package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.network.IdentityWire;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

final class MapAccessTest {
    @Test void defaultsFollowAuthenticationAndNeverInferTestModeFromTheBackendName(@TempDir Path root) throws Exception {
        var env = new HashMap<String, String>();
        env.put("CRAFTOV_FORWARDING_FILE", Files.writeString(root.resolve("secret"), "test").toString());
        env.put("CRAFTOV_BRIDGE_BACKEND", "craftov-test");
        assertFalse(Settings.read(env).testMaps());
        env.put("CRAFTOV_TEST_MAPS", "true");
        assertTrue(Settings.read(env).testMaps());
        env.remove("CRAFTOV_TEST_MAPS");
        env.put("CRAFTOV_AUTH", "local");
        assertTrue(Settings.read(env).testMaps());
        env.put("CRAFTOV_TEST_MAPS", "false");
        assertFalse(Settings.read(env).testMaps());
        for (String invalid : List.of("", "enable", "1", " true")) {
            env.put("CRAFTOV_TEST_MAPS", invalid);
            assertThrows(IllegalArgumentException.class, () -> Settings.read(env));
        }
    }

    @Test void hidingAnImageRemovesItsNameAndClickInsteadOfPaintingADimMap() {
        var panel = new PanelLayout("deploy");
        var click = net.kyori.adventure.text.event.ClickEvent.runCommand("/cv queue proving");
        var rendered = panel.render(Map.of("proving", new PanelLayout.Tile("hidden", click, Component.text("试验场"))), Map.of());
        String encoded = rendered.toString();
        assertFalse(encoded.contains("试验场"));
        assertFalse(encoded.contains("proving"));
        for (char c : new char[]{'\ue474', '\ue475', '\ue476'}) assertFalse(encoded.contains(String.valueOf(c)));
    }

    private static final class Visitor extends Player {
        private Instance world;
        private Pos position;
        private byte[] challenge;
        private final List<String> chat = new ArrayList<>();

        Visitor(Worlds worlds, String name) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(UUID.randomUUID(), name));
            world = worlds.lobby();
            position = worlds.home();
        }
        @Override public Instance getInstance() { return world; }
        @Override public Pos getPosition() { return position; }
        @Override public CompletableFuture<Void> setInstance(Instance next, Pos spawn) {
            world = next;
            position = spawn;
            return CompletableFuture.completedFuture(null);
        }
        @Override public void sendMessage(Component line) { chat.add(PlainTextComponentSerializer.plainText().serialize(line)); }
        @Override public void sendPluginMessage(String channel, byte[] data) {
            if (channel.equals(IdentityWire.CHANNEL)) challenge = data;
        }
        void authenticate(Game game, IdentityWire wire, boolean admin) {
            var request = wire.readRequest(challenge).orElseThrow();
            game.identity(this, wire.reply(request, new IdentityWire.Identity("admin", "", admin, 0)));
        }
    }

    @Test @Timeout(25) void oneRevokedMemberRejectsOnlyTheirOriginalSignupBeforeAnyFee(@TempDir Path root) throws Exception {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var worlds = new Worlds(root);
        worlds.lobby().viewDistance(2);
        var key = Files.write(root.resolve("bridge"), new byte[32]);
        var wire = new IdentityWire(key, "craftov-test");
        var env = Map.of("CRAFTOV_BRIDGE_FILE", key.toString(), "CRAFTOV_WAIT_SECONDS", "22",
                "CRAFTOV_FORWARDING_FILE", Files.writeString(root.resolve("forwarding"), UUID.randomUUID().toString()).toString(),
                "CRAFTOV_CONTENT", root.toString());
        var catalog = new LootCatalog();
        var accounts = new Accounts(root, 5000, catalog);
        var game = new Game(Settings.read(env), worlds, new PackService(), accounts, catalog, env);
        var leader = new Visitor(worlds, "Leader");
        var mate = new Visitor(worlds, "Member");
        var solo = new Visitor(worlds, "Other");
        try {
            for (var player : List.of(leader, mate, solo)) {
                accounts.attach(accounts.load(player.getUuid(), player.getUsername()).join());
                game.join(player);
                MinecraftServer.getSchedulerManager().processTick();
                assertTrue(game.visibleMaps(player).isEmpty());
                player.authenticate(game, wire, player != mate);
            }
            assertEquals(List.of("proving"), game.visibleMaps(leader));
            assertFalse(game.mayPlay(mate, "proving"));
            game.party(leader, new String[]{"invite", mate.getUsername()});
            game.party(mate, new String[]{"accept"});
            var roster = game.terminalRoster(leader);
            assertEquals(List.of(leader.getUuid(), mate.getUuid()), roster);
            var preview = game.readiness(leader.getUuid(), roster, "proving", "NORMAL", false);
            assertEquals(1, preview.missing());
            assertNull(preview.personal());
            String[] signup = {"queue", "proving", "NORMAL", "trio", "casual", "fill"};
            game.command(leader, signup);
            assertFalse(game.queued(leader));
            assertFalse(game.queued(mate));
            assertTrue(leader.chat.getLast().contains("未就绪 1 人"));
            // Refresh takes place every 400 ticks. Only replies to a new challenge are valid.
            tick(game, 400);
            mate.authenticate(game, wire, true);
            assertTrue(game.queueCards(mate).containsKey("proving"));
            assertEquals(0, game.readiness(leader.getUuid(), roster, "proving", "NORMAL", false).missing());
            var balance = accounts.lobbyProfile(leader.getUuid()).money;
            var peerBalance = accounts.lobbyProfile(mate.getUuid()).money;
            game.command(leader, signup);
            game.command(solo, signup);
            assertTrue(game.queued(leader) && game.queued(mate) && game.queued(solo));
            tick(game, 400);
            mate.authenticate(game, wire, false);
            assertFalse(game.mayPlay(mate, "proving"));
            assertTrue(game.queueCards(mate).isEmpty(), "a page turn after revocation must not reuse the old map");
            tick(game, 50);
            assertFalse(game.queued(leader) || game.queued(mate));
            assertEquals(balance, accounts.lobbyProfile(leader.getUuid()).money);
            assertEquals(peerBalance, accounts.lobbyProfile(mate.getUuid()).money);
            assertNull(accounts.lobbyProfile(leader.getUuid()).deployment);
            assertNull(accounts.lobbyProfile(mate.getUuid()).deployment);
            for (int i = 0; i < 200 && !game.canUseRaidTerminal(solo); i++) {
                tick(game, 1);
                Thread.sleep(2);
            }
            assertTrue(game.canUseRaidTerminal(solo));
        } finally {
            game.shutdown();
            if (solo.world != worlds.lobby()) worlds.close(solo.world);
        }
    }

    private static void tick(Game game, int count) {
        for (int i = 0; i < count; i++) {
            game.tick();
            MinecraftServer.getSchedulerManager().processTick();
        }
    }
}
