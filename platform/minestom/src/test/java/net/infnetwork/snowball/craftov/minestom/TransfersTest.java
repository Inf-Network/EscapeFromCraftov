package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import net.minestom.server.world.DimensionType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

final class TransfersTest {
    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final class DelayedWorld extends InstanceContainer {
        private final CompletableFuture<Chunk> ready = new CompletableFuture<>();
        DelayedWorld() { super(UUID.randomUUID(), DimensionType.OVERWORLD, (net.minestom.server.instance.ChunkLoader) null); }
        @Override public CompletableFuture<Chunk> loadChunk(int x, int z) { return ready; }
        @Override public boolean isRegistered() { return true; }
    }

    private static final class Traveller extends Player {
        private Instance world = new DelayedWorld();
        private boolean connected = true;
        Traveller() {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(UUID.randomUUID(), "Traveller"));
        }
        @Override public boolean isOnline() { return connected; }
        @Override public Instance getInstance() { return world; }
        @Override public CompletableFuture<Void> setInstance(Instance world, Pos position) {
            this.world = world;
            return CompletableFuture.completedFuture(null);
        }
    }

    private final Transfers transfers = new Transfers();
    private final Traveller player = new Traveller();
    private final Instance start = player.world;
    private final DelayedWorld raid = new DelayedWorld();
    private final List<String> events = new ArrayList<>();

    private void deploy(DelayedWorld destination) {
        transfers.go(player, destination, Pos.ZERO, () -> events.add("ok"), failure -> events.add("failed"));
        assertTrue(transfers.busy(player));
    }

    private void complete(DelayedWorld world) {
        world.ready.complete(null);
        for (int i = 0; i < 3; i++) MinecraftServer.getSchedulerManager().processTick();
    }

    @Test void leaveWhileLoading() {
        deploy(raid);
        transfers.cancel(player);
        complete(raid);
        assertSame(start, player.world);
        assertTrue(events.isEmpty());
        assertFalse(transfers.busy(player));
    }

    @Test void disconnectBeforeQuitEvent() {
        deploy(raid);
        player.connected = false;
        complete(raid);
        assertSame(start, player.world);
        assertTrue(events.isEmpty());
    }

    @Test void newTicketReplacesSlowTransfer() {
        var other = new DelayedWorld();
        deploy(raid);
        deploy(other);
        complete(other);
        complete(raid);
        assertSame(other, player.world);
        assertEquals(List.of("ok"), events);
    }

    @Test void brokenNeighbourFailsWithoutMoving() {
        deploy(raid);
        raid.ready.completeExceptionally(new IllegalArgumentException("bad region"));
        complete(raid);
        assertSame(start, player.world);
        assertEquals(List.of("failed"), events);
        assertFalse(transfers.busy(player));
    }
}
