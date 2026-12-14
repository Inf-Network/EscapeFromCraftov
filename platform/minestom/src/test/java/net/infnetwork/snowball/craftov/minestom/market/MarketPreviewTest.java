package net.infnetwork.snowball.craftov.minestom.market;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class MarketPreviewTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final long RESET = LocalDate.of(2026, 12, 15).atTime(4, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    private final MarketBook book = new MarketBook();
    private final Profile seller = new Profile(UUID.randomUUID(), "seller");
    private final ItemRecord helmet = new ItemRecord("helmet_2", 1);

    @Test void missingConditionUsesTheCatalogAndSmallFractionsStayDistinctFromFullAndEmpty() {
        assertEquals(List.of("耐久 30/30"), MarketPreview.condition(CATALOG, helmet));
        assertNull(helmet.dura);
        helmet.dura = 29.999;
        assertEquals(List.of("耐久 29.99/30"), MarketPreview.condition(CATALOG, helmet));
        assertEquals(29.999, helmet.dura);
        helmet.dura = 0.001;
        assertEquals(List.of("耐久 <0.01/30"), MarketPreview.condition(CATALOG, helmet));
        helmet.dura = 0.0;
        assertEquals(List.of("耐久 0/30"), MarketPreview.condition(CATALOG, helmet));
        assertEquals(List.of("耐久 40/40"), MarketPreview.condition(CATALOG, new ItemRecord("armor_1", 1)));
        assertEquals(List.of("剩余次数 3/3"), MarketPreview.condition(CATALOG, new ItemRecord("key_wh", 1)));
        assertEquals(List.of("剩余用量 120/120"), MarketPreview.condition(CATALOG, new ItemRecord("medkit_s", 1)));
        assertTrue(MarketPreview.condition(CATALOG, new ItemRecord("screws", 2)).isEmpty());
    }

    @Test void anOverpricedOfferStillCostsTheListingFeeButHasNoBuyerUntilLevelUp() {
        var rules = new MarketRules(CATALOG, Map.of("min-buy-level", 7, "virtual-max-value", .5));
        seller.level = 6;
        seller.money = 10000;
        helmet.dura = 10.0;
        seller.stash.add(helmet);
        assertEquals(List.of("未满 7 级，仅系统可买", "系统最高收购价 ◈1,500", "超出系统价，升级前无法成交"),
                MarketPreview.buyers(rules, book, seller, helmet, 1501, RESET));
        assertEquals(10000, seller.money);
        assertTrue(book.listings.isEmpty());
        assertNull(rules.list(book, seller, 0, helmet, 1501, RESET));
        assertEquals(9970, seller.money);
        assertEquals(0, rules.virtualChance(book, book.listings.values().iterator().next(), RESET + 60000));
        seller.level = 7;
        assertEquals(List.of("系统最高收购价 ◈1,500", "超出系统价，只能卖给玩家"),
                MarketPreview.buyers(rules, book, seller, helmet, 1501, RESET));
    }

    @Test void eligibilityAndSystemAvailabilityAreSeparate() {
        var rules = new MarketRules(CATALOG, Map.of("virtual-buyers", false));
        seller.level = 1;
        assertEquals(List.of("未满 3 级，仅系统可买", "系统收购已关闭", "当前无法成交"),
                MarketPreview.buyers(rules, book, seller, helmet, 100, RESET));
        var rare = new ItemRecord("helmet_5", 1);
        assertEquals(List.of("系统不收此物品", "未满 3 级，无法上架"), MarketPreview.buyers(rules, book, seller, rare, 1, RESET));
        seller.level = 3;
        assertEquals(List.of("系统不收此物品", "只能卖给其他玩家"), MarketPreview.buyers(rules, book, seller, rare, 1, RESET));
        helmet.kit = true;
        assertEquals(List.of("该物品无法上架"), MarketPreview.buyers(rules, book, seller, helmet, 1, RESET));
    }

    @Test void quotaUsesTheSameSellerItemAndResetAsTheActualPurchase() {
        var rules = new MarketRules(CATALOG, Map.of("virtual-daily-cap", 1, "virtual-min-age-seconds", 9));
        seller.level = 3;
        seller.money = 10000;
        seller.stash.add(helmet.copy());
        assertNull(rules.list(book, seller, 0, helmet, 4200, RESET - 10000));
        String id = book.listings.keySet().iterator().next();
        assertNull(rules.process(book, seller, id, RESET - 1000, 0));
        assertEquals(List.of("系统最高收购价 ◈4,200", "今日该物品收购已满"),
                MarketPreview.buyers(rules, book, seller, helmet, 4200, RESET - 1));
        var other = new Profile(UUID.randomUUID(), "other");
        other.level = 3;
        var available = List.of("系统最高收购价 ◈4,200", "上架满 9 秒后随机收购");
        assertEquals(available, MarketPreview.buyers(rules, book, other, helmet, 4200, RESET - 1));
        assertEquals(available, MarketPreview.buyers(rules, book, seller, helmet, 4200, RESET));
        assertTrue(MarketPreview.buyers(rules, book, seller, new ItemRecord("helmet_3", 1), 1, RESET - 1)
                .contains("上架满 9 秒后随机收购"));
    }
}
