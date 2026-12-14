package net.infnetwork.snowball.craftov.minestom.cosmetic;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.profile.Profile.Preset;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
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
            if (valid(entry.getKey()) && id != null && trader.sells(id)) {
                total = Math.addExact(total, trader.cost(id, count(preset, entry.getKey(), id)));
            }
        }
        return total;
    }

    /** The page and the committed receipt use the same stock allocation and price checks. */
    public record Preview(long cost, List<String> shortages) {
        public Preview { shortages = List.copyOf(shortages); }
    }

    private record Layout(Preview preview, List<ItemRecord> reserve, Map<Integer, ItemRecord> loadout) {}

    public Preview preview(Profile p, int index) {
        return plan(p, index).preview();
    }

    public Result apply(Profile p, int index) {
        return apply(p, index, null);
    }

    public Result apply(Profile p, int index, @Nullable Preview expected) {
        Layout layout = plan(p, index);
        Preview quote = layout.preview();
        if (expected != null && !quote.equals(expected)) return new Result(false, "配装费用或缺额已变化，请重新查看方案。");
        boolean complete = quote.shortages().isEmpty();
        if (!complete && layout.loadout().isEmpty()) {
            return new Result(false, "未配装，原装备和余额不变。\n" + String.join("\n", quote.shortages()));
        }
        p.stash = layout.reserve();
        p.loadout = layout.loadout();
        p.money -= quote.cost();
        String summary = (complete ? "完成配装" : "部分配装") + " · " + p.presets.get(index).name
                + " · 购买花费 " + Trader.money(quote.cost());
        return new Result(true, complete ? summary : summary + "\n" + String.join("\n", quote.shortages()));
    }

    private static Layout refused(String reason) {
        return new Layout(new Preview(0, List.of(reason)), List.of(), Map.of());
    }

    private Layout plan(Profile p, int index) {
        if (index < 0 || index >= Math.min(MAX, p.presets.size())) return refused("方案不存在。");
        Preset preset = p.presets.get(index);
        var reserve = new ArrayList<>(p.stash);
        reserve.addAll(new TreeMap<>(p.loadout).values());
        if (reserve.stream().mapToLong(ItemRecord::footprint).sum() > p.stashCapacity) {
            return refused("仓库空间不足，无法暂存当前装备。");
        }
        var bag = new Cargo(catalog, new Profile(), false);
        var missing = new ArrayList<String>();
        long spent = 0;
        // Equip containers before checking the cells they unlock.
        var slots = new ArrayList<>(preset.slots.keySet());
        slots.sort(Comparator.<Integer>comparingInt(slot -> slot >= Cargo.PACK ? 0 : 1).thenComparingInt(i -> i));
        for (int slot : slots) {
            String id = preset.slots.get(slot);
            if (!valid(slot) || id == null || catalog.category(id) == LootCatalog.Category.MELEE) continue;
            int want = count(preset, slot, id);
            if (want < 1) {
                missing.add(catalog.name(id) + "（方案数量无效）");
                continue;
            }
            int requested = preset.amounts.getOrDefault(slot, 1);
            Fill fill = fill(bag, reserve, slot, id, want, p.money - spent);
            spent = Math.addExact(spent, fill.cost());
            if (fill.amount() < requested) {
                String reason = fill.amount() == want ? "单格最多 " + want + " 份" : fill.reason();
                missing.add(catalog.name(id) + " " + fill.amount() + "/" + requested
                        + "，还缺 " + (requested - fill.amount()) + " 份（" + reason + "）");
            }
        }
        var next = new TreeMap<Integer, ItemRecord>();
        for (int slot = 0; slot <= Cargo.HEAD; slot++) if (bag.at(slot) != null) next.put(slot, bag.at(slot));
        return new Layout(new Preview(spent, missing), reserve, next);
    }

    private record Fill(int amount, long cost, String reason) {
        static Fill skipped(String reason) { return new Fill(0, 0, reason); }
    }

    private Fill fill(Cargo bag, List<ItemRecord> reserve, int slot, String id, int want, long available) {
        if (!catalog.known(id)) return Fill.skipped("物品已不在物品表中");
        if (!bag.unlocked(slot)) return Fill.skipped(slot < 18 ? "胸挂格未解锁" : "背包格未解锁");
        int found = first(reserve, id);
        if (found < 0) {
            if (!trader.sells(id)) return Fill.skipped("无可用库存，商人不出售");
            long cost = trader.cost(id, want);
            if (cost <= 0) return Fill.skipped("商人价格无效");
            if (available < cost) return Fill.skipped("块币不足，需要 " + Trader.money(cost));
            if (!bag.placePreset(slot, catalog.create(id, want))) return Fill.skipped("没有合适的空位");
            return new Fill(want, cost, "");
        }

        // Paper takes one stack per slot. Never silently buy a remainder or merge
        // a second record with a different condition, kit flag or opaque data.
        ItemRecord source = reserve.get(found);
        var part = source.copy();
        part.amount = Math.min(source.amount, want);
        if (part.amount != source.amount && source.uid != null) return Fill.skipped("带唯一标识的物品不能拆分");
        if (!bag.placePreset(slot, part)) return Fill.skipped("没有合适的空位");
        if (source.amount == part.amount) reserve.remove(found);
        else {
            var rest = source.copy();
            rest.amount -= part.amount;
            reserve.set(found, rest);
        }
        if (part.amount == want) return new Fill(want, 0, "");
        return new Fill(part.amount, 0, trader.sells(id) ? "首组库存不足，未自动补购差额" : "首组库存不足，商人不出售");
    }

    private static int first(List<ItemRecord> items, String id) {
        for (int i = 0; i < items.size(); i++) {
            var item = items.get(i);
            if (id.equals(item.id) && !item.hasContents() && !item.isTest() && item.amount > 0) return i;
        }
        return -1;
    }
}
