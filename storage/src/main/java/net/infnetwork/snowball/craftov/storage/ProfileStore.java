package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.profile.Profile;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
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
    private final MarketJournal market;
    private final long compensation;
    private volatile Thread worker;
    private final ExecutorService io = Executors.newSingleThreadExecutor(task -> {
        worker = Thread.ofPlatform().name("craftov-profile-io").unstarted(task);
        return worker;
    });
    // Only the writer changes ownership. Each weak reference doubles as a generation token:
    // even an in-place market credit invalidates snapshots taken before the credit.
    private final Map<UUID, WeakReference<Profile>> loaded = new ConcurrentHashMap<>();
    private final Map<UUID, IOException> failed = new HashMap<>();

    ProfileStore(Path root, long compensation, IntConsumer checkpoint) throws IOException {
        files = new ProfileFiles(root);
        try {
            market = new MarketJournal(files, checkpoint);
        } catch (IOException | RuntimeException error) {
            files.close();
            throw error;
        }
        this.compensation = compensation;
    }

    /** Blocking startup. Uses only serverRoot/minestom-data/players, never Paper's data folder. */
    public static ProfileStore open(Path serverRoot, long compensation) throws IOException {
        return new ProfileStore(serverRoot, compensation, step -> {});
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
        var generation = loaded.get(uuid);
        String json = ProfileJson.write(profile);
        return submit(() -> {
            if (generation == null || generation != loaded.get(uuid) || !generation.refersTo(profile)) {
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

    public CompletableFuture<MarketBook> market() { return submit(market::read); }

    /**
     * The caller freezes both participants until the tick accepting the result. Read the latest
     * durable images on the same FIFO as ordinary saves, including an offline seller's file.
     * Never create a missing participant or borrow the mutable state of an online player.
     */
    public CompletableFuture<MarketBook.Result> exchange(Set<UUID> participants, Map<UUID, Profile> sessions,
                                                        MarketBook.Order order) {
        return exchange(participants, sessions, order, null);
    }

    /**
     * An owner that retains its live sessions merges committed changes under its own lock on
     * the writer. Rotate the save tokens after the merge so no earlier snapshot can undo it.
     * Without a merge hook the committed drafts replace the old sessions as usual.
     */
    public CompletableFuture<MarketBook.Result> exchange(Set<UUID> participants, Map<UUID, Profile> sessions,
            MarketBook.Order order, @Nullable Consumer<Map<UUID, Profile>> merge) {
        var ids = Set.copyOf(participants);
        var live = Map.copyOf(sessions);
        if (ids.isEmpty() || ids.size() > 2 || !ids.containsAll(live.keySet())) {
            throw new IllegalArgumentException("Invalid market participants");
        }
        return submit(() -> {
            String original = market.current();
            MarketBook book = original.isEmpty() ? new MarketBook() : MarketBook.decode(original);
            var before = new LinkedHashMap<UUID, String>();
            var drafts = new LinkedHashMap<UUID, Profile>();
            for (UUID id : ids) {
                if (failed.containsKey(id)) throw new IOException("Unsaved market participant: " + id);
                var owner = loaded.get(id);
                if (live.containsKey(id) && (owner == null || !owner.refersTo(live.get(id)))) {
                    throw new IOException("Superseded market session: " + id);
                }
                String json = Files.readString(files.file(id));
                before.put(id, json);
                drafts.put(id, ProfileJson.read(id, json));
            }
            String reason = order.apply(book, Map.copyOf(drafts));
            if (reason != null) return new MarketBook.Result(null, Map.of(), reason);
            book.revision = Math.incrementExact(book.revision);
            market.commit(original, book, before, drafts);
            // Fence old snapshots even if the merge fails. Never mark an offline player as
            // loaded before their first login has recovered any interrupted deployment.
            var committed = Map.copyOf(drafts);
            for (UUID id : ids) {
                if (loaded.containsKey(id)) loaded.put(id, new WeakReference<>(committed.get(id)));
            }
            if (merge != null) {
                merge.accept(committed);
                live.forEach((id, session) -> loaded.put(id, new WeakReference<>(session)));
            }
            return new MarketBook.Result(book, committed, null);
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
        market.check();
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
                    market.check();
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
