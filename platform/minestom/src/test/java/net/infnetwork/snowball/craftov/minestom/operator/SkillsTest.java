package net.infnetwork.snowball.craftov.minestom.operator;

import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class SkillsTest {
    @Test void allFourClocksRoundUpAndDoNotRefreshOnRetry() {
        var timers = new Cooldowns();
        var seconds = new int[]{40, 60, 50, 55};
        for (var op : Operator.values()) {
            var id = UUID.randomUUID();
            int duration = seconds[op.ordinal()];
            assertEquals(0, timers.activate(id, op, 10));
            assertEquals(duration, timers.activate(id, op, 29));
            assertEquals(duration - 1, timers.left(id, 30));
            assertEquals(1, timers.left(id, 9 + duration * 20L));
            assertEquals(0, timers.left(id, 10 + duration * 20L));
        }
    }

    @Test void coverIsAnInstanceOverlayAndExpiresAtExactlyFifteenSeconds(@TempDir Path root) {
        if (MinecraftServer.process() == null) MinecraftServer.init();
        var worlds = new Worlds(root);
        var first = worlds.open("proving");
        var other = worlds.open("proving");
        try {
            var cover = new Cover(first);
            var origin = new Pos(8.5, 65, 8.5);
            var eye = origin.add(0, 1.6, 0);
            var end = eye.add(0, 0, 4);
            assertTrue(cover.deploy(origin, 5));
            assertFalse(cover.deploy(origin, 100));
            assertTrue(cover.blocks(eye, end));
            assertTrue(cover.blocks(end, eye));
            assertFalse(cover.blocks(eye, eye.add(0, 0, 1)));
            assertFalse(new Cover(other).blocks(eye, end));
            assertTrue(first.getBlock(eye.add(0, 0, 2)).isAir());
            assertTrue(other.getBlock(eye.add(0, 0, 2)).isAir());
            cover.tick(304);
            assertTrue(cover.blocks(eye, end));
            cover.tick(305);
            assertFalse(cover.blocks(eye, end));
        } finally {
            worlds.close(first);
            worlds.close(other);
        }
    }
}
