package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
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
        var shared = crate.view(session, "crate", 0, random, 2);
        assertFalse(shared.firstDisplay());
        assertEquals(1, shared.items().size());
        assertSame(crate.search().getFirst(), shared.items().getFirst());
        assertNull(shared.items().getFirst().uid);
        assertEquals(0, session.searches());
        assertTrue(shared.transfer(0, item -> true));
        assertTrue(crate.search().isEmpty());
        var next = new Crate(List::of).view(session, "crate", 0, random, 3);
        assertEquals("master_chip", next.items().getFirst().id);
        assertNotNull(next.items().getFirst().uid);
    }

    @Test void depositedGoldCannotSuppressPityOrShiftTheDisplayedTransferIndices() {
        var natural = ITEMS.create("screws", 1);
        var mixed = new Crate(() -> List.of(natural));
        var deposits = new SharedDeposit(mixed, 2);
        open(mixed);
        assertTrue(bag.accept(ITEMS.create("pocket_watch", 1), -1));
        assertTrue(mixed.deposit(deposits.snapshot(bag), bag, 3));
        var gifted = mixed.search().getLast();
        var viewer = new Profile(UUID.randomUUID(), "Viewer");
        viewer.luck.pity.put("GOLD", 29);
        var luck = new PersonalLuck(ITEMS, viewer.uuid, "r", "NORMAL", 0, viewer.luck);
        var view = mixed.view(luck, "crate", 0, random, 1);
        assertEquals(3, view.items().size());
        assertSame(natural, view.items().get(0));
        assertSame(gifted, view.items().get(1));
        var award = view.items().get(2);
        assertNotNull(award.uid);
        assertEquals("GOLD", ITEMS.quality(award.id));
        assertTrue(view.transfer(0, item -> item == natural));
        var refreshed = mixed.view(luck, "crate", 0, random, 2);
        assertEquals(List.of(gifted, award), refreshed.items());
        assertEquals(1, luck.searches());
        assertTrue(refreshed.transfer(1, item -> item == award));
        assertTrue(refreshed.transfer(0, item -> item == gifted));
        assertTrue(mixed.search().isEmpty());
    }

    @Test void aHandoffDuringSearchLeavesTheCurrentNaturalTimerAndPartialOriginIntact() {
        var original = ITEMS.create("tape", 1);
        var next = ITEMS.create("master_chip", 1);
        var shared = new Crate(() -> List.of(original, next));
        var clock = shared.clock(ITEMS, "crate");
        int tick = 0;
        while (clock.revealed() == 0) clock.advance(++tick, null);
        for (int i = 0; i < 4; i++) assertFalse(clock.advance(++tick, null));
        var early = shared.preview(null, view -> true);
        var deposits = new SharedDeposit(shared, 3);
        assertTrue(bag.accept(ITEMS.create("screws", 5), -1));
        var intent = deposits.snapshot(bag);
        assertTrue(shared.deposit(intent, bag, 3));
        assertEquals(1, intent.placedSlot());
        assertTrue(early.stale());
        var middle = shared.preview(null, view -> true);
        assertEquals(2, middle.items().size());
        assertEquals(1, middle.hidden());
        assertEquals(1, middle.collect(1, false, item -> 2));
        var rest = shared.preview(null, view -> true);
        assertEquals(3, rest.items().get(1).amount);
        assertTrue(deposits.deposited(rest.items().get(1)));
        assertEquals(List.of(original), shared.natural(rest.items()));
        int left = ITEMS.searchTime(next) / 50 - 4;
        for (int i = 1; i < left; i++) assertFalse(clock.advance(++tick, null));
        assertTrue(clock.advance(++tick, null));
        assertSame(next, open(shared).items().getLast());
    }

    @Test void copiedRemaindersRetainOnlyTheirOwnOriginAcrossWrappersAndMultipleSplits() {
        open(crate);
        assertTrue(bag.accept(ITEMS.create("screws", 5), -1));
        assertTrue(crate.deposit(box.snapshot(bag), bag, 3));
        var stack = open(crate).items().getFirst();
        var reopened = new SharedDeposit(crate, 2);
        assertTrue(reopened.deposited(stack));
        var ordinary = stack.copy();
        var partial = stack.copy();
        partial.amount = 3;
        reopened.replace(stack, partial);
        assertFalse(box.deposited(stack));
        assertTrue(box.deposited(partial));
        assertEquals(List.of(ordinary), crate.natural(List.of(partial, ordinary)));
        var last = partial.copy();
        last.amount = 1;
        box.replace(partial, last);
        assertFalse(reopened.deposited(partial));
        assertTrue(reopened.natural(List.of(last)).isEmpty());
        var naturalRemainder = ordinary.copy();
        naturalRemainder.amount = 1;
        reopened.replace(ordinary, naturalRemainder);
        assertEquals(List.of(naturalRemainder), crate.natural(List.of(naturalRemainder, last)));
        assertFalse(new SharedDeposit(new Crate(List::of), 2).deposited(last));
        box.replace(last, null);
        assertFalse(reopened.deposited(last));
    }

    @Test void aRemainingPublicStackIsVisibleButNotALuckSearchForTheNextPlayer() {
        open(crate);
        assertTrue(bag.accept(ITEMS.create("screws", 5), -1));
        assertTrue(crate.deposit(box.snapshot(bag), bag, 3));
        var stack = open(crate).items().getFirst();
        stack.amount = 2;
        box.replace(stack, stack);
        assertPublicRemainder(crate, stack);
    }

    @Test void aCopiedRemainderCannotTurnIntoAnEmptyFirstRollForTheNextPlayer() {
        // Stage the shared cells after a partial pickup. The per-cell collector lives on #379.
        var cells = new ArrayList<ItemRecord>();
        var target = new Crate(() -> cells);
        var deposits = new SharedDeposit(target, 2);
        assertTrue(bag.accept(ITEMS.create("screws", 5), -1));
        assertTrue(deposits.snapshot(bag).insert(target, bag, 3, cells));
        var previous = cells.getFirst();
        var remainder = previous.copy();
        remainder.amount = 2;
        cells.set(0, remainder);
        deposits.replace(previous, remainder);
        assertPublicRemainder(target, remainder);
    }

    private void assertPublicRemainder(Crate target, ItemRecord stack) {
        var next = new Profile(UUID.randomUUID(), "Next");
        next.luck.jackpots.put("master_chip", 1000);
        var session = new PersonalLuck(ITEMS, next.uuid, "r", "NORMAL", 0, next.luck);
        var view = target.view(session, "crate", 0, random, 2);
        assertFalse(view.firstDisplay());
        assertEquals(List.of(stack), view.items());
        assertEquals(0, session.searches());
        assertTrue(view.transfer(0, item -> item.amount == 2));
        assertTrue(target.search().isEmpty());
        var award = new Crate(List::of).view(session, "crate", 0, random, 3).items().getFirst();
        assertEquals("master_chip", award.id);
        assertNotNull(award.uid);
    }
}
