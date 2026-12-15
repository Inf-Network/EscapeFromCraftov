package net.infnetwork.snowball.craftov.minestom.trader;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog.Category;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.ToLongFunction;

/** Paper trader prices and placement rules. Each operation is evaluated on a lobby draft. */
public final class Trader {
    public enum Tab {
        WEAPON("武器", Category.WEAPON), AMMO("弹药", Category.AMMO), ARMOR("护甲", Category.ARMOR),
        HELMET("头盔", Category.HELMET), CARRY("胸挂和背包", Category.RIG, Category.BACKPACK),
        MEDICAL("医疗", Category.MEDICAL), THROWABLE("投掷物", Category.THROWABLE),
        ATTACHMENT("配件", Category.ATTACHMENT), SERVICE("服务");

        public final String title;
        private final List<Category> categories;
        Tab(String title, Category... categories) {
            this.title = title;
            this.categories = List.of(categories);
        }
    }

    public record Result(boolean changed, String message, @Nullable BiFunction<Profile, MarketBook, Result> marketCheck) {
        public Result(boolean changed, String message) { this(changed, message, null); }
        // A full stash can still require a durable review if the UID is listed.
        public boolean needsCommit() { return changed || marketCheck != null; }
        static Result ok(String text) { return new Result(true, text); }
        static Result reject(String text) { return new Result(false, text); }
    }

    private final LootCatalog catalog;
    private final double buyRate;
    private final double sellRate;
    private final double repairRate;
    public final long maxGear;
    public final long maxAssets;
    private final long cooldown;
    private final ToLongFunction<UUID> listed;

    public Trader(LootCatalog catalog) { this(catalog, ignored -> 0); }

    public Trader(LootCatalog catalog, ToLongFunction<UUID> listed) {
        this.listed = listed;
        this.catalog = catalog;
        try (var input = Trader.class.getResourceAsStream("/content/config.yml")) {
            if (input == null) throw new IllegalStateException("Missing config.yml");
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            Map<String, Object> config = new Yaml(new SafeConstructor(options)).load(input);
            var shop = (Map<?, ?>) config.get("trader");
            var kit = (Map<?, ?>) config.get("free-kit");
            buyRate = number(shop, "buy-multiplier", 1.15).doubleValue();
            sellRate = number(shop, "sell-multiplier", 0.55).doubleValue();
            repairRate = number(shop, "repair-rate", 0.75).doubleValue();
            maxGear = number(kit, "max-value", 15_000).longValue();
            maxAssets = number(kit, "max-assets", 200_000).longValue();
            cooldown = Math.multiplyExact(number(kit, "cooldown-minutes", 20).longValue(), 60_000L);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static Number number(Map<?, ?> section, String key, Number fallback) {
        return section != null && section.get(key) instanceof Number n ? n : fallback;
    }

    public static String money(long amount) { return String.format(Locale.ROOT, "◈%,d", amount); }

    public record RepairQuote(int count, long cost) {
        public String description() {
            return count == 0 ? "没有需要维修的护甲。" : "维修 " + count + " 件护甲需要 " + money(cost);
        }
    }

    // Paper rounds each worn or carried piece before adding the invoice. A missing durability
    // represents a full bar. Storage, secure cells and the contents of other items are separate.
    private long repairCost(ItemRecord item) {
        if (item.isTest() || item.dura == null) return 0;
        Category category = catalog.category(item.id);
        if (category != Category.ARMOR && category != Category.HELMET) return 0;
        double full = catalog.durability(item.id);
        if (item.amount != 1 || !Double.isFinite(full) || full <= 0 || !Double.isFinite(item.dura)
                || item.dura < 0 || item.dura > full) throw new ArithmeticException("Invalid armor durability");
        double price = (full - item.dura) / full * catalog.value(item.id) * repairRate;
        if (!Double.isFinite(price) || price < 0 || price >= 0x1p63) throw new ArithmeticException("Invalid repair price");
        return Math.round(price);
    }

    public RepairQuote repairQuote(Profile profile) {
        int count = 0;
        long cost = 0;
        for (var item : profile.loadout.values()) {
            long fee = repairCost(item);
            if (fee == 0) continue;
            count++;
            cost = Math.addExact(cost, fee);
        }
        return new RepairQuote(count, cost);
    }

    /** Only run on a Trade draft. The original records must survive a failed save unchanged. */
    public Result repair(Profile draft, RepairQuote expected) {
        var quote = repairQuote(draft);
        if (!quote.equals(expected)) return Result.reject("维修报价已变化，请重新查看。");
        if (quote.count() == 0) return Result.reject(quote.description());
        if (draft.money < quote.cost()) return Result.reject("块币不足，" + quote.description());
        for (var entry : draft.loadout.entrySet()) {
            if (repairCost(entry.getValue()) == 0) continue;
            ItemRecord repaired = entry.getValue().copy();
            repaired.dura = catalog.durability(repaired.id);
            entry.setValue(repaired);
        }
        draft.money = Math.subtractExact(draft.money, quote.cost());
        return Result.ok("已维修 " + quote.count() + " 件护甲，花费 " + money(quote.cost()) + "。");
    }

    public List<String> stock(Tab tab) {
        return catalog.shop().stream().filter(id -> tab.categories.contains(catalog.category(id))).toList();
    }

    public int quantity(String id, boolean right) {
        if (right) return catalog.stack(id);
        return catalog.category(id) == Category.AMMO ? 30 : 1;
    }

    public long price(String id, boolean right) {
        return cost(id, quantity(id, right));
    }

    public long cost(String id, int amount) {
        return Math.multiplyExact(Math.round(catalog.value(id) * buyRate), amount);
    }

    /** Round the worn unit price first and apply the trade multiplier once to the entire record. */
    long value(ItemRecord item, boolean selling) {
        if (!catalog.known(item.id) || item.isTest() || catalog.category(item.id) == Category.MELEE) return 0;
        double unit = selling && item.isKit() ? 0 : catalog.value(item.id);
        double full = catalog.durability(item.id);
        if (full > 0 && item.dura != null) {
            double fraction = Math.clamp(item.dura / full, 0, 1);
            unit *= switch (catalog.category(item.id)) {
                case MEDICAL, KEY -> Math.max(0.1, fraction);
                default -> 0.25 + 0.75 * fraction;
            };
        }
        long total = Math.multiplyExact(Math.round(unit), Math.max(1, item.amount));
        if (item.ammo != null && item.ammo > 0 && item.ammoType != null) {
            total = Math.addExact(total, Math.multiplyExact(catalog.value(item.ammoType), item.ammo));
        }
        if (item.optic != null) total = Math.addExact(total, catalog.value(item.optic));
        if (item.attach != null) for (String part : item.attach.values()) total = Math.addExact(total, catalog.value(part));
        if (item.contents != null) for (var child : item.contents) total = Math.addExact(total, value(child, selling));
        return total;
    }

    public long quote(ItemRecord item) { return Math.round(value(item, true) * sellRate); }

    public long gear(Profile p) {
        long total = 0;
        for (var entry : p.loadout.entrySet()) {
            if (entry.getKey() != Cargo.KNIFE) total = Math.addExact(total, value(entry.getValue(), false));
        }
        return total;
    }

    public long assets(Profile p) {
        long total = Math.addExact(Math.addExact(p.money, p.escortEscrow), gear(p));
        for (var records : List.of(p.stash, p.mailbox, p.secure)) {
            for (var record : records) total = Math.addExact(total, value(record, false));
        }
        for (var claim : p.claims) total = Math.addExact(total, value(claim.item, false));
        long escrow = listed.applyAsLong(p.uuid);
        return escrow == Long.MAX_VALUE ? Long.MAX_VALUE : Math.addExact(total, escrow);
    }

    /** The catalog also contains tradeable items with no retail tab, such as valuables. */
    public boolean sells(String id) {
        return catalog.shop().contains(id) && Arrays.stream(Tab.values()).anyMatch(t -> t.categories.contains(catalog.category(id)));
    }

    public Result buy(Profile p, String id, boolean right) {
        if (!sells(id)) return Result.reject("该物品不在商店出售");
        long cost = price(id, right);
        if (cost <= 0 || p.money < cost) return Result.reject("块币不足，需要 " + money(cost));
        Cargo cargo = new Cargo(catalog, p, false);
        int quantity = quantity(id, right);
        for (int left = quantity; left > 0;) {
            int n = Math.min(left, catalog.stack(id));
            if (!cargo.deliver(catalog.create(id, n))) return Result.reject("背包与仓库空间不足");
            left -= n;
        }
        if (cargo.stashUsed() > p.stashCapacity) return Result.reject("仓库空间不足");
        boolean overflow = cargo.stashUsed() > p.stashUsed();
        cargo.saveLobby(p);
        p.money -= cost;
        return Result.ok("已购买「" + catalog.name(id) + "」×" + quantity + "，支付 " + money(cost)
                + (overflow ? "，部分存入仓库" : ""));
    }

    private boolean sellable(ItemRecord item) {
        if (item.isTest() || !catalog.known(item.id) || catalog.category(item.id) == Category.MELEE) return false;
        return item.contents == null || item.contents.stream().allMatch(this::sellable);
    }

    public Result sell(Profile p, int slot) {
        ItemRecord item = p.loadout.get(slot);
        if (slot < 0 || slot >= Cargo.PACK || slot == Cargo.KNIFE || slot == Cargo.TERMINAL || item == null
                || !sellable(item)) return Result.reject("该物品无法出售");
        long price = quote(item);
        if (price <= 0) return Result.reject("免费补给物品本身没有收购价");
        credit(p, price);
        p.loadout.remove(slot);
        return Result.ok("已出售「" + catalog.name(item.id) + "」×" + item.amount + "，获得 " + money(price));
    }

    public Result sellValuables(Profile p) {
        long total = 0;
        for (int i = 0; i < Cargo.PACK; i++) {
            var item = p.loadout.get(i);
            if (item == null || catalog.category(item.id) != Category.VALUABLE || !sellable(item)) continue;
            long price = quote(item);
            if (price <= 0) continue;
            total = Math.addExact(total, price);
            p.loadout.remove(i);
        }
        if (total == 0) return Result.reject("没有可出售的物资");
        credit(p, total);
        return Result.ok("已出售随身物资，获得 " + money(total));
    }

    private static void credit(Profile p, long amount) {
        long balance = Math.addExact(p.money, amount);
        p.stats.put("sold_value", Math.addExact(p.stat("sold_value"), amount));
        p.money = balance;
    }

    public long remaining(Profile p, long now) {
        long last = p.stat("free_kit_at");
        return last <= 0 ? 0 : Math.max(0, Math.addExact(last, cooldown) - now);
    }

    public Result kit(Profile p, long now) {
        if (gear(p) > maxGear) return Result.reject("战备值超过 " + money(maxGear) + "，暂不能领取免费补给");
        long assets = assets(p);
        if (assets == Long.MAX_VALUE) return Result.reject("无法核对交易行资产，免费补给暂不可用");
        if (assets > maxAssets) return Result.reject("总资产超过 " + money(maxAssets) + "，暂不能领取免费补给");
        long wait = remaining(p, now);
        if (wait > 0) return Result.reject("免费补给冷却中，还需 " + Math.ceilDiv(wait, 1000) + " 秒");
        var kit = catalog.freeKit();
        if (kit.isEmpty()) return Result.reject("免费补给暂不可用");
        Cargo cargo = new Cargo(catalog, p, false);
        for (ItemRecord item : kit) {
            if (!cargo.deliver(item)) return Result.reject("仓库空间不足，免费补给尚未领取");
        }
        cargo.saveLobby(p);
        p.stats.put("free_kit_at", now);
        return Result.ok("已领取免费补给，祝你好运。");
    }
}
