package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.event.EventDispatcher;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class MapBoundsTest {
    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @Test void edgesAreInclusiveAndInvalidRectanglesFailAtLoad() {
        MapBounds bounds = MapBounds.read(Map.of("min-x", -12.5, "min-z", -5, "max-x", 17, "max-z", 1));
        assertTrue(bounds.contains(new Pos(-12.5, 64, 1)));
        assertFalse(bounds.contains(new Pos(-12.51, 64, 1)));
        assertFalse(bounds.contains(new Pos(3, 64, 1.1)));
        assertThrows(IllegalArgumentException.class, () -> new MapBounds(1, 2, 0, 3));
        assertThrows(IllegalArgumentException.class, () -> MapBounds.read(Map.of("min-x", "NaN")));
    }

    @Test void noRectangleStopsAtEmptyTerrain(@TempDir Path root) {
        Worlds worlds = new Worlds(root);
        var raid = worlds.open("proving");
        assertFalse(blocked(raid, worlds.exit("proving")));
        var outside = new Pos(-8, 65, 8);
        raid.loadChunk(outside).join();
        assertTrue(blocked(raid, outside));
        worlds.close(raid);
    }

    @Test void loadedViewDoesNotExtendPlayableArea() {
        Path root = Path.of("../../build/world-content");
        assumeTrue(Files.isDirectory(root));
        Worlds worlds = new Worlds(root);
        var raid = worlds.open("rustport");
        Pos edge = new Pos(207, 65, 10);
        raid.loadChunk(edge).join();
        assertFalse(blocked(raid, edge));
        assertTrue(blocked(raid, edge.add(0.1, 0, 0)));
        assertTrue(blocked(raid, new Pos(-0.1, 65, 10)));
        for (var start : worlds.spawns("rustport")) assertFalse(blocked(raid, start));
        worlds.close(raid);
    }

    @Test void exportedBoundsIncludeEveryExitAndLever() {
        Path root = Path.of("../../build/world-content");
        assumeTrue(Files.isDirectory(root));
        Worlds worlds = new Worlds(root);
        int exits = 0, switches = 0;
        for (String id : worlds.maps()) {
            var raid = worlds.open(id);
            try {
                var layout = worlds.exits(id);
                assertEquals(layout.primary().center(), worlds.exit(id));
                for (var exit : layout.points()) {
                    assertFalse(blocked(raid, exit.center()), id + "/" + exit.id());
                    exits++;
                }
                for (var lever : layout.switches().values()) {
                    assertFalse(blocked(raid, lever.block().asPos()), id + "/" + lever.id());
                    switches++;
                }
            } finally {
                worlds.close(raid);
            }
        }
        assertEquals(19, exits);
        assertEquals(3, switches);
    }

    private static boolean blocked(Instance world, Pos position) {
        Player player = new Player(new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) {}
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        }, new GameProfile(UUID.randomUUID(), "Walker")) {
            @Override public Instance getInstance() { return world; }
        };
        var event = new PlayerMoveEvent(player, position, true);
        EventDispatcher.call(event);
        return event.isCancelled();
    }
}
