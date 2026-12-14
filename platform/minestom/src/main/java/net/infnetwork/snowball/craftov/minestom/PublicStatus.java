package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.network.PublicCounts;
import net.minestom.server.MinecraftServer;
import net.minestom.server.timer.TaskSchedule;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;

/** Publish one immutable snapshot per second, independently of the optional Paper host. */
final class PublicStatus {
    private PublicStatus() {}

    static void start(Game game) {
        String configured = System.getenv("CRAFTOV_PUBLIC_DIR");
        if (configured == null || configured.isBlank()) return;
        Path directory = Path.of(configured);
        if (!directory.isAbsolute()) throw new IllegalArgumentException("CRAFTOV_PUBLIC_DIR must be absolute");
        var next = new AtomicReference<PublicCounts>();
        var scheduler = MinecraftServer.getSchedulerManager();
        var task = scheduler.scheduleTask(() -> next.set(game.publicCounts()), TaskSchedule.nextTick(), TaskSchedule.tick(20));
        // Coalesce snapshots on slow storage. A stalled publish cannot accumulate a backlog of per-tick writes.
        var writer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("craftov-public").factory());
        writer.scheduleWithFixedDelay(new Runnable() {
            private boolean failed;
            @Override public void run() {
                PublicCounts counts = next.getAndSet(null);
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
