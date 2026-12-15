package net.infnetwork.snowball.craftov.minestom.market;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class MarketRulesTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final long NOW = LocalDate.of(2026, 12, 14).atTime(3, 58).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    private final MarketBook book = new MarketBook();
    private final Profile seller = new Profile(UUID.randomUUID(), "seller");
    private final Profile buyer = new Profile(UUID.randomUUID(), "buyer");
    private MarketRules rules = new MarketRules(CATALOG);

    MarketRulesTest() {
        seller.level = buyer.level = 3;
        seller.money = buyer.money = 10000;
        seller.stash.add(new ItemRecord("screws", 2));
    }

    private MarketBook.Listing list(long price) {
        assertNull(rules.list(book, seller, 0, seller.stash.getFirst(), price, NOW));
        return book.listings.values().stream().reduce((a,b) -> b).orElseThrow();
    }

    @Test void purchasePreviewIsAdvisoryAndDoesNotLoadOrEditAccounts() {
        var listing = list(501);
        assertTrue(rules.purchaseHint(seller, listing, OptionalInt.of(3)).startsWith("本人挂单"));
        assertTrue(rules.purchaseHint(buyer, listing, OptionalInt.empty()).contains("核对购买资格"));
        assertTrue(rules.purchaseHint(buyer, listing, OptionalInt.of(2)).contains("仅系统可买"));
        assertTrue(rules.purchaseHint(buyer, listing, OptionalInt.of(3)).startsWith("点击购买"));
        buyer.level = 1;
        assertTrue(rules.purchaseHint(buyer, listing, OptionalInt.of(1)).contains("需要账号等级 3"));
        buyer.level = 3;
        buyer.money = 500;
        assertEquals("块币不足", rules.purchaseHint(buyer, listing, OptionalInt.of(3)));
        buyer.money = 501;
        buyer.stashCapacity = 0;
        assertEquals("仓库空间不足", rules.purchaseHint(buyer, listing, OptionalInt.of(3)));
        assertEquals(1, book.listings.size());
        assertTrue(buyer.stash.isEmpty());
        assertEquals(9990, seller.money);
    }

    @Test void aMixedSettlementKeepsOnlyTheActualReceiptForEachOrder() {
        var first = list(351);
        seller.stash.add(new ItemRecord("screws", 2));
        var second = list(350);
        seller.stash.add(new ItemRecord("screws", 2));
        var expired = list(500);
        expired.expires = NOW + 50000;
        var receipts = new ArrayList<String>();
        long balance = seller.money;
        long time = NOW + 55000;
        assertNotNull(rules.process(book, seller, first.id, time, .99, receipts::add));
        assertTrue(receipts.isEmpty());
        for (var item : List.of(first, expired, second)) {
            assertNull(rules.process(book, seller, item.id, time, 0, receipts::add));
            assertNotNull(rules.process(book, seller, item.id, time, 0, receipts::add));
        }
        assertEquals(List.of("交易行「螺丝钉盒」×2 已由系统买家买下，成交价 ◈351，税费 ◈18，税后入账 ◈333",
                "交易行「螺丝钉盒」×2已过期，已退回暂存箱。",
                "交易行「螺丝钉盒」×2 已由系统买家买下，成交价 ◈350，税费 ◈18，税后入账 ◈332"), receipts);
        assertEquals(balance + 665, seller.money);
        assertEquals(1, seller.mailbox.size());
        assertEquals(2, seller.stat("market_sales"));
    }

    @Test void fullStackChangesHandsOnceWithRoundedFeesAndPriceHistory() {
        var l = list(501);
        assertEquals(9990, seller.money);
        assertEquals(600, rules.listedValue(book, seller.uuid));
        assertTrue(seller.stash.isEmpty());
        assertNotNull(rules.buy(book, seller, seller, l.id, NOW));
        assertNull(rules.buy(book, buyer, seller, l.id, NOW));
        assertNotNull(rules.buy(book, buyer, seller, l.id, NOW));
        assertNotNull(rules.cancel(book, seller, l.id));
        assertEquals(10466, seller.money);
        assertEquals(9499, buyer.money);
        assertEquals(476, seller.marketIncome);
        assertEquals(9, buyer.marketIncome);
        assertEquals(1, seller.stat("market_sales"));
        assertEquals(476, seller.stat("market_income"));
        assertEquals(2, buyer.stash.getFirst().amount);
        assertEquals(254.325, rules.reference(book, "screws"), 0.00001);
        assertEquals(List.of(251L), book.history.get("screws"));
    }

    @Test void rejectedListingNeverConsumesTheStackOrFee() {
        var item = seller.stash.getFirst();
        assertFalse(rules.allowed(new ItemRecord("knife_tactical", 1)));
        assertFalse(rules.allowed(new ItemRecord("missing", 1)));
        item.test = true;
        assertNotNull(rules.list(book, seller, 0, item, 300, NOW));
        item.test = null;
        item.kit = true;
        assertNotNull(rules.list(book, seller, 0, item, 300, NOW));
        item.kit = null;
        item.contents = List.of(new ItemRecord("bandage", 1));
        assertNotNull(rules.list(book, seller, 0, item, 300, NOW));
        item.contents = null;
        assertNotNull(rules.list(book, seller, 0, item, 0, NOW));
        assertNotNull(rules.list(book, seller, 0, item, 1531, NOW));
        assertNotNull(rules.list(book, seller, 0, new ItemRecord("screws", 1), 100, NOW));
        assertEquals(10000, seller.money);
        seller.money = 0;
        assertNotNull(rules.list(book, seller, 0, item, 500, NOW));
        assertEquals(1, seller.stash.size());
        assertTrue(book.listings.isEmpty());
    }

    @Test void cancelAndExpiryReturnToMailboxWithoutRefundingDeposit() {
        var l = list(500);
        assertNotNull(rules.cancel(book, buyer, l.id));
        assertNull(rules.cancel(book, seller, l.id));
        assertNotNull(rules.cancel(book, seller, l.id));
        assertEquals(1, seller.mailbox.size());
        seller.stash.add(seller.mailbox.removeFirst());
        var expiring = list(500);
        assertNotNull(rules.buy(book, buyer, seller, expiring.id, expiring.expires));
        assertNull(rules.process(book, seller, expiring.id, expiring.expires, 0));
        assertEquals(9980, seller.money);
        assertEquals(1, seller.mailbox.size());
        assertTrue(book.listings.isEmpty());
    }

    @Test void bothLevelsFundsRoomAddressAndIncomeAreRechecked() {
        seller.level = 1;
        var l = list(500);
        assertNotNull(rules.buy(book, buyer, seller, l.id, NOW));
        seller.level = 3;
        buyer.level = 1;
        assertNotNull(rules.buy(book, buyer, seller, l.id, NOW));
        buyer.level = 3;
        buyer.money = 499;
        assertNotNull(rules.buy(book, buyer, seller, l.id, NOW));
        buyer.money = 500;
        buyer.stashCapacity = 0;
        assertNotNull(rules.buy(book, buyer, seller, l.id, NOW));
        buyer.stashCapacity = 1;
        buyer.ips.add("local");
        seller.ips.add("local");
        rules = new MarketRules(CATALOG, Map.of("block-same-ip", true, "daily-player-income-cap", 475));
        assertNotNull(rules.buy(book, buyer, seller, l.id, NOW));
        buyer.ips.clear();
        buyer.marketDay = LocalDate.of(2026, 12, 13).toEpochDay();
        buyer.marketIncome = 466;
        assertNotNull(rules.buy(book, buyer, seller, l.id, NOW));
        buyer.marketIncome = 0;
        seller.marketDay = buyer.marketDay;
        seller.marketIncome = 1;
        assertNotNull(rules.buy(book, buyer, seller, l.id, NOW));
        assertEquals(500, buyer.money);
        assertNull(rules.buy(book, buyer, seller, l.id, NOW + 120000));
        assertEquals(475, seller.marketIncome);
    }

    @Test void virtualBuyersRespectAgePriceDailyQuotaAndRarity() {
        rules = new MarketRules(CATALOG, Map.of("virtual-daily-cap", 1));
        var l = list(350);
        assertEquals(0, rules.virtualChance(book, l, NOW + 44999));
        assertEquals(0.3, rules.virtualChance(book, l, NOW + 45000));
        assertNull(rules.process(book, seller, l.id, NOW + 45000, 0.1));
        assertEquals(0, seller.marketIncome);
        assertTrue(book.reference.isEmpty());
        assertEquals(1, book.history.get("screws").size());
        seller.stash.add(new ItemRecord("screws", 2));
        var next = list(420);
        assertEquals(0, rules.virtualChance(book, next, NOW + 60000));
        assertEquals(0.04, rules.virtualChance(book, next, NOW + 120000));
        assertEquals(0, rules.virtualPrice(new ItemRecord("gold_bar", 1)));
    }
}
