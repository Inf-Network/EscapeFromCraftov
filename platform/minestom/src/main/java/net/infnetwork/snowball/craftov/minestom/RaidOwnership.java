package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Match-local deployment identities and counts. A new seat never replaces another raid's history. */
final class RaidOwnership {
    private final LootCatalog catalog;
    private final Map<String, UUID> refundable = new HashMap<>();
    private final Map<UUID, Inventory> starts = new HashMap<>();
    private final Map<UUID, Inventory> losses = new HashMap<>();

    RaidOwnership(LootCatalog catalog) { this.catalog = catalog; }

    void begin(UUID player, Cargo bag) {
        var start = new Inventory();
        List<ItemRecord> gear = new ArrayList<>(bag.secure());
        for (int slot = 0; slot <= Cargo.HEAD; slot++) {
            var item = bag.at(slot);
            if (item != null) gear.add(item);
        }
        for (var item : gear) start.visit(item, true, Set.of());
        starts.put(player, start);
    }

    /** Only a committed loss can be looted. Keep the secure items out of the missing counts. */
    void lost(UUID player, List<ItemRecord> secure) {
        var kept = new Inventory();
        for (var item : secure) kept.visit(item, false, Set.of());
        losses.put(player, kept);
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

    long handed(UUID player, Profile p, int oldMail) {
        if (losses.isEmpty()) return 0;
        Set<String> foreign = new HashSet<>();
        Map<String, Long> missing = new HashMap<>();
        losses.forEach((owner, kept) -> {
            var start = starts.get(owner);
            if (owner.equals(player) || start == null) return;
            foreign.addAll(start.ids);
            start.counts.forEach((id, amount) -> missing.merge(id,
                    Math.max(0L, amount - kept.counts.getOrDefault(id, 0L)), Math::addExact));
        });
        var out = new Inventory();
        for (var item : p.loadout.values()) out.visit(item, false, foreign);
        for (var item : p.secure) out.visit(item, false, foreign);
        for (var item : p.mailbox.subList(oldMail, p.mailbox.size())) out.visit(item, false, foreign);
        long total = out.singles;
        var own = starts.get(player);
        for (var entry : out.counts.entrySet()) {
            String id = entry.getKey();
            long count = entry.getValue();
            long excess = count - (own == null ? 0L : own.counts.getOrDefault(id, 0L));
            long given = Math.min(excess, missing.getOrDefault(id, 0L));
            if (given > 0) total = Math.addExact(total, Math.multiplyExact(out.values.get(id), given) / count);
        }
        return total;
    }

    private final class Inventory {
        final Set<String> ids = new HashSet<>();
        final Map<String, Long> counts = new HashMap<>(), values = new HashMap<>();
        long singles;

        void visit(ItemRecord item, boolean tag, Set<String> foreign) {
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
            if (!stack && item.uid != null && foreign.contains(item.uid)) {
                singles = Math.addExact(singles, value);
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
