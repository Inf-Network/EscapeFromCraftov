package net.infnetwork.snowball.craftov.minestom.market;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.money;

/** Short tooltip lines for one stack and the buyers it can reach at the selected price. */
public final class MarketPreview {
    private MarketPreview() {}

    public static List<String> condition(LootCatalog catalog, ItemRecord item) {
        double max = catalog.durability(item.id);
        if (max <= 0) return List.of();
        String label = switch (catalog.category(item.id)) {
            case KEY -> "剩余次数";
            case MEDICAL -> "剩余用量";
            default -> "耐久";
        };
        double left = item.dura == null ? max : Math.clamp(item.dura, 0, max);
        return List.of(label + " " + points(left) + "/" + points(max));
    }

    // Random wear is fractional. Never round a worn piece up to brand new.
    private static String points(double value) {
        if (value > 0 && value < 0.01) return "<0.01";
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.DOWN).stripTrailingZeros().toPlainString();
    }

    public static List<String> buyers(MarketRules rules, MarketBook book, Profile seller, ItemRecord item,
                                      long price, long now) {
        if (!rules.allowed(item)) return List.of(item.hasContents() ? "请先清空胸挂或背包" : "该物品无法上架");
        int level = rules.minimumLevel();
        boolean low = seller.level < level;
        long limit = rules.virtualPrice(item);
        if (limit <= 0) return List.of("系统不收此物品", low ? "未满 " + level + " 级，无法上架" : "只能卖给其他玩家");

        // A high quote can still be listed and charged even when nobody can buy it yet.
        var lines = new ArrayList<String>();
        if (low) lines.add("未满 " + level + " 级，仅系统可买");
        if (!rules.virtualEnabled()) {
            lines.add("系统收购已关闭");
            lines.add(low ? "当前无法成交" : "只能卖给其他玩家");
            return lines;
        }
        lines.add("系统最高收购价 " + money(limit));
        boolean capped = rules.virtualCapped(book, seller.uuid, item.id, now);
        if (capped) lines.add("今日该物品收购已满");
        if (price > limit) lines.add(low ? "超出系统价，升级前无法成交" : "超出系统价，只能卖给玩家");
        else if (!capped) lines.add(rules.virtualDelay() > 0 ? "上架满 " + rules.virtualDelay() + " 秒后随机收购" : "系统随机收购");
        return lines;
    }
}
