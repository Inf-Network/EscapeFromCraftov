package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.core.luck.LuckRules;
import java.util.ArrayList;
import java.util.List;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.WeakHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.BiPredicate;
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
    private final BountyWrites bounties;
    // The single writer can have at most one interrupted review. Unrelated saves need not wait.
    private @Nullable MailReview pendingReview;
    private @Nullable Object reviewMonitor;
    private final long compensation;
    private volatile Thread worker;
    private @Nullable ProfileBackups backups;
    private final ExecutorService io = Executors.newSingleThreadExecutor(task -> {
        worker = Thread.ofPlatform().name("craftov-profile-io").unstarted(task);
        return worker;
    });
    // Only the writer changes ownership. Each weak reference doubles as a generation token:
    // even an in-place market credit invalidates snapshots taken before the credit.
    private final Map<UUID, WeakReference<Profile>> loaded = new ConcurrentHashMap<>();
    private final Map<UUID, IOException> failed = new HashMap<>();
    // A queued save may still contain a claim cancelled by an earlier extraction. Keep the
    // fence only for the lifetime of that session, including a load awaiting tick attachment.
    private record Revision(String raid, Set<String> claims, Set<String> kept, String carrier, long credit,
                            long now, LuckRules rules, @Nullable Long readyAt, List<String> earlier) {
        boolean apply(Profile p) {
            boolean changed = false;
            if (readyAt != null) {
                for (String previous : earlier) changed |= p.reserveInsurancePosition(previous);
                changed |= p.closeInsurance(raid, readyAt);
            } else if (!claims.isEmpty()) {
                changed = p.claims.removeIf(c -> raid.equals(c.waitingFor) && c.item.uid != null && claims.contains(c.item.uid));
            }
            for (var line : p.luck.raids) {
                if (!raid.equals(line.raid) || line.pending == null) continue;
                if (readyAt != null) changed |= rules.close(p.luck, line, now);
                else {
                    rules.recovered(p.luck, line, claims, kept, now, carrier, credit);
                    changed = true;
                }
            }
            return changed;
        }
    }
    private final Map<Profile, List<Consumer<Profile>>> revisions = new WeakHashMap<>();

    private void merge(UUID id, Consumer<Profile> revision) {
        var ref = loaded.get(id);
        Profile live = ref == null ? null : ref.get();
        if (live == null) return;
        revisions.computeIfAbsent(live, unused -> new ArrayList<>()).add(revision);
        revision.accept(live);
    }

    ProfileStore(Path root, long compensation, IntConsumer checkpoint) throws IOException {
        files = new ProfileFiles(root);
        try {
            market = new MarketJournal(files, checkpoint);
            var review = MailReview.read(files);
            if (review != null) review.recover(files);
            bounties = new BountyWrites(files, market, loaded, failed);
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
        return load(uuid, name, onCreate, new LuckRules(Map.of()));
    }

    public CompletableFuture<Profile> load(UUID uuid, String name, @Nullable Consumer<Profile> onCreate, LuckRules rules) {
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
            if (!loaded.containsKey(uuid)) {
                boolean changed = RaidRecovery.voidRaid(profile, compensation);
                // A new process has no live contracts. Redo replay has already closed paid ones.
                changed |= EscortPayment.reclaim(profile);
                // After redo replay no seat from a previous process can extract another UID.
                // Preserve the original absolute fallback deadlines, even on a late login.
                // Closing moves pending receipts to the end, so visit a stable snapshot.
                for (var result : List.copyOf(profile.insuranceResults)) {
                    if (result.returned < 0) changed |= profile.closeInsurance(result.raid, null);
                }
                for (var line : profile.luck.raids) changed |= rules.close(profile.luck, line, System.currentTimeMillis());
                if (changed) files.write(uuid, ProfileJson.write(profile));
            }
            loaded.put(uuid, new WeakReference<>(profile));
            return profile;
        });
    }

    /** Run once before admitting logins, after any interrupted journal has been installed. */
    public CompletableFuture<Map<UUID, Integer>> openBounties() {
        return submit(() -> bounties.initialize(compensation));
    }

    public CompletableFuture<@Nullable String> placeBounty(Profile payer, Profile target, long step, Object monitor) {
        return submit(() -> bounties.place(payer, target, step, monitor));
    }

    /** Snapshot synchronously on the owner thread. Only the immutable JSON is written later. */
    public CompletableFuture<Void> save(Profile profile) {
        return save(profile, null, null);
    }

    /** Check escrow and settle the letter on the same writer as listings and cancellations.
     * A refused payout still requires a durable hold when a listing owns the UID. */
    public CompletableFuture<Void> saveMailWithMarket(Profile profile, Object monitor, BiPredicate<Profile, MarketBook> edit) {
        return save(profile, Objects.requireNonNull(edit), Objects.requireNonNull(monitor));
    }

    private void recoverReview() throws IOException {
        var review = pendingReview;
        if (review == null) return;
        review.recover(files);
        synchronized (Objects.requireNonNull(reviewMonitor)) {
            merge(review.owner(), review);
            var owner = loaded.get(review.owner());
            var live = owner == null ? null : owner.get();
            if (live != null) live.mail = new ArrayList<>(live.mail);
        }
        failed.remove(review.owner());
        pendingReview = null;
        reviewMonitor = null;
    }

    private CompletableFuture<Void> save(Profile profile, @Nullable BiPredicate<Profile, MarketBook> edit,
                                         @Nullable Object monitor) {
        UUID uuid = Objects.requireNonNull(profile.uuid);
        var generation = loaded.get(uuid);
        String json = ProfileJson.write(profile);
        return submit(() -> {
            if (generation == null || generation != loaded.get(uuid) || !generation.refersTo(profile)) {
                throw new IllegalStateException("Unknown or superseded profile: " + uuid);
            }
            if (pendingReview != null && (edit != null || uuid.equals(pendingReview.owner()))) recoverReview();
            var book = edit != null ? market.read() : null;
            Profile snapshot = null;
            MailReview review = null;
            boolean payout = false;
            try {
                if (edit != null || revisions.containsKey(profile) || bounties.modified(profile)) {
                    snapshot = ProfileJson.read(uuid, json);
                    for (var change : revisions.getOrDefault(profile, List.of())) change.accept(snapshot);
                    bounties.protect(profile, snapshot);
                    if (edit != null) {
                        var unheld = snapshot.mail.stream().filter(m -> !m.claimed && m.escrowReviewUid == null).toList();
                        payout = edit.test(snapshot, book);
                        // A partial batch can both pay an earlier letter and flag the next one.
                        for (var mail : unheld) {
                            if (mail.escrowReviewUid == null) continue;
                            review = new MailReview(uuid, mail.id, mail.escrowReviewUid);
                            pendingReview = review;
                            reviewMonitor = monitor;
                            review.prepare(files);
                            break;
                        }
                        if (!payout && review == null) return null;
                    }
                    files.write(uuid, ProfileJson.write(snapshot));
                } else files.write(uuid, json);
                failed.remove(uuid);
            } catch (IOException ex) {
                failed.put(uuid, ex);
                throw ex;
            }
            if (monitor != null) synchronized (monitor) {
                if (!payout && review != null) {
                    // Only merge the hold. Replay it onto already queued snapshots so unrelated
                    // lobby changes survive and cannot silently remove the hold.
                    merge(uuid, review);
                    profile.mail = new ArrayList<>(profile.mail);
                } else {
                    profile.money = snapshot.money;
                    profile.stash = snapshot.stash;
                    profile.mail = snapshot.mail;
                    // A snapshot queued before the merge must not undo a payout.
                    loaded.put(uuid, new WeakReference<>(profile));
                }
            }
            if (review != null) {
                review.finish(files);
                pendingReview = null;
                reviewMonitor = null;
            }
            return null;
        });
    }

    /** A death becomes searchable only after the loss is durable. On extraction retire each
     * matching return in the very same commit as the new owner's inventory and raid result. */
    public CompletableFuture<Void> settle(Profile player, String raid, Map<UUID, Set<String>> recovered, Object monitor) {
        return settle(player, raid, recovered, Map.of(), new LuckRules(Map.of()), monitor);
    }

    public CompletableFuture<Void> settle(Profile player, String raid, Map<UUID, Set<String>> recovered,
                                          Map<UUID, Set<String>> kept, LuckRules rules, Object monitor) {
        return settle(player, raid, recovered, kept, Map.of(), rules, monitor);
    }

    public CompletableFuture<Void> settle(Profile player, String raid, Map<UUID, Set<String>> recovered,
                                          Map<UUID, Set<String>> kept, Map<UUID, Long> squadCredits,
                                          LuckRules rules, Object monitor) {
        return settle(player, raid, recovered, kept, squadCredits, rules, monitor, Map.of(), null);
    }

    public CompletableFuture<Void> settle(Profile player, String raid, Map<UUID, Set<String>> recovered,
                                          Map<UUID, Set<String>> kept, Map<UUID, Long> squadCredits,
                                          LuckRules rules, Object monitor, Map<UUID, BountyDebit> claimed,
                                          @Nullable EscortPayment payment) {
        var debits = Map.copyOf(claimed);
        UUID id = player.uuid;
        var generation = loaded.get(id);
        String json = ProfileJson.write(player);
        var changes = new LinkedHashMap<UUID, Revision>();
        var owners = new HashSet<>(recovered.keySet());
        owners.addAll(kept.keySet());
        owners.addAll(squadCredits.keySet());
        long now = System.currentTimeMillis();
        for (var owner : owners) changes.put(owner, new Revision(raid, Set.copyOf(recovered.getOrDefault(owner, Set.of())),
                Set.copyOf(kept.getOrDefault(owner, Set.of())), id.toString(), squadCredits.getOrDefault(owner, 0L), now, rules, null, List.of()));
        return submit(() -> {
            if (generation == null || generation != loaded.get(id) || !generation.refersTo(player)) {
                throw new IOException("Superseded raid session: " + id);
            }
            try {
                var before = new LinkedHashMap<UUID, String>();
                var after = new LinkedHashMap<UUID, Profile>();
                if (failed.containsKey(id)) throw new IOException("Unsaved raid session: " + id);
                String current = Files.readString(files.file(id));
                Profile deployed = ProfileJson.read(id, current);
                Profile result = ProfileJson.read(id, json);
                if (!raid.equals(deployed.activeRaid) || deployed.deployment == null || !raid.equals(deployed.deployment.raid)
                        || result.activeRaid != null || result.deployment != null || changes.containsKey(id)) {
                    throw new IOException("Invalid raid settlement: " + id);
                }
                for (var change : revisions.getOrDefault(player, List.of())) change.accept(result);
                bounties.protect(player, result);
                before.put(id, current);
                after.put(id, result);
                for (var entry : changes.entrySet()) {
                    UUID owner = entry.getKey();
                    if (failed.containsKey(owner)) throw new IOException("Unsaved claim owner: " + owner);
                    String original = Files.readString(files.file(owner));
                    Profile draft = ProfileJson.read(owner, original);
                    if (raid.equals(draft.activeRaid)) throw new IOException("Unsettled claim owner: " + owner);
                    var change = entry.getValue();
                    var missing = new HashSet<>(change.claims);
                    for (var c : draft.claims) {
                        if (raid.equals(c.waitingFor) && c.item.uid != null && change.claims.contains(c.item.uid)
                                && !missing.remove(c.item.uid)) throw new IOException("Duplicate return: " + owner);
                    }
                    if (!missing.isEmpty()) throw new IOException("Missing return: " + owner);
                    if (!change.kept.isEmpty() && draft.luck.raids.stream().noneMatch(line -> raid.equals(line.raid)
                            && line.pending != null && line.pending.refunds.keySet().containsAll(change.kept))) {
                        throw new IOException("Missing payout origin: " + owner);
                    }
                    if (change.credit > 0 && draft.luck.raids.stream().noneMatch(line -> raid.equals(line.raid)
                            && line.pending != null && line.pending.squadOpen
                            && !line.pending.squadCredits.containsKey(change.carrier))) {
                        throw new IOException("Missing or settled squad loss: " + owner);
                    }
                    change.apply(draft);
                    before.put(owner, original);
                    after.put(owner, draft);
                }
                var incomes = new LinkedHashMap<UUID, Long>();
                if (payment != null) {
                    if (!payment.client().equals(id) || deployed.escortEscrow != payment.held() || result.escortEscrow != 0) {
                        throw new IOException("Mismatched escort escrow: " + id);
                    }
                    for (var entry : payment.payouts().entrySet()) {
                        UUID guard = entry.getKey();
                        if (failed.containsKey(guard)) throw new IOException("Unsaved escort: " + guard);
                        // A recipient can also own a return cancelled by the same extraction.
                        Profile draft = after.get(guard);
                        if (draft == null) {
                            String original = Files.readString(files.file(guard));
                            draft = ProfileJson.read(guard, original);
                            before.put(guard, original);
                            after.put(guard, draft);
                        }
                        long total = Math.addExact(draft.stat("escort_income"), entry.getValue());
                        EscortPayment.credit(draft, total);
                        incomes.put(guard, total);
                    }
                } else if (deployed.escortEscrow != result.escortEscrow) {
                    throw new IOException("Unexpected escrow change: " + id);
                }
                bounties.stage(id, debits, before, after);
                market.settle(before, after);
                synchronized (monitor) {
                    // A snapshot taken before settlement cannot put the raid marker back.
                    loaded.put(id, new WeakReference<>(player));
                    changes.forEach((owner, change) -> merge(owner, change::apply));
                    incomes.forEach((guard, total) -> merge(guard, p -> EscortPayment.credit(p, total)));
                    debits.keySet().forEach(target -> bounties.publish(target, after.get(target)));
                }
            } catch (IOException error) {
                failed.put(id, error);
                throw error;
            }
            return null;
        });
    }

    /** Shutdown only, after the final active snapshots. Offline clients need the same refund. */
    public CompletableFuture<Void> refundEscort(UUID client, long reward) {
        return submit(() -> {
            if (failed.containsKey(client)) throw new IOException("Unsaved escort client: " + client);
            Profile p = files.read(client);
            if (p == null || p.escortEscrow != reward) throw new IOException("Missing escrow: " + client);
            EscortPayment.reclaim(p);
            files.write(client, ProfileJson.write(p));
            return null;
        });
    }

    /**
     * Closing an old instance must not serialize the mutable account of its owner. They may
     * already have started a new raid or a transaction. Patch only the most recent durable file
     * on the same writer that orders settlement, disconnect and the next load.
     */
    public CompletableFuture<Void> closeClaims(UUID uuid, String raid, long readyAt) {
        return closeClaims(uuid, raid, readyAt, new LuckRules(Map.of()), this);
    }

    public CompletableFuture<Void> closeClaims(UUID uuid, String raid, long readyAt, LuckRules rules, Object monitor) {
        return closeClaims(uuid, raid, readyAt, rules, monitor, List.of());
    }

    public CompletableFuture<Void> closeClaims(UUID uuid, String raid, long readyAt, LuckRules rules, Object monitor,
                                               List<String> earlier) {
        var pending = List.copyOf(earlier);
        return submit(() -> {
            Profile committed = files.read(uuid);
            if (committed == null) throw new IOException("No committed claim owner: " + uuid);
            var close = new Revision(raid, Set.of(), Set.of(), "", 0, System.currentTimeMillis(), rules, readyAt, pending);
            if (close.apply(committed)) {
                files.write(uuid, ProfileJson.write(committed));
                synchronized (monitor) { merge(uuid, close::apply); }
            }
            return null;
        });
    }

    /** Patch only the committed receipt. Never save a lobby image or touch claims to acknowledge chat. */
    public CompletableFuture<Void> acknowledgeInsurance(UUID uuid, String raid, Object monitor) {
        return submit(() -> {
            if (failed.containsKey(uuid)) throw new IOException("Unsaved insurance owner: " + uuid);
            Profile committed = files.read(uuid);
            if (committed == null) throw new IOException("No committed insurance owner: " + uuid);
            for (var result : committed.insuranceResults) {
                if (!raid.equals(result.raid) || result.returned < 0 || result.announced) continue;
                result.announced = true;
                files.write(uuid, ProfileJson.write(committed));
                synchronized (monitor) {
                    merge(uuid, p -> {
                        for (var r : p.insuranceResults) if (raid.equals(r.raid)) r.announced = true;
                    });
                }
                break;
            }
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
            // A sale or cancellation must not erase the evidence of an interrupted hold.
            recoverReview();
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

    /** Enable only for a host that finished startup, never for inspection or restore tools. */
    public synchronized void startBackups(BackupPolicy policy) {
        if (io.isShutdown() || backups != null) throw new IllegalStateException("Cannot start profile backups");
        if (!policy.enabled()) return;
        backups = new ProfileBackups(this, files.data(), policy, java.time.Clock.systemUTC());
        backups.start();
    }

    CompletableFuture<ProfileSnapshot> snapshot() {
        return submit(() -> {
            checkWrites();
            return ProfileSnapshot.capture(files.data());
        });
    }

    private void checkWrites() throws IOException {
        market.check();
        recoverReview();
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
        ProfileBackups service;
        synchronized (this) {
            if (io.isShutdown()) return;
            service = backups;
            if (service != null) service.stop();
            io.shutdown();
        }
        boolean interrupted = false;
        try (files) {
            while (!io.isTerminated()) {
                try {
                    io.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
            if (service != null) service.await();
            checkWrites();
            if (service != null) service.shutdown();
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
