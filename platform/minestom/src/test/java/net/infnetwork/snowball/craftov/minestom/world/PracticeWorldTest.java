package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class PracticeWorldTest {
    @BeforeAll static void registries() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @Test void rangeWithoutMaps(@TempDir Path root) throws IOException {
        assertNull(PracticeWorld.Course.load(root));
        var world = new PracticeWorld(null);
        try {
            world.loadChunk(PracticeWorld.RANGE).join();
            assertTrue(world.getBlock(PracticeWorld.RANGE.sub(0, 1, 0)).isSolid());
            assertTrue(world.getBlock(PracticeWorld.RANGE).isAir());
        } finally {
            world.close();
            world.close();
        }
        assertFalse(world.isRegistered());
    }

    @Test void gatesBelongToOnePlayer() throws IOException {
        Path root = Path.of("../../build/world-content");
        assumeTrue(Files.isRegularFile(root.resolve("maps/training.yml")));
        var course = PracticeWorld.Course.load(root);
        assertNotNull(course);
        assertFalse(RaidMap.load(root).containsKey("training"));
        var first = new PracticeWorld(course);
        var second = new PracticeWorld(course);
        try {
            first.loadChunk(course.spawn()).join();
            assertTrue(first.getBlock(course.spawn().sub(0, 1, 0)).isSolid());
            first.loadChunk(course.lever()).join();
            assertTrue(first.getBlock(course.lever()).compare(Block.LEVER));
            for (int x : new int[]{15, 45, 60}) {
                var pos = new BlockVec(x, 65, 10);
                first.loadChunk(pos).join();
                second.loadChunk(pos).join();
                first.change(pos, Block.AIR);
                assertTrue(first.getBlock(pos).isAir());
                assertTrue(second.getBlock(pos).compare(Block.IRON_BARS));
            }
        } finally {
            first.close();
            second.close();
        }
        assertFalse(first.isRegistered());
        assertFalse(second.isRegistered());
    }
}
