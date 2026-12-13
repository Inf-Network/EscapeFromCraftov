package net.infnetwork.snowball.craftov.minestom.rewards;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Discoveries come only from what survived a successful extraction, including new overflow. */
public final class CollectionBook {
    public static final List<Long> REWARDS = List.of(100_000L, 300_000L, 800_000L, 2_000_000L);
    private final LootCatalog catalog;
    private final List<String> ids;

    public CollectionBook(LootCatalog catalog) {
        this.catalog = catalog;
        ids = ((Map<?, ?>) ContentTables.ITEMS.get("items")).keySet().stream().map(Object::toString)
                .filter(id -> catalog.category(id) == LootCatalog.Category.COLLECTIBLE).toList();
    }

    public List<String> ids() { return ids; }

    public int percent(Profile p) {
        return ids.isEmpty() ? 0 : (int) (ids.stream().filter(p.collected::contains).count() * 100 / ids.size());
    }

    public List<String> register(Profile p, int previousMailboxSize, List<String> messages) {
        var fresh = new ArrayList<String>();
        collect(p, p.loadout.values(), fresh);
        collect(p, p.secure, fresh);
        collect(p, p.mailbox.subList(previousMailboxSize, p.mailbox.size()), fresh);
        if (fresh.isEmpty()) return List.of();
        int percent = percent(p);
        for (int i = 0; i < REWARDS.size(); i++) {
            int threshold = (i + 1) * 25;
            if (percent >= threshold && p.collectionRewards.add(threshold)) {
                p.money = Math.addExact(p.money, REWARDS.get(i));
                messages.add("收藏室完成度达到 " + threshold + "% · 奖励 ◈" + REWARDS.get(i));
            }
        }
        return List.copyOf(fresh);
    }

    private void collect(Profile p, Iterable<ItemRecord> items, List<String> fresh) {
        for (ItemRecord item : items) {
            if (item.isTest()) continue;
            if (ids.contains(item.id) && p.collected.add(item.id)) fresh.add(catalog.name(item.id));
            if (item.hasContents()) collect(p, item.contents, fresh);
        }
    }
}
