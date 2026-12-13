package net.infnetwork.snowball.craftov.minestom.trader;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class TraderTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Trader SHOP = new Trader(CATALOG);
    private final Profile p = new Profile(UUID.randomUUID(), "Trader");

    @Test void catalogAndQuantitiesFollowPaper() {
        p.money = 100_000;
        assertFalse(SHOP.stock(Trader.Tab.WEAPON).contains("knife_starter"));
        assertFalse(SHOP.buy(p, "helmet_5", false).changed());
        assertFalse(SHOP.buy(p, "screws", false).changed());
        assertFalse(SHOP.buy(p, "missing", false).changed());
        assertEquals(30, SHOP.quantity("ammo_9_fmj", false));
        assertEquals(60, SHOP.quantity("ammo_9_fmj", true));
        assertEquals(920, SHOP.price("bandage", false));
        assertTrue(SHOP.buy(p, "bandage", true).changed());
        assertEquals(100_000 - 3 * 920, p.money);
        assertEquals(3, p.loadout.get(3).amount);
        assertTrue(SHOP.sell(p, 3).changed());
        assertFalse(SHOP.sell(p, 3).changed());
        assertEquals(1320, p.stat("sold_value"));
        assertEquals(100_000 - 2760 + 1320, p.money);
    }

    @Test void wearChargesAndNestedItemsAreValuedOnce() {
        ItemRecord item = new ItemRecord("armor_2", 1);
        item.dura = 30.0;
        assertEquals(5000, SHOP.value(item, false));
        var medicine = new ItemRecord("medkit_s", 1);
        medicine.dura = 0.0;
        assertEquals(350, SHOP.value(medicine, false));
        item.kit = true;
        item.contents = List.of(medicine);
        item.ammoType = "screws";
        item.ammo = 2;
        item.optic = "tape";
        item.attach = Map.of("part", "tape");
        assertEquals(1850, SHOP.value(item, true));
        assertEquals(6850, SHOP.value(item, false));
        item.test = true;
        assertEquals(0, SHOP.quote(item));
    }

    @Test void noRoomOrNoMoneyLeavesEvenAPartialStackUntouched() {
        p.money = 0;
        assertFalse(SHOP.buy(p, "bandage", false).changed());
        assertTrue(p.loadout.isEmpty());
        p.money = 5000;
        p.stashCapacity = 0;
        p.loadout.put(3, new ItemRecord("bandage", 2));
        for (int i = 4; i < 8; i++) p.loadout.put(i, new ItemRecord("splint", 2));
        assertFalse(SHOP.buy(p, "bandage", true).changed());
        assertEquals(5000, p.money);
        assertEquals(2, p.loadout.get(3).amount);
        assertTrue(p.stash.isEmpty());
        p.stashCapacity = 1;
        assertTrue(SHOP.buy(p, "bandage", true).changed());
        assertEquals(3, p.loadout.get(3).amount);
        assertEquals(2, p.stash.getFirst().amount);
        assertEquals(2240, p.money);
    }

    @Test void purchasesFillEmptyEquipmentBeforeUsingInventory() {
        p.money = 100_000;
        assertTrue(SHOP.buy(p, "pack_1", false).changed());
        assertTrue(SHOP.buy(p, "armor_1", false).changed());
        assertEquals("pack_1", p.loadout.get(36).id);
        assertEquals("armor_1", p.loadout.get(38).id);
        assertTrue(SHOP.buy(p, "armor_1", false).changed());
        assertEquals("armor_1", p.loadout.get(18).id);
        assertFalse(SHOP.sell(p, 38).changed());
    }

    @Test void assetLimitIncludesEscrowSecureMailboxAndClaimsButNotKnives() {
        p.money = 197_000;
        p.escortEscrow = 1000;
        p.stash.add(new ItemRecord("screws", 1));
        p.secure.add(new ItemRecord("tape", 1));
        p.mailbox.add(new ItemRecord("screws", 2));
        p.claims.add(new Profile.Claim(new ItemRecord("bandage", 1), 0));
        p.loadout.put(2, new ItemRecord("knife_tactical", 1));
        assertEquals(200_150, SHOP.assets(p));
        assertEquals(0, SHOP.gear(p));
        assertFalse(SHOP.kit(p, 2_000_000).changed());
        assertEquals(0, p.stat("free_kit_at"));
    }

    @Test void kitMarksEveryStackAndCooldownSurvivesALostLoadout() {
        long now = 4_000_000;
        p.money = SHOP.maxAssets;
        assertTrue(SHOP.kit(p, now).changed());
        assertTrue(p.loadout.values().stream().allMatch(ItemRecord::isKit));
        assertTrue(p.stash.stream().allMatch(ItemRecord::isKit));
        assertFalse(p.loadout.isEmpty());
        assertTrue(p.loadout.containsKey(37));
        assertFalse(SHOP.kit(p, now + 1).changed());
        p.loadout.clear();
        p.stash.clear();
        assertFalse(SHOP.kit(p, now + 1_199_999).changed());
        assertTrue(SHOP.kit(p, now + 1_200_000).changed());
    }

    @Test void kitPlacementFailureDoesNotStartCooldownOrGiveAnyItems() {
        for (int i = 3; i <= 7; i++) p.loadout.put(i, new ItemRecord("screws", 1));
        p.stashCapacity = 0;
        assertFalse(SHOP.kit(p, 3_000_000).changed());
        assertEquals(5, p.loadout.size());
        assertTrue(p.stash.isEmpty());
        assertEquals(0, p.stat("free_kit_at"));
    }

    @Test void batchSaleExcludesCollectiblesTrialsAndFreeItems() {
        var trial = new ItemRecord("screws", 1);
        trial.test = true;
        var free = new ItemRecord("bandage", 1);
        free.kit = true;
        p.loadout.put(3, new ItemRecord("screws", 2));
        p.loadout.put(4, new ItemRecord("master_chip", 1));
        p.loadout.put(5, trial);
        p.loadout.put(6, free);
        assertFalse(SHOP.sell(p, 5).changed());
        assertFalse(SHOP.sell(p, 6).changed());
        assertTrue(SHOP.sellValuables(p).changed());
        assertFalse(SHOP.sellValuables(p).changed());
        assertEquals(330, p.money);
        assertEquals(3, p.loadout.size());
    }
}
