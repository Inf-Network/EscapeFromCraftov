package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.SharedInstance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.ChunkDataPacket;
import net.minestom.server.world.biome.Biome;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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

    private static byte[] packet(Chunk chunk) {
        var data = assertInstanceOf(ChunkDataPacket.class,
                SendablePacket.extractServerPacket(ConnectionState.PLAY, chunk.getFullDataPacket()));
        return NetworkBuffer.makeArray(ChunkDataPacket.SERIALIZER, data);
    }

    @Test void everyExportedWarmChunkSurvivesTwoRotationsByteForByte() throws Exception {
        Path root = Path.of("../../build/world-content");
        assumeTrue(Files.isDirectory(root));
        var worlds = new Worlds(root);
        var manager = MinecraftServer.getInstanceManager();
        for (String map : worlds.maps()) {
            for (int round = 0; round < 2; round++) {
                var before = Set.copyOf(manager.getInstances());
                var raid = (SharedInstance) worlds.open(map);
                var base = raid.getInstanceContainer();
                var warm = List.copyOf(base.getChunks());
                assertFalse(warm.isEmpty());
                var expected = warm.stream().map(TemplateCacheTest::packet).toList();
                assertFalse(Worlds.copiedTerrain(raid.loadChunk(-100, -100).join()));
                worlds.close(raid);
                tick(base, Worlds.IDLE_TICKS);
                var fresh = replacement(before);
                drain(base);
                assertEquals(before.size(), manager.getInstances().size());
                assertNull(((Terrain.Preheating) fresh).warmup());
                assertSame(base.getChunkLoader(), fresh.getChunkLoader());
                assertEquals(warm.size(), fresh.getChunks().size());
                for (int i = 0; i < warm.size(); i++) {
                    var old = warm.get(i);
                    var copy = fresh.getChunk(old.getChunkX(), old.getChunkZ());
                    String at = map + " " + old.getChunkX() + "," + old.getChunkZ();
                    assertNotNull(copy, at);
                    assertTrue(Worlds.copiedTerrain(copy), at);
                    assertFalse(old.isLoaded());
                    assertSame(fresh, copy.getInstance());
                    assertTrue(copy.isReadOnly());
                    assertNotSame(old.getFullDataPacket(), copy.getFullDataPacket());
                    assertNotSame(old.motionBlockingHeightmap(), copy.motionBlockingHeightmap());
                    assertNotSame(old.worldSurfaceHeightmap(), copy.worldSurfaceHeightmap());
                    assertArrayEquals(expected.get(i), packet(copy), at);
                }
                var exit = worlds.exit(map);
                var copied = fresh.getChunkAt(exit);
                var biome = fresh.getBiome(exit);
                copied.lockWriteLock();
                try {
                    copied.setBlock(exit, Block.STONE);
                    copied.setBiome(exit.blockX(), exit.blockY(), exit.blockZ(),
                            biome.equals(Biome.PLAINS) ? Biome.DESERT : Biome.PLAINS);
                    copied.reset();
                } finally {
                    copied.unlockWriteLock();
                }
                assertEquals(biome, fresh.getBiome(exit));
                assertTrue(fresh.getBlock(exit).isAir());
                assertTrue(fresh.getBlock(exit.sub(0, 1, 0)).isSolid());
            }
        }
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

    @Test void reopeningDuringParallelCopiesDiscardsOnlyTheCandidate() throws Exception {
        Path root = Path.of("../../build/world-content");
        assumeTrue(Files.isDirectory(root));
        var worlds = new Worlds(root);
        var manager = MinecraftServer.getInstanceManager();
        var before = Set.copyOf(manager.getInstances());
        var first = (SharedInstance) worlds.open("rustport");
        var base = first.getInstanceContainer();
        int expected = base.getChunks().size();
        var original = first.loadChunk(-2, -2).join();
        worlds.close(first);

        var loader = base.getChunkLoader();
        var started = new CompletableFuture<Void>();
        var proceed = new CompletableFuture<Void>();
        var copies = new AtomicInteger();
        base.setChunkLoader(new Terrain() {
            @Override public void populate(Chunk chunk) { fail(); }
            @Override public Chunk loadChunk(Instance instance, int x, int z) {
                started.complete(null);
                proceed.join();
                var result = loader.loadChunk(instance, x, z);
                if (Worlds.copiedTerrain(result)) copies.incrementAndGet();
                return result;
            }
        });
        try {
            tick(base, Worlds.IDLE_TICKS);
            started.get(5, TimeUnit.SECONDS);
            var discarded = replacement(before);
            var reopened = (SharedInstance) worlds.open("rustport");
            assertSame(base, reopened.getInstanceContainer());
            proceed.complete(null);
            drain(discarded);
            assertNull(((Terrain.Preheating) discarded).warmup());
            assertEquals(expected, copies.get());
            assertSame(original, reopened.getChunk(-2, -2));
            assertEquals(List.of(reopened), base.getSharedInstances());
            worlds.close(reopened);
            assertEquals(before, manager.getInstances());
        } finally {
            proceed.complete(null);
            base.setChunkLoader(loader);
        }
    }

    @Test void lateLoadVetoesSwapButIdleTemplateRetriesWithoutAnotherRaid(@TempDir Path root) throws Exception {
        var worlds = new Worlds(root);
        var manager = MinecraftServer.getInstanceManager();
        var before = Set.copyOf(manager.getInstances());
        var raid = (SharedInstance) worlds.open("proving");
        var base = raid.getInstanceContainer();
        int warm = base.getChunks().size();
        var original = raid.loadChunk(5, 5).join();
        worlds.close(raid);

        // The candidate has its own loader now. Hold a late load on the idle parent across
        // the scheduler tick that decides whether the candidate can replace it.
        tick(base, Worlds.IDLE_TICKS);
        var discarded = replacement(before);
        var loader = base.getChunkLoader();
        var started = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        try {
            base.setChunkLoader((Terrain) chunk -> {
                started.complete(null);
                release.orTimeout(5, TimeUnit.SECONDS).join();
            });
            var late = base.loadChunk(6, 6);
            started.get(5, TimeUnit.SECONDS);
            drain(discarded);
            tick(base, Worlds.IDLE_TICKS);
            assertEquals(before, manager.getInstances());
            assertSame(original, base.getChunk(5, 5));
            assertFalse(late.isDone());
            release.complete(null);
            assertSame(late.get(5, TimeUnit.SECONDS), base.getChunk(6, 6));
        } finally {
            release.complete(null);
            base.setChunkLoader(loader);
        }

        tick(base, Worlds.IDLE_TICKS - 1);
        assertEquals(before, manager.getInstances());
        tick(base, 1);
        var fresh = replacement(before);
        drain(base);
        assertEquals(before.size(), manager.getInstances().size());
        assertTrue(fresh.isRegistered());
        assertEquals(warm, fresh.getChunks().size());
        assertNotNull(fresh.getChunkAt(worlds.exit("proving")));
        assertNull(fresh.getChunk(5, 5));
        assertNull(fresh.getChunk(6, 6));
    }

    private enum Fault { CONSTRUCTION, SUBMISSION, EMPTY_LANDING }

    @ParameterizedTest @EnumSource(Fault.class)
    void idleGenerationRetriesFailedWarmupWithoutAnotherRaid(Fault fault, @TempDir Path root) throws Exception {
        var worlds = new Worlds(root);
        var manager = MinecraftServer.getInstanceManager();
        var before = Set.copyOf(manager.getInstances());
        var raid = (SharedInstance) worlds.open("proving");
        var base = raid.getInstanceContainer();
        var original = raid.loadChunk(5, 5).join();
        worlds.close(raid);

        var loader = base.getChunkLoader();
        var exceptions = MinecraftServer.getExceptionManager();
        var handler = exceptions.getExceptionHandler();
        var failures = new ArrayList<Throwable>();
        try {
            exceptions.setExceptionHandler(failures::add);
            base.setChunkLoader(new Terrain() {
                @Override public void loadInstance(Instance instance) {
                    if (fault == Fault.CONSTRUCTION) throw new IllegalStateException("Cannot construct template");
                }
                @Override public boolean supportsParallelLoading() {
                    if (fault == Fault.SUBMISSION) throw new IllegalStateException("Cannot submit chunk");
                    return true;
                }
                @Override public void populate(Chunk chunk) {} // Empty landing fails asynchronous validation.
            });
            tick(base, Worlds.IDLE_TICKS);
            if (fault != Fault.CONSTRUCTION) drain(replacement(before));
            assertEquals(1, failures.size());
            assertEquals(before, manager.getInstances());
            assertSame(original, base.getChunk(5, 5));
        } finally {
            exceptions.setExceptionHandler(handler);
            base.setChunkLoader(loader);
        }

        tick(base, Worlds.IDLE_TICKS - 1);
        assertEquals(before, manager.getInstances());
        tick(base, 1);
        var fresh = replacement(before);
        drain(base);
        assertEquals(before.size(), manager.getInstances().size());
        assertTrue(fresh.isRegistered());
        assertNull(fresh.getChunk(5, 5));
        assertNotNull(fresh.getChunkAt(worlds.exit("proving")));
    }

    @Test void failedSubmissionDrainsEarlierLoadsAndAllowsImmediateReopen() throws Exception {
        Path root = Path.of("../../build/world-content");
        assumeTrue(Files.isDirectory(root));
        var worlds = new Worlds(root);
        var manager = MinecraftServer.getInstanceManager();
        var before = Set.copyOf(manager.getInstances());
        var first = (SharedInstance) worlds.open("rustport");
        var base = first.getInstanceContainer();
        var original = first.loadChunk(-2, -2).join();
        worlds.close(first);

        var loader = base.getChunkLoader();
        var pending = new CompletableFuture<Void>();
        var exceptions = MinecraftServer.getExceptionManager();
        var handler = exceptions.getExceptionHandler();
        var failure = new IllegalStateException("Second submission failed");
        try {
            exceptions.setExceptionHandler(error -> assertSame(failure, error));
            base.setChunkLoader(new Terrain() {
                private int submitted;
                @Override public boolean supportsParallelLoading() {
                    if (++submitted == 2) throw failure;
                    return true;
                }
                @Override public void populate(Chunk chunk) { pending.join(); }
            });
            tick(base, Worlds.IDLE_TICKS + 1);
            var discarded = replacement(before);
            tick(discarded, 2);
            assertTrue(discarded.isRegistered());
            var reopened = (SharedInstance) worlds.open("rustport");
            pending.complete(null);
            drain(discarded);
            tick(base, Worlds.IDLE_TICKS + 1);
            assertSame(base, reopened.getInstanceContainer());
            assertSame(original, reopened.getChunk(-2, -2));
            worlds.close(reopened);
            assertEquals(before, manager.getInstances());
        } finally {
            pending.complete(null);
            exceptions.setExceptionHandler(handler);
            base.setChunkLoader(loader);
        }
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
