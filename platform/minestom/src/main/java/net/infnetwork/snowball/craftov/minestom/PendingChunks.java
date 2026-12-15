package net.infnetwork.snowball.craftov.minestom;

import it.unimi.dsi.fastutil.longs.LongArrayPriorityQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongPriorityQueue;
import net.minestom.server.coordinate.CoordConversion;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.SharedInstance;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/** Keep queued terrain and late disk reads inside the player's current view. */
final class PendingChunks {
    // Minestom 2026.05.17 has no cancellation hook. Prune under its own lock, before it
    // constructs a batch, so counts, load events and the client's flow control stay intact.
    private static final VarHandle LOCK, QUEUE, ENTRIES;
    static {
        try {
            var access = MethodHandles.privateLookupIn(Player.class, MethodHandles.lookup());
            LOCK = access.findVarHandle(Player.class, "chunkQueueLock", ReentrantLock.class);
            QUEUE = access.findVarHandle(Player.class, "chunkQueue", LongPriorityQueue.class);
            ENTRIES = MethodHandles.privateLookupIn(LongArrayPriorityQueue.class, MethodHandles.lookup())
                    .findVarHandle(LongArrayPriorityQueue.class, "array", long[].class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    final ReentrantLock lock;
    private final Player player;
    private final LongArrayPriorityQueue queue;
    private final Map<Long, Instance> loading = new HashMap<>();
    private final LongOpenHashSet offered = new LongOpenHashSet();

    PendingChunks(Player player) {
        this.player = player;
        this.lock = (ReentrantLock) LOCK.get(player);
        this.queue = (LongArrayPriorityQueue) QUEUE.get(player);
    }

    static boolean inside(Pos center, int radius, int x, int z) {
        return Math.abs(x - center.chunkX()) <= radius && Math.abs(z - center.chunkZ()) <= radius;
    }

    // Movement and expansion can attach separate callbacks to one cold read. A batch may
    // drain between them, so keep the coordinate until the client unloads it.
    boolean offer(int x, int z) {
        assert lock.isHeldByCurrentThread();
        return offered.add(CoordConversion.chunkIndex(x, z));
    }

    void unload(int x, int z) {
        lock.lock();
        try {
            offered.remove(CoordConversion.chunkIndex(x, z));
        } finally {
            lock.unlock();
        }
    }

    void reset() {
        lock.lock();
        try {
            offered.clear();
        } finally {
            lock.unlock();
        }
    }

    void expand(Instance world, int x, int z) {
        long index = CoordConversion.chunkIndex(x, z);
        lock.lock();
        try {
            // Keep one callback even if the same cold coordinate leaves and re-enters view.
            var previous = loading.get(index);
            if (previous == world || previous != null && SharedInstance.areLinked(previous, world)) return;
            loading.put(index, world);
        } finally {
            lock.unlock();
        }
        world.loadOptionalChunk(x, z).whenComplete((chunk, error) -> {
            lock.lock();
            try {
                // A linked replay room can reuse this exact terrain without another spawn batch.
                // sendChunk checks the destination's chunk identity and current client center.
                if (loading.remove(index, world) && chunk != null) player.sendChunk(chunk);
            } finally {
                lock.unlock();
            }
        });
    }

    void retainInView(Pos center, int radius) {
        lock.lock();
        try {
            if (queue.isEmpty()) return;
            // Dequeuing each minimum would scan a shrinking array quadratically. Fastutil
            // clear() resets the size and cached minimum, leaving its primitive array intact.
            long[] entries = (long[]) ENTRIES.get(queue);
            int size = queue.size();
            queue.clear();
            for (int i = 0; i < size; i++) {
                long index = entries[i];
                if (inside(center, radius, CoordConversion.chunkIndexGetX(index), CoordConversion.chunkIndexGetZ(index))) {
                    queue.enqueue(index);
                }
            }
        } finally {
            lock.unlock();
        }
    }
}
