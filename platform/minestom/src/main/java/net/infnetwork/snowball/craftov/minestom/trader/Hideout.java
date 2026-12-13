package net.infnetwork.snowball.craftov.minestom.trader;

import net.infnetwork.snowball.craftov.economy.Capacity;
import net.infnetwork.snowball.craftov.economy.HideoutTable;
import net.infnetwork.snowball.craftov.economy.HideoutTable.Cost;
import net.infnetwork.snowball.craftov.economy.HideoutTable.Facility;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.money;

/** Real-time production on a single lobby draft. No scheduler writes to an offline profile. */
public final class Hideout {
    private final LootCatalog catalog;
    private final List<Long> rates;

    public Hideout(LootCatalog catalog) {
        this.catalog = catalog;
        Object section = ContentTables.CONFIG.get("hideout");
        rates = section instanceof Map<?, ?> map && map.get("intel-income") instanceof List<?> list && !list.isEmpty()
                ? list.stream().map(value -> ((Number) value).longValue()).toList() : HideoutTable.INCOME;
    }

    public static int level(Profile p, String id) { return p.hideout.getOrDefault(id, 0); }

    private static boolean matches(@Nullable ItemRecord item, String id) {
        return item != null && id.equals(item.id) && item.amount > 0 && !item.isTest() && !item.hasContents();
    }

    public static long have(Profile p, String id) {
        long total = 0;
        for (var item : p.stash) if (matches(item, id)) total += item.amount;
        for (int slot = 0; slot < Cargo.PACK; slot++) {
            var item = p.loadout.get(slot);
            if (matches(item, id)) total += item.amount;
        }
        return total;
    }

    private static ItemRecord remainder(ItemRecord source, int used) {
        var copy = source.copy();
        copy.amount -= used;
        return copy;
    }

    private static boolean pay(Profile p, Cost cost) {
        if (p.money < cost.money()) return false;
        for (var entry : cost.items().entrySet()) if (have(p, entry.getKey()) < entry.getValue()) return false;
        p.money -= cost.money();
        for (var entry : cost.items().entrySet()) {
            int need = entry.getValue();
            for (var it = p.stash.listIterator(); need > 0 && it.hasNext();) {
                var item = it.next();
                if (!matches(item, entry.getKey())) continue;
                int take = Math.min(need, item.amount);
                if (take == item.amount) it.remove();
                else it.set(remainder(item, take));
                need -= take;
            }
            for (int slot = 0; need > 0 && slot < Cargo.PACK; slot++) {
                var item = p.loadout.get(slot);
                if (!matches(item, entry.getKey())) continue;
                int take = Math.min(need, item.amount);
                if (take == item.amount) p.loadout.remove(slot);
                else p.loadout.put(slot, remainder(item, take));
                need -= take;
            }
        }
        return true;
    }

    public long rate(Profile p) { return rates.get(Math.clamp(level(p, "intel"), 0, rates.size() - 1)); }

    public long pending(Profile p, long now) {
        if (level(p, "intel") <= 0 || p.intelSince <= 0 || p.intelSince >= now) return 0;
        return Math.round(rate(p) * Math.min(24, (now - p.intelSince) / 3_600_000.0));
    }

    public Result claim(Profile p, long now) {
        long amount = pending(p, now);
        if (amount <= 0) return Result.reject("暂无可领取的情报收益。");
        p.money = Math.addExact(p.money, amount);
        p.intelSince = now;
        return Result.ok("领取情报收益 " + money(amount));
    }

    public Result upgrade(Profile p, Facility f, long now) {
        int current = level(p, f.id());
        if (current < 0 || current >= f.maxLevel()) return Result.reject("该设施无法继续升级。");
        if (!f.id().equals("generator") && level(p, "generator") <= current) {
            return Result.reject("需要发电机 Lv." + (current + 1));
        }
        if (!pay(p, f.upgrades().get(current))) return Result.reject("材料或块币不足。");
        long income = 0;
        if (f.id().equals("intel")) {
            // The pending balance cannot finance the upgrade. Bank it at the old rate.
            income = pending(p, now);
            p.money = Math.addExact(p.money, income);
            p.intelSince = current == 0 ? now : Math.max(p.intelSince, now);
        }
        p.hideout.put(f.id(), current + 1);
        return Result.ok(f.name() + " 升级到 Lv." + (current + 1) + (income > 0 ? " · 结清情报收益 " + money(income) : ""));
    }

    public Result start(Profile p, Facility f, String recipe, long now) {
        var r = HideoutTable.recipe(f, recipe);
        if (r == null || !catalog.known(r.output())) return Result.reject("配方不可用。");
        if (level(p, f.id()) < r.level()) return Result.reject("需要" + f.name() + " Lv." + r.level());
        if (p.crafts.containsKey(f.id())) return Result.reject("请先领取已完成的生产，或等待制作结束。");
        var job = new Profile.Craft();
        job.recipe = r.id();
        job.endsAt = Math.addExact(now, r.minutes() * 60_000L);
        if (!pay(p, r.cost())) return Result.reject("材料或块币不足。");
        p.crafts.put(f.id(), job);
        return Result.ok("开始制作「" + catalog.name(r.output()) + "」×" + r.amount() + " · " + r.minutes() + " 分钟");
    }

    public Result collect(Profile p, Facility f, long now) {
        var job = p.crafts.get(f.id());
        if (job == null || job.endsAt <= 0 || now < job.endsAt) return Result.reject("暂无已完成的生产。");
        var r = HideoutTable.recipe(f, job.recipe);
        if (r == null || !catalog.known(r.output())) return Result.reject("配方不可用，已保留原生产记录。");
        int max = Math.max(1, catalog.stack(r.output()));
        for (int left = r.amount(); left > 0; left -= max) p.mailbox.add(new ItemRecord(r.output(), Math.min(left, max)));
        p.crafts.remove(f.id());
        return Result.ok("已领取「" + catalog.name(r.output()) + "」×" + r.amount() + "，已存入暂存箱。");
    }

    public static Result expand(Profile p, boolean secure) {
        if (secure && (p.secureTier < 1 || p.secureTier >= Capacity.MAX_TIER)) return Result.reject("安全箱无法继续升级。");
        if (!secure && (p.stashCapacity < 120 || p.stashCapacity > Capacity.MAX_STASH - Capacity.STASH_STEP)) {
            return Result.reject("仓库无法继续扩容。");
        }
        long price = secure ? Capacity.securePrice(p.secureTier + 1) : Capacity.stashPrice(p.stashCapacity);
        if (p.money < price) return Result.reject("块币不足，需要 " + money(price));
        p.money -= price;
        if (secure) return Result.ok("安全箱升级为 " + Capacity.secureSlots(++p.secureTier) + " 格。");
        p.stashCapacity += Capacity.STASH_STEP;
        return Result.ok("仓库扩容至 " + p.stashCapacity + " 格。");
    }
}
