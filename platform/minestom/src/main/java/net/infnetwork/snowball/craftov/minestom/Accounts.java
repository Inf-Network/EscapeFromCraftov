package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import java.util.List;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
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
        return store.load(id, name).thenCompose(profile -> {
            if (profile.receivedStarter) return CompletableFuture.completedFuture(profile);
            catalog.starter(profile);
            return store.save(profile).thenApply(ignored -> profile);
        });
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

    synchronized CompletableFuture<Void> settle(UUID id, boolean extracted, boolean cancelled, List<ItemRecord> bag) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Stopping"));
        Profile p = profiles.get(id);
        if (cancelled) RaidRecovery.voidRaid(p, compensation);
        else {
            if (extracted) {
                p.addStat("extracts", 1);
                for (ItemRecord record : bag) {
                    if (record.isTest()) continue;
                    if (p.stashUsed() + record.footprint() <= p.stashCapacity) p.stash.add(record);
                    else p.mailbox.add(record);
                    p.addStat("extracted_value", catalog.value(record.id) * record.amount);
                }
            }
            p.luck.deployed = null;
            p.leaveRaid();
        }
        return store.save(p);
    }

    // Minestom can run its shutdown hook outside the tick thread. Lock out future mutations before
    // submitting the last snapshots. A crash or write failure leaves recovery markers on disk.
    synchronized void shutdown() {
        if (closed) return;
        closed = true;
        for (Profile p : profiles.values()) {
            try {
                if (RaidRecovery.voidRaid(p, compensation)) store.save(p);
            } catch (RuntimeException e) {
                LOG.error("Failed to void raid for {}", p.uuid, e);
            }
        }
        try {
            store.close();
        } catch (IOException e) {
            LOG.error("Could not flush all profiles", e);
        }
    }
}
