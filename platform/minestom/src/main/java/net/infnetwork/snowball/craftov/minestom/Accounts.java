package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rank.RaidProgress;
import net.infnetwork.snowball.craftov.minestom.rank.RankView;
import net.kyori.adventure.text.Component;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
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
        this(ProfileStore.open(root, compensation), compensation, catalog);
    }

    Accounts(ProfileStore store, long compensation, LootCatalog catalog) {
        this.catalog = catalog;
        this.compensation = compensation;
        this.store = store;
    }

    synchronized CompletableFuture<Profile> load(UUID id, String name) {
        Profile active = profiles.get(id);
        if (active != null) return CompletableFuture.completedFuture(active);
        return store.load(id, name, p -> {
            catalog.starter(p);
            new Cargo(catalog, p, false).saveLobby(p);
        });
    }

    synchronized void attach(Profile profile) {
        if (!closed) profiles.put(profile.uuid, profile);
    }

    synchronized Cargo cargo(UUID id, boolean raid) {
        return new Cargo(catalog, profiles.get(id), raid);
    }

    synchronized CompletableFuture<Void> save(UUID id, Cargo cargo) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Stopping"));
        Profile p = profiles.get(id);
        cargo.saveLobby(p);
        return store.save(p);
    }

    synchronized void release(UUID id) { profiles.remove(id); }

    synchronized void score(UUID id, String counter) {
        Profile p = profiles.get(id);
        if (!closed && p != null && p.deployment != null) p.statInRaid(counter, 1);
    }

    synchronized int level(UUID id) { return profiles.get(id).level; }

    synchronized Component rank(UUID id) { return RankView.account(profiles.get(id)); }

    synchronized Component report(UUID id, int number, boolean settlement) {
        return RankView.report(profiles.get(id), number, settlement);
    }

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

    synchronized RaidExits.Access access(UUID id, Cargo bag, boolean packedCursor) {
        Profile p = profiles.get(id);
        // Paper's CarryService.FEET is the equipped backpack. Loose bags in loot do not count.
        return new RaidExits.Access(p.money, packedCursor || bag.at(Cargo.PACK) != null);
    }

    /** Null means the player is no longer eligible and can try again without losing their seat. */
    synchronized @Nullable CompletableFuture<Void> settle(UUID id, String raid, @Nullable Exit exit,
            boolean packedCursor, boolean cancelled, Cargo bag) {
        return settle(id, raid, exit, packedCursor, cancelled, bag, null);
    }

    synchronized @Nullable CompletableFuture<Void> settle(UUID id, String raid, @Nullable Exit exit,
            boolean packedCursor, boolean cancelled, Cargo bag, @Nullable RaidProgress result) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Stopping"));
        Profile p = profiles.get(id);
        if (p == null || !raid.equals(p.activeRaid) || p.deployment == null || !raid.equals(p.deployment.raid)) {
            return CompletableFuture.failedFuture(new IllegalStateException("Stale settlement for " + id));
        }
        if (cancelled) {
            if (exit != null) throw new IllegalArgumentException("Cancelled extraction");
            RaidRecovery.voidRaid(p, compensation);
            return store.save(p);
        }
        if (exit != null && (exit.type() == Type.PAID && p.money < exit.fee()
                || exit.type() == Type.NO_BACKPACK && access(id, bag, packedCursor).backpack())) return null;

        // Cargo replaces the loadout and secure slots. Copy-on-write keeps the live deployment
        // recoverable until the same atomic save has committed the fee and the new inventory.
        var loadout = p.loadout;
        var secure = p.secure;
        var mailbox = p.mailbox;
        var stats = p.stats;
        var deployment = p.deployment;
        var luck = p.luck.deployed;
        long money = p.money;
        int level = p.level, points = p.rankPoints, tutorial = p.tutorialMask;
        long xp = p.xp, seasonXp = p.seasonXp;
        var season = p.seasonId;
        var claimed = p.seasonClaimed;
        var reports = p.reports;
        Runnable restore = () -> {
            p.money = money;
            p.level = level;
            p.xp = xp;
            p.rankPoints = points;
            p.tutorialMask = tutorial;
            p.seasonId = season;
            p.seasonXp = seasonXp;
            p.seasonClaimed = claimed;
            p.reports = reports;
            p.loadout = loadout;
            p.secure = secure;
            p.mailbox = mailbox;
            p.stats = stats;
            p.deployment = deployment;
            p.activeRaid = raid;
            p.luck.deployed = luck;
        };
        try {
            p.mailbox = new ArrayList<>(mailbox);
            p.stats = new HashMap<>(stats);
            if (exit != null) p.money -= exit.fee();
            var haul = bag.settle(p, exit != null);
            var progress = result != null ? result : new RaidProgress(deployment.map,
                    exit == null ? "行动失败" : "撤离成功 · " + exit.name(), false, false, 0);
            progress.settle(p, deployment, haul, exit != null);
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
