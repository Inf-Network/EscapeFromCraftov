package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.minestom.escort.Contracts;
import net.infnetwork.snowball.craftov.storage.EscortPayment;
import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.cosmetic.LegacyLooks;
import net.infnetwork.snowball.craftov.minestom.bounty.Bounties;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.PersonalLuck;
import net.infnetwork.snowball.craftov.minestom.rank.RaidProgress;
import net.infnetwork.snowball.craftov.minestom.rank.RankView;
import net.infnetwork.snowball.craftov.minestom.rewards.CollectionBook;
import net.infnetwork.snowball.craftov.minestom.rewards.DailyTasks;
import net.infnetwork.snowball.craftov.minestom.rewards.SeasonPass;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.kyori.adventure.text.Component;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;

/** One mutable profile per connected or reconnectable player. The store owns ordered disk access. */
final class Accounts {
    private static final Logger LOG = LoggerFactory.getLogger(Accounts.class);
    private final Map<UUID, Profile> profiles = new HashMap<>();
    private final ProfileStore store;
    private final Contracts contracts = new Contracts();
    private final long compensation;
    private final LootCatalog catalog;
    private final DeploymentPolicy policy;
    private final CollectionBook book;
    private final DailyTasks daily;
    private final Bounties bounties;
    private final Map<String, RaidOwnership> ownership = new HashMap<>();
    private final Map<String, Set<UUID>> insured = new HashMap<>();
    private record PendingReturn(UUID owner, String raid) {}
    private final Map<PendingReturn, Long> deadlines = new LinkedHashMap<>();
    private final Set<PendingReturn> submitting = new HashSet<>();
    // Keep only identifiers across disconnects. A chat send and its disk acknowledgement are separate.
    private final Set<PendingReturn> sentNotices = new HashSet<>();
    private final Set<PendingReturn> writingNotices = new HashSet<>();
    private boolean closed;
    private boolean stoppingMarket;
    private CompletableFuture<?> lastExchange = CompletableFuture.completedFuture(null);

    Accounts(Path root, long compensation, LootCatalog catalog) throws IOException {
        this(ProfileStore.open(root, compensation), compensation, catalog);
    }

    Accounts(ProfileStore store, long compensation, LootCatalog catalog) {
        this(store, compensation, catalog, null, null);
    }

    Accounts(ProfileStore store, long compensation, LootCatalog catalog, DeploymentPolicy policy) {
        this(store, compensation, catalog, policy, null);
    }

    /** Takes ownership immediately, before Server can register its shutdown task. */
    Accounts(ProfileStore store, long compensation, LootCatalog catalog, @Nullable DeploymentPolicy policy,
             @Nullable DailyTasks daily) {
        this.store = store;
        this.compensation = compensation;
        this.catalog = catalog;
        try {
            this.policy = policy == null ? new DeploymentPolicy(catalog) : policy;
            this.daily = daily == null ? DailyTasks.practice() : daily;
            this.book = new CollectionBook(catalog);
            this.bounties = new Bounties(store.openBounties().join(), java.time.Clock.systemDefaultZone());
        } catch (RuntimeException | Error error) {
            try {
                store.close();
            } catch (IOException | RuntimeException closeError) {
                error.addSuppressed(closeError);
            }
            throw error;
        }
    }

    synchronized CompletableFuture<Profile> load(UUID id, String name) {
        Profile active = profiles.get(id);
        if (active != null) return CompletableFuture.completedFuture(active);
        return store.load(id, name, p -> {
            catalog.starter(p);
            new Cargo(catalog, p, false).saveLobby(p);
        }, catalog.luck()).thenApply(LegacyLooks::migrate);
    }

    synchronized void attach(Profile profile) {
        if (!closed) {
            // An earlier disk read may have completed just before its raid closed.
            for (var entry : deadlines.entrySet()) {
                if (entry.getKey().owner().equals(profile.uuid)) {
                    policy.closed(profile, entry.getKey().raid(), entry.getValue());
                }
            }
            if (profile.tutorialMask == 0 && profile.stat("extracts") > 0) profile.tutorialDone = true;
            profiles.put(profile.uuid, profile);
            bounties.update(profile.uuid, profile.rankPoints);
        }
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

    synchronized @Nullable Profile lobbyProfile(UUID id) {
        Profile p = profiles.get(id);
        return closed || p == null || p.activeRaid != null || p.deployment != null ? null : p;
    }

    synchronized CompletableFuture<Void> guide(UUID id, boolean practice, Guide.Step... steps) {
        Profile p = profiles.get(id);
        if (closed || p == null) return CompletableFuture.completedFuture(null);
        boolean changed = practice ? Guide.RULES.record(p, steps) : Guide.RULES.advance(p, steps);
        return changed ? store.save(p) : CompletableFuture.completedFuture(null);
    }

    synchronized CompletableFuture<Void> briefing(UUID id, boolean muted) {
        Profile p = lobbyProfile(id);
        if (p == null || p.briefed && p.guideMuted == muted) return CompletableFuture.completedFuture(null);
        p.guideMuted = muted;
        p.briefed = true;
        return store.save(p);
    }

    synchronized CompletableFuture<Void> select(UUID id, Operator op) {
        Profile p = lobbyProfile(id);
        if (p == null || !p.unlockedOperators.contains(op.id)) {
            return CompletableFuture.failedFuture(new IllegalStateException("Unavailable operator"));
        }
        String previous = p.operator;
        p.operator = op.id;
        try {
            return store.save(p).whenComplete((ignored, error) -> {
                if (error != null) synchronized (Accounts.this) { p.operator = previous; }
            });
        } catch (RuntimeException error) {
            p.operator = previous;
            return CompletableFuture.failedFuture(error);
        }
    }

    Contracts contracts() { return contracts; }

    synchronized CompletableFuture<Void> escrow(Contracts.Edit order) {
        var p = lobbyProfile(order.client());
        if (p == null || stoppingMarket) return CompletableFuture.failedFuture(new IllegalStateException("Unavailable client"));
        contracts.begin(p, order);
        CompletableFuture<Void> save;
        try { save = store.save(p); }
        catch (RuntimeException error) { save = CompletableFuture.failedFuture(error); }
        var write = save.whenComplete((unused, error) -> {
            synchronized (Accounts.this) { contracts.complete(p, order, error == null); }
        });
        lastExchange = write.handle((unused, error) -> null);
        return write;
    }

    synchronized CompletableFuture<Void> trade(UUID id, Trade trade) {
        Profile p = lobbyProfile(id);
        if (p == null) return CompletableFuture.failedFuture(new IllegalStateException("No active lobby profile"));
        return trade.commit(p, store, this);
    }

    synchronized Bounties.@Nullable Mark mark(UUID id, boolean lobby, boolean ranked, long gear) {
        Profile target = profiles.get(id);
        return target == null ? null : bounties.mark(target, lobby, ranked, gear);
    }

    synchronized CompletableFuture<@Nullable String> placeBounty(UUID payer, UUID target) {
        Profile from = lobbyProfile(payer), to = profiles.get(target);
        if (stoppingMarket || from == null || to == null) return CompletableFuture.completedFuture("当前无法追加悬赏。");
        var write = store.placeBounty(from, to, Bounties.STEP, this);
        lastExchange = write.handle((ignored, error) -> null);
        return write;
    }

    synchronized long collect(UUID scorer, String raid, Bounties.Mark mark) {
        Profile owner = profiles.get(scorer);
        return closed || owner == null ? 0 : bounties.collect(owner, raid, mark);
    }

    CompletableFuture<MarketBook> market() { return store.market(); }

    synchronized CompletableFuture<MarketBook.Result> exchange(Set<UUID> ids, MarketBook.Order order) {
        if (closed || stoppingMarket) return CompletableFuture.failedFuture(new IllegalStateException("Stopping"));
        var live = new HashMap<UUID, Profile>();
        for (UUID id : ids) if (profiles.containsKey(id)) live.put(id, profiles.get(id));
        var before = new HashMap<UUID, MarketBefore>();
        var write = store.exchange(ids, live, (book, drafts) -> {
            for (UUID id : live.keySet()) before.put(id, new MarketBefore(drafts.get(id)));
            return order.apply(book, drafts);
        }, committed -> {
            synchronized (Accounts.this) {
                live.forEach((id, session) -> before.get(id).merge(session, committed.get(id)));
            }
        });
        // The profile FIFO finishes earlier exchanges before this one. Keep only a barrier.
        lastExchange = write.handle((result, failure) -> null);
        return write;
    }

    /** Compare the two durable drafts, never the draft and a seller still earning raid rewards. */
    private record MarketBefore(long money, long sales, long income, long day, long daily,
                                List<ItemRecord> stash, int mailbox, Set<String> knives) {
        MarketBefore(Profile p) {
            this(p.money, p.stat("market_sales"), p.stat("market_income"), p.marketDay, p.marketIncome,
                    List.copyOf(p.stash), p.mailbox.size(), Set.copyOf(p.knives));
        }

        void merge(Profile live, Profile after) {
            // Market proceeds must never enter deployment.earned or the reversible raid stats.
            live.money = Math.addExact(live.money, Math.subtractExact(after.money, money));
            long sold = after.stat("market_sales") - sales;
            long received = after.stat("market_income") - income;
            if (sold != 0) live.addStat("market_sales", sold);
            if (received != 0) live.addStat("market_income", received);
            if (day != after.marketDay || daily != after.marketIncome) {
                long gain = after.marketIncome - (day == after.marketDay ? daily : 0);
                live.marketIncome = Math.addExact(live.marketDay == after.marketDay ? live.marketIncome : 0, gain);
                live.marketDay = after.marketDay;
            }
            // One lobby order removes one stack or appends one purchase. Keep all other live
            // records, including their extensions. Renew the list to invalidate stale windows.
            if (stash.size() != after.stash.size()) {
                var updated = new ArrayList<>(live.stash);
                if (stash.size() > after.stash.size()) {
                    int index = 0;
                    while (index < after.stash.size() && stash.get(index) == after.stash.get(index)) index++;
                    updated.remove(index);
                } else updated.add(after.stash.getLast().copy());
                live.stash = updated;
            }
            // Reward claims check mailbox identity before committing their own draft. Retain
            // live deliveries but invalidate any draft made before these returns arrived.
            if (after.mailbox.size() > mailbox) {
                var updated = new ArrayList<>(live.mailbox);
                for (int i = mailbox; i < after.mailbox.size(); i++) updated.add(after.mailbox.get(i).copy());
                live.mailbox = updated;
            }
            for (String knife : after.knives) if (!knives.contains(knife)) live.knives.add(knife);
        }
    }

    CollectionBook collection() { return book; }
    DailyTasks tasks() { return daily; }

    /** Called before the regular lobby save and before taking the deployment snapshot. */
    synchronized void prepareRewards(UUID id) {
        Profile p = lobbyProfile(id);
        if (p == null) return;
        daily.refresh(p);
        SeasonPass.sync(p);
    }

    synchronized List<Profile.TaskState> raidTasks(UUID id) {
        Profile p = profiles.get(id);
        if (closed || p == null || p.deployment == null) return List.of();
        daily.refresh(p);
        return p.tasks.stream().map(Profile.TaskState::copy).toList();
    }

    synchronized Trader.Result rerollInRaid(UUID id, int index, long day, String kind) {
        Profile p = profiles.get(id);
        if (closed || p == null || p.deployment == null) return new Trader.Result(false, "行动已结束。");
        return daily.reroll(p, index, day, kind);
    }

    synchronized List<String> task(UUID id, DailyTasks.Kind kind) {
        Profile p = profiles.get(id);
        if (closed || p == null || p.deployment == null) return List.of();
        return daily.event(p, kind);
    }

    synchronized void release(UUID id) { profiles.remove(id); }

    synchronized DeploymentPolicy.Quote quote(UUID id, String tier) {
        return policy.quote(profiles.get(id), tier);
    }

    String insuranceTerms() { return policy.terms(); }

    private static String resultLine(Profile.InsuranceResult result) {
        int cancelled = result.rolled - result.returned;
        return "保险理赔 · " + result.map + " · 找回 " + result.returned + " 件，未找回 "
                + (result.eligible - result.returned) + " 件"
                + (cancelled > 0 ? "（其中 " + cancelled + " 件因被带出撤销理赔）" : "")
                + (result.returned > 0 ? "。到账后请在暂存箱查收。" : "。");
    }

    synchronized List<String> insuranceHistory(UUID id) {
        var p = lobbyProfile(id);
        if (p == null) return List.of();
        return p.insuranceResults.reversed().stream().filter(r -> r.returned >= 0
                && !deadlines.containsKey(new PendingReturn(id, r.raid))).limit(3).map(Accounts::resultLine).toList();
    }

    /** Only the current lobby connection consumes a committed notice. Delivery is independent. */
    synchronized void announceInsurance(UUID id, Consumer<String> send) {
        var p = lobbyProfile(id);
        if (p == null) return;
        for (var result : p.insuranceResults) {
            if (result.announced || result.returned < 0) continue;
            var key = new PendingReturn(id, result.raid);
            if (deadlines.containsKey(key)) continue;
            if (!sentNotices.contains(key)) {
                try {
                    send.accept(resultLine(result));
                } catch (RuntimeException error) {
                    // A failed send remains unread. Only a successful send may suppress a later attempt.
                    LOG.warn("Could not send insurance notice to {}", id, error);
                    return;
                }
                sentNotices.add(key);
            }
            result.announced = true;
            submitNoticeAck(key);
        }
    }

    private void submitNoticeAck(PendingReturn key) {
        if (!writingNotices.add(key)) return;
        store.acknowledgeInsurance(key.owner(), key.raid(), this).whenComplete((ignored, error) -> {
            synchronized (Accounts.this) {
                writingNotices.remove(key);
                if (error == null) sentNotices.remove(key);
                else LOG.warn("Insurance notice acknowledgement deferred for {}", key.owner(), error);
            }
        });
    }

    synchronized CompletableFuture<Void> autoInsure(UUID id, boolean enabled) {
        Profile owner = profiles.get(id);
        if (closed || owner == null || owner.deployment != null) {
            return CompletableFuture.failedFuture(new IllegalStateException("Not in lobby"));
        }
        owner.autoInsure = enabled;
        return store.save(owner);
    }

    synchronized int deliver(UUID id, Cargo lobby) {
        Profile p = profiles.get(id);
        if (closed || p == null || p.deployment != null || p.claims.isEmpty() || lobby.inRaid()) return 0;
        if (deadlines.keySet().stream().anyMatch(k -> k.owner().equals(id))) return 0;
        int from = p.mailbox.size();
        int count = policy.deliver(p, System.currentTimeMillis(), insured.keySet());
        for (int i = from; i < p.mailbox.size(); i++) lobby.arrival(p.mailbox.get(i));
        return count;
    }

    synchronized void closeRaid(String raid) {
        ownership.remove(raid);
        Set<UUID> owners = insured.remove(raid);
        if (owners == null) return;
        long now = System.currentTimeMillis();
        for (UUID id : owners) {
            Profile owner = profiles.get(id);
            if (owner != null) policy.closed(owner, raid, now);
            PendingReturn key = new PendingReturn(id, raid);
            deadlines.put(key, now);
            submitDeadline(key);
        }
    }

    private void submitDeadline(PendingReturn key) {
        if (!submitting.add(key)) return;
        // The insertion order is the order of the original closes, including ties in the same tick.
        var earlier = new ArrayList<String>();
        for (PendingReturn pending : deadlines.keySet()) {
            if (pending.equals(key)) break;
            if (pending.owner().equals(key.owner())) earlier.add(pending.raid());
        }
        long readyAt = policy.deadline(deadlines.get(key));
        store.closeClaims(key.owner(), key.raid(), readyAt, catalog.luck(), this, earlier).whenComplete((ignored, error) -> {
            synchronized (Accounts.this) {
                submitting.remove(key);
                if (error == null) deadlines.remove(key);
                else LOG.error("Deferring insurance deadline for {}", key.owner(), error);
            }
        });
    }

    synchronized void retryClaims() {
        if (closed) return;
        for (PendingReturn key : List.copyOf(deadlines.keySet())) submitDeadline(key);
        for (PendingReturn key : Set.copyOf(sentNotices)) submitNoticeAck(key);
    }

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

    /** No live profile reference escapes to crate callbacks or the server shutdown hook. */
    synchronized @Nullable PersonalLuck personal(UUID id, String raid, Pool pool, boolean test, long tick) {
        if (closed || test || !catalog.luck().enabled()) return null;
        var original = profiles.get(id).luck;
        catalog.luck().decay(original, System.currentTimeMillis());
        return new PersonalLuck(catalog, id, raid, pool.tier(), tick, original);
    }

    synchronized CompletableFuture<Void> begin(UUID id, String raid, Pool pool) {
        return begin(id, raid, pool, cargo(id, true));
    }

    synchronized CompletableFuture<Void> begin(UUID id, String raid, Pool pool, Cargo bag) {
        return begin(id, raid, pool, bag, 0);
    }

    synchronized CompletableFuture<Void> begin(UUID id, String raid, Pool pool, Cargo bag, int squad) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Stopping"));
        Profile p = profiles.get(id);
        var cost = policy.quote(p, pool.tier());
        if (cost.rejection() != null) throw new IllegalStateException(cost.rejection());
        prepareRewards(id);
        RaidRecovery.begin(p, raid, pool.map(), pool.tier(), false, cost.entry(), cost.charged());
        ownership.computeIfAbsent(raid, ignored -> new RaidOwnership(catalog)).begin(id, bag, squad);
        if (cost.charged() > 0) policy.insure(bag, id, raid);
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
        return settle(id, raid, exit, packedCursor, cancelled, bag, result, null, 0, 0);
    }

    synchronized @Nullable CompletableFuture<Void> settle(UUID id, String raid, @Nullable Exit exit,
            boolean packedCursor, boolean cancelled, Cargo bag, @Nullable RaidProgress result,
            @Nullable PersonalLuck personal, int alongside, long tick) {
        return settle(id, raid, exit, packedCursor, cancelled, bag, result, personal, alongside, tick, new Receipt());
    }

    /** Only published by Game on a successful write, never on a rejected or failed settlement. */
    static final class Receipt {
        final List<String> messages = new ArrayList<>();
        @Nullable String seasonReminder;
        List<String> found = List.of();
        List<ItemRecord> remains = List.of();
        @Nullable EscortPayment payment;
    }

    synchronized @Nullable CompletableFuture<Void> settle(UUID id, String raid, @Nullable Exit exit,
            boolean packedCursor, boolean cancelled, Cargo bag, @Nullable RaidProgress result,
            @Nullable PersonalLuck personal, int alongside, long tick, Receipt receipt) {
        return settle(id, raid, exit, packedCursor, cancelled, bag, result, personal, alongside, tick, receipt,
                cancelled ? null : contracts.payment(id, raid, exit != null));
    }

    synchronized @Nullable CompletableFuture<Void> settle(UUID id, String raid, @Nullable Exit exit,
            boolean packedCursor, boolean cancelled, Cargo bag, @Nullable RaidProgress result,
            @Nullable PersonalLuck personal, int alongside, long tick, Receipt receipt, @Nullable EscortPayment payment) {
        if (closed) return CompletableFuture.failedFuture(new IllegalStateException("Stopping"));
        Profile p = profiles.get(id);
        if (p == null || !raid.equals(p.activeRaid) || p.deployment == null || !raid.equals(p.deployment.raid)) {
            return CompletableFuture.failedFuture(new IllegalStateException("Stale settlement for " + id));
        }
        if (cancelled) {
            if (exit != null) throw new IllegalArgumentException("Cancelled extraction");
            RaidRecovery.voidRaid(p, compensation);
            bounties.release(raid, id);
            return store.save(p).whenComplete((unused, error) -> {
                if (error == null) contracts.finished(id, raid, true);
                else contracts.failed(id, raid);
            });
        }
        if (exit != null && (exit.type() == Type.PAID && p.money < exit.fee()
                || exit.type() == Type.NO_BACKPACK && access(id, bag, packedCursor).backpack())) return null;

        // Cargo replaces the loadout and secure slots. Copy-on-write keeps the live deployment
        // recoverable until the same atomic save has committed the fee and the new inventory.
        var loadout = p.loadout;
        var secure = p.secure;
        var mailbox = p.mailbox;
        var stats = p.stats;
        var claims = p.claims;
        var insuranceResults = p.insuranceResults;
        var deployment = p.deployment;
        var oldLuck = p.luck;
        var luckSnapshot = oldLuck.deployed;
        long money = p.money, escrow = p.escortEscrow;
        int level = p.level, points = p.rankPoints, tutorial = p.tutorialMask;
        boolean tutorialDone = p.tutorialDone;
        long xp = p.xp, seasonXp = p.seasonXp;
        var season = p.seasonId;
        var claimed = p.seasonClaimed;
        var reports = p.reports;
        var tasks = p.tasks;
        long taskDay = p.taskDay;
        var collected = p.collected;
        var milestones = p.collectionRewards;
        var field = ownership.get(raid);
        var allocation = field == null ? null : field.new Allocation(id);
        Runnable restore = () -> {
            bounties.release(raid, id);
            if (allocation != null) allocation.release();
            p.money = money;
            p.escortEscrow = escrow;
            p.level = level;
            p.xp = xp;
            p.rankPoints = points;
            p.tutorialMask = tutorial;
            p.tutorialDone = tutorialDone;
            p.seasonId = season;
            p.seasonXp = seasonXp;
            p.seasonClaimed = claimed;
            p.reports = reports;
            p.tasks = tasks;
            p.taskDay = taskDay;
            p.collected = collected;
            p.collectionRewards = milestones;
            p.loadout = loadout;
            p.secure = secure;
            p.mailbox = mailbox;
            p.stats = stats;
            p.claims = claims;
            p.insuranceResults = insuranceResults;
            p.deployment = deployment;
            p.activeRaid = raid;
            p.luck = oldLuck;
            p.luck.deployed = luckSnapshot;
        };
        try {
            p.mailbox = new ArrayList<>(mailbox);
            p.stats = new HashMap<>(stats);
            long now = System.currentTimeMillis();
            if (exit != null) p.money -= exit.fee();
            // Roll once. Only the new returns offset this loss, never previously pending claims.
            var insurance = new Profile.InsuranceResult();
            List<Profile.Claim> pending = deployment.premium > 0
                    ? policy.leftBehind(bag, id, raid, now, ThreadLocalRandom.current(), exit != null, insurance) : List.of();
            if (insurance.eligible > 0) {
                insurance.raid = raid;
                insurance.map = result == null ? deployment.map : result.map();
                insurance.rolled = pending.size();
                p.insuranceResults = new ArrayList<>(insuranceResults);
                // Retain recent history for manual lookup, never evict an unfinished or unread result.
                int retained = 0;
                for (var it = p.insuranceResults.reversed().iterator(); it.hasNext();) {
                    if (it.next().announced && ++retained > 3) it.remove();
                }
                p.insuranceResults.add(insurance);
            }
            var remains = exit == null ? Salvage.remains(catalog, bag, id, raid, pending) : List.<ItemRecord>of();
            var recovered = Salvage.recovered(bag, id, raid, exit != null);
            if (!pending.isEmpty()) {
                p.claims = new ArrayList<>(claims);
                p.claims.addAll(pending);
            }
            // Settle the bag once. The report uses its haul, while luck also accounts for fees
            // and the exact return batch above. All three belong to the same atomic save.
            if (exit != null && Guide.RULES.advance(p, Guide.Step.DEPLOY, Guide.Step.EXTRACT) && p.tutorialDone) {
                receipt.messages.add("新手指引完成！奖励 ◈" + Guide.RULES.reward);
            }
            var haul = bag.settle(p, exit != null, () -> allocation == null ? 0 : allocation.handed(p, mailbox.size()));
            if (exit == null && allocation != null) allocation.handed(p, mailbox.size()); // Protected cells only.
            var progress = result != null ? result : new RaidProgress(deployment.map,
                    exit == null ? "行动失败" : "撤离成功 · " + exit.name(), false, false, 0);
            progress.settle(p, deployment, haul, exit != null);
            if (exit != null) {
                p.tasks = new ArrayList<>(tasks.stream().map(Profile.TaskState::copy).toList());
                p.collected = new LinkedHashSet<>(collected);
                p.collectionRewards = new LinkedHashSet<>(milestones);
                daily.extraction(p, deployment.map, haul.profit(), receipt.messages);
                receipt.found = book.register(p, mailbox.size(), receipt.messages);
            }
            // One notification covers the whole deployment, including tasks retained on death.
            String seasonReminder = SeasonPass.reminder(p, deployment, catalog);
            if (personal != null) {
                p.luck = personal.settle(p, deployment, mailbox.size(), exit != null,
                        exit == null ? 0 : exit.fee(), alongside + (contracts.serving(id, raid) ? 1 : 0), tick, now, pending, remains,
                        field == null ? Set.of() : field.brought(id), allocation == null ? 0 : allocation.fromSquad(),
                        exit == null && field != null && field.hasSquad(id) && !remains.isEmpty());
            }
            var kept = field == null ? Map.<UUID, Set<String>>of() : field.kept(p, mailbox.size());
            var unsettled = personal == null ? null : p.luck.raids.getFirst().pending;
            var credits = allocation == null ? Map.<UUID, Long>of() : allocation.credits();
            var debits = bounties.debits(raid, id);
            if (payment != null) payment.release(p);
            var write = store.settle(p, raid, recovered, kept, credits, catalog.luck(), this, debits, payment).whenComplete((ignored, error) -> {
                synchronized (Accounts.this) {
                    if (error != null) {
                        restore.run();
                        contracts.failed(id, raid);
                    } else {
                        bounties.release(raid, id);
                        bounties.update(id, p.rankPoints);
                        if (exit == null && field != null) field.lost(id, p.secure, remains, unsettled != null && unsettled.squadOpen);
                        contracts.finished(id, raid, false);
                        receipt.seasonReminder = seasonReminder;
                        receipt.payment = payment;
                        receipt.remains = remains;
                        if (unsettled != null && field != null) field.register(id, unsettled);
                        if ((insurance.eligible > 0 || unsettled != null) && !closed) insured.computeIfAbsent(raid, unused -> new HashSet<>()).add(id);
                    }
                }
            });
            // Only foreign claims need to merge before closing the owners' next deployments.
            // Ordinary writes drain through store.close(), outside the account lock.
            if (payment != null || !debits.isEmpty() || !recovered.isEmpty() || !kept.isEmpty() || !credits.isEmpty()) lastExchange = write.handle((ignored, error) -> null);
            return write;
        } catch (RuntimeException error) {
            restore.run();
            contracts.failed(id, raid);
            return CompletableFuture.failedFuture(error);
        }
    }

    // Minestom can run its shutdown hook outside the tick thread. Lock out future mutations before
    // submitting the last snapshots. A crash or write failure leaves recovery markers on disk.
    private synchronized boolean stopAccepting() {
        if (closed) return false;
        retryClaims();
        closed = true;
        for (String raid : Set.copyOf(insured.keySet())) closeRaid(raid);
        for (Profile p : profiles.values()) {
            try {
                if (RaidRecovery.voidRaid(p, compensation)) store.save(p);
            } catch (RuntimeException e) {
                LOG.error("Failed to void raid for {}", p.uuid, e);
            }
        }
        // Queue refunds after void snapshots, including any client who has since logged out.
        contracts.outstanding().forEach((id, held) -> store.refundEscort(id, held).whenComplete((unused, error) -> {
            if (error != null) LOG.error("Escort refund deferred until restart for {}", id, error);
        }));
        return true;
    }

    void shutdown() {
        // A failed save callback takes the account lock. Never hold it while joining the I/O worker.
        CompletableFuture<?> barrier;
        synchronized (this) {
            if (stoppingMarket) return;
            stoppingMarket = true;
            barrier = lastExchange;
        }
        // A pending payout must precede the final void snapshot of an active seller.
        barrier.join();
        if (!stopAccepting()) return;
        try {
            store.close();
        } catch (IOException e) {
            LOG.error("Could not complete profile flush or shutdown backup", e);
        }
    }
}
