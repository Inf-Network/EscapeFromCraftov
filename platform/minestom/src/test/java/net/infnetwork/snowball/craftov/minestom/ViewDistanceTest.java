package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.minestom.server.MinecraftServer;
import net.minestom.server.ServerFlag;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.ChunkLoader;
import net.minestom.server.instance.DynamicChunk;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.world.DimensionType;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.ChunkBatchFinishedPacket;
import net.minestom.server.network.packet.server.play.UnloadChunkPacket;
import net.minestom.server.network.packet.server.play.UpdateViewPositionPacket;
import net.minestom.server.network.player.ClientSettings;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Client render distance may change during login, in the waiting room or after a world transfer. */
final class ViewDistanceTest {
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static ClientSettings settings(int distance) {
        var defaults = ClientSettings.DEFAULT;
        return new ClientSettings(Locale.TAIWAN, (byte) distance, defaults.chatMessageType(), false,
                (byte) 35, defaults.mainHand(), true, false, ClientSettings.ParticleSetting.MINIMAL);
    }

    private static SquadPlayer player() { return player(new ArrayList<>()); }

    private static SquadPlayer player(List<SendablePacket> received) {
        var connection = new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) { received.add(packet); }
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        };
        var player = new SquadPlayer(connection, new GameProfile(UUID.randomUUID(), "ViewCheck"),
                new InventoryIcons(new LootCatalog()));
        connection.setPlayer(player);
        connection.setClientState(ConnectionState.PLAY);
        connection.setServerState(ConnectionState.PLAY);
        return player;
    }

    @Test void onlyTheDistanceCanChange() {
        for (int radius = 2; radius <= 32; radius++) {
            var raw = settings(radius);
            for (var allowed : new int[]{2, 6, 8, 12, 32}) {
                var bounded = SquadPlayer.bounded(raw, allowed);
                assertEquals(settings(Math.min(allowed, radius)), bounded);
                if (radius <= allowed) assertSame(raw, bounded);
            }
        }
    }

    @Test void loginSettingsAndSubsequentLocaleUpdatesRespectTheCap() {
        var player = player();
        player.refreshSettings(settings(32));
        assertEquals(settings(Math.min(32, ServerFlag.CHUNK_VIEW_DISTANCE)), player.getSettings());
        player.setLocale(Locale.CANADA_FRENCH);
        assertEquals(Locale.CANADA_FRENCH, player.getLocale());
        assertEquals(Math.min(32, ServerFlag.CHUNK_VIEW_DISTANCE), player.getSettings().viewDistance());
        player.refreshSettings(settings(2));
        assertEquals(settings(2), player.getSettings());
    }

    @Test void coldWorldRetainsTheSchedulerAwareFuture() throws Exception {
        var manager = MinecraftServer.getInstanceManager();
        var loading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var world = manager.createInstanceContainer(new ChunkLoader() {
            @Override public boolean supportsParallelLoading() { return true; }
            @Override public Chunk loadChunk(Instance instance, int x, int z) {
                loading.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Blocked terrain load");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                return new DynamicChunk(instance, x, z);
            }
            @Override public void saveChunk(Chunk chunk) {}
        });
        var player = player();
        try {
            world.viewDistance(2);
            var pending = player.setInstance(world, new Pos(0.5, 65, 0.5));
            assertTrue(loading.await(5, TimeUnit.SECONDS));
            assertFalse(pending.isDone());
            player.refreshSettings(settings(5));
            release.countDown();
            // Calling a plain CompletableFuture.join here would hang the calling tick thread.
            assertNotEquals(CompletableFuture.class, pending.getClass().getMethod("join").getDeclaringClass());
            pending.orTimeout(10, TimeUnit.SECONDS).join();
            assertSame(world, player.getInstance());
            assertEquals(3, player.effectiveViewDistance());
            assertEquals(49, world.getChunks().size());
        } finally {
            release.countDown();
            if (player.getInstance() != null) player.remove();
            manager.unregisterInstance(world);
        }
    }

    @Test void leavingTheHoldingRoomRestoresTheLatestRequestedDistance() {
        var manager = MinecraftServer.getInstanceManager();
        var holding = manager.createInstanceContainer();
        var lobby = manager.createInstanceContainer();
        var received = new ArrayList<SendablePacket>();
        var player = player(received);
        try {
            holding.viewDistance(2);
            lobby.viewDistance(6);
            var origin = new Pos(0.5, 64, 0.5);
            Transfers.load(holding, origin, 3).join();
            Transfers.load(lobby, origin, 7).join();
            player.refreshSettings(settings(10));
            player.setInstance(holding, origin).join();
            drain(player);
            assertTrue(received.contains(holding.getChunk(0, 0).getFullDataPacket()));
            assertEquals(2, player.getSettings().viewDistance());
            assertEquals(3, player.effectiveViewDistance());
            player.refreshSettings(settings(5));
            player.setLocale(Locale.ENGLISH);
            assertEquals(2, player.getSettings().viewDistance());
            player.setInstance(lobby, origin).join();
            drain(player);
            assertTrue(received.contains(lobby.getChunk(0, 0).getFullDataPacket()));
            assertEquals(5, player.getSettings().viewDistance());
            assertEquals(6, player.effectiveViewDistance());
            assertEquals(Locale.ENGLISH, player.getLocale());
            player.refreshSettings(settings(10));
            assertEquals(6, player.getSettings().viewDistance());
            assertEquals(7, player.effectiveViewDistance());
            player.refreshSettings(settings(2));
            assertEquals(3, player.effectiveViewDistance());
            assertEquals(49, holding.getChunks().size());
            assertEquals(225, lobby.getChunks().size());
        } finally {
            if (player.getInstance() != null) player.remove();
            manager.unregisterInstance(holding);
            manager.unregisterInstance(lobby);
        }
    }

    private static void drain(SquadPlayer player) {
        for (int i = 0; i < 40; i++) {
            player.onChunkBatchReceived(12);
            player.update(System.nanoTime());
        }
    }

    private static Map<SendablePacket, Long> packetCounts(List<SendablePacket> received) {
        var counts = new IdentityHashMap<SendablePacket, Long>();
        for (var packet : received) counts.merge(packet, 1L, Long::sum);
        return counts;
    }

    @Test void movingWithAnUnacknowledgedBatchDropsOldEdgesBeforeReturning() {
        var manager = MinecraftServer.getInstanceManager();
        var world = manager.createInstanceContainer();
        var received = new ArrayList<SendablePacket>();
        var player = player(received);
        try {
            world.viewDistance(6);
            var home = new Pos(0.5, 65, 0.5);
            Transfers.load(world, home, 9).join();
            player.refreshSettings(settings(6));
            player.setInstance(world, home).join();

            // Leave the spawn batch unacknowledged. Five distinct centers before the
            // return evict the origin from Minestom's recent-chunk limiter.
            int[][] path = {{1, 0}, {2, 0}, {2, 1}, {1, 1}, {0, 1}, {0, 0}};
            for (int[] step : path) {
                int start = received.size();
                player.refreshPosition(new Pos(step[0] * 16 + 1, 65, step[1] * 16 + 1));
                player.update(System.nanoTime());
                var centers = received.subList(start, received.size()).stream()
                        .filter(UpdateViewPositionPacket.class::isInstance).toList();
                assertEquals(List.of(new UpdateViewPositionPacket(step[0], step[1])), centers);
            }
            assertEquals(1, received.stream().filter(ChunkBatchFinishedPacket.class::isInstance).count());
            assertTrue(received.contains(new UnloadChunkPacket(-7, 0)));
            assertTrue(received.contains(new UnloadChunkPacket(9, 0)));
            assertFalse(received.contains(world.getChunk(-7, 0).getFullDataPacket()));
            assertFalse(received.contains(world.getChunk(9, 0).getFullDataPacket()));

            drain(player);
            var counts = packetCounts(received);
            assertAll(
                    () -> assertEquals(0L, counts.getOrDefault(world.getChunk(9, 0).getFullDataPacket(), 0L),
                            "outgoing edge (9,0) delivered after unload"),
                    () -> assertEquals(1L, counts.getOrDefault(world.getChunk(-7, 0).getFullDataPacket(), 0L),
                            "returning edge (-7,0) must be delivered once"));
            for (var chunk : world.getChunks()) {
                int x = chunk.getChunkX(), z = chunk.getChunkZ();
                long expected = Math.abs(x) <= 7 && Math.abs(z) <= 7 ? 1 : 0;
                assertEquals(expected, counts.getOrDefault(chunk.getFullDataPacket(), 0L), x + "," + z);
            }
        } finally {
            if (player.getInstance() != null) player.remove();
            manager.unregisterInstance(world);
        }
    }

    @ParameterizedTest(name = "cold movement and expansion, linked transfer = {0}")
    @ValueSource(booleans = {false, true})
    void movementAndExpansionShareOneColdDeliveryUntilUnload(boolean linked) {
        var manager = MinecraftServer.getInstanceManager();
        var delay = new CompletableFuture<Chunk>();
        var template = new InstanceContainer(UUID.randomUUID(), DimensionType.OVERWORLD) {
            @Override public CompletableFuture<Chunk> loadOptionalChunk(int x, int z) {
                if (x == 8 && z == 0 && !delay.isDone()) return delay;
                return super.loadOptionalChunk(x, z);
            }
        };
        manager.registerInstance(template);
        var first = manager.createSharedInstance(template);
        var second = manager.createSharedInstance(template);
        var received = new ArrayList<SendablePacket>();
        var player = player(received);
        try {
            first.viewDistance(6);
            second.viewDistance(6);
            var home = new Pos(0.5, 65, 0.5);
            var across = home.add(16, 0, 0);
            Transfers.load(template, home, 7).join();
            for (int z = -7; z <= 7; z++) if (z != 0) template.loadChunk(8, z).join();
            player.refreshSettings(settings(6));
            player.setInstance(first, home).join();
            drain(player);
            received.clear();

            // The native movement callback and the subsequent expansion await the same read.
            player.refreshPosition(across);
            assertTrue(delay.getNumberOfDependents() > 0);
            assertNull(template.getChunk(8, 0));
            player.refreshSettings(settings(2));
            player.refreshSettings(settings(6));
            if (linked) player.setInstance(second, across).join();
            var edge = template.loadChunk(8, 0).join();
            assertTrue(delay.complete(edge));
            drain(player);
            assertEquals(1, received.stream().filter(p -> p == edge.getFullDataPacket()).count(),
                    "cold (8,0) after movement and 6 -> 2 -> 6");

            received.clear();
            player.refreshSettings(settings(2));
            assertTrue(received.contains(new UnloadChunkPacket(8, 0)));
            player.refreshSettings(settings(6));
            drain(player);
            assertEquals(1, received.stream().filter(p -> p == edge.getFullDataPacket()).count(),
                    "a real unload must allow a new delivery");

            // Minestom also unloads on movement, without going through refreshSettings.
            // Use fresh centers so its recent-chunk limiter cannot suppress the updates.
            Transfers.load(template, home, 9).join();
            received.clear();
            player.refreshPosition(home.add(-16, 0, 0));
            drain(player);
            assertTrue(received.contains(new UnloadChunkPacket(8, 0)));
            player.refreshPosition(home.add(32, 0, 0));
            drain(player);
            assertEquals(1, received.stream().filter(p -> p == edge.getFullDataPacket()).count(),
                    "moving back into view must resend the unloaded chunk once");
        } finally {
            delay.cancel(false);
            if (player.getInstance() != null) player.remove();
            manager.unregisterInstance(second);
            manager.unregisterInstance(first);
            manager.unregisterInstance(template);
        }
    }

    @Test void aDelayedExpansionSurvivesALinkedRoomWithoutResendingTheInnerSquare() {
        var manager = MinecraftServer.getInstanceManager();
        var delay = new CompletableFuture<Chunk>();
        var template = new InstanceContainer(UUID.randomUUID(), DimensionType.OVERWORLD) {
            @Override public CompletableFuture<Chunk> loadOptionalChunk(int x, int z) {
                if (x == 7 && z == 0) return delay;
                return super.loadOptionalChunk(x, z);
            }
        };
        manager.registerInstance(template);
        var first = manager.createSharedInstance(template);
        var second = manager.createSharedInstance(template);
        var received = new ArrayList<SendablePacket>();
        var player = player(received);
        try {
            first.viewDistance(6);
            second.viewDistance(6);
            var home = new Pos(0.5, 65, 0.5);
            Transfers.load(template, home, 7).join();
            player.refreshSettings(settings(2));
            player.setInstance(first, home).join();
            player.refreshSettings(settings(6));
            player.refreshSettings(settings(2));
            player.refreshSettings(settings(6));
            assertFalse(delay.isDone());
            assertTrue(delay.getNumberOfDependents() > 0);
            player.setInstance(second, home).join();
            delay.complete(template.getChunk(7, 0));
            drain(player);
            var packets = packetCounts(received);
            for (var chunk : template.getChunks()) {
                assertEquals(1L, packets.getOrDefault(chunk.getFullDataPacket(), 0L),
                        () -> "Missing or repeated at " + chunk.getChunkX() + "," + chunk.getChunkZ());
            }
        } finally {
            delay.cancel(false);
            if (player.getInstance() != null) player.remove();
            manager.unregisterInstance(second);
            manager.unregisterInstance(first);
            manager.unregisterInstance(template);
        }
    }
}
