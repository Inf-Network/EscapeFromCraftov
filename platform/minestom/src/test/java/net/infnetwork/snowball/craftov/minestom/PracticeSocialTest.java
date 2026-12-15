package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.network.IdentityWire;
import net.infnetwork.snowball.craftov.core.network.IdentityWire.Channel;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.infnetwork.snowball.craftov.minestom.world.PracticeWorld;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/** Run actual channel selection and dispatch with local players and an isolated in-memory peer. */
final class PracticeSocialTest {
    private static final class Visitor extends Player {
        private Instance world;
        private Pos position;
        private byte[] request;
        private int outbound;
        private final List<String> lines = new ArrayList<>();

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
        @Override public void sendMessage(Component line) { lines.add(line.toString()); }
        @Override public void sendPluginMessage(String channel, byte[] packet) {
            if (channel.equals(IdentityWire.CHANNEL)) request = packet;
            if (channel.equals(LobbyNetwork.UP)) outbound++;
        }
        boolean saw(String text) { return lines.stream().anyMatch(line -> line.contains(text)); }
    }

    private static void broadcast(Game game, Player carrier, String text) {
        for (byte[] frame : ChannelCodec.encode("BroadcastRaw", UUID.randomUUID().toString(),
                ChannelCodec.serialize(Component.text(text)), Channel.STAFF.permission, "true", "", text)) {
            game.social(carrier, LobbyNetwork.DOWN, frame);
        }
    }

    @Test @Timeout(20) void pendingTransfersDoNotExposeLobbyTraffic(@TempDir Path root) throws Exception {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var worlds = new Worlds(root);
        worlds.lobby().viewDistance(2);
        var scheduler = MinecraftServer.getSchedulerManager();
        var key = Files.write(root.resolve("bridge"), new byte[32]);
        var wire = new IdentityWire(key, "craftov-test");
        var env = Map.of("CRAFTOV_BRIDGE_FILE", key.toString(), "CRAFTOV_NETWORK_CHAT", "true",
                "CRAFTOV_META", "true", "CRAFTOV_FORWARDING_FILE", Files.writeString(root.resolve("forwarding"),
                        UUID.randomUUID().toString()).toString(), "CRAFTOV_CONTENT", root.toString());
        var catalog = new LootCatalog();
        var accounts = new Accounts(root, 5000, catalog);
        var game = new Game(Settings.read(env), worlds, new PackService(), accounts, catalog, env);
        var a = new Visitor(worlds, "Trainee");
        var b = new Visitor(worlds, "Lobby");
        try {
            for (var p : List.of(a, b)) {
                accounts.attach(accounts.load(p.getUuid(), p.getUsername()).join());
                game.join(p);
                scheduler.processTick();
                var request = wire.readRequest(p.request).orElseThrow();
                game.identity(p, wire.reply(request, new IdentityWire.Identity("group", "", false, Channel.STAFF.bit())));
            }
            game.channel(a, Channel.STAFF, new String[0]);
            game.chatDelivery(a, worlds.lobby(), "before").run();
            assertEquals(1, a.outbound);
            broadcast(game, b, "visibleBefore");
            assertTrue(a.saw("visibleBefore"));
            game.command(a, new String[]{"range"});
            assertSame(worlds.lobby(), a.world);
            game.chatDelivery(b, worlds.lobby(), "pendingLocal").run();
            broadcast(game, b, "pendingRemote");
            assertFalse(a.saw("pendingLocal") || a.saw("pendingRemote"));
            while (a.world == worlds.lobby()) { scheduler.processTick(); Thread.sleep(1); }
            assertInstanceOf(PracticeWorld.class, a.world);
            // The proxy can use any connection as transport. Recipients are chosen separately.
            broadcast(game, a, "lobbyOnly");
            assertTrue(b.saw("lobbyOnly"));
            assertFalse(a.saw("lobbyOnly"));
            game.channel(a, Channel.STAFF, new String[]{"private"});
            game.chatDelivery(a, a.world, "privateLine").run();
            assertFalse(b.saw("privateLine"));
            game.command(a, new String[]{"leave"});
            broadcast(game, b, "returning");
            assertFalse(a.saw("returning"));
            while (a.world != worlds.lobby()) { scheduler.processTick(); Thread.sleep(1); }
            game.chatDelivery(a, a.world, "backLocal").run();
            assertTrue(b.saw("backLocal"));
            assertEquals(1, a.outbound, "old channel must be cleared on entry");
            broadcast(game, b, "visibleAfter");
            assertTrue(a.saw("visibleAfter"));
            b.lines.clear();
            for (int i = 0; i < 100; i++) game.tick();
            assertTrue(b.saw("Lobby"), "the pending lobby arrival must still be announced");
            assertFalse(b.saw("Trainee"), "do not replay a delayed announcement on return");
        } finally {
            game.quit(a);
            game.quit(b);
            game.shutdown();
            scheduler.processTick();
        }
    }
}
