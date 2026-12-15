package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A single open stash. Sorting only changes the visible indices, never the order on disk. */
final class StashActions {
    enum Sort {
        STORED("入库顺序"), VALUE("价值"), RARITY("品质"), CATEGORY("类别"), NEWEST("最新");
        final String label;
        Sort(String label) { this.label = label; }
    }

    private static final List<String> QUALITY = List.of("WHITE", "GREEN", "BLUE", "PURPLE", "GOLD", "RED");
    // Include transient extraJson at every depth when comparing the two inventory copies.
    private static final Gson SNAPSHOT = new GsonBuilder().excludeFieldsWithModifiers(Modifier.STATIC).create();
    static final int CONFIRM_TICKS = confirmTicks();
    private final Set<ItemRecord> selected = Collections.newSetFromMap(new IdentityHashMap<>());
    private final LootCatalog catalog;
    private final Trader trader;
    private Sort sort = Sort.STORED;
    private boolean selecting;
    private @Nullable Quote armed;

    StashActions(LootCatalog catalog, Trader trader) {
        this.catalog = catalog;
        this.trader = trader;
    }

    private static int confirmTicks() {
        var config = (Map<?, ?>) ContentTables.CONFIG.get("stash");
        double seconds = config != null && config.get("sell-confirm-seconds") instanceof Number n ? n.doubleValue() : 5;
        return Math.clamp(Math.round(seconds * 20), 20, Integer.MAX_VALUE);
    }

    String label() { return sort.label; }
    boolean selecting() { return selecting; }
    boolean picked(ItemRecord item) { return selected.contains(item); }
    int count() { return selected.size(); }
    @Nullable Quote armed() { return armed; }
    void cancel() { armed = null; }
    void cycle() { sort = sort == Sort.NEWEST ? Sort.VALUE : Sort.values()[sort.ordinal() + 1]; }
    void mode(boolean clear) {
        if (clear) {
            selected.clear();
            cancel();
        } else selecting = !selecting;
    }

    void toggle(ItemRecord item) {
        cancel();
        if (!selected.remove(item)) selected.add(item);
    }

    void changed(List<ItemRecord> records) {
        cancel();
        // Deposits and swaps can replace a previously selected stack by a merged copy.
        selected.retainAll(records);
    }

    // A committed carrier edit rebuilds the lobby records. Removal shifts later entries
    // by one, and any displaced carrier is appended. Never select that replacement.
    void rebind(List<ItemRecord> before, List<ItemRecord> after, int removed) {
        var retained = new ArrayList<ItemRecord>();
        for (int i = 0; i < before.size(); i++) {
            if (i == removed || !picked(before.get(i))) continue;
            int next = removed >= 0 && i > removed ? i - 1 : i;
            if (next < after.size() && SNAPSHOT.toJsonTree(before.get(i)).equals(SNAPSHOT.toJsonTree(after.get(next)))) {
                retained.add(after.get(next));
            }
        }
        selected.clear();
        selected.addAll(retained);
    }

    record Appraisal(String compact, String exact) {}

    /** Paper appraises the stash before filtering. The catalog already visits packed contents,
     * and neither the trader's kit discount nor deployment eligibility applies here. */
    Appraisal appraise(List<ItemRecord> records) {
        long total = 0;
        try {
            for (var item : records) total = Math.addExact(total, catalog.carriedValue(item));
        } catch (ArithmeticException overflow) {
            return new Appraisal("估价超限", "超出显示范围");
        }
        return new Appraisal(RankPanel.shortMoney(total), Trader.money(total));
    }

    void sort(List<Integer> indices, List<ItemRecord> records) {
        Comparator<Integer> value = Comparator.<Integer>comparingLong(i -> value(records.get(i))).reversed();
        Comparator<Integer> rarity = Comparator.<Integer>comparingInt(i -> QUALITY.indexOf(catalog.quality(records.get(i).id))).reversed();
        Comparator<Integer> category = Comparator.comparingInt(i -> {
            String id = records.get(i).id;
            return catalog.known(id) ? catalog.category(id).ordinal() : Integer.MAX_VALUE;
        });
        switch (sort) {
            case STORED -> { }
            case VALUE -> indices.sort(value);
            case RARITY -> indices.sort(rarity.thenComparing(value));
            case CATEGORY -> indices.sort(category.thenComparing(rarity).thenComparing(value));
            case NEWEST -> Collections.reverse(indices);
        }
    }

    private long value(ItemRecord item) {
        try { return catalog.gearValue(item); }
        catch (ArithmeticException invalid) { return 0; }
    }

    private boolean valid(ItemRecord item) {
        if (item == null || item.id == null || !catalog.known(item.id) || item.amount < 1 || item.isTest()
                || catalog.category(item.id) == LootCatalog.Category.MELEE || item.insured != null || item.insuredAs != null
                || item.dura != null && !Double.isFinite(item.dura)
                || item.ammo != null && (item.ammo < 0 || item.ammo > 0 && item.ammoType == null)
                || item.ammoType != null && !catalog.known(item.ammoType)
                || item.optic != null && !catalog.known(item.optic)) return false;
        // Legacy records can carry value-bearing fields from a different item definition.
        // Reject the whole quote before multiplying an extra value across split stacks.
        if (item.amount > catalog.stack(item.id)) return false;
        if (item.contents != null && !item.contents.isEmpty() && catalog.slots(item.id) <= 0) return false;
        if (item.ammo != null || item.ammoType != null || item.optic != null || item.attach != null && !item.attach.isEmpty()) {
            if (item.amount != 1 || catalog.category(item.id) != LootCatalog.Category.WEAPON) return false;
            if (item.ammoType != null && catalog.category(item.ammoType) != LootCatalog.Category.AMMO) return false;
            if (item.optic != null && catalog.category(item.optic) != LootCatalog.Category.ATTACHMENT) return false;
            if (item.attach != null) for (String part : item.attach.values()) {
                if (part == null || catalog.category(part) != LootCatalog.Category.ATTACHMENT) return false;
            }
        }
        if (item.contents != null) for (var child : item.contents) if (!valid(child)) return false;
        return true;
    }

    long price(ItemRecord item) {
        try { return valid(item) ? trader.quote(item) : 0; }
        catch (ArithmeticException invalid) { return 0; }
    }

    long total() {
        long total = 0;
        for (var item : selected) {
            long price = price(item);
            if (price <= 0 || total > Long.MAX_VALUE - price) return 0;
            total += price;
        }
        return total;
    }

    private record Line(int index, ItemRecord displayed, ItemRecord original, JsonElement snapshot, long price) {}
    record Quote(Profile owner, List<ItemRecord> stash, List<Line> lines, long total) {}

    /** Freeze the actual trees, not just the amount. Equal-priced stacks can have different owners or IDs. */
    @Nullable Quote arm(Profile owner, List<ItemRecord> records) {
        cancel();
        long total = total();
        if (total <= 0 || records.size() != owner.stash.size()) return null;
        var lines = new ArrayList<Line>();
        for (int index = 0; index < records.size(); index++) {
            var shown = records.get(index);
            if (!picked(shown)) continue;
            var original = owner.stash.get(index);
            var snapshot = SNAPSHOT.toJsonTree(shown);
            if (!valid(original) || !snapshot.equals(SNAPSHOT.toJsonTree(original))) return null;
            lines.add(new Line(index, shown, original, snapshot, price(shown)));
        }
        if (lines.size() != count()) return null;
        return armed = new Quote(owner, owner.stash, List.copyOf(lines), total);
    }

    /** Consume the confirmation before building the disposable Trade draft. */
    @Nullable Trade confirm(Profile owner, List<ItemRecord> records) {
        Quote offer = armed;
        cancel();
        if (offer == null || offer.owner != owner || offer.stash != owner.stash || owner.activeRaid != null
                || owner.deployment != null || records.size() != owner.stash.size() || offer.lines.size() != count()) return null;
        for (var line : offer.lines) {
            if (line.index >= records.size() || records.get(line.index) != line.displayed || !picked(line.displayed)
                    || owner.stash.get(line.index) != line.original || price(line.original) != line.price
                    || price(line.displayed) != line.price || !line.snapshot.equals(SNAPSHOT.toJsonTree(line.displayed))
                    || !line.snapshot.equals(SNAPSHOT.toJsonTree(line.original))) return null;
        }
        return new Trade(owner, draft -> {
            draft.money = Math.addExact(draft.money, offer.total);
            draft.stats.put("sold_value", Math.addExact(draft.stat("sold_value"), offer.total));
            for (var line : offer.lines.reversed()) draft.stash.remove(line.index);
            return new Trader.Result(true, "已出售 " + offer.lines.size() + " 件，获得 " + Trader.money(offer.total));
        });
    }
}
