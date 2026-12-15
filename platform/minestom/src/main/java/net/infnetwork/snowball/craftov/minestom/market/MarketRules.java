package net.infnetwork.snowball.craftov.minestom.market;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import net.infnetwork.snowball.craftov.storage.MarketBook.Listing;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Consumer;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.money;

/** Paper market rules on detached records. Nothing here depends on online players or worlds. */
public final class MarketRules {
    private static final List<String> RARITIES = List.of("WHITE", "GREEN", "BLUE", "PURPLE", "GOLD", "RED");
    private final LootCatalog catalog;
    private final Map<?, ?> settings;
    private final Map<?, ?> items = (Map<?, ?>) ContentTables.ITEMS.get("items");
    private final double multiplier;
    private final int virtualRarity;
    private final int level;

    public MarketRules(LootCatalog catalog) {
        this(catalog, (Map<?, ?>) ContentTables.CONFIG.get("market"));
    }

    MarketRules(LootCatalog catalog, Map<?, ?> settings) {
        this.catalog = catalog;
        this.settings = settings;
        multiplier = number("reference-multiplier", 0.85).doubleValue();
        int rarity = RARITIES.indexOf(String.valueOf(settings.get("virtual-max-rarity")));
        virtualRarity = rarity < 0 ? RARITIES.indexOf("PURPLE") : rarity;
        level = number("min-buy-level", 3).intValue();
    }

    private Number number(String key, Number fallback) {
        return settings.get(key) instanceof Number n ? n : fallback;
    }

    public int minimumLevel() { return level; }
    public long fee(long price) { return Math.round(price * number("listing-fee", 0.02).doubleValue()); }
    public long payout(long price) { return price - Math.round(price * number("sale-tax", 0.05).doubleValue()); }
    public long unitAnchor(String id) { return Math.round(catalog.value(id) * multiplier); }
    public long anchor(ItemRecord item) { return Math.max(1, Math.round(catalog.gearValue(item) * multiplier)); }
    public long ceiling(ItemRecord item) {
        return Math.max(anchor(item), Math.round(catalog.gearValue(item) * multiplier * number("max-price-multiplier", 3).doubleValue()));
    }

    public long listedValue(MarketBook book, UUID owner) {
        long total = 0;
        for (Listing l : book.listings.values()) {
            if (l.seller.equals(owner)) total = Math.addExact(total, catalog.gearValue(l.item));
        }
        return total;
    }

    public double reference(MarketBook book, String id) {
        double base = catalog.value(id) * multiplier;
        return Math.clamp(book.reference.getOrDefault(id, base), base * number("trade-price-min", 0.6).doubleValue(),
                base * number("trade-price-max", 1.5).doubleValue());
    }

    public boolean allowed(ItemRecord item) {
        return item != null && catalog.known(item.id) && item.amount > 0 && !item.isTest() && !item.isKit()
                && catalog.category(item.id) != LootCatalog.Category.MELEE && !item.hasContents()
                && items.get(item.id) instanceof Map<?, ?> row && !Boolean.FALSE.equals(row.get("tradeable"));
    }

    public long virtualPrice(ItemRecord item) {
        if (!allowed(item) || RARITIES.indexOf(catalog.quality(item.id)) > virtualRarity) return 0;
        return Math.round(catalog.gearValue(item) * number("virtual-max-value", 0.7).doubleValue());
    }

    private static long day(long now) {
        return Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDateTime().minusHours(4).toLocalDate().toEpochDay();
    }

    boolean virtualEnabled() { return !Boolean.FALSE.equals(settings.get("virtual-buyers")); }
    long virtualDelay() { return number("virtual-min-age-seconds", 45).longValue(); }

    boolean virtualCapped(MarketBook book, UUID seller, String id, long now) {
        int limit = number("virtual-daily-cap", 10).intValue();
        return limit > 0 && day(now) == book.virtualDay && book.virtualSales.getOrDefault(key(seller, id), 0) >= limit;
    }

    public double virtualChance(MarketBook book, Listing l, long now) {
        if (!virtualEnabled() || now >= l.expires || now - l.created < virtualDelay() * 1000L
                || virtualCapped(book, l.seller, l.item.id, now)) return 0;
        long price = virtualPrice(l.item);
        if (price <= 0 || l.price > price) return 0;
        double ratio = l.price / (double) price;
        return ratio <= 0.85 ? 0.30 : ratio <= 0.93 ? 0.12 : 0.04;
    }

    private static String key(UUID seller, String id) { return seller + ":" + id; }

    public @Nullable String list(MarketBook book, Profile seller, int index, ItemRecord expected, long price, long now) {
        if (seller.activeRaid != null || seller.deployment != null) return "请先回到大厅";
        if (index < 0 || index >= seller.stash.size() || !MarketBook.same(expected, seller.stash.get(index))) return "仓库已变化，请重新选择";
        if (book.listings.values().stream().filter(l -> seller.uuid.equals(l.seller)).count() >= number("max-listings", 12).intValue()) {
            return "同时上架数量已达上限";
        }
        ItemRecord item = seller.stash.get(index);
        if (item.hasContents()) return "请先清空胸挂或背包";
        if (!allowed(item)) return "该物品无法上架";
        if (seller.level < level && virtualPrice(item) <= 0) return "此物品仅能卖给玩家，需账号等级 " + level;
        if (price < 1 || price > ceiling(item)) return "整组售价须在 ◈1 至 " + money(ceiling(item)) + " 之间";
        long fee = fee(price);
        if (seller.money < fee) return "上架手续费不足，需要 " + money(fee);
        var listing = new Listing();
        listing.id = UUID.randomUUID().toString().replace("-", "");
        listing.created = now;
        listing.expires = Math.addExact(now, Math.multiplyExact(number("listing-hours", 48).longValue(), 3_600_000L));
        listing.seller = seller.uuid;
        listing.sellerName = seller.name;
        listing.price = price;
        listing.item = seller.stash.remove(index);
        seller.money -= fee;
        book.listings.put(listing.id, listing);
        return null;
    }

    public String returnDestination(ItemRecord item) {
        return catalog.category(item.id) == LootCatalog.Category.MELEE ? "外观收藏" : "暂存箱";
    }

    public @Nullable String cancel(MarketBook book, Profile seller, String id) {
        Listing l = book.listings.get(id);
        if (l == null || !seller.uuid.equals(l.seller)) return "商品已售出或不是你的挂单";
        book.listings.remove(id);
        if (catalog.category(l.item.id) == LootCatalog.Category.MELEE) seller.knives.add(l.item.id);
        else seller.mailbox.add(l.item);
        return null;
    }

    /** This is a preview. The writer still checks both full account drafts, including private restrictions. */
    public String purchaseHint(Profile buyer, Listing listing, OptionalInt sellerLevel) {
        if (buyer.uuid.equals(listing.seller)) return "本人挂单 · 可在我的上架撤单";
        if (buyer.level < level) return "需要账号等级 " + level + " 才能购买";
        if (sellerLevel.isPresent() && sellerLevel.getAsInt() < level) return "卖家等级不足 " + level + " · 仅系统可买";
        if (buyer.money < listing.price) return "块币不足";
        if ((long) buyer.stashUsed() + listing.item.footprint() > buyer.stashCapacity) return "仓库空间不足";
        if (sellerLevel.isEmpty()) return "点击核对购买资格 · 双方需 " + level + " 级";
        return "点击购买 · 双方等级需达到 " + level;
    }

    public String soldNotice(Listing listing, String buyer) {
        long credited = payout(listing.price);
        return "交易行「" + catalog.name(listing.item.id) + "」×" + listing.item.amount + " 已由" + buyer
                + "买下，成交价 " + money(listing.price) + "，税费 " + money(listing.price - credited)
                + "，税后入账 " + money(credited);
    }

    public @Nullable String buy(MarketBook book, Profile buyer, Profile seller, String id, long now) {
        Listing l = book.listings.get(id);
        if (l == null || !seller.uuid.equals(l.seller) || now >= l.expires || !allowed(l.item)) return "商品已售出、过期或下架";
        if (buyer.activeRaid != null || buyer.deployment != null) return "请先回到大厅";
        if (buyer.uuid.equals(seller.uuid)) return "不能购买自己的商品";
        if (buyer.level < level || seller.level < level) return "双方账号等级均需达到 " + level;
        if (Boolean.TRUE.equals(settings.get("block-same-ip")) && !Collections.disjoint(buyer.ips, seller.ips)) {
            return "双方曾使用相同网络地址，不能交易";
        }
        if (buyer.money < l.price) return "块币不足";
        if ((long) buyer.stashUsed() + l.item.footprint() > buyer.stashCapacity) return "仓库空间不足";
        long today = day(now);
        long bargain = Math.max(0, anchor(l.item) - l.price);
        long cap = number("daily-player-income-cap", 0).longValue();
        if (cap > 0 && bargain > 0 && income(buyer, today) > cap - bargain) return "今日交易行收益已达上限";
        if (cap > 0 && income(seller, today) > cap - payout(l.price)) return "卖家今日交易行收益已达上限";
        gain(buyer, today, bargain);
        buyer.money -= l.price;
        buyer.stash.add(l.item.copy());
        sold(book, seller, l, true, today);
        return null;
    }

    private static long income(Profile p, long day) { return p.marketDay == day ? p.marketIncome : 0; }
    private static void gain(Profile p, long day, long value) {
        if (value <= 0) return;
        p.marketIncome = Math.addExact(income(p, day), value);
        p.marketDay = day;
    }

    /** Recheck expiry and the per-seller quota inside the serial transaction. */
    public @Nullable String process(MarketBook book, Profile seller, String id, long now, double roll) {
        return process(book, seller, id, now, roll, ignored -> {});
    }

    /** Collect text alongside draft edits. Only a successful commit may publish these notices. */
    public @Nullable String process(MarketBook book, Profile seller, String id, long now, double roll,
                                    Consumer<String> pending) {
        Listing l = book.listings.get(id);
        if (l == null || !seller.uuid.equals(l.seller)) return "商品已下架";
        boolean withdrawn = !allowed(l.item);
        if (now >= l.expires || withdrawn) {
            var failure = cancel(book, seller, id);
            if (failure == null) {
                String reason = withdrawn ? "已停止交易" : "已过期";
                String destination = returnDestination(l.item);
                pending.accept("交易行「" + catalog.name(l.item.id) + "」×" + l.item.amount + reason + "，已退回" + destination + "。");
            }
            return failure;
        }
        if (roll >= virtualChance(book, l, now)) return "本轮未成交";
        long today = day(now);
        if (book.virtualDay != today) {
            book.virtualSales.clear();
            book.virtualDay = today;
        }
        if (number("virtual-daily-cap", 10).intValue() > 0) book.virtualSales.merge(key(l.seller, l.item.id), 1, Math::addExact);
        sold(book, seller, l, false, today);
        pending.accept(soldNotice(l, "系统买家"));
        return null;
    }

    private void sold(MarketBook book, Profile seller, Listing l, boolean playerSale, long today) {
        long received = payout(l.price);
        seller.money = Math.addExact(seller.money, received);
        seller.stats.merge("market_sales", 1L, Math::addExact);
        seller.stats.merge("market_income", received, Math::addExact);
        if (playerSale) gain(seller, today, received);
        book.listings.remove(l.id);
        double base = catalog.value(l.item.id) * multiplier;
        double anchor = catalog.gearValue(l.item) * multiplier;
        if (base <= 0 || anchor <= 0) return;
        double ratio = l.price / anchor;
        double unit = ratio * base;
        var history = book.history.computeIfAbsent(l.item.id, ignored -> new ArrayList<>());
        history.add(Math.round(unit));
        while (history.size() > 20) history.removeFirst();
        if (playerSale && ratio >= number("trade-outlier-min", 0.5).doubleValue()
                && ratio <= number("trade-outlier-max", 2.0).doubleValue()) {
            book.reference.put(l.item.id, 0.85 * reference(book, l.item.id) + 0.15 * unit);
        }
    }
}
