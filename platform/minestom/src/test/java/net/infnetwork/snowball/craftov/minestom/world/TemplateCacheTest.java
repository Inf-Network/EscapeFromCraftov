package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.SharedInstance;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class TemplateCacheTest {
    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static void tick(InstanceContainer base, int count) {
        for (int n = 0; n < count; n++) base.tick(System.currentTimeMillis());
    }

    private static InstanceContainer replacement(Set<Instance> before) {
        return MinecraftServer.getInstanceManager().getInstances().stream()
                .filter(i -> !before.contains(i)).map(InstanceContainer.class::cast).findFirst().orElseThrow();
    }

    private static void drain(InstanceContainer retired) throws InterruptedException {
        // I/O completes off-thread and hands the swap back to the main scheduler.
        for (int n = 0; n < 1000 && retired.isRegistered(); n++) {
            MinecraftServer.getSchedulerManager().processTick();
            tick(retired, 1);
            Thread.sleep(1);
        }
        assertFalse(retired.isRegistered());
        assertTrue(retired.getChunks().isEmpty());
    }

    @Test void keepsSharedTerrainUntilLastExitAndReopensWithOnlyWarmChunks(@TempDir Path root) throws Exception {
        var worlds = new Worlds(root);
        var manager = MinecraftServer.getInstanceManager();
        var before = Set.copyOf(manager.getInstances());
        var first = (SharedInstance) worlds.open("proving");
        var second = worlds.open("proving");
        var base = first.getInstanceContainer();
        int initial = base.getChunks().size();
        for (int x = 1; x <= 80; x++) first.loadChunk(x, 0).join();
        worlds.close(first);
        tick(base, Worlds.IDLE_TICKS + 1);
        assertSame(base.getChunk(80, 0), second.getChunk(80, 0));
        assertEquals(initial + 80, base.getChunks().size());
        worlds.close(second);
        tick(base, Worlds.IDLE_TICKS - 1);
        assertEquals(before, manager.getInstances());
        tick(base, 1);
        var fresh = replacement(before);
        drain(base);
        assertEquals(before.size(), manager.getInstances().size());
        var reopened = (SharedInstance) worlds.open("proving");
        assertSame(fresh, reopened.getInstanceContainer());
        assertEquals(initial, reopened.getChunks().size());
        assertNull(reopened.getChunk(80, 0));
        for (var crate : worlds.crates("proving")) assertNotNull(reopened.getChunkAt(crate.pos()));
        worlds.close(reopened);
    }

    @Test void reopeningDuringWarmupKeepsOriginalGeneration(@TempDir Path root) throws Exception {
        var worlds = new Worlds(root);
        var before = Set.copyOf(MinecraftServer.getInstanceManager().getInstances());
        var first = (SharedInstance) worlds.open("proving");
        var base = first.getInstanceContainer();
        var original = first.loadChunk(5, 5).join();
        worlds.close(first);
        tick(base, Worlds.IDLE_TICKS + 1);
        var unused = replacement(before);
        var again = (SharedInstance) worlds.open("proving");
        drain(unused);
        assertSame(base, again.getInstanceContainer());
        assertSame(original, again.getChunk(5, 5));
        assertTrue(original.isLoaded());
        worlds.close(again);
        assertEquals(before, MinecraftServer.getInstanceManager().getInstances());
    }
}
