package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.profile.Profile;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Single-writer UUID profiles for one Minestom run. Disk reads, recovery and writes share a FIFO.
 * A loaded profile belongs to its player thread. Dispatch continuations there before using it.
 */
public final class ProfileStore implements AutoCloseable {
    private final ProfileFiles files;
    private final long compensation;
    private volatile Thread worker;
    private final ExecutorService io = Executors.newSingleThreadExecutor(task -> {
        worker = Thread.ofPlatform().name("craftov-profile-io").unstarted(task);
        return worker;
    });
    // Only the I/O thread touches these maps until shutdown. Remember each UUID for this run
    // without retaining logged-out inventories. A reconnect invalidates the old instance.
    private final Map<UUID, WeakReference<Profile>> loaded = new HashMap<>();
    private final Map<UUID, IOException> failed = new HashMap<>();

    private ProfileStore(Path root, long compensation) throws IOException {
        files = new ProfileFiles(root);
        this.compensation = compensation;
    }

    /** Blocking startup. Uses only serverRoot/minestom-data/players, never Paper's data folder. */
    public static ProfileStore open(Path serverRoot, long compensation) throws IOException {
        return new ProfileStore(serverRoot, compensation);
    }

    /**
     * Load after earlier saves. Only the first load per run can be a crash. Finish any recovery
     * on disk before exposing the player. Save before reloading or unsaved changes will be lost.
     */
    public CompletableFuture<Profile> load(UUID uuid, String name) {
        return load(uuid, name, null);
    }

    /** Only an absent file qualifies for the initial grant. A legacy profile may lack its flag. */
    public CompletableFuture<Profile> load(UUID uuid, String name, @Nullable Consumer<Profile> onCreate) {
        Objects.requireNonNull(uuid);
        Objects.requireNonNull(name);
        return submit(() -> {
            if (failed.containsKey(uuid)) throw new IOException("Unsaved profile: " + uuid, failed.get(uuid));
            Profile profile = files.read(uuid);
            if (profile == null) {
                profile = new Profile(uuid, name);
                if (onCreate != null) {
                    onCreate.accept(profile);
                    files.write(uuid, ProfileJson.write(profile));
                }
            }
            profile.name = name;
            if (!loaded.containsKey(uuid) && RaidRecovery.voidRaid(profile, compensation)) {
                files.write(uuid, ProfileJson.write(profile));
            }
            loaded.put(uuid, new WeakReference<>(profile));
            return profile;
        });
    }

    /** Snapshot synchronously on the owner thread. Only the immutable JSON is written later. */
    public CompletableFuture<Void> save(Profile profile) {
        UUID uuid = Objects.requireNonNull(profile.uuid);
        String json = ProfileJson.write(profile);
        return submit(() -> {
            WeakReference<Profile> current = loaded.get(uuid);
            if (current == null || !current.refersTo(profile)) {
                throw new IllegalStateException("Unknown or superseded profile: " + uuid);
            }
            try {
                files.write(uuid, json);
                failed.remove(uuid);
            } catch (IOException ex) {
                failed.put(uuid, ex);
                throw ex;
            }
            return null;
        });
    }

    /**
     * Closing an old instance must not serialize the mutable account of its owner. They may
     * already have started a new raid or a transaction. Patch only the most recent durable file
     * on the same writer that orders settlement, disconnect and the next load.
     */
    public CompletableFuture<Void> closeClaims(UUID uuid, String raid, long readyAt) {
        return submit(() -> {
            Profile committed = files.read(uuid);
            if (committed == null) throw new IOException("No committed claim owner: " + uuid);
            boolean changed = false;
            for (var claim : committed.claims) {
                if (!raid.equals(claim.waitingFor)) continue;
                claim.waitingFor = null;
                claim.readyAt = readyAt;
                changed = true;
            }
            if (changed) files.write(uuid, ProfileJson.write(committed));
            return null;
        });
    }

    /** Wait for everything already queued and surface any profile still awaiting a successful retry. */
    public CompletableFuture<Void> flush() {
        return submit(() -> {
            checkWrites();
            return null;
        });
    }

    private void checkWrites() throws IOException {
        if (failed.isEmpty()) return;
        IOException error = new IOException("Unsaved profiles: " + failed.keySet());
        failed.values().forEach(error::addSuppressed);
        throw error;
    }

    @FunctionalInterface
    private interface Operation<T> {
        T run() throws IOException;
    }

    private <T> CompletableFuture<T> submit(Operation<T> task) {
        // Cancelling a caller's wait must not cancel a queued debit, settlement or recovery.
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return task.run();
                } catch (IOException ex) {
                    throw new CompletionException(ex);
                }
            }, io).copy();
        } catch (RejectedExecutionException ex) {
            return CompletableFuture.failedFuture(new IllegalStateException("Profile store closed", ex));
        }
    }

    /** Blocking shutdown. Finish accepting player changes and enqueue final saves before calling. */
    @Override
    public void close() throws IOException {
        if (Thread.currentThread() == worker) throw new IllegalStateException("Cannot close from profile I/O");
        io.shutdown();
        boolean interrupted = false;
        try (files) {
            while (!io.isTerminated()) {
                try {
                    io.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
            checkWrites();
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
