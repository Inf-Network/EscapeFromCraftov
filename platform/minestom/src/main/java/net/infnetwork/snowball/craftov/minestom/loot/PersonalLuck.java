package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.core.luck.LuckRules;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog.Rarity;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;

/** One seat's detached ledger. A reconnect reuses it; a void discards it without a disk debit. */
public final class PersonalLuck {
    private static final Logger LOG = LoggerFactory.getLogger(PersonalLuck.class);
    private static final List<Rarity> PRIORITY = List.of(Rarity.RED, Rarity.GOLD);
    private record Award(String id, String source) {}
    private record Payout(String uid, String source, long value) {}

    private final LootCatalog catalog;
    private final LuckRules rules;
    private final UUID player;
    private final String raid;
    private final String tier;
    private final long startTick;
    private final Profile.Luck working;
    private final boolean boosted;
    private final long openingQuota;
    private final Set<String> foundJackpots = new HashSet<>();
    private final List<Payout> payouts = new ArrayList<>();
    // A null value means already searched (including an award that has since been collected).
    private final Map<Crate, ItemRecord> offers = new IdentityHashMap<>();
    // Rare finds removed before the final reveal still belong to this search. Never
    // remember hidden cells or merge the ledgers of players sharing one inventory.
    private final Map<Crate, Set<ItemRecord>> early = new IdentityHashMap<>();
    private int searches;
    private int granted;

    public PersonalLuck(LootCatalog catalog, UUID player, String raid, String tier, long startTick, Profile.Luck original) {
        this.catalog = catalog;
        this.rules = catalog.luck();
        this.player = player;
        this.raid = raid;
        this.tier = tier;
        this.startTick = startTick;
        this.working = copy(original);
        this.openingQuota = original.quota;
        this.boosted = original.boostRaids > 0;
    }

    public int boostAtDeploy() { return rules.notifyBoost() ? working.boostRaids : 0; }
    public int boostGranted() { return rules.notifyBoost() ? granted : 0; }
    public int searches() { return searches; }

    void observe(Crate crate, List<ItemRecord> visible) {
        for (var item : visible) {
            if (!catalog.countsAs(item, Rarity.GOLD) && !catalog.countsAs(item, Rarity.RED)) continue;
            var seen = early.computeIfAbsent(crate, ignored -> Collections.newSetFromMap(new IdentityHashMap<>()));
            if (seen.add(crate.discovery(item))) found(item);
        }
    }

    /** A window may be cancelled or replaced. Only the displayed result can change the ledger. */
    record Offer(@Nullable ItemRecord item, Runnable commit) {}

    @Nullable Offer prepare(Crate crate, String type, int zone, List<ItemRecord> base, boolean fresh,
                            RandomGenerator random, long now) {
        if (offers.containsKey(crate)) return new Offer(offers.get(crate), () -> {});
        if (!catalog.rolled(type) || !fresh && base.isEmpty()) return null;
        // Stage just the counters needed for this roll. Raid history and prior awards stay put.
        var pending = new Profile.Luck();
        pending.quota = working.quota;
        pending.quotaAt = working.quotaAt;
        pending.playedAt = working.playedAt;
        var seen = early.getOrDefault(crate, Set.of());
        var pools = new EnumMap<Rarity, List<String>>(Rarity.class);
        for (Rarity rarity : PRIORITY) {
            var pool = catalog.finds(type, rarity);
            if (!pool.isEmpty()) {
                pools.put(rarity, pool);
                if (seen.stream().noneMatch(item -> catalog.countsAs(item, rarity))) {
                    pending.pity.put(rarity.name(), LuckRules.increment(working.pity.getOrDefault(rarity.name(), 0), 1));
                }
            }
        }
        if (!pools.isEmpty()) rules.decay(pending, now);
        Award choice = pools.isEmpty() ? null : choose(type, zone, base, pools, pending, random);
        ItemRecord item = choice == null ? null : catalog.personal(choice.id);
        return new Offer(item, () -> {
            offers.put(crate, item);
            searches++;
            working.pity.putAll(pending.pity);
            working.quota = pending.quota;
            working.quotaAt = pending.quotaAt;
            early.remove(crate);
            for (ItemRecord natural : base) if (!seen.contains(crate.discovery(natural))) found(natural);
            if (item == null || choice == null) return;
            long price = catalog.value(item.id);
            if (choice.source.equals("quota")) working.quota -= price;
            found(item);
            payouts.add(new Payout(item.uid, choice.source, price));
            LOG.info("[luck] player={} raid={} crate={} award={} source={} value={}", player, raid, type, item.id, choice.source, price);
        });
    }

    private @Nullable Award choose(String type, int zone, List<ItemRecord> base,
                                   Map<Rarity, List<String>> pools, Profile.Luck pending, RandomGenerator random) {
        if (pools.containsKey(Rarity.RED) && foundJackpots.isEmpty()) {
            for (String id : catalog.jackpots()) {
                if (random.nextDouble() < rules.jackpotChance(working.jackpots.getOrDefault(id, 0))) {
                    return new Award(id, "jackpot");
                }
            }
        }
        for (Rarity rarity : PRIORITY) {
            if (!pending.pity.containsKey(rarity.name()) || base.stream().anyMatch(item -> catalog.countsAs(item, rarity))) continue;
            if (random.nextDouble() < rules.pityChance(rarity.name(), pending.pity.get(rarity.name()))) {
                return new Award(catalog.pick(type, pools.get(rarity), random), "pity-" + rarity);
            }
        }
        if (boosted) {
            for (Rarity rarity : PRIORITY) {
                if (!pools.containsKey(rarity)) continue;
                double extra = (rules.boost(rarity.name()) - 1) * catalog.rate(type, catalog.shift(tier) + zone, rarity);
                if (random.nextDouble() < extra) return new Award(catalog.pick(type, pools.get(rarity), random), "boost-" + rarity);
            }
        }
        if (pending.quota >= rules.minimum() && random.nextDouble() < rules.quotaChance()) {
            var affordable = pools.values().stream().flatMap(List::stream)
                    .filter(id -> catalog.value(id) >= rules.minimum() && catalog.value(id) <= pending.quota).toList();
            if (!affordable.isEmpty()) return new Award(catalog.pick(type, affordable, random), "quota");
        }
        return null;
    }

    // Delayed pickup must preserve progress earned at another crate since this first reveal.
    private void found(ItemRecord item) {
        for (Rarity rarity : PRIORITY) {
            if (catalog.countsAs(item, rarity)) working.pity.put(rarity.name(), 0);
        }
        if (item.isTest() || !catalog.jackpot(item.id)) return;
        for (String id : catalog.jackpots()) working.jackpots.computeIfPresent(id, (key, count) -> Math.min(count, rules.jackpotSoft()));
        working.jackpots.put(item.id, 0);
        foundJackpots.add(item.id);
    }

    boolean offered(Crate crate) { return offers.get(crate) != null; }

    boolean take(Crate crate, ItemRecord expected, Predicate<ItemRecord> accept) {
        if (offers.get(crate) != expected || !accept.test(expected)) return false;
        offers.put(crate, null);
        return true;
    }

    /** Use only the retained inventory, including nested items and newly mailed overflow. */
    public Profile.Luck settle(Profile profile, Profile.Deployment deployed, int oldMail, boolean extracted,
                               long exitFee, int alongside, long tick, long now) {
        return settle(profile, deployed, oldMail, extracted, exitFee, alongside, tick, now, List.of());
    }

    /** Pass only claims accepted for this player in this deployment, before mailbox delivery.
     * Historical claims and their delivery times do not belong to the current raid's result. */
    public Profile.Luck settle(Profile profile, Profile.Deployment deployed, int oldMail, boolean extracted,
                               long exitFee, int alongside, long tick, long now, Collection<Profile.Claim> activeClaims) {
        return settle(profile, deployed, oldMail, extracted, exitFee, alongside, tick, now, activeClaims, List.of(), Set.of(), 0, false);
    }

    public Profile.Luck settle(Profile profile, Profile.Deployment deployed, int oldMail, boolean extracted,
                               long exitFee, int alongside, long tick, long now, Collection<Profile.Claim> activeClaims,
                               List<ItemRecord> remains, Set<String> startingIds, long fromSquad, boolean squadOpen) {
        if (!player.equals(profile.uuid) || !raid.equals(deployed.raid) || !tier.equals(deployed.tier)) {
            throw new IllegalStateException("Wrong luck session for " + profile.uuid);
        }
        var inventory = new InventoryDelta();
        // Legacy singletons receive a UID on the raid copy after the crash snapshot is taken.
        inventory.brought.addAll(startingIds);
        inventory.visit(deployed.loadout.values(), false);
        inventory.visit(deployed.secure, false);
        inventory.visit(profile.loadout.values(), true);
        inventory.visit(profile.secure, true);
        inventory.visit(profile.mailbox.subList(oldMail, profile.mailbox.size()), true);
        var line = new Profile.LuckRaid();
        line.raid = raid;
        line.tier = tier;
        line.time = now;
        long net = Math.subtractExact(inventory.net, fromSquad) - deployed.entryFee - deployed.premium - exitFee;
        line.net = inventory.afterInsurance(net, activeClaims);
        line.red = extracted && inventory.red;
        line.kills = deployed.stats.getOrDefault("kills", 0L).intValue();
        line.deaths = extracted ? 0 : 1;
        line.coop = deployed.stats.getOrDefault("revives", 0L).intValue() + (extracted ? alongside : 0);
        // A previous raid may close or have a claim revoked while this detached seat is live.
        var next = copy(working, profile.luck);
        next.boostRaids = profile.luck.boostRaids;
        rules.credit(next, profile.luck.quota - openingQuota);
        var pending = new Profile.PendingLuck();
        pending.beforeInsurance = net;
        pending.squadOpen = squadOpen;
        for (var claim : activeClaims) {
            if (claim.item.uid != null && raid.equals(claim.waitingFor)) {
                pending.returns.put(claim.item.uid, Math.max(0, catalog.gearValue(claim.item)));
            }
        }
        Set<String> transferable = new HashSet<>();
        for (var item : remains) if (item.uid != null) transferable.add(item.uid);
        rules.decay(next, now);
        for (Payout payout : payouts) {
            if (payout.source.startsWith("boost-") || inventory.kept.contains(payout.uid)) continue;
            long refund = rules.refund(payout.value);
            if (transferable.contains(payout.uid)) {
                pending.refunds.put(payout.uid, refund);
                continue;
            }
            rules.credit(next, refund);
            LOG.info("[luck] player={} raid={} unkept={} source={} refund={}", player, raid, payout.uid, payout.source, refund);
        }
        if (squadOpen || !pending.returns.isEmpty() || !pending.refunds.isEmpty()) {
            line.pending = pending;
            line.open = true;
        }
        int seconds = (int) Math.clamp((tick - startTick) / 20, 0, Integer.MAX_VALUE);
        rules.finish(next, line, catalog.shift(tier), seconds, searches, boosted, catalog.jackpots(), foundJackpots);
        granted = working.boostRaids <= 1 && next.boostRaids > 0 ? next.boostRaids : 0;
        return next;
    }

    private final class InventoryDelta {
        private final Set<String> brought = new HashSet<>();
        private final Set<String> kept = new HashSet<>();
        // Original Paper profiles and natural non-stackable drops can lack an instance ID.
        private final Map<String, Integer> untagged = new HashMap<>();
        private long net;
        private boolean red;

        // Like Paper's closeRaid, credit only actual returned value, before computing income
        // and compensation. A return cannot create a profit, a red find or a carried award.
        long afterInsurance(long loss, Collection<Profile.Claim> activeClaims) {
            if (loss >= 0 || activeClaims.isEmpty()) return loss;
            Set<String> counted = new HashSet<>(kept);
            Set<ItemRecord> untaggedReturns = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            for (Profile.Claim claim : activeClaims) {
                if (claim == null || claim.item == null) continue;
                ItemRecord item = claim.item;
                if (item.uid == null ? !untaggedReturns.add(item) : !counted.add(item.uid)) continue;
                // The insurance policy strips packed contents and separates insured children.
                loss = Math.min(0, loss + Math.max(0, catalog.gearValue(item)));
                if (loss == 0) break;
            }
            return loss;
        }

        void visit(Collection<ItemRecord> records, boolean out) {
            for (ItemRecord item : records) {
                // The shared rank/insurance appraisal already includes packed contents. Only
                // identity tracking must recurse here, or nested items would be priced twice.
                long value = catalog.gearValue(item);
                net = out ? Math.addExact(net, value) : Math.subtractExact(net, value);
                track(item, out);
            }
        }

        private void track(ItemRecord item, boolean out) {
            if (item.isTest()) return;
            if (item.uid != null) (out ? kept : brought).add(item.uid);
            if (catalog.countsAs(item, Rarity.RED)) {
                if (item.uid == null) {
                    if (untagged.merge(item.id, out ? -1 : 1, Integer::sum) < 0) red = true;
                } else if (out && !brought.contains(item.uid)) red = true;
            }
            if (item.contents != null) for (var child : item.contents) track(child, out);
        }
    }

    // Compensation marks historical lines. Never mutate any object still owned by the old save.
    private static Profile.Luck copy(Profile.Luck old) {
        return copy(old, old);
    }

    private static Profile.Luck copy(Profile.Luck old, Profile.Luck history) {
        Profile.Luck next = new Profile.Luck();
        next.extraJson = old.extraJson;
        next.pity.putAll(old.pity);
        next.jackpots.putAll(old.jackpots);
        next.quota = old.quota;
        next.quotaAt = old.quotaAt;
        next.playedAt = old.playedAt;
        next.boostRaids = old.boostRaids;
        for (var entry : history.raids) {
            var line = new Profile.LuckRaid();
            line.extraJson = entry.extraJson;
            line.raid = entry.raid;
            line.time = entry.time;
            line.tier = entry.tier;
            line.net = entry.net;
            line.open = entry.open;
            line.pending = entry.pending == null ? null : entry.pending.copy();
            line.compensated = entry.compensated;
            line.kills = entry.kills;
            line.deaths = entry.deaths;
            line.coop = entry.coop;
            line.red = entry.red;
            line.qualified = entry.qualified;
            next.raids.add(line);
        }
        return next;
    }
}
