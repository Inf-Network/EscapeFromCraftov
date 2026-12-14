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

/** A committed loss can change hands repeatedly. Only items actually kept cancel a return. */
final class Salvage {
    private Salvage() {}

    static List<ItemRecord> remains(LootCatalog catalog, Cargo bag, UUID owner, String raid, List<Profile.Claim> pending) {
        Set<String> covered = new HashSet<>();
        for (var claim : pending) covered.add(claim.item.uid);
        List<ItemRecord> result = new ArrayList<>();
        String mark = owner + ":" + raid;
        for (int slot = 0; slot <= Cargo.HEAD; slot++) {
            var item = bag.at(slot);
            if (item != null && slot != Cargo.KNIFE && slot != Cargo.TERMINAL) {
                drop(catalog, item, mark, covered, result);
            }
        }
        return List.copyOf(result);
    }

    private static void drop(LootCatalog catalog, ItemRecord source, String mark, Set<String> covered,
                             List<ItemRecord> out) {
        if (source.isTest() || catalog.category(source.id) == LootCatalog.Category.MELEE) return;
        // Carriers are searchable as separate cells, just as if still worn. A previous
        // owner's return ticket must follow the item through a second player's loss.
        var item = source.copy();
        item.contents = null;
        if (mark.equals(item.insured) && !covered.contains(item.uid)) item.uninsure();
        if (catalog.known(item.id) && item.amount > 0) out.add(item);
        if (source.hasContents()) for (var child : source.contents) drop(catalog, child, mark, covered, out);
    }

    static Map<UUID, Set<String>> recovered(Cargo bag, UUID player, String raid, boolean extracted) {
        var result = new HashMap<UUID, Set<String>>();
        for (var item : bag.secure()) collect(item, player, raid, result);
        if (extracted) {
            for (int slot = 0; slot <= Cargo.HEAD; slot++) {
                var item = bag.at(slot);
                if (item != null) collect(item, player, raid, result);
            }
            for (var item : bag.mailbox()) collect(item, player, raid, result);
        }
        return result;
    }

    private static void collect(ItemRecord item, UUID player, String raid, Map<UUID, Set<String>> result) {
        if (item.isTest()) return;
        if (item.insured != null) {
            int delimiter = item.insured.indexOf(':');
            if (delimiter < 0 || !raid.equals(item.insured.substring(delimiter + 1))) {
                throw new IllegalStateException("Invalid recovery origin");
            }
            var owner = UUID.fromString(item.insured.substring(0, delimiter));
            if (!owner.equals(player) && (item.uid == null || !result.computeIfAbsent(owner, k -> new HashSet<>()).add(item.uid))) {
                throw new IllegalStateException("Missing or duplicate recovery identity");
            }
        }
        if (item.hasContents()) for (var child : item.contents) collect(child, player, raid, result);
    }
}
