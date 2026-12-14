package net.infnetwork.snowball.craftov.minestom.cosmetic;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class PresetsTest {
    private final LootCatalog catalog = new LootCatalog();
    private final Trader trader = new Trader(catalog);
    private final Presets presets = new Presets(catalog, trader);
    private final Profile p = new Profile();

    @Test void onlyTheNextSlotCanBeAppendedAndFullListsHaveNoExtraSlot() {
        for (int next = 0; next < Presets.MAX; next++) {
            for (int gap = next + 1; gap < Presets.MAX; gap++) {
                assertFalse(presets.capture(p, gap).changed());
                assertEquals(next, p.presets.size());
            }
            assertTrue(presets.capture(p, next).changed());
            assertEquals("方案 " + (next + 1), p.presets.get(next).name);
        }
        assertFalse(presets.capture(p, Presets.MAX).changed());
        assertTrue(presets.delete(p, Presets.MAX - 1).changed());
        assertTrue(presets.capture(p, Presets.MAX - 1).changed());
        assertEquals("方案 5", p.presets.getLast().name);
    }

    @Test void fiveReplaceableListsNeverIncludeTheFixedSlotsOrBorrowedItems() {
        p.loadout.put(2, new ItemRecord("knife_starter", 1));
        p.loadout.put(8, new ItemRecord("bandage", 1));
        var trial = new ItemRecord("bandage", 1);
        trial.test = true;
        p.loadout.put(4, trial);
        for (int i = 0; i < 5; i++) assertTrue(presets.capture(p, i).changed());
        assertTrue(p.presets.getFirst().slots.isEmpty());
        assertFalse(presets.capture(p, 5).changed());
        p.presets.getFirst().extraJson = "{\"future\":4}";
        p.loadout.put(3, new ItemRecord("bandage", 2));
        assertTrue(presets.capture(p, 0).changed());
        var preset = p.presets.getFirst();
        assertEquals("{\"future\":4}", preset.extraJson);
        assertEquals(2, preset.amounts.get(3));
        assertEquals(1840, presets.estimate(preset));
        assertTrue(presets.delete(p, 0).changed());
        assertEquals(4, p.presets.size());
    }

    @Test void applyingUsesRealRecordsBeforeBuyingAndNeverMutatesTheOldStack() {
        p.money = 200000;
        p.secure.add(new ItemRecord("screws", 1));
        var stock = new ItemRecord("bandage", 4);
        stock.extraJson = "{\"future\":true}";
        p.stash.add(stock);
        var preset = new Profile.Preset("出发");
        p.presets.add(preset);
        preset.slots.put(9, "bandage");
        preset.amounts.put(9, 2);
        preset.slots.put(Cargo.RIG, "rig_1");
        preset.slots.put(3, "unknown_future");
        preset.slots.put(4, "knife_tactical");
        assertTrue(presets.apply(p, 0).changed());
        assertEquals(200000 - trader.price("rig_1", false), p.money);
        assertEquals(4, stock.amount);
        assertEquals(2, p.stash.getFirst().amount);
        assertEquals(2, p.loadout.get(9).amount);
        assertEquals(stock.extraJson, p.loadout.get(9).extraJson);
        assertEquals(stock.extraJson, p.stash.getFirst().extraJson);
        assertEquals(2, p.loadout.size());
        assertTrue(p.knives.isEmpty());
        assertEquals("screws", p.secure.getFirst().id);
    }

    @Test void presetQuotesAndPurchasesOnlyUseTheRetailTabs() {
        var plan = new Profile.Preset("采购");
        p.presets.add(plan);
        p.money = 100_000;
        assertTrue(catalog.shop().contains("screws"));
        assertFalse(trader.buy(p, "screws", false).changed());
        plan.slots.put(3, "screws");
        plan.slots.put(4, "bandage");
        plan.amounts.put(4, 2);
        long price = trader.cost("bandage", 2);
        assertEquals(price, presets.estimate(plan));
        assertTrue(presets.apply(p, 0).changed());
        assertEquals(100_000 - price, p.money);
        assertNull(p.loadout.get(3));
        assertEquals(2, p.loadout.get(4).amount);
        assertTrue(p.stash.isEmpty());
    }

    @Test void anOwnedNonRetailItemCanStillBeEquippedWithoutAPurchase() {
        var plan = new Profile.Preset("自备");
        plan.slots.put(3, "screws");
        p.presets.add(plan);
        p.stash.add(new ItemRecord("screws", 1));
        assertEquals(0, presets.estimate(plan));
        assertTrue(presets.apply(p, 0).changed());
        assertEquals("screws", p.loadout.get(3).id);
        assertTrue(p.stash.isEmpty());
        assertEquals(0, p.money);
    }

    @Test void missingContainerCannotSpendMoneyOrUnpackStorage() {
        var packed = new ItemRecord("rig_1", 1);
        packed.contents = List.of(new ItemRecord("screws", 1));
        p.stash.add(packed);
        p.money = 1000;
        var preset = new Profile.Preset("出发");
        p.presets.add(preset);
        preset.slots.put(Cargo.RIG, "rig_1");
        preset.slots.put(9, "bandage");
        presets.apply(p, 0);
        assertSame(packed, p.stash.getFirst());
        assertEquals(1000, p.money);
        assertTrue(p.loadout.isEmpty());
        p.loadout.put(3, new ItemRecord("bandage", 1));
        p.stashCapacity = 2;
        assertFalse(presets.apply(p, 0).changed());
        assertEquals(1, p.loadout.size());
        assertEquals(1, p.stash.size());
    }

    @Test void neverClonesAUniqueIdOrBuysForInvalidCells() {
        var unique = new ItemRecord("bandage", 2);
        unique.uid = "one-legacy-instance";
        p.stash.add(unique);
        p.money = 50000;
        var plan = new Profile.Preset("旧版");
        plan.slots.put(3, "bandage");
        plan.slots.put(-1, "medkit_s");
        plan.slots.put(8, "medkit_s");
        plan.slots.put(42, "medkit_s");
        plan.slots.put(5, "medkit_s");
        plan.amounts.put(5, -1);
        p.presets.add(plan);
        presets.apply(p, 0);
        assertEquals(50000, p.money);
        assertEquals(List.of(unique), p.stash);
        assertEquals(2, unique.amount);
        assertTrue(p.loadout.isEmpty());
    }
}
