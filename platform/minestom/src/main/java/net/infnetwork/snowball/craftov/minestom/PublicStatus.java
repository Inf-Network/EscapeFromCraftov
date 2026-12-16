package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.network.PublicQueues;
import net.minestom.server.MinecraftServer;
import net.minestom.server.timer.TaskSchedule;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;

/** Publish one immutable snapshot per second, independently of the optional Paper host. */
final class PublicStatus {
    private PublicStatus() {}

    static Set<String> selection(String configured) {
        if (configured.isBlank()) return Set.of();
        var ids = new HashSet<String>();
        for (String token : configured.split(",", -1)) {
            String id = token.strip();
            if (!id.matches("[a-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid CRAFTOV_PUBLIC_QUEUES");
            ids.add(id);
            if (ids.size() > 64) throw new IllegalArgumentException("Too many maps in CRAFTOV_PUBLIC_QUEUES");
        }
        return ids;
    }

    static void start(Game game) {
        String configured = System.getenv("CRAFTOV_PUBLIC_DIR");
        if (configured == null || configured.isBlank()) return;
        Path directory = Path.of(configured);
        if (!directory.isAbsolute()) throw new IllegalArgumentException("CRAFTOV_PUBLIC_DIR must be absolute");
        var pools = game.publicPools(selection(System.getenv().getOrDefault("CRAFTOV_PUBLIC_QUEUES", "")));
        var next = new AtomicReference<PublicQueues>();
        var scheduler = MinecraftServer.getSchedulerManager();
        var task = scheduler.scheduleTask(() -> next.set(game.publicCounts(pools)), TaskSchedule.nextTick(), TaskSchedule.tick(20));
        // Coalesce snapshots on slow storage. A stalled publish cannot accumulate a backlog of per-tick writes.
        var writer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("craftov-public").factory());
        writer.scheduleWithFixedDelay(new Runnable() {
            private boolean failed;
            @Override public void run() {
                PublicQueues counts = next.getAndSet(null);
                if (counts == null) return;
                try {
                    counts.publish(directory);
                    failed = false;
                } catch (IOException | RuntimeException error) {
                    if (!failed) System.getLogger(PublicStatus.class.getName()).log(System.Logger.Level.WARNING,
                            "Cannot publish Craftov counts to " + directory, error);
                    failed = true;
                }
            }
        }, 100, 1000, TimeUnit.MILLISECONDS);
        scheduler.buildShutdownTask(() -> {
            task.cancel();
            writer.shutdownNow();
        });
    }
}
