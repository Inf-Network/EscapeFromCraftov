package net.infnetwork.snowball.craftov.minestom.replay;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.BlockChangePacket;
import net.minestom.server.network.packet.server.play.BossBarPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class ReplayRoomTest {
    private static final class Connection extends PlayerConnection {
        final List<UUID> bars = new ArrayList<>();
        final List<BlockChangePacket> blocks = new ArrayList<>();
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof BossBarPacket bar && bar.action() instanceof BossBarPacket.AddAction) bars.add(bar.uuid());
            if (packet instanceof BlockChangePacket change) blocks.add(change);
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }

    // Simulate the linked-instance fast path: no chunk packets to reset client-side changes.
    private static final class Viewer extends Player {
        private Instance world;
        private boolean online = true;
        private Pos position = new Pos(8.5, 65, 8.5);
        Viewer(Connection connection, Instance world) {
            super(connection, new GameProfile(UUID.randomUUID(), "ReplayViewer"));
            this.world = world;
        }
        @Override public boolean isOnline() { return online; }
        @Override public Instance getInstance() { return world; }
        @Override public Pos getPosition() { return position; }
        @Override public CompletableFuture<Void> setInstance(Instance next, Pos spawn) {
            world = next;
            return CompletableFuture.completedFuture(null);
        }
    }

    @Test void exportedDoorGlassCoverAndSwitchResetForOnlyTheViewer() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var root = Path.of("../../build/world-content");
        assumeTrue(Files.exists(root.resolve("maps/proving.yml")));
        var worlds = new Worlds(root);
        var world = worlds.open("proving");
        var lever = worlds.exits("proving").switches().keySet().iterator().next();
        var blocks = new RaidBlocks(world, worlds.doors("proving"), Set.of(lever));
        var door = new BlockVec(8, 65, 48);
        var upper = new BlockVec(8, 66, 48);
        var glass = new BlockVec(45, 66, 38);
        var cover = new BlockVec(45, 66, 37);
        var cells = List.of(door, upper, glass, cover, lever);
        var connection = new Connection();
        var viewer = new Viewer(connection, world);
        viewer.position = new Pos(45.5, 65, 36);
        var room = new ReplayRoom(worlds, "proving", viewer);
        try {
            for (var cell : cells) world.loadChunk(cell).join();
            var catalog = new LootCatalog();
            var profile = new Profile();
            profile.loadout.put(3, catalog.create("key_dorm", 1));
            blocks.door(door, new Cargo(catalog, profile, true), catalog);
            assertTrue(blocks.breakFirst(viewer, 5));
            blocks.cover(cover, true);
            blocks.power(lever, true);
            blocks.onSupportLost(cell -> fail("restore changed live blocks"));
            room.enter(blocks);
            assertEquals(cells.size(), connection.blocks.size());
            for (var cell : cells) {
                assertTrue(connection.blocks.contains(new BlockChangePacket(cell, world.getBlock(cell))), cell.toString());
                assertNotEquals(world.getBlock(cell), blocks.getBlock(cell));
            }
        } finally {
            room.close(worlds);
            worlds.close(world);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void enteringResetsTheOverlayAndClosingDestroysTheBar(boolean disconnect, @TempDir Path root) {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var worlds = new Worlds(root);
        var world = worlds.open("proving");
        var blocks = new RaidBlocks(world, Map.of(), Set.of());
        var cell = new BlockVec(8, 65, 8);
        assertTrue(world.getBlock(cell).isAir());
        blocks.cover(cell, true);
        var connection = new Connection();
        var viewer = new Viewer(connection, world);
        var room = new ReplayRoom(worlds, "proving", viewer);
        var manager = MinecraftServer.getBossBarManager();
        try {
            room.enter(blocks);
            assertEquals(List.of(new BlockChangePacket(cell, Block.AIR)), connection.blocks);
            assertEquals(Block.TINTED_GLASS, blocks.getBlock(cell));
            var bar = manager.getPlayerBossBars(viewer).iterator().next();
            UUID original = connection.bars.getFirst();
            if (disconnect) {
                viewer.online = false;
                manager.removeAllBossBars(viewer);
            }
            room.close(worlds);
            assertTrue(manager.getPlayerBossBars(viewer).isEmpty());
            // A merely hidden bar would reuse its old manager holder and network UUID.
            viewer.online = true;
            try {
                viewer.showBossBar(bar);
                assertNotEquals(original, connection.bars.getLast());
            } finally {
                manager.destroyBossBar(bar);
            }
        } finally {
            worlds.close(world);
        }
    }
}
