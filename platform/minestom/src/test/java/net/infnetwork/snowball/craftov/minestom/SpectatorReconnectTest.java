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
import net.minestom.server.instance.EntityTracker;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Use the real seat and per-connection Meta state with an in-memory peer and no listening socket. */
final class SpectatorReconnectTest {
    private static final PlainTextComponentSerializer TEXT = PlainTextComponentSerializer.plainText();

    private static final class Visitor extends Player {
        private Instance world;
        private Pos position;
        private byte[] challenge, query;
        private final List<String> chat = new ArrayList<>(), cues = new ArrayList<>();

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
            world = next;
            position = spawn;
            return CompletableFuture.completedFuture(null);
        }
        @Override public void sendMessage(Component line) { chat.add(TEXT.serialize(line)); }
        @Override public void sendActionBar(Component line) { cues.add(TEXT.serialize(line)); }
        @Override public void sendPluginMessage(String channel, byte[] data) {
            if (channel.equals(IdentityWire.CHANNEL)) challenge = data;
            if (channel.equals(MetaState.CHANNEL)) query = data;
        }
        void authenticate(Game game, IdentityWire wire) {
            var request = wire.readRequest(challenge).orElseThrow();
            game.identity(this, wire.reply(request, new IdentityWire.Identity("group", "", false, 0)));
            assertNotNull(query);
        }
        void track() { world.getEntityTracker().register(this, position, EntityTracker.Target.ENTITIES, null); }
        void untrack() { world.getEntityTracker().unregister(this, EntityTracker.Target.ENTITIES, null); }
        String caption() {
            return MinecraftServer.getBossBarManager().getPlayerBossBars(this).stream()
                    .map(bar -> TEXT.serialize(bar.name())).filter(s -> s.startsWith("正在观战队友")).findFirst().orElse("");
        }
        void checkTarget(Game game, String expected) {
            String cue = "正在观战队友 " + expected;
            String hint = cue + " · 按 Shift 返回大厅";
            assertEquals(hint, caption());
            assertEquals(cue, cues.getLast());
            game.command(this, new String[]{"status"});
            assertEquals(hint, chat.getLast());
        }
    }

    private static void advance(Game game, BooleanSupplier done) throws InterruptedException {
        for (int i = 0; !done.getAsBoolean() && i < 500; i++) {
            game.tick();
            MinecraftServer.getSchedulerManager().processTick();
            Thread.sleep(2);
        }
        assertTrue(done.getAsBoolean(), game.summary());
    }

    @ParameterizedTest @NullAndEmptySource @ValueSource(strings = {"PrivateOne", "privateone"}) @Timeout(20)
    void followingTheRejoinedSeatRequiresItsOwnConfirmedNickname(String reply, @TempDir Path root) throws Exception {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var worlds = new Worlds(root);
        worlds.lobby().viewDistance(2);
        var key = Files.write(root.resolve("bridge"), new byte[32]);
        var wire = new IdentityWire(key, "craftov-test");
        var env = Map.of("CRAFTOV_META", "true", "CRAFTOV_BRIDGE_FILE", key.toString(), "CRAFTOV_WAIT_SECONDS", "1", "CRAFTOV_TEST_MAPS", "true",
                "CRAFTOV_FORWARDING_FILE", Files.writeString(root.resolve("forwarding"), UUID.randomUUID().toString()).toString(),
                "CRAFTOV_CONTENT", root.toString());
        var catalog = new LootCatalog();
        var accounts = new Accounts(root, 5000, catalog);
        var game = new Game(Settings.read(env), worlds, new PackService(), accounts, catalog, env);
        var viewer = new Visitor(worlds, UUID.randomUUID(), "Viewer");
        var first = new Visitor(worlds, UUID.randomUUID(), "PrivateOne");
        var other = new Visitor(worlds, UUID.randomUUID(), "Other");
        var back = new Visitor(worlds, first.getUuid(), first.getUsername());
        try {
            for (var player : List.of(viewer, first, other)) {
                accounts.attach(accounts.load(player.getUuid(), player.getUsername()).join());
                game.join(player);
                MinecraftServer.getSchedulerManager().processTick();
                player.authenticate(game, wire);
                if (player != viewer) {
                    game.party(viewer, new String[]{"invite", player.getUsername()});
                    game.party(player, new String[]{"accept"});
                }
            }
            game.social(first, MetaState.CHANNEL, MetaStateTest.reply(first.query, "旧昵称"));
            game.command(viewer, new String[]{"queue", "proving", "NORMAL"});
            advance(game, () -> game.canUseRaidTerminal(viewer) && game.canUseRaidTerminal(first) && game.canUseRaidTerminal(other));
            var raid = game.raidAccess(viewer.getUuid());
            assertNotNull(raid);
            first.track();
            raid.eliminated(viewer.getUuid(), null, "事件");
            advance(game, () -> !viewer.caption().isEmpty());
            viewer.checkTarget(game, "旧昵称（2 号）");
            other.track();
            first.untrack();
            game.quit(first);
            game.tick();
            viewer.checkTarget(game, "3 号");
            viewer.chat.clear();
            viewer.cues.clear();

            game.join(back);
            advance(game, () -> raid.active(back));
            back.track();
            back.authenticate(game, wire);
            game.social(back, MetaState.CHANNEL, MetaStateTest.reply(first.query, "迟到昵称"));
            if (reply != null) game.social(back, MetaState.CHANNEL, MetaStateTest.reply(back.query, reply));
            other.untrack();
            game.quit(other);
            game.tick();
            viewer.checkTarget(game, "2 号");
            assertEquals(List.of("正在观战队友 2 号 · 按 Shift 返回大厅", "正在观战队友 2 号 · 按 Shift 返回大厅"), viewer.chat);
            assertEquals(List.of("正在观战队友 2 号"), viewer.cues);

            game.social(back, MetaState.CHANNEL, new byte[]{(byte) 130});
            game.social(back, MetaState.CHANNEL, MetaStateTest.reply(back.query, "新昵称"));
            game.tick();
            viewer.checkTarget(game, "新昵称（2 号）");
            game.social(back, MetaState.CHANNEL, new byte[]{(byte) 130});
            game.social(back, MetaState.CHANNEL, MetaStateTest.reply(back.query, ""));
            game.tick();
            viewer.checkTarget(game, "2 号");
        } finally {
            for (var player : List.of(first, other, back)) {
                if (player.world.getEntityById(player.getEntityId()) == player) player.untrack();
            }
            game.shutdown();
            worlds.close(first.world);
        }
    }
}
