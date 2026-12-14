package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class LootPickupsTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final LootPickups notices = new LootPickups();
    private final List<LootPickups.Find> seen = new ArrayList<>();
    private final Random random = new Random(22);
    private final Profile p = new Profile(UUID.randomUUID(), "Finder");

    private Crate.View open(Crate box) { return box.view(null, "crate", 0, random, 1); }

    @Test void partialSecurePickupAndCarryRemainderUseOneIdentityAcrossReopens() {
        var original = new ItemRecord("gold_bar", 2);
        var box = new Crate(() -> List.of(original));
        var first = open(box);
        var other = open(box);
        p.secure.add(new ItemRecord("radio", 1));
        p.secure.add(new ItemRecord("gold_bar", 1));
        var bag = new Cargo(CATALOG, p, true);
        assertEquals(1, notices.collect(box, first, 0, false, bag::protectFromCrate, events -> {
            assertEquals(1, box.revision());
            assertEquals(1, box.search().getFirst().amount);
            assertThrows(UnsupportedOperationException.class, events::clear);
            seen.addAll(events);
        }));
        assertEquals(2, original.amount);
        assertEquals(0, notices.collect(box, other, 0, false, item -> fail(), events -> fail()));
        assertEquals(0, notices.collect(box, open(box), 0, false, bag::protectFromCrate, events -> fail()));
        assertEquals(1, notices.collect(box, open(box), 0, false, item -> bag.pickUp(item, 0), seen::addAll));
        assertEquals(2, seen.size());
        assertEquals(seen.getFirst(), seen.getLast());
        assertTrue(box.search().isEmpty());
        assertEquals(2, bag.secure().getLast().amount);
        assertEquals(1, bag.at(3).amount);
    }

    @Test void onlyAcceptedRecordsOfTheBatchArePublishedAfterCommit() {
        var trial = new ItemRecord("master_chip", 1);
        trial.test = true;
        var box = new Crate(() -> List.of(new ItemRecord("gold_bar", 1), trial, new ItemRecord("pocket_watch", 1)));
        assertEquals(2, notices.collect(box, open(box), 0, true, item -> item.id.equals("gold_bar") ? 0 : 1, seen::addAll));
        assertEquals(1, seen.size());
        assertEquals("pocket_watch", seen.getFirst().id());
        assertEquals("gold_bar", box.search().getFirst().id);
        assertEquals(2, box.revision());
    }

    @Test void depositedStockAndItsRemainderDoNotBecomeDiscoveries() {
        var box = new Crate(List::of);
        open(box);
        var bag = new Cargo(CATALOG, p, true);
        assertTrue(bag.accept(new ItemRecord("gold_bar", 2), 0));
        assertTrue(box.deposit(new SharedDeposit(box, 3).snapshot(bag), bag, 3));
        for (int i = 0; i < 2; i++) {
            assertEquals(1, notices.collect(box, open(box), 0, false, item -> 1, events -> fail()));
        }
        assertTrue(box.search().isEmpty());
    }

    @Test void copiedPlayerRemainsAreHandoffsEvenAfterSplittingButUidsKeepTheirKey() {
        var gold = new ItemRecord("gold_bar", 2);
        var numbered = new ItemRecord("master_chip", 1);
        numbered.uid = "personal";
        var box = new Crate(() -> List.of(gold, numbered));
        assertEquals(2, notices.collect(box, open(box), 0, true, item -> item.amount, seen::addAll));
        var lost = List.of(gold.copy(), numbered.copy());
        notices.playerRemains(lost);
        var body = new Crate(() -> lost);
        assertEquals(1, notices.collect(body, open(body), 0, false, item -> 1, events -> fail()));
        assertEquals(2, notices.collect(body, open(body), 0, true, item -> 1, seen::addAll));
        assertEquals(3, seen.size());
        assertEquals(seen.get(1), seen.get(2));
        assertEquals("uid:personal", seen.getLast().origin());
        assertNull(lost.getFirst().uid);
        assertEquals(2, lost.getFirst().amount);
        assertTrue(body.search().isEmpty());
    }

    @Test void scavengedDepositStaysSilentAlongsideFreshIdenticalGuardAndMapLoot() {
        var bag = new Cargo(CATALOG, p, true);
        var box = new Crate(() -> List.of(new ItemRecord("gold_bar", 2), new ItemRecord("gold_bar", 1)));
        assertEquals(1, notices.collect(box, open(box), 0, false, item -> bag.pickUp(item, 0), seen::addAll));
        assertTrue(box.deposit(new SharedDeposit(box, 3).snapshot(bag), bag, 3));
        assertEquals(1, notices.collect(box, open(box), 1, false, item -> 1, events -> fail()));
        var carried = box.takeBest(CATALOG, notices);
        assertEquals(2, carried.size());
        assertTrue(box.search().isEmpty());
        var drops = new ArrayList<ItemRecord>();
        drops.add(new ItemRecord("gold_bar", 1));
        drops.addAll(carried);
        var body = new Crate(() -> drops);
        assertEquals(3, notices.collect(body, open(body), 0, true, item -> 1, seen::addAll));
        assertEquals(3, seen.size()); // Initial pickup, guard roll and untouched map roll.
        assertEquals(3, seen.stream().distinct().count());
        assertTrue(drops.stream().allMatch(item -> item.uid == null && item.amount == 1));
    }

    @Test void scavengingTheRestOfANaturalRollKeepsItsFirstOrigin() {
        var box = new Crate(() -> List.of(new ItemRecord("gold_bar", 2)));
        assertEquals(1, notices.collect(box, open(box), 0, false, item -> 1, seen::addAll));
        var carried = box.takeBest(CATALOG, notices);
        var body = new Crate(() -> carried);
        assertEquals(1, notices.collect(body, open(body), 0, false, item -> 1, seen::addAll));
        assertEquals(2, seen.size());
        assertEquals(seen.getFirst(), seen.getLast());
    }

    @Test void privateAwardFailedPickupAndReplayLeaveOneReceiptAndOneSearch() {
        p.luck.jackpots.put("master_chip", 1000);
        var box = new Crate(List::of);
        var luck = new PersonalLuck(CATALOG, p.uuid, "r", "NORMAL", 1, p.luck);
        var view = box.view(luck, "crate", 0, random, 1);
        assertEquals(0, notices.collect(box, view, 0, false, item -> 0, events -> fail()));
        assertTrue(open(box).items().isEmpty());
        var bag = new Cargo(CATALOG, p, true);
        assertEquals(1, notices.collect(box, view, 0, false, bag::protectFromCrate, seen::addAll));
        assertEquals(0, notices.collect(box, view, 0, false, item -> fail(), events -> fail()));
        assertEquals(1, seen.size());
        assertEquals("master_chip", seen.getFirst().id());
        assertEquals("uid:" + bag.secure().getFirst().uid, seen.getFirst().origin());
        assertEquals(1, luck.searches());
        assertEquals(0, box.revision());
    }

    @Test void cancelledOrUnrevealedPageNeverCallsTheReceiver() {
        var box = new Crate(() -> List.of(new ItemRecord("gold_bar", 1)));
        box.clock(CATALOG, "crate");
        var view = box.preview(null, page -> true);
        assertNotNull(view);
        assertEquals(0, notices.collect(box, view, 0, true, item -> fail(), events -> fail()));
        assertNull(box.preview(null, page -> {
            assertEquals(0, notices.collect(box, page, 0, false, item -> fail(), events -> fail()));
            return false;
        }));
        assertEquals(0, box.revision());
    }

    @Test void failedNotificationCannotRollBackOrReplayTheTransfer() {
        var box = new Crate(() -> List.of(new ItemRecord("gold_bar", 1)));
        var page = open(box);
        var bag = new Cargo(CATALOG, p, true);
        assertEquals(1, notices.collect(box, page, 0, false, bag::protectFromCrate, events -> {
            throw new IllegalStateException("simulated viewer disconnect");
        }));
        assertTrue(box.search().isEmpty());
        assertEquals(1, box.revision());
        assertEquals(0, notices.collect(box, page, 0, false, item -> fail(), events -> fail()));
        assertEquals(1, bag.secure().size());
        assertEquals("gold_bar", bag.secure().getFirst().id);
    }
}
