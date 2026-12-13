package net.infnetwork.snowball.craftov.minestom.cosmetic;

import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Paper's profile-only forms and their per-form looks. Only a display model reaches the client. */
public final class Looks {
    public static final String STARTER = "knife_starter";
    public static final Looks STANDARD = new Looks(ContentTables.CONFIG);
    public record Skin(String id, String form, String title, String lore, long points, long coins) {
        public String model() { return "craftov:knife_skin/" + id; }
        public String price() { return coins > 0 ? Trader.money(coins) : points + " 点券"; }
    }
    public record Display(String form, String model, String title) {}

    private final Map<?, ?> forms;
    private final Map<?, ?> skins;
    private final List<String> ids;
    private final Map<String, Skin> cards = new LinkedHashMap<>();

    Looks(Map<String, ?> config) {
        forms = section(config, "knives");
        skins = section(config, "skins");
        var items = section(ContentTables.ITEMS, "items");
        ids = items.keySet().stream().map(Object::toString)
                .filter(id -> "MELEE".equals(section(items, id).get("category"))).toList();
        section(ContentTables.SKINS, "skins").forEach((key, raw) -> {
            String id = key.toString();
            var row = (Map<?, ?>) raw;
            String form = row.get("knife").toString();
            if (!ids.contains(form)) return;
            long points = price(section(skins, "prices"), id, price(row, "price", 0));
            long coins = price(section(skins, "coin-prices"), id, price(row, "coins", 0));
            cards.put(id, new Skin(id, form, row.get("name").toString(), row.get("lore").toString(), points, coins));
        });
    }

    private static Map<?, ?> section(Map<?, ?> map, String key) {
        return map.get(key) instanceof Map<?, ?> section ? section : Map.of();
    }

    private static long price(Map<?, ?> map, String id, long fallback) {
        return map.get(id) instanceof Number n ? Math.max(0, n.longValue()) : fallback;
    }

    public List<String> forms() { return ids; }
    public List<Skin> cards(String form) { return cards.values().stream().filter(s -> s.form.equals(form)).toList(); }
    public boolean open() { return Boolean.TRUE.equals(skins.get("shop-open")); }
    public boolean owns(Profile p, String form) {
        return ids.contains(form) && (STARTER.equals(form) || p.knives.contains(form) || Boolean.TRUE.equals(forms.get("own-all")));
    }
    public boolean owns(Profile p, Skin skin) { return p.skins.contains(skin.id) || Boolean.TRUE.equals(skins.get("own-all")); }
    public String selected(Profile p) { return p.knife != null && owns(p, p.knife) ? p.knife : STARTER; }

    public @Nullable Skin worn(Profile p, String form) {
        Skin skin = cards.get(p.knifeSkins.get(form));
        return skin != null && skin.form.equals(form) && owns(p, form) && owns(p, skin) ? skin : null;
    }

    public Display display(Profile p, LootCatalog catalog) {
        String form = selected(p);
        Skin skin = worn(p, form);
        return skin == null ? new Display(form, catalog.model(form), catalog.name(form))
                : new Display(form, skin.model(), catalog.name(form) + " · " + skin.title);
    }

    private boolean coins() { return Boolean.TRUE.equals(forms.get("coin-unlock")); }
    private long cost(String form, Trader trader) {
        return coins() ? price(section(forms, "prices"), form, trader.price(form, false))
                : price(section(forms, "point-prices"), form, 0);
    }
    public String price(String form, Trader trader) {
        long amount = cost(form, trader);
        return coins() ? Trader.money(amount) : amount == 0 ? "暂未定价" : amount + " 点券";
    }

    private static @Nullable String debit(Profile p, boolean coins, long amount) {
        if (coins) {
            if (p.money < amount) return "块币不足，需要 " + Trader.money(amount);
            p.money -= amount;
        } else {
            if (p.points < amount) return "点券不足，需要 " + amount + " 点券";
            p.points -= amount;
        }
        return null;
    }

    public Result unlock(Profile p, String form, Trader trader) {
        if (!ids.contains(form) || owns(p, form)) return new Result(false, "该外观不存在或已解锁。");
        long amount = cost(form, trader);
        if (amount == 0 && !coins()) return new Result(false, "该外观暂未定价。");
        String error = debit(p, coins(), amount);
        if (error != null) return new Result(false, error);
        p.knives.add(form);
        return new Result(true, "已解锁外观 · " + price(form, trader));
    }

    public Result select(Profile p, String form) {
        if (!owns(p, form)) return new Result(false, "请先解锁此外观。");
        if (selected(p).equals(form)) return new Result(false, "已经在使用。");
        p.knife = form;
        return new Result(true, "已切换外观。");
    }

    /** A purchase and its selection must be in the same profile snapshot. */
    public Result wear(Profile p, String form, @Nullable String id) {
        if (!owns(p, form)) return new Result(false, "请先解锁此外观。");
        if (id == null) {
            if (p.knifeSkins.remove(form) == null) return new Result(false, "已经是默认外观。");
            return new Result(true, "已恢复默认外观。");
        }
        Skin skin = cards.get(id);
        if (skin == null || !skin.form.equals(form)) return new Result(false, "皮肤与外观不匹配。");
        if (skin == worn(p, form)) return new Result(false, "已经在使用。");
        boolean buy = !owns(p, skin);
        if (buy) {
            if (skin.coins == 0 && !open()) return new Result(false, "点券商店暂未开放。");
            String error = debit(p, skin.coins > 0, skin.coins > 0 ? skin.coins : skin.points);
            if (error != null) return new Result(false, error);
            p.skins.add(id);
        }
        p.knifeSkins.put(form, id);
        return new Result(true, (buy ? "已购买并装备 " : "已装备 ") + skin.title);
    }
}
