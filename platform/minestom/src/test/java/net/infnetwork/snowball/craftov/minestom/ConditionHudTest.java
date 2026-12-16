package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.hud.HandFrame;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.infnetwork.snowball.craftov.minestom.hud.HandProgress;
import net.infnetwork.snowball.craftov.minestom.hud.Reticle;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.pack.PackService;
import net.infnetwork.snowball.craftov.minestom.pack.TestPacks;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.kyori.adventure.resource.ResourcePackStatus;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.listener.common.ResourcePackListener;
import net.minestom.server.network.packet.client.common.ClientResourcePackStatusPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.common.PluginMessagePacket;
import net.minestom.server.network.packet.server.common.ResourcePackPushPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the actual tick scheduler and outgoing HUD packets without a socket or downloads. */
final class ConditionHudTest {
    private static final class Viewer extends PlayerConnection {
        private final Player player;
        private boolean offered;
        private byte[] frame;
        private UUID pack;
        private final List<byte[]> hands = new ArrayList<>();

        Viewer(Worlds worlds, UUID id) {
            player = new Player(this, new GameProfile(id, "HudViewer")) {
                private Instance world = worlds.lobby();
                private Pos position = worlds.home();
                @Override public Instance getInstance() { return world; }
                @Override public Pos getPosition() { return position; }
                @Override public CompletableFuture<Void> setInstance(Instance next, Pos spawn) {
                    world = next;
                    position = spawn;
                    return CompletableFuture.completedFuture(null);
                }
            };
        }

        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof ResourcePackPushPacket push) pack = push.id();
            if (!(packet instanceof PluginMessagePacket message)) return;
            if (message.channel().equals("craftov:hello")) offered = true;
            if (message.channel().equals("craftov:hud")) frame = message.data();
            if (message.channel().equals("craftov:hand")) hands.add(message.data());
        }

        void loadPack() {
            ResourcePackListener.listener(new ClientResourcePackStatusPacket(pack, ResourcePackStatus.SUCCESSFULLY_LOADED), player);
        }

        String title() {
            var bars = MinecraftServer.getBossBarManager().getPlayerBossBars(player);
            return bars.stream().map(bar -> PlainTextComponentSerializer.plainText().serialize(bar.name()))
                    .reduce("", String::concat);
        }

        void join(Game game) {
            game.join(player);
            MinecraftServer.getSchedulerManager().processTick();
            assertTrue(offered);
            game.hello(player);
            Server.hudMessage(game, player, "craftov:hud_ack", new byte[]{1});
        }

        HudFrame next(Game game, int version) throws Exception {
            frame = null;
            for (int i = 0; i < 500 && frame == null; i++) {
                MinecraftServer.getSchedulerManager().processTick();
                game.tick();
                if (i >= 5 && frame == null) Thread.sleep(2);
            }
            assertNotNull(frame, game.summary());
            assertEquals(version, frame[0]);
            assertTrue(frame.length <= HudFrame.MAX_BYTES);
            return HudFrame.decode(frame);
        }
    }

    @Test @Timeout(20) void handPacketsReplaceOnlyTheNegotiatedPanelAndClearOnce(@TempDir Path root) throws Exception {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var worlds = new Worlds(root);
        worlds.lobby().viewDistance(2);
        var env = Map.of("CRAFTOV_AUTH", "local", "CRAFTOV_WAIT_SECONDS", "1", "CRAFTOV_CONTENT", root.toString());
        var catalog = new LootCatalog();
        var accounts = new Accounts(root, 5000, catalog);
        var packs = TestPacks.atlas();
        var game = new Game(Settings.read(env), worlds, packs, accounts, catalog, env);
        var id = UUID.randomUUID();
        var viewer = new Viewer(worlds, id);
        var player = viewer.player;
        try {
            accounts.attach(accounts.load(id, player.getUsername()).join());
            viewer.join(game);
            Server.hudMessage(game, player, "craftov:hud_caps", new byte[]{2});
            Server.hudMessage(game, player, "craftov:condition_caps", new byte[]{1});
            Server.hudMessage(game, player, "craftov:hand_caps", new byte[]{1});
            MinecraftServer.getSchedulerManager().processTick();
            game.command(player, new String[]{"queue", "proving", "NORMAL"});
            viewer.next(game, 3);
            assertTrue(viewer.hands.isEmpty());
            Server.hudMessage(game, player, "craftov:hand_caps", new byte[]{0});
            viewer.loadPack();
            player.setHeldItemSlot((byte) 0);
            viewer.next(game, 3);
            var raid = game.raidAccess(id);
            var item = raid.inventory(id).at(0);
            String name = catalog.name(item.id);
            assertTrue(viewer.title().contains(name), viewer.title());
            for (byte[] invalid : new byte[][]{{}, {1, 0}, {2}}) {
                Server.hudMessage(game, player, "craftov:hand_caps", invalid);
            }
            viewer.next(game, 3);
            assertTrue(viewer.hands.isEmpty());
            Server.hudMessage(game, player, "craftov:hand_caps", new byte[]{1});
            viewer.next(game, 3);
            assertFalse(viewer.title().contains(name));
            assertEquals(1, viewer.hands.size());
            assertFalse(java.util.Arrays.equals(HandFrame.EMPTY.encode(), viewer.hands.getFirst()));
            Server.hudMessage(game, player, "craftov:hud_ack", new byte[]{1});
            viewer.next(game, 3);
            assertEquals(1, viewer.hands.size());
            game.tick();
            raid.handFrame(player, Reticle.DOT, HandProgress.restore(0, 32, 15));
            game.tick();
            assertEquals(2, viewer.hands.size());
            assertFalse(viewer.title().contains(name));
            player.setHeldItemSlot((byte) 2);
            viewer.next(game, 3);
            viewer.next(game, 3);
            assertEquals(3, viewer.hands.size());
            assertArrayEquals(HandFrame.EMPTY.encode(), viewer.hands.getLast());
            player.setHeldItemSlot((byte) 0);
            viewer.next(game, 3);
            assertArrayEquals(viewer.hands.getFirst(), viewer.hands.getLast());
            Server.hudMessage(game, player, "craftov:hand_caps", new byte[]{0});
            viewer.next(game, 3);
            assertArrayEquals(HandFrame.EMPTY.encode(), viewer.hands.getLast());
            assertTrue(viewer.title().contains(name));
            Server.hudMessage(game, player, "craftov:hand_caps", new byte[]{1});
            viewer.next(game, 3);
            packs.quit(player);
            game.tick();
            assertEquals(7, viewer.hands.size());
            assertArrayEquals(HandFrame.EMPTY.encode(), viewer.hands.getLast());
            packs.join(player);
            viewer.loadPack();
            viewer.next(game, 3);
            assertArrayEquals(viewer.hands.getFirst(), viewer.hands.getLast());
            game.quit(player);
            assertEquals(9, viewer.hands.size());
            assertArrayEquals(HandFrame.EMPTY.encode(), viewer.hands.getLast());
            var back = new Viewer(worlds, id);
            back.join(game);
            back.loadPack();
            Server.hudMessage(game, back.player, "craftov:hud_caps", new byte[]{2});
            Server.hudMessage(game, back.player, "craftov:condition_caps", new byte[]{1});
            Server.hudMessage(game, player, "craftov:hand_caps", new byte[]{1});
            back.next(game, 3);
            assertTrue(back.hands.isEmpty());
            assertTrue(back.title().contains(name));
            game.quit(back.player);
        } finally {
            game.shutdown();
            MinecraftServer.getSchedulerManager().processTick();
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true}) @Timeout(20)
    void idleHandClearsOnKnockdownOrLeaseExpiry(boolean down, @TempDir Path root) throws Exception {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var worlds = new Worlds(root);
        worlds.lobby().viewDistance(2);
        var env = Map.of("CRAFTOV_AUTH", "local", "CRAFTOV_WAIT_SECONDS", "1", "CRAFTOV_CONTENT", root.toString());
        var catalog = new LootCatalog();
        var accounts = new Accounts(root, 5000, catalog);
        var game = new Game(Settings.read(env), worlds, TestPacks.atlas(), accounts, catalog, env);
        var id = UUID.randomUUID();
        var viewer = new Viewer(worlds, id);
        var player = viewer.player;
        try {
            accounts.attach(accounts.load(id, player.getUsername()).join());
            viewer.join(game);
            viewer.loadPack();
            Server.hudMessage(game, player, "craftov:hud_caps", new byte[]{2});
            Server.hudMessage(game, player, "craftov:condition_caps", new byte[]{1});
            Server.hudMessage(game, player, "craftov:hand_caps", new byte[]{1});
            MinecraftServer.getSchedulerManager().processTick();
            game.command(player, new String[]{"queue", "proving", "NORMAL"});
            viewer.next(game, 3);
            assertEquals(1, viewer.hands.size());
            var raid = game.raidAccess(id);
            String name = catalog.name(raid.inventory(id).at(0).id);
            if (down) {
                assertTrue(raid.inventory(id).accept(catalog.create("revive_kit", 1), -1));
                raid.hit(player, null, 100, "测试");
                assertTrue(raid.downed(id));
            }
            for (int tick = 0; tick < (down ? 1 : 60); tick++) game.tick();
            assertEquals(2, viewer.hands.size());
            assertArrayEquals(HandFrame.EMPTY.encode(), viewer.hands.getLast());
            Server.hudMessage(game, player, "craftov:hud_ack", new byte[]{1});
            MinecraftServer.getSchedulerManager().processTick();
            for (int tick = 0; tick < 10; tick++) game.tick();
            assertEquals(2, viewer.hands.size());
            assertEquals(!down, viewer.title().contains(name), viewer.title());
        } finally {
            game.quit(player);
            game.shutdown();
            MinecraftServer.getSchedulerManager().processTick();
        }
    }

    @Test @Timeout(20) void onlyAnExactOptInAddsLiveSeatDataToThisConnection(@TempDir Path root) throws Exception {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var worlds = new Worlds(root);
        worlds.lobby().viewDistance(2);
        var env = Map.of("CRAFTOV_AUTH", "local", "CRAFTOV_WAIT_SECONDS", "1", "CRAFTOV_CONTENT", root.toString());
        var catalog = new LootCatalog();
        var accounts = new Accounts(root, 5000, catalog);
        var game = new Game(Settings.read(env), worlds, new PackService(), accounts, catalog, env);
        var id = UUID.randomUUID();
        var viewer = new Viewer(worlds, id);
        var player = viewer.player;
        try {
            accounts.attach(accounts.load(id, player.getUsername()).join());
            viewer.join(game);
            MinecraftServer.getSchedulerManager().processTick();
            game.command(player, new String[]{"queue", "proving", "NORMAL"});
            assertNull(viewer.next(game, 1).detail());
            Server.hudMessage(game, player, "craftov:hud_caps", new byte[]{2});
            for (byte[] invalid : new byte[][]{{}, {1, 0}, {2}, {(byte) 255}}) {
                Server.hudMessage(game, player, "craftov:condition_caps", invalid);
                assertNull(viewer.next(game, 2).detail().condition());
            }
            var bag = game.raidAccess(id).inventory(id);
            bag.at(Cargo.HEAD).dura = 10.0;
            bag.at(Cargo.ARMOR).dura = 12.0;
            Server.hudMessage(game, player, "craftov:condition_caps", new byte[]{1});
            assertEquals(new HudFrame.Condition(34, 20, 2, 2, 0, 0, 0, false), viewer.next(game, 3).detail().condition());
            bag.at(Cargo.HEAD).dura = 0.0;
            Server.hudMessage(game, player, "craftov:hud_ack", new byte[]{1});
            assertEquals(0, viewer.next(game, 3).detail().condition().helmet());

            game.quit(player);
            var back = new Viewer(worlds, id);
            back.join(game);
            Server.hudMessage(game, back.player, "craftov:hud_caps", new byte[]{2});
            Server.hudMessage(game, player, "craftov:condition_caps", new byte[]{1});
            assertNull(back.next(game, 2).detail().condition());
        } finally {
            game.shutdown();
            MinecraftServer.getSchedulerManager().processTick();
        }
    }
}
