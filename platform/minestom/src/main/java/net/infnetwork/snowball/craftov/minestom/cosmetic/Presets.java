package net.infnetwork.snowball.craftov.minestom.cosmetic;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.profile.Profile.Preset;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;

/** A preset is a shopping list, never an inventory snapshot that can be restored for free. */
public final class Presets {
    public static final int MAX = 5;
    private final LootCatalog catalog;
    private final Trader trader;

    public Presets(LootCatalog catalog, Trader trader) {
        this.catalog = catalog;
        this.trader = trader;
    }

    private static boolean valid(int slot) {
        return slot >= 0 && slot <= Cargo.HEAD && slot != Cargo.KNIFE && slot != Cargo.TERMINAL;
    }

    public Result capture(Profile p, int index) {
        if (index < 0 || index >= MAX || index > p.presets.size()) return new Result(false, "方案位置无效。");
        boolean newEntry = index == p.presets.size();
        var preset = new Preset("方案 " + (index + 1));
        if (!newEntry) {
            var old = p.presets.get(index);
            preset.name = old.name;
            preset.extraJson = old.extraJson;
        }
        p.loadout.forEach((slot, item) -> {
            if (!valid(slot) || item.isTest() || catalog.category(item.id) == LootCatalog.Category.MELEE) return;
            preset.slots.put(slot, item.id);
            preset.amounts.put(slot, item.amount);
        });
        if (newEntry) p.presets.add(preset);
        else p.presets.set(index, preset);
        return new Result(true, (newEntry ? "已保存当前配装" : "已覆盖配装方案") + " · " + preset.name);
    }

    public Result delete(Profile p, int index) {
        if (index < 0 || index >= Math.min(MAX, p.presets.size())) return new Result(false, "方案不存在。");
        return new Result(true, "已删除配装方案 · " + p.presets.remove(index).name);
    }

    private int count(Preset preset, int slot, String id) {
        Integer amount = preset.amounts.getOrDefault(slot, 1);
        return amount == null ? 0 : Math.clamp(amount, 0, catalog.stack(id));
    }

    public long estimate(Preset preset) {
        long total = 0;
        for (var entry : preset.slots.entrySet()) {
            String id = entry.getValue();
            if (valid(entry.getKey()) && id != null && catalog.shop().contains(id)) {
                total = Math.addExact(total, trader.cost(id, count(preset, entry.getKey(), id)));
            }
        }
        return total;
    }

    public Result apply(Profile p, int index) {
        if (index < 0 || index >= Math.min(MAX, p.presets.size())) return new Result(false, "方案不存在。");
        Preset preset = p.presets.get(index);
        var reserve = new ArrayList<>(p.stash);
        reserve.addAll(new TreeMap<>(p.loadout).values());
        if (reserve.stream().mapToLong(ItemRecord::footprint).sum() > p.stashCapacity) {
            return new Result(false, "仓库空间不足，无法暂存当前装备。");
        }
        var bag = new Cargo(catalog, new Profile(), false);
        var missing = new ArrayList<String>();
        long spent = 0;
        // A container must unlock its cells before a request for one can consume stock or money.
        var slots = new ArrayList<>(preset.slots.keySet());
        slots.sort(Comparator.<Integer>comparingInt(slot -> slot >= Cargo.PACK ? 0 : 1).thenComparingInt(i -> i));
        for (int slot : slots) {
            String id = preset.slots.get(slot);
            if (!valid(slot) || id == null || catalog.category(id) == LootCatalog.Category.MELEE) continue;
            int want = count(preset, slot, id);
            if (!catalog.known(id) || want < 1 || !bag.unlocked(slot)) {
                missing.add(catalog.name(id));
                continue;
            }
            int found = first(reserve, id);
            if (found >= 0) {
                ItemRecord source = reserve.get(found);
                var part = source.copy();
                part.amount = Math.min(source.amount, want);
                // Never duplicate a unique instance id by splitting a malformed legacy stack.
                if ((part.amount != source.amount && source.uid != null) || !bag.placePreset(slot, part)) {
                    missing.add(catalog.name(id));
                    continue;
                }
                if (source.amount == part.amount) reserve.remove(found);
                else {
                    // A draft may share untouched records with the live stash until the write commits.
                    var rest = source.copy();
                    rest.amount -= part.amount;
                    reserve.set(found, rest);
                }
            } else {
                long cost = trader.cost(id, want);
                if (!catalog.shop().contains(id) || cost <= 0 || p.money < spent || p.money - spent < cost
                        || !bag.placePreset(slot, catalog.create(id, want))) missing.add(catalog.name(id));
                else spent = Math.addExact(spent, cost);
            }
        }
        var next = new TreeMap<Integer, ItemRecord>();
        for (int slot = 0; slot <= Cargo.HEAD; slot++) if (bag.at(slot) != null) next.put(slot, bag.at(slot));
        p.stash = reserve;
        p.loadout = next;
        p.money -= spent;
        return new Result(true, "已按方案 " + preset.name + " 完成配装 · 购买花费 " + Trader.money(spent)
                + (missing.isEmpty() ? "" : "\n没有放上：" + String.join("、", missing)));
    }

    private static int first(List<ItemRecord> items, String id) {
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            if (id.equals(item.id) && !item.hasContents() && !item.isTest() && item.amount > 0) return i;
        }
        return -1;
    }
}
