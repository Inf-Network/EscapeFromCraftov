package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.coordinate.CoordConversion;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.ChunkLoader;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.world.DimensionType;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** One in-flight terrain request per coordinate, shared only by raids of this generation. */
class TemplateChunks extends InstanceContainer {
    private final Map<Long, CompletableFuture<Chunk>> pending = new ConcurrentHashMap<>();
    private volatile boolean stopped;

    TemplateChunks(ChunkLoader loader) {
        super(UUID.randomUUID(), DimensionType.OVERWORLD, loader);
    }

    final boolean loading() { return !pending.isEmpty(); }

    final void stopLoading() { stopped = true; }

    // 2026.05.17 inserts a private future BEFORE asking the loader about parallelism.
    // A throw there leaves the private future pending forever. Resolve the policy once
    // before submission and expose that result only during this synchronous call.
    private static final ScopedValue<Boolean> PARALLEL = ScopedValue.newInstance();

    private record CheckedLoader(ChunkLoader source) implements ChunkLoader {
        @Override public boolean supportsParallelLoading() {
            return PARALLEL.isBound() ? PARALLEL.get() : source.supportsParallelLoading();
        }
        @Override public @Nullable Chunk loadChunk(Instance instance, int x, int z) { return source.loadChunk(instance, x, z); }
        @Override public void loadInstance(Instance instance) { source.loadInstance(instance); }
        @Override public void unloadChunk(Chunk chunk) { source.unloadChunk(chunk); }
        @Override public void saveInstance(Instance instance) { source.saveInstance(instance); }
        @Override public void saveChunk(Chunk chunk) { source.saveChunk(chunk); }
        @Override public void saveChunks(Collection<Chunk> chunks) { source.saveChunks(chunks); }
        @Override public boolean supportsParallelSaving() { return source.supportsParallelSaving(); }
    }

    @Override public final void setChunkLoader(ChunkLoader loader) {
        super.setChunkLoader(new CheckedLoader(Objects.requireNonNull(loader)));
    }

    @Override public final ChunkLoader getChunkLoader() {
        return ((CheckedLoader) super.getChunkLoader()).source();
    }

    @Override protected final CompletableFuture<Chunk> retrieveChunk(int x, int z) {
        // Minestom checks getChunk before claiming its loadingChunks entry. A different raid can
        // finish and remove that entry between those two operations, even on a second lookup.
        Long index = CoordConversion.chunkIndex(x, z);
        var request = new CompletableFuture<Chunk>();
        var existing = pending.putIfAbsent(index, request);
        if (existing != null) return existing.copy();
        try {
            lookup(x, z).whenComplete((chunk, error) -> {
                // An error callback may retry immediately on this same thread.
                pending.remove(index, request);
                if (error == null) request.complete(chunk);
                else request.completeExceptionally(error);
            });
        } catch (RuntimeException | Error failure) {
            pending.remove(index, request);
            request.completeExceptionally(failure);
            throw failure;
        }
        // A cancelled transfer must not cancel another viewer's result or retire the template early.
        return request.copy();
    }

    private CompletableFuture<Chunk> lookup(int x, int z) {
        // Claim first, then recheck. Keep the claim until Minestom has published the chunk.
        if (stopped) return CompletableFuture.failedFuture(new IllegalStateException("Template is retiring"));
        var cached = getChunk(x, z);
        if (cached != null) return CompletableFuture.completedFuture(cached);
        return ScopedValue.where(PARALLEL, getChunkLoader().supportsParallelLoading())
                .call(() -> super.retrieveChunk(x, z));
    }
}
