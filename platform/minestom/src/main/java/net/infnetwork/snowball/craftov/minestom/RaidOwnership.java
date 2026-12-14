package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Match-local deployment identities and counts. A new seat never replaces another raid's history. */
final class RaidOwnership {
    private final LootCatalog catalog;
    private final Map<String, UUID> refundable = new HashMap<>();
    private final Map<UUID, Inventory> starts = new HashMap<>();
    private final Map<UUID, Integer> squads = new HashMap<>();
    private final Map<String, UUID> original = new HashMap<>();
    private final Map<UUID, Map<String, Long>> remaining = new LinkedHashMap<>();
    private final Set<UUID> awaitingSquad = new HashSet<>();

    RaidOwnership(LootCatalog catalog) { this.catalog = catalog; }

    void begin(UUID player, Cargo bag, int squad) {
        if (squad > 0) squads.put(player, squad);
        var start = new Inventory();
        List<ItemRecord> gear = new ArrayList<>(bag.secure());
        for (int slot = 0; slot <= Cargo.HEAD; slot++) {
            var item = bag.at(slot);
            if (item != null) gear.add(item);
        }
        for (var item : gear) start.visit(item, true, Map.of());
        starts.put(player, start);
    }

    /** Only the published contents can change hands. Missing gear may have been consumed. */
    void lost(UUID player, List<ItemRecord> secure, List<ItemRecord> remains, boolean squadOpen) {
        var start = starts.get(player);
        if (start == null || remains.isEmpty()) return;
        var dropped = new Inventory();
        for (var item : remains) dropped.visit(item, false, Map.of());
        var kept = new Inventory();
        for (var item : secure) kept.visit(item, false, Map.of());
        for (String uid : start.ids) {
            if (dropped.ids.contains(uid) && !kept.ids.contains(uid)) original.put(uid, player);
        }
        var missing = new HashMap<String, Long>();
        start.counts.forEach((id, count) -> {
            long amount = Math.min(count - kept.counts.getOrDefault(id, 0L), dropped.counts.getOrDefault(id, 0L));
            if (amount > 0) missing.put(id, amount);
        });
        remaining.put(player, missing);
        if (squadOpen) awaitingSquad.add(player);
    }

    boolean hasSquad(UUID player) {
        return squads.containsKey(player) && squads.keySet().stream().anyMatch(other ->
                !player.equals(other) && squads.get(player).equals(squads.get(other)));
    }

    Set<String> brought(UUID player) {
        var start = starts.get(player);
        return start == null ? Set.of() : Set.copyOf(start.ids);
    }

    void register(UUID player, Profile.PendingLuck pending) {
        for (String uid : pending.refunds.keySet()) refundable.put(uid, player);
    }

    /** Only the final retained inventory settles a previous player's award, including secure
     * items on a later death. A pickup, an intermediate body or an aborted raid never does. */
    Map<UUID, Set<String>> kept(Profile p, int oldMail) {
        if (refundable.isEmpty()) return Map.of();
        Map<UUID, Set<String>> byOwner = new HashMap<>();
        for (var item : p.loadout.values()) kept(item, byOwner);
        for (var item : p.secure) kept(item, byOwner);
        for (var item : p.mailbox.subList(oldMail, p.mailbox.size())) kept(item, byOwner);
        return byOwner;
    }

    private void kept(ItemRecord item, Map<UUID, Set<String>> byOwner) {
        if (item.isTest()) return;
        UUID owner = refundable.get(item.uid);
        if (owner != null) byOwner.computeIfAbsent(owner, k -> new HashSet<>()).add(item.uid);
        if (item.contents != null) for (var child : item.contents) kept(child, byOwner);
    }

    /** Reserve quantities before enqueueing the write. A second settlement in the same tick
     * sees only the remainder. A failed transaction releases exactly its own allocation. */
    final class Allocation {
        private final UUID player;
        private final Map<UUID, Map<String, Long>> reserved = new HashMap<>();
        private final Map<UUID, Long> squad = new HashMap<>();
        private long total;
        private long fromSquad;

        Allocation(UUID player) { this.player = player; }

        private void charge(UUID owner, long value) {
            total = Math.addExact(total, value);
            if (value > 0 && awaitingSquad.contains(owner) && squads.get(owner).equals(squads.get(player))) {
                squad.merge(owner, value, Math::addExact);
                fromSquad = Math.addExact(fromSquad, value);
            }
        }

        long handed(Profile p, int oldMail) {
            if (remaining.isEmpty()) return 0;
            var out = new Inventory();
            for (var item : p.loadout.values()) out.visit(item, false, original);
            for (var item : p.secure) out.visit(item, false, original);
            for (var item : p.mailbox.subList(oldMail, p.mailbox.size())) out.visit(item, false, original);
            out.singles.forEach(this::charge);
            var own = starts.get(player);
            out.counts.forEach((id, count) -> {
                long excess = count - (own == null ? 0 : own.counts.getOrDefault(id, 0L));
                if (excess <= 0) return;
                long assigned = 0, charged = 0;
                for (var entry : remaining.entrySet()) {
                    UUID owner = entry.getKey();
                    if (owner.equals(player)) continue;
                    long available = entry.getValue().getOrDefault(id, 0L);
                    long units = Math.min(excess - assigned, available);
                    if (units <= 0) continue;
                    reserved.computeIfAbsent(owner, ignored -> new HashMap<>()).put(id, units);
                    entry.getValue().put(id, available - units);
                    assigned += units;
                    // Cumulative rounding preserves the exact total across several donors.
                    long value = Math.multiplyExact(out.values.get(id), assigned) / count;
                    charge(owner, value - charged);
                    charged = value;
                    if (assigned == excess) break;
                }
            });
            return total;
        }

        long fromSquad() { return fromSquad; }
        Map<UUID, Long> credits() { return Map.copyOf(squad); }

        void release() {
            reserved.forEach((owner, counts) -> counts.forEach((id, amount) ->
                    remaining.get(owner).merge(id, amount, Math::addExact)));
            reserved.clear();
        }
    }

    private final class Inventory {
        final Set<String> ids = new HashSet<>();
        final Map<String, Long> counts = new HashMap<>(), values = new HashMap<>();
        final Map<UUID, Long> singles = new HashMap<>();

        void visit(ItemRecord item, boolean tag, Map<String, UUID> foreign) {
            if (item.isTest() || !catalog.known(item.id)) return;
            boolean stack = catalog.stack(item.id) > 1;
            if (tag && !stack && item.uid == null) item.uid = UUID.randomUUID().toString();
            if (item.uid != null) ids.add(item.uid);
            long value = catalog.gearValue(item);
            if (item.contents != null) for (var child : item.contents) {
                value = Math.subtractExact(value, catalog.gearValue(child));
                visit(child, tag, foreign);
            }
            // A tagged stack still participates in the quantity rule, never in both buckets.
            if (!stack && item.uid != null && foreign.containsKey(item.uid)) {
                singles.merge(foreign.get(item.uid), value, Math::addExact);
                return;
            }
            if (stack) count(item.id, item.amount, value);
            if (item.ammo != null && item.ammo > 0 && item.ammoType != null) {
                count(item.ammoType, item.ammo, Math.multiplyExact(catalog.value(item.ammoType), item.ammo));
            }
        }

        void count(String id, long quantity, long value) {
            counts.merge(id, quantity, Math::addExact);
            values.merge(id, value, Math::addExact);
        }
    }
}
