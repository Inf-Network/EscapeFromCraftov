package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

final class CrateCursorTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final Profile owner = new Profile(UUID.randomUUID(), "Owner");
    private final LootPickups pickups = new LootPickups();
    private final List<LootPickups.Find> finds = new ArrayList<>();
    private final Crate box = new Crate(() -> List.of(new ItemRecord("screws", 5)));

    private CrateCursor cursor(Cargo bag) {
        return cursor(bag, box.view(null, "crate", 0, new Random(2), 10), new SharedDeposit(box, 3).snapshot(bag));
    }

    private CrateCursor cursor(Cargo bag, Crate.View view, SharedDeposit.Snapshot handoff) {
        return new CrateCursor(box, view, bag, new CrateKeys(bag, handoff), handoff, pickups, finds::addAll, CATALOG);
    }

    @Test void evenDragCapsEachDestinationAndCountsOneDiscoveryAcrossTheRemainder() {
        owner.loadout.put(4, new ItemRecord("screws", 4));
        var bag = new Cargo(CATALOG, owner, true);
        var first = cursor(bag);
        var selected = first.select(false, 0, false);
        var result = first.drag(selected, List.of(3, 4), false);
        assertTrue(result.moved());
        assertEquals(2, bag.at(3).amount);
        assertEquals(5, bag.at(4).amount);
        assertEquals(2, result.remaining().amount());
        assertEquals(2, box.search().getFirst().amount);
        assertFalse(first.drag(selected, List.of(5, 6), false).moved());
        var next = cursor(bag).drag(result.remaining(), List.of(5, 6), true);
        assertTrue(next.moved());
        assertNull(next.remaining());
        assertEquals(1, bag.at(5).amount);
        assertEquals(1, bag.at(6).amount);
        assertTrue(box.depleted());
        assertEquals(2, finds.size());
        assertEquals(finds.getFirst(), finds.getLast());
    }

    @Test void carryDragSpendsOnlyTheSelectedHalfAndNeverAuthorizesADeposit() {
        owner.loadout.put(3, new ItemRecord("tape", 5));
        var bag = new Cargo(CATALOG, owner, true);
        var c = cursor(bag);
        var half = c.select(true, 3, true);
        assertFalse(c.drag(half, List.of(4, 3), false).moved());
        assertFalse(c.drag(half, List.of(4, 5, 6, 7), true).moved());
        var result = c.drag(half, List.of(4, 5, 6), true);
        assertTrue(result.moved());
        assertNull(result.remaining());
        assertEquals(2, bag.at(3).amount);
        for (int slot : List.of(4, 5, 6)) {
            assertEquals(1, bag.at(slot).amount);
            assertFalse(bag.shareable(slot, bag.at(slot)));
        }
        assertFalse(c.drag(half, List.of(6, 7), true).moved());
        assertEquals(0, box.revision());
        assertTrue(finds.isEmpty());
    }

    @Test void invalidLaterCellsNeverLeaveAnEarlierCellChanged() {
        owner.loadout.put(4, new ItemRecord("tape", 2));
        owner.loadout.put(5, new ItemRecord("screws", 5));
        var bag = new Cargo(CATALOG, owner, true);
        var c = cursor(bag);
        var selected = c.select(false, 0, false);
        assertFalse(c.drag(selected, List.of(), false).moved());
        for (int slot : List.of(-1, 0, 1, 2, 3, 4, 5, 8, 9, 18, 36)) {
            assertFalse(c.drag(selected, List.of(3, slot), false).moved());
            assertNull(bag.at(3));
        }
        assertTrue(bag.consume(4, bag.at(4), 2));
        assertFalse(c.drag(selected, List.of(3, 4), true).moved());
        assertNull(bag.at(3));
        assertEquals(0, box.revision());
        assertTrue(finds.isEmpty());
    }

    @Test void aFullBagCannotTurnADragIntoAnExchange() {
        for (int i = 3; i <= 7; i++) owner.loadout.put(i, new ItemRecord("screws", 5));
        var bag = new Cargo(CATALOG, owner, true);
        var c = cursor(bag);
        assertFalse(c.drag(c.select(false, 0, false), List.of(4, 5), false).moved());
        for (int i = 3; i <= 7; i++) assertEquals(5, bag.at(i).amount);
        assertEquals(5, box.search().getFirst().amount);
        assertEquals(0, box.revision());
    }

    @Test void sourceMetadataOrAnIdenticalReplacementCannotAuthorizeTheGesture() {
        var bag = new Cargo(CATALOG, owner, true);
        assertTrue(bag.accept(new ItemRecord("tape", 5), -1));
        var c = cursor(bag);
        var selected = c.select(true, 3, false);
        assertTrue(c.canDrag(selected));
        assertTrue(bag.consume(3, bag.at(3), 5));
        assertTrue(bag.accept(new ItemRecord("tape", 5), -1));
        assertFalse(c.drag(selected, List.of(4, 5), true).moved());
        var top = c.select(false, 0, false);
        box.search().getFirst().extraJson = "{}";
        assertFalse(c.drag(top, List.of(4, 5), false).moved());
        assertFalse(c.select(false, 0, false).draggable());
        var item = box.search().getFirst();
        item.extraJson = null;
        item.uid = "unique";
        assertFalse(c.select(false, 0, false).draggable());
        item.uid = null;
        item.kit = true;
        assertFalse(c.select(false, 0, false).draggable());
        item.kit = null;
        item.test = true;
        assertFalse(c.select(false, 0, false).draggable());
        assertEquals(1, bag.used());
        assertTrue(finds.isEmpty());
    }

    @Test void twoSelectionsGrantNothingAndOnlyOneCanCommit() {
        var a = new Cargo(CATALOG, owner, true);
        var b = new Cargo(CATALOG, new Profile(UUID.randomUUID(), "Rival"), true);
        var first = cursor(a);
        var second = cursor(b);
        var left = first.select(false, 0, false);
        var right = second.select(false, 0, false);
        assertEquals(5, box.search().getFirst().amount);
        assertEquals(0, a.used() + b.used());
        assertTrue(finds.isEmpty());
        assertTrue(second.place(right, true, 4, false));
        assertFalse(first.place(left, true, 3, false));
        assertFalse(second.place(right, true, 5, false));
        assertEquals(1, finds.size());
        assertTrue(box.search().isEmpty());
        assertEquals(0, a.used());
        assertEquals(5, b.at(4).amount);
    }

    @Test void exactBagTargetsSplitAndMergeWithoutUsingLockedOrFixedCells() {
        owner.loadout.put(Cargo.PACK, new ItemRecord("pack_1", 1));
        var bag = new Cargo(CATALOG, owner, true);
        var cursor = cursor(bag);
        var top = cursor.select(false, 0, false);
        for (int slot : new int[]{-1, 0, 2, 8, 9, 36, 37, 40}) assertFalse(cursor.place(top, true, slot, false));
        assertTrue(cursor.place(top, true, 18, true));
        assertEquals(1, bag.at(18).amount);
        assertEquals(4, box.search().getFirst().amount);
        cursor = cursor(bag);
        assertTrue(cursor.place(cursor.select(false, 0, false), true, 18, false));
        assertEquals(finds.getFirst().origin(), finds.getLast().origin());
        assertEquals(5, bag.at(18).amount);
        cursor = cursor(bag);
        var half = cursor.select(true, 18, true);
        assertEquals(3, half.amount());
        assertTrue(cursor.place(half, true, 3, false));
        assertEquals(3, bag.at(3).amount);
        assertEquals(2, bag.at(18).amount);
        assertFalse(cursor.place(half, true, 4, true));
        cursor = cursor(bag);
        assertTrue(cursor.place(cursor.select(true, 3, false), true, 18, true));
        assertEquals(2, bag.at(3).amount);
        assertEquals(3, bag.at(18).amount);
    }

    @Test void halfStackSpendsOnlyTheSelectedUnitsAcrossSeveralCells() {
        owner.loadout.put(3, new ItemRecord("tape", 5));
        var bag = new Cargo(CATALOG, owner, true);
        var first = cursor(bag);
        var half = first.select(true, 3, true);
        var selection = half;
        for (int slot = 4; slot <= 6; slot++) {
            var current = cursor(bag);
            assertEquals(7 - slot, selection.amount());
            var result = current.commit(selection, true, slot, true);
            assertTrue(result.moved());
            assertEquals(1, bag.at(slot).amount);
            assertFalse(bag.shareable(slot, bag.at(slot)));
            assertFalse(first.commit(half, true, 7, true).moved());
            selection = result.remaining();
        }
        assertNull(selection);
        assertNull(bag.at(7));
        assertEquals(2, bag.at(3).amount);
        assertFalse(bag.shareable(3, bag.at(3)));
        assertEquals(0, box.revision());
        assertTrue(finds.isEmpty());
    }

    @Test void finalUnitCannotSwapWithAnUnrelatedStackOrMoveBackUp() {
        var bag = new Cargo(CATALOG, owner, true);
        assertTrue(bag.accept(new ItemRecord("tape", 2), -1));
        assertTrue(bag.accept(new ItemRecord("battery", 1), -1));
        var first = cursor(bag);
        var rest = first.commit(first.select(true, 3, false), true, 5, true).remaining();
        assertEquals(1, rest.amount());
        assertTrue(bag.shareable(3, bag.at(3)));
        var next = cursor(bag);
        for (boolean one : List.of(true, false)) {
            assertFalse(next.commit(rest, true, 4, one).moved());
            assertFalse(next.commit(rest, false, 0, one).moved());
            assertFalse(next.commit(rest, false, 2, one).moved());
        }
        assertEquals(0, box.revision());
        assertEquals("battery", bag.at(4).id);
        assertTrue(next.commit(rest, true, 5, true).moved());
        assertEquals(2, bag.at(5).amount);
        assertNull(bag.at(3));
    }

    @Test void repeatedPickupsPreserveTheRollAndOnlyAcceptTheRenderedDestination() {
        var bag = new Cargo(CATALOG, owner, true);
        assertTrue(bag.accept(new ItemRecord("tape", 1), -1));
        var c = cursor(bag);
        var first = c.select(false, 0, false);
        var next = c.commit(first, true, 4, true).remaining();
        assertFalse(c.commit(first, true, 5, true).moved());
        c = cursor(bag);
        assertTrue(bag.move(3, 5));
        assertFalse(c.commit(next, true, 5, true).moved());
        assertFalse(c.commit(next, true, Cargo.TERMINAL, true).moved());
        assertFalse(c.commit(next, true, 9, true).moved());
        var rest = c.commit(next, true, 4, true).remaining();
        assertEquals(3, rest.amount());
        var done = cursor(bag).commit(rest, true, 6, false);
        assertTrue(done.moved());
        assertNull(done.remaining());
        assertEquals(2, bag.at(4).amount);
        assertEquals(3, bag.at(6).amount);
        assertTrue(box.search().isEmpty());
        assertEquals(3, finds.size());
        assertEquals(1, finds.stream().distinct().count());
    }

    @Test void competingPickupAndIdenticalCarryReplacementInvalidateTheRemainder() {
        var a = new Cargo(CATALOG, owner, true);
        var b = new Cargo(CATALOG, new Profile(UUID.randomUUID(), "Other"), true);
        var first = cursor(a);
        var selection = first.commit(first.select(false, 0, false), true, 3, true).remaining();
        var stale = cursor(a);
        var rival = cursor(b);
        assertTrue(rival.commit(rival.select(false, 0, false), true, 4, false).moved());
        assertFalse(stale.commit(selection, true, 4, true).moved());
        assertNull(a.at(4));
        assertEquals(1, a.at(3).amount);
        assertEquals(4, b.at(4).amount);
        var next = cursor(b);
        var source = next.select(true, 4, false);
        var rest = next.commit(source, true, 3, true).remaining();
        assertTrue(b.consume(4, b.at(4), 3));
        assertTrue(b.consume(3, b.at(3), 1));
        assertTrue(b.accept(new ItemRecord("screws", 3), -1));
        assertTrue(b.move(3, 4));
        assertFalse(cursor(b).commit(rest, true, 5, true).moved());
        assertNull(b.at(5));
        assertEquals(3, b.at(4).amount);
    }

    @Test void aReturnedStackKeepsItsOriginEvenWhenToppedUpAndTakenInParts() {
        var bag = new Cargo(CATALOG, owner, true);
        assertTrue(bag.accept(new ItemRecord("tape", 5), -1));
        var c = cursor(bag);
        assertTrue(c.place(c.select(true, 3, true), false, 5, false));
        assertEquals(3, box.search().get(1).amount);
        c = cursor(bag);
        assertTrue(c.place(c.select(true, 3, false), false, 1, true));
        assertEquals(4, box.search().get(1).amount);
        assertEquals(1, bag.at(3).amount);
        c = cursor(bag);
        assertTrue(c.place(c.select(false, 1, false), true, 4, true));
        assertEquals(3, box.search().get(1).amount);
        assertEquals(1, box.natural(box.search()).size());
        assertTrue(finds.isEmpty());
        c = cursor(bag);
        assertTrue(c.place(c.select(true, 4, false), false, 0, false));
        assertEquals("screws", bag.at(4).id);
        assertEquals(5, bag.at(4).amount);
        assertTrue(box.natural(box.search()).isEmpty());
        assertEquals(1, finds.size());
        assertEquals(5, bag.at(3).amount + box.search().stream().mapToInt(i -> i.amount).sum());
    }

    @Test void changedSourceDestinationAndPublicEligibilityRejectEvenWhenIconsMatch() {
        var bag = new Cargo(CATALOG, owner, true);
        assertTrue(bag.accept(new ItemRecord("tape", 2), -1));
        var c = cursor(bag);
        var selected = c.select(true, 3, false);
        assertTrue(bag.consume(3, bag.at(3), 2));
        assertTrue(bag.accept(new ItemRecord("tape", 2), -1));
        assertFalse(c.place(selected, false, 4, false));
        assertFalse(c.place(c.select(false, 0, false), true, 3, false));
        c = cursor(bag);
        selected = c.select(true, 3, false);
        bag.at(3).extraJson = "{\"bound\":true}";
        assertFalse(c.place(selected, false, 0, false));
        assertEquals(0, box.revision());
        assertEquals(2, bag.at(3).amount);
        assertEquals(5, box.search().getFirst().amount);
    }

    @Test void deploymentStockAndBoundItemsCannotEnterPublicCellsInEitherDirection() {
        owner.loadout.put(3, new ItemRecord("tape", 3));
        for (Consumer<ItemRecord> mark : List.<Consumer<ItemRecord>>of(
                i -> i.kit = true, i -> i.test = true, i -> i.insured = "ticket", i -> i.uid = "award",
                i -> i.extraJson = "{\"future\":1}")) {
            var fresh = new Cargo(CATALOG, owner, true);
            assertTrue(fresh.accept(new ItemRecord("battery", 1), -1));
            mark.accept(fresh.at(4));
            var c = cursor(fresh);
            for (int slot : new int[]{3, 4}) {
                var source = c.select(true, slot, false);
                assertFalse(c.place(source, false, 1, false));
                assertFalse(c.place(source, false, 0, false));
                assertFalse(c.place(c.select(false, 0, false), true, slot, false));
            }
        }
        assertEquals(0, box.revision());
        assertTrue(finds.isEmpty());
    }

    @Test void neverMixNaturalAndDepositedQuantitiesOrExpandTheSharedCapacity() {
        var bag = new Cargo(CATALOG, owner, true);
        assertTrue(bag.accept(new ItemRecord("screws", 3), -1));
        var picker = new Cargo(CATALOG, new Profile(UUID.randomUUID(), "Picker"), true);
        var first = cursor(picker);
        assertTrue(first.place(first.select(false, 0, false), true, 4, true));
        var view = box.view(null, "crate", 0, new Random(1), 0);
        var full = cursor(bag, view, new SharedDeposit(box, 1).snapshot(bag));
        var choice = full.select(true, 3, false);
        assertFalse(full.place(choice, false, 0, true));
        assertFalse(full.place(choice, false, 1, false));
        assertEquals(3, bag.at(3).amount);
        assertEquals(4, box.search().getFirst().amount);
        assertEquals(box.search(), box.natural(box.search()));
        var readOnly = cursor(bag, view, null);
        assertFalse(readOnly.place(readOnly.select(true, 3, false), false, 1, false));
        assertEquals(1, box.revision());
    }

    @Test void indivisibleExtensionsSurviveWholeTransfersAndRejectSingles() {
        var bag = new Cargo(CATALOG, owner, true);
        var record = box.search().getFirst();
        record.extraJson = "{\"future\":7}";
        var c = cursor(bag);
        var choice = c.select(false, 0, false);
        var single = c.commit(choice, true, 3, true);
        assertFalse(single.moved());
        assertNull(single.remaining());
        assertTrue(c.place(choice, true, 3, false));
        assertEquals(record.extraJson, bag.at(3).extraJson);
        c = cursor(bag);
        var half = c.select(true, 3, true);
        assertEquals(5, half.amount());
        assertFalse(c.place(half, true, 4, true));
        assertFalse(c.place(half, false, 0, false));
        assertEquals(5, bag.at(3).amount);
        assertTrue(box.search().isEmpty());
    }

    @Test void rewardIsOnlyConsumedWhenPlacedAndCanNeverBeReturned() {
        owner.luck.jackpots.put("master_chip", 1000);
        var luck = new PersonalLuck(CATALOG, owner.uuid, "raid", "NORMAL", 0, owner.luck);
        var bag = new Cargo(CATALOG, owner, true);
        assertTrue(bag.accept(new ItemRecord("tape", 1), -1));
        var view = box.view(luck, "crate", 0, new Random(3), 1);
        var c = cursor(bag, view, new SharedDeposit(box, 2).snapshot(bag));
        var reward = c.select(false, 1, false);
        assertNotNull(reward);
        assertFalse(c.place(reward, true, 3, false));
        assertFalse(c.place(c.select(true, 3, false), false, 1, false));
        assertTrue(c.place(reward, true, 4, false));
        assertFalse(c.place(reward, true, 5, false));
        assertNotNull(bag.at(4).uid);
        assertEquals(view.items().get(1).uid, bag.at(4).uid);
        assertEquals(1, finds.size());
        assertEquals(1, box.view(luck, "crate", 0, new Random(3), 2).items().size());
    }
}
