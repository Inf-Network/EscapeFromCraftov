package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.MinecraftServer;
import net.minestom.server.event.instance.InstanceChunkLoadEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.SharedInstance;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
final class TemplateLookupTest {
    @BeforeAll static void setup() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    /** Stop a chosen lookup just after reading the miss, before the caller acts on it. */
    private static final class Delayed extends TemplateChunks implements AutoCloseable {
        private final AtomicInteger pause = new AtomicInteger();
        private final CompletableFuture<Void> missed = new CompletableFuture<>();
        private final CompletableFuture<Void> resume = new CompletableFuture<>();
        private final AtomicInteger events = new AtomicInteger();
        private final CompletableFuture<Void> loaded = new CompletableFuture<>();

        Delayed(Terrain loader) {
            super(loader);
            MinecraftServer.getInstanceManager().registerInstance(this);
            eventNode().addListener(InstanceChunkLoadEvent.class, event -> {
                if (event.getChunkX() == 3 && event.getChunkZ() == 3) {
                    events.incrementAndGet();
                    loaded.complete(null);
                }
            });
        }

        @Override public Chunk getChunk(int x, int z) {
            var result = super.getChunk(x, z);
            if (result == null && x == 3 && z == 3 && pause.decrementAndGet() == 0) {
                missed.complete(null);
                resume.orTimeout(5, TimeUnit.SECONDS).join();
            }
            return result;
        }

        @Override public void close() {
            resume.complete(null);
            MinecraftServer.getInstanceManager().unregisterInstance(this);
        }
    }

    @Test void aMissResumingAfterTheOtherRaidHasPublishedUsesTheCachedChunk() throws Exception {
        var loads = new AtomicInteger();
        try (var base = new Delayed(chunk -> loads.incrementAndGet())) {
            var first = new SharedInstance(UUID.randomUUID(), base);
            var second = new SharedInstance(UUID.randomUUID(), base);
            base.pause.set(1);
            var delayed = CompletableFuture.supplyAsync(() -> first.loadOptionalChunk(3, 3), Thread::startVirtualThread);
            base.missed.get(5, TimeUnit.SECONDS);
            var original = second.loadChunk(3, 3).get(5, TimeUnit.SECONDS);
            base.loaded.get(5, TimeUnit.SECONDS);
            assertSame(original, base.getChunk(3, 3));
            base.resume.complete(null);
            var result = delayed.get(5, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
            assertEquals(1, loads.get(), "one template load at (3,3)");
            assertEquals(1, base.events.get());
            assertSame(original, result);
            assertSame(original, first.getChunk(3, 3));
            assertSame(original, second.loadOptionalChunk(3, 3).join());
            assertFalse(base.loading());
        }
    }

    @Test void aSecondCacheCheckAloneWouldStillRace() throws Exception {
        var loads = new AtomicInteger();
        try (var base = new Delayed(chunk -> loads.incrementAndGet())) {
            base.pause.set(2);
            var delayed = CompletableFuture.supplyAsync(() -> base.loadChunk(3, 3), Thread::startVirtualThread);
            base.missed.get(5, TimeUnit.SECONDS);
            assertTrue(base.loading());
            var follower = base.loadOptionalChunk(3, 3);
            assertFalse(follower.isDone());
            assertEquals(0, loads.get());
            base.resume.complete(null);
            var original = delayed.get(5, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
            assertSame(original, follower.get(5, TimeUnit.SECONDS));
            assertFalse(base.loading());
            assertEquals(1, loads.get());
        }
    }

    @Test void cancellationDoesNotCancelTheLoadOrBlockUnrelatedChunks() throws Exception {
        var started = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var loads = new AtomicInteger();
        try (var base = new Delayed(chunk -> {
            if (chunk.getChunkX() == 3) {
                loads.incrementAndGet();
                started.complete(null);
                release.orTimeout(5, TimeUnit.SECONDS).join();
            }
        })) {
            try {
                base.enableAutoChunkLoad(false);
                assertNull(base.loadOptionalChunk(3, 3).join());
                var cancelled = base.loadChunk(3, 3);
                started.get(5, TimeUnit.SECONDS);
                assertTrue(cancelled.cancel(false));
                assertTrue(base.loading());
                var other = base.loadChunk(-3, 3).get(5, TimeUnit.SECONDS);
                assertSame(other, base.loadOptionalChunk(-3, 3).join());
                assertTrue(base.loading());
                var waiting = base.loadChunk(3, 3);
                release.complete(null);
                assertSame(waiting.get(5, TimeUnit.SECONDS), base.loadOptionalChunk(3, 3).join());
                assertFalse(base.loading());
                assertEquals(1, loads.get());
            } finally {
                release.complete(null);
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void failedLoadCanBeRetriedImmediatelyFromItsCompletion(boolean parallel) throws Exception {
        var attempts = new AtomicInteger();
        var failure = new IllegalArgumentException("broken chunk");
        var reported = new CompletableFuture<Throwable>();
        var exceptions = MinecraftServer.getExceptionManager();
        var previous = exceptions.getExceptionHandler();
        try (var base = new Delayed(new Terrain() {
            @Override public boolean supportsParallelLoading() { return parallel; }
            @Override public void populate(Chunk chunk) {
                if (attempts.incrementAndGet() == 1) throw failure;
            }
        })) {
            exceptions.setExceptionHandler(reported::complete);
            var first = base.loadChunk(3, 3);
            var retry = first.exceptionallyCompose(error -> base.loadChunk(3, 3));
            assertSame(failure, assertThrows(CompletionException.class, first::join).getCause());
            var chunk = retry.get(5, TimeUnit.SECONDS);
            assertSame(failure, reported.get(5, TimeUnit.SECONDS));
            assertSame(chunk, base.getChunk(3, 3));
            assertEquals(2, attempts.get());
            assertFalse(base.loading());
        } finally {
            exceptions.setExceptionHandler(previous);
        }
    }

    @Test void aLateMissCannotPopulateAnAlreadyRetiringTemplate() throws Exception {
        try (var base = new Delayed(chunk -> fail("unexpected terrain read"))) {
            base.pause.set(1);
            var delayed = CompletableFuture.supplyAsync(() -> base.loadChunk(3, 3), Thread::startVirtualThread);
            base.missed.get(5, TimeUnit.SECONDS);
            base.stopLoading();
            assertFalse(base.loading());
            base.resume.complete(null);
            var result = delayed.get(5, TimeUnit.SECONDS);
            assertInstanceOf(IllegalStateException.class, assertThrows(CompletionException.class, result::join).getCause());
            assertFalse(base.loading());
            assertTrue(base.getChunks().isEmpty());
        }
    }

    @Test void theSameCoordinateInAnotherGenerationLoadsIndependently() throws Exception {
        var loads = new AtomicInteger();
        Terrain loader = chunk -> loads.incrementAndGet();
        try (var old = new Delayed(loader); var next = new Delayed(loader)) {
            old.pause.set(2);
            var delayed = CompletableFuture.supplyAsync(() -> old.loadChunk(3, 3), Thread::startVirtualThread);
            old.missed.get(5, TimeUnit.SECONDS);
            var fresh = next.loadChunk(3, 3).get(5, TimeUnit.SECONDS);
            assertSame(next, fresh.getInstance());
            assertTrue(old.loading());
            assertFalse(next.loading());
            old.resume.complete(null);
            var original = delayed.get(5, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
            assertSame(old, original.getInstance());
            assertNotSame(original, fresh);
            assertEquals(2, loads.get());
        }
    }

    @Test void aSubmissionFailureMustNotPoisonTheSameCoordinateOnRetry() throws Exception {
        var submissions = new AtomicInteger();
        var failure = new IllegalStateException("first submission failed");
        var loader = new Terrain() {
            @Override public boolean supportsParallelLoading() {
                if (submissions.incrementAndGet() == 1) throw failure;
                return true;
            }
            @Override public void populate(Chunk chunk) {}
        };
        try (var base = new Delayed(loader)) {
            assertSame(loader, base.getChunkLoader());
            assertSame(failure, assertThrows(IllegalStateException.class, () -> base.loadChunk(3, 3)));
            assertFalse(base.loading());
            var retry = base.loadOptionalChunk(3, 3);
            assertEquals(2, submissions.get());
            assertSame(retry.get(5, TimeUnit.SECONDS), base.getChunk(3, 3));
            assertFalse(base.loading());
        }
    }
}
