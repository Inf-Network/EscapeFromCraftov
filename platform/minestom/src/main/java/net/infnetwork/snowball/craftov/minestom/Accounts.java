package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import org.jspecify.annotations.Nullable;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** One mutable profile per connected or reconnectable player. The store owns ordered disk access. */
final class Accounts {
    private static final Logger LOG = LoggerFactory.getLogger(Accounts.class);
    private final Map<UUID, Profile> profiles = new HashMap<>();
    private final ProfileStore store;
    private final long compensation;
    private final LootCatalog catalog;
    private boolean closed;

    Accounts(Path root, long compensation, LootCatalog catalog) throws IOException {
        this.catalog = catalog;
        this.compensation = compensation;
        this.store = ProfileStore.open(root, compensation);
    }

    synchronized CompletableFuture<Profile> load(UUID id, String name) {
        Profile active = profiles.get(id);
        if (active != null) return CompletableFuture.completedFuture(active);
        return store.load(id, name, catalog::starter);
    }

    synchronized void attach(Profile profile) {
        if (!closed) profiles.put(profile.uuid, profile);
    }

    synchronized List<ItemRecord> stash(UUID id) { return List.copyOf(profiles.get(id).stash); }

    synchronized void release(UUID id) { profiles.remove(id); }

    synchronized String summary(UUID id) {
        Profile p = profiles.get(id);
        return "测试档案 · 行动 " + p.stat("raids") + " 次 · 撤离 " + p.stat("extracts") + " 次 · 邮件 " + p.mail.size() + " 封";
    }

    synchronized CompletableFuture<Void> begin(UUID id, String raid, Pool pool) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Stopping"));
        Profile p = profiles.get(id);
        // The test host has no equipment economy yet. Do not charge for a partial match.
        RaidRecovery.begin(p, raid, pool.map(), pool.tier(), false, 0, 0);
        return store.save(p);
    }

    synchronized RaidExits.Access access(UUID id, boolean packedCursor) {
        Profile p = profiles.get(id);
        // Paper's CarryService.FEET is the equipped backpack. Loose bags in loot do not count.
        return new RaidExits.Access(p.money, packedCursor || p.loadout.get(36) != null);
    }

    /** Null means the player is no longer eligible and can try again without losing their seat. */
    synchronized @Nullable CompletableFuture<Void> settle(UUID id, String raid, @Nullable Exit exit,
            boolean packedCursor, boolean cancelled, List<ItemRecord> bag) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Stopping"));
        Profile p = profiles.get(id);
        if (p == null || !raid.equals(p.activeRaid) || p.deployment == null || !raid.equals(p.deployment.raid)) {
            return CompletableFuture.failedFuture(new IllegalStateException("Stale settlement for " + id));
        }
        if (exit == null) {
            if (cancelled) RaidRecovery.voidRaid(p, compensation);
            else {
                p.luck.deployed = null;
                p.leaveRaid();
            }
            return store.save(p);
        }
        if (cancelled) throw new IllegalArgumentException("Cancelled extraction");
        if (exit.type() == Type.PAID && p.money < exit.fee()
                || exit.type() == Type.NO_BACKPACK && access(id, packedCursor).backpack()) return null;

        // Keep the pre-commit collections available until the single atomic save succeeds.
        var stash = p.stash;
        var mailbox = p.mailbox;
        var stats = p.stats;
        var deployment = p.deployment;
        var luck = p.luck.deployed;
        long money = p.money;
        Runnable restore = () -> {
            p.money = money;
            p.stash = stash;
            p.mailbox = mailbox;
            p.stats = stats;
            p.deployment = deployment;
            p.activeRaid = raid;
            p.luck.deployed = luck;
        };
        try {
            p.stash = new ArrayList<>(stash);
            p.mailbox = new ArrayList<>(mailbox);
            p.stats = new HashMap<>(stats);
            p.money -= exit.fee();
            p.addStat("extracts", 1);
            for (ItemRecord record : bag) {
                if (record.isTest()) continue;
                if (p.stashUsed() + record.footprint() <= p.stashCapacity) p.stash.add(record);
                else p.mailbox.add(record);
                p.addStat("extracted_value", catalog.value(record.id) * record.amount);
            }
            p.luck.deployed = null;
            p.leaveRaid();
            return store.save(p).whenComplete((ignored, error) -> {
                if (error != null) synchronized (Accounts.this) { restore.run(); }
            });
        } catch (RuntimeException error) {
            restore.run();
            return CompletableFuture.failedFuture(error);
        }
    }

    // Minestom can run its shutdown hook outside the tick thread. Lock out future mutations before
    // submitting the last snapshots. A crash or write failure leaves recovery markers on disk.
    private synchronized boolean stopAccepting() {
        if (closed) return false;
        closed = true;
        for (Profile p : profiles.values()) {
            try {
                if (RaidRecovery.voidRaid(p, compensation)) store.save(p);
            } catch (RuntimeException e) {
                LOG.error("Failed to void raid for {}", p.uuid, e);
            }
        }
        return true;
    }

    void shutdown() {
        // A failed save callback takes the account lock. Never hold it while joining the I/O worker.
        if (!stopAccepting()) return;
        try {
            store.close();
        } catch (IOException e) {
            LOG.error("Could not flush all profiles", e);
        }
    }
}
