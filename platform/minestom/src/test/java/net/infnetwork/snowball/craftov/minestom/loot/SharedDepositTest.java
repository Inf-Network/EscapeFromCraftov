package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

final class SharedDepositTest {
    private static final LootCatalog ITEMS = new LootCatalog();
    private final Profile owner = new Profile(UUID.randomUUID(), "Owner");
    private final Cargo bag = new Cargo(ITEMS, owner, true);
    private final Random random = new Random(4);
    private final Crate crate = new Crate(List::of);
    private final SharedDeposit box = new SharedDeposit(crate, 2);

    private Crate.View open(Crate target) { return target.view(null, "crate", 0, random, 1); }

    @Test void requiresTheDisplayedBoxSourceAndStackAndLeavesEveryFailureUntouched() {
        var rolls = new AtomicInteger();
        var target = new Crate(() -> {
            rolls.incrementAndGet();
            return List.of(new ItemRecord("screws", 5));
        });
        var storage = new SharedDeposit(target, 2);
        assertTrue(bag.accept(ITEMS.create("screws", 5), -1));
        var item = bag.at(3);
        var unseen = storage.snapshot(bag);
        assertFalse(target.deposit(unseen, bag, 3));
        assertEquals(0, rolls.get());
        var first = open(target);
        var intent = storage.snapshot(bag);
        open(crate);
        assertFalse(crate.deposit(intent, bag, 3));
        assertFalse(target.deposit(intent, new Cargo(ITEMS, owner, true), 3));
        for (int slot : new int[]{-1, Cargo.KNIFE, Cargo.TERMINAL, 9, 18, Cargo.PACK, Cargo.HEAD, 40}) {
            assertFalse(target.deposit(intent, bag, slot));
        }
        assertSame(item, bag.at(3));
        assertEquals(0, target.revision());
        assertEquals(-1, intent.placedSlot());
        assertTrue(target.deposit(intent, bag, 3));
        assertEquals(1, intent.placedSlot());
        assertTrue(storage.deposited(target.search().getLast()));
        assertFalse(storage.deposited(target.search().getFirst()));
        assertNull(bag.at(3));
        assertEquals(1, target.revision());
        assertTrue(first.stale());
        assertFalse(first.transfer(0, it -> fail()));
        assertFalse(target.deposit(intent, bag, 3));
        item.amount = 1;
        assertEquals(List.of(5, 5), target.search().stream().map(i -> i.amount).toList());
        assertEquals(1, storage.natural(target.search()).size());
        assertSame(target.search().getFirst(), storage.natural(target.search()).getFirst());
        assertTrue(bag.accept(ITEMS.create("tape", 1), -1));
        assertFalse(target.deposit(storage.snapshot(bag), bag, 3));
        assertEquals("tape", bag.at(3).id);
        assertEquals(1, target.revision());
        assertEquals(1, rolls.get());
    }

    @Test void staleClickCannotConsumeAReplacementOrAChangedAmount() {
        open(crate);
        assertTrue(bag.accept(ITEMS.create("screws", 4), -1));
        var old = box.snapshot(bag);
        assertTrue(bag.consume(3, bag.at(3), 1));
        assertFalse(crate.deposit(old, bag, 3));
        var changed = box.snapshot(bag);
        assertTrue(bag.consume(3, bag.at(3), 3));
        assertTrue(bag.accept(ITEMS.create("screws", 3), -1));
        assertFalse(crate.deposit(changed, bag, 3));
        assertEquals(3, bag.at(3).amount);
        assertEquals(0, crate.revision());
        assertTrue(crate.search().isEmpty());
    }

    @Test void onlyOneViewerCanFillTheLastSlotAndItCanBePickedUpOnlyOnce() {
        var one = new SharedDeposit(crate, 1);
        var other = new Cargo(ITEMS, new Profile(UUID.randomUUID(), "Other"), true);
        assertTrue(bag.accept(ITEMS.create("screws", 2), -1));
        assertTrue(other.accept(ITEMS.create("tape", 1), -1));
        open(crate);
        var a = one.snapshot(bag);
        var b = one.snapshot(other);
        assertTrue(crate.deposit(a, bag, 3));
        assertFalse(crate.deposit(b, other, 3));
        var first = open(crate);
        var second = open(crate);
        assertTrue(first.transfer(0, item -> other.accept(item, -1)));
        assertFalse(second.transfer(0, item -> bag.accept(item, -1)));
        assertFalse(crate.deposit(b, other, 3));
        assertTrue(crate.deposit(one.snapshot(other), other, 3));
        assertEquals("tape", crate.search().getFirst().id);
        assertEquals(2, other.at(4).amount);
        assertEquals(0, bag.used());
        assertTrue(one.natural(crate.search()).isEmpty());
    }

    @Test void refusesBoundInvalidAndNestedStacksEvenAfterTheSnapshot() {
        open(crate);
        for (Consumer<ItemRecord> tamper : List.<Consumer<ItemRecord>>of(
                i -> i.test = true, i -> i.kit = true, i -> i.uid = "private", i -> i.insured = "owner:raid",
                i -> i.insuredAs = i.copy(), i -> i.amount = 0, i -> i.amount = 6, i -> i.id = "unknown",
                i -> i.optic = "tape", i -> i.extraJson = "{\"bound\":true}", i -> i.dura = Double.NaN,
                i -> i.contents = List.of(new ItemRecord("tape", 1)))) {
            var source = new Cargo(ITEMS, owner, true);
            assertTrue(source.accept(ITEMS.create("screws", 1), -1));
            var snap = box.snapshot(source);
            var record = source.at(3);
            tamper.accept(record);
            assertFalse(crate.deposit(snap, source, 3));
            assertFalse(box.snapshot(source).selectable(3));
            assertSame(record, source.at(3));
        }
        var lobby = new Cargo(ITEMS, owner, false);
        assertTrue(lobby.accept(ITEMS.create("screws", 1), -1));
        assertFalse(crate.deposit(box.snapshot(lobby), lobby, 3));
        assertTrue(crate.search().isEmpty());
        assertEquals(0, crate.revision());
    }

    @Test void departureFloorSurvivesMovesSecureSplitsAndMergesAndCannotBeCoveredBySamples() {
        open(crate);
        owner.loadout.put(3, ITEMS.create("screws", 3));
        owner.secure.add(ITEMS.create("screws", 1));
        var source = new Cargo(ITEMS, owner, true);
        assertTrue(source.unprotect(0));
        assertTrue(source.move(3, 4));
        var sample = ITEMS.create("screws", 5);
        sample.test = true;
        assertTrue(source.accept(sample, -1));
        assertFalse(crate.deposit(box.snapshot(source), source, 3));
        assertFalse(crate.deposit(box.snapshot(source), source, 4));
        assertTrue(source.accept(ITEMS.create("screws", 3), -1));
        assertEquals(5, source.at(4).amount);
        assertEquals(2, source.at(5).amount);
        assertFalse(crate.deposit(box.snapshot(source), source, 4));
        assertTrue(crate.deposit(box.snapshot(source), source, 5));
        assertEquals(2, crate.search().getFirst().amount);
        assertFalse(crate.deposit(box.snapshot(source), source, 4));
    }

    @Test void simultaneousWindowsCannotSpendTheSameSurplusAgainstTwoDifferentCrates() {
        var other = new Crate(List::of);
        open(crate);
        open(other);
        owner.loadout.put(3, ITEMS.create("gold_bar", 2));
        var source = new Cargo(ITEMS, owner, true);
        assertTrue(source.accept(ITEMS.create("gold_bar", 2), -1));
        var first = box.snapshot(source);
        var next = new SharedDeposit(other, 1).snapshot(source);
        assertTrue(first.selectable(3));
        assertTrue(next.selectable(4));
        assertTrue(crate.deposit(first, source, 3));
        assertFalse(other.deposit(next, source, 4));
        assertTrue(other.search().isEmpty());
        assertEquals(2, source.at(4).amount);
        assertEquals(2, crate.search().getFirst().amount);
    }

    @Test void ordinaryDurableLootRetainsConditionAndRivalPickupInvalidatesOldWindows() {
        open(crate);
        var supply = ITEMS.create("medkit_s", 1);
        supply.dura = 10.0;
        assertTrue(bag.accept(supply, -1));
        var previous = box.snapshot(bag);
        bag.at(3).dura = 8.0;
        assertFalse(crate.deposit(previous, bag, 3));
        assertTrue(crate.deposit(box.snapshot(bag), bag, 3));
        var displayed = open(crate);
        var haul = crate.takeBest(ITEMS);
        assertEquals(1, haul.size());
        assertEquals(8.0, haul.getFirst().dura);
        assertTrue(displayed.stale());
        assertFalse(displayed.transfer(0, item -> fail()));
        assertTrue(crate.search().isEmpty());
        assertTrue(crate.takeBest(ITEMS).isEmpty());
    }

    @Test void privateOfferIsNotACellAndAnUnclaimedOfferSurvivesPublicDeposits() {
        owner.luck.jackpots.put("master_chip", 1000);
        var luck = new PersonalLuck(ITEMS, owner.uuid, "r", "NORMAL", 0, owner.luck);
        var first = crate.view(luck, "crate", 0, random, 1);
        var award = first.items().getFirst();
        assertNotNull(award.uid);
        assertTrue(bag.accept(ITEMS.create("screws", 1), -1));
        assertTrue(crate.deposit(box.snapshot(bag), bag, 3));
        assertTrue(first.stale());
        assertFalse(first.transfer(0, item -> fail()));
        assertEquals(1, open(crate).items().size());
        var refreshed = crate.view(luck, "crate", 0, random, 2);
        assertSame(award, refreshed.items().getLast());
        assertTrue(refreshed.transfer(1, item -> bag.accept(item, -1)));
        assertFalse(crate.deposit(box.snapshot(bag), bag, 3));
        assertEquals(award.uid, bag.at(3).uid);
        assertEquals(1, luck.searches());
        assertEquals(1, crate.search().size());
    }

    @Test void playerDepositsAloneCannotBecomeANaturalDiscoveryOrUnlockAnotherPityRoll() {
        var initial = open(crate);
        assertTrue(initial.firstDisplay());
        assertTrue(bag.accept(ITEMS.create("master_chip", 1), -1));
        assertTrue(crate.deposit(box.snapshot(bag), bag, 3));
        var third = new Profile(UUID.randomUUID(), "Third");
        third.luck.jackpots.put("master_chip", 1000);
        var session = new PersonalLuck(ITEMS, third.uuid, "r", "NORMAL", 0, third.luck);
        assertNull(session.prepare(crate, "crate", 0, box.natural(crate.search()), false, random, 2));
        assertEquals(0, session.searches());
        assertEquals(1, open(crate).items().size());
        var next = new Crate(List::of).view(session, "crate", 0, random, 3);
        assertEquals("master_chip", next.items().getFirst().id);
        assertNotNull(next.items().getFirst().uid);
    }
}
