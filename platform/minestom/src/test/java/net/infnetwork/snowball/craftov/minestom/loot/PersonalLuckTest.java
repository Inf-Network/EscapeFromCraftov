package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.loot.LootCatalog.Rarity.*;
import static org.junit.jupiter.api.Assertions.*;

final class PersonalLuckTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final long NOW = 1_800_000_000_000L;
    private final Profile p = new Profile(UUID.randomUUID(), "Ada");
    private final Crate box = new Crate(() -> List.of(new ItemRecord("screws", 1)));
    private final Random rng = new Random(318);

    private PersonalLuck start(Profile owner) {
        RaidRecovery.begin(owner, "r", "rustport", "NORMAL", false, 0, 0);
        return new PersonalLuck(CATALOG, owner.uuid, "r", "NORMAL", 100, owner.luck);
    }

    private Profile.Luck finish(PersonalLuck session, boolean extracted) {
        return session.settle(p, p.deployment, 0, extracted, 0, 0, 120, NOW);
    }

    @Test void aResidentCanEmptyABoxBeforeAnyPlayerStartsSearching() {
        var owner = start(p);
        assertEquals(1, box.takeBest(CATALOG).size());
        assertTrue(box.depleted());
        assertFalse(box.searched());
        assertEquals("箱子已空 · [潜行+右键] 寄放", Crates.hint(box, "杂物箱", true, owner));
        assertEquals(0, owner.searches());
        assertFalse(box.searched());
    }

    @Test void emptySharedBoxOnlyOffersOpenToTheOwnerOfAnOutstandingReward() {
        p.luck.jackpots.put("master_chip", 1000);
        var owner = start(p);
        assertEquals("[右键] 搜索 杂物箱", Crates.hint(box, "杂物箱", true, owner));
        assertEquals(0, owner.searches());
        var clock = box.clock(CATALOG, "crate");
        for (int tick = 1; !clock.ready(); tick++) clock.advance(tick, null);
        var view = box.view(owner, "crate", 0, rng, NOW);
        assertTrue(view.transfer(0, item -> true));
        assertTrue(box.depleted());
        assertEquals("[右键] 打开 杂物箱", Crates.hint(box, "杂物箱", true, owner));
        assertTrue(Crates.hint(box, "杂物箱", true, null).contains("寄放"));
        assertTrue(box.view(owner, "crate", 0, rng, NOW).transfer(0, item -> true));
        assertTrue(Crates.hint(box, "杂物箱", true, owner).contains("寄放"));
        assertEquals(1, owner.searches());
    }

    @Test void aPausedClockAndRejectedWindowCannotConsumeTheFirstSearchOrGuaranteedAward() {
        p.luck.jackpots.put("master_chip", 1000);
        p.luck.pity.put("GOLD", 12);
        var session = start(p);
        var clock = box.clock(CATALOG, "crate");
        assertFalse(clock.advance(1, null));
        assertNull(box.open(session, "crate", 0, rng, NOW, view -> fail("still searching")));
        assertEquals(0, session.searches());
        for (int tick = 100; tick < 200 && !clock.ready(); tick++) clock.advance(tick, null);
        assertTrue(clock.ready());
        assertNull(box.open(session, "crate", 0, rng, NOW, view -> {
            assertEquals("master_chip", view.items().getLast().id);
            assertEquals(0, session.searches());
            return false;
        }));
        var cancelled = finish(session, false);
        assertEquals(0, session.searches());
        assertEquals(12, cancelled.pity.get("GOLD"));
        assertEquals(1000, cancelled.jackpots.get("master_chip"));
        assertEquals(0, cancelled.quota);

        var first = box.view(session, "crate", 0, rng, NOW);
        var again = box.view(session, "crate", 0, rng, NOW);
        assertTrue(first.firstDisplay());
        assertFalse(again.firstDisplay());
        assertSame(first.items().getLast(), again.items().getLast());
        assertEquals(1, session.searches());
        var settled = finish(session, false);
        assertEquals(0, settled.jackpots.get("master_chip"));
        assertEquals(900_000, settled.quota);
    }

    @Test void preRolledEmptyCrateCountsOnlyForItsFirstViewer() {
        var empty = new Crate(List::of);
        var first = start(p);
        var next = start(new Profile(UUID.randomUUID(), "other"));
        assertTrue(empty.clock(CATALOG, "crate").ready());
        assertNull(empty.open(first, "crate", 0, rng, NOW, view -> false));
        assertTrue(empty.view(first, "crate", 0, rng, NOW).firstDisplay());
        assertFalse(empty.view(first, "crate", 0, rng, NOW).firstDisplay());
        assertFalse(empty.view(next, "crate", 0, rng, NOW).firstDisplay());
        assertEquals(1, first.searches());
        assertEquals(0, next.searches());
        assertEquals(1, finish(first, false).pity.get("GOLD"));
    }

    @Test void sharedRollRemainsIntactAndPrivateRewardsAreNotReplayed() {
        p.luck.jackpots.put("master_chip", 1000);
        var first = start(p);
        var other = start(new Profile(UUID.randomUUID(), "other"));
        var a = box.view(first, "crate", 0, rng, NOW);
        var b = box.view(other, "crate", 0, rng, NOW);
        assertEquals(1, b.items().size());
        assertSame(a.items().getFirst(), b.items().getFirst());
        var award = a.items().getLast();
        assertEquals("master_chip", award.id);
        assertNotNull(award.uid);
        assertFalse(a.transfer(1, item -> false));
        assertTrue(b.transfer(0, item -> true));
        assertTrue(a.stale());
        assertFalse(a.transfer(1, item -> true));
        var reopened = box.view(first, "crate", 0, rng, NOW);
        assertSame(award, reopened.items().getFirst());
        assertTrue(reopened.transfer(0, item -> true));
        assertFalse(reopened.transfer(0, item -> true));
        assertTrue(box.view(first, "crate", 0, rng, NOW).items().isEmpty());
        assertEquals(1, first.searches());
        assertEquals(1, other.searches());
        assertTrue(box.search().isEmpty());
        assertEquals(1, box.revision());
    }

    @Test void consumedBoxesAndSamplesAreExcludedAndAmmoCannotAdvanceOrResetPity() {
        p.luck.pity.put("GOLD", 29);
        var session = start(p);
        box.search();
        box.take(0, 0, new java.util.ArrayList<>());
        box.view(session, "crate", 0, rng, NOW);
        new Crate(List::of).view(session, "test_valuables", 0, rng, NOW);
        new Crate(List::of).view(session, "ammo_box", 0, rng, NOW);
        assertEquals(1, session.searches());
        assertEquals(29, finish(session, false).pity.get("GOLD"));
        assertTrue(CATALOG.finds("ammo_box", GOLD).isEmpty());
        assertTrue(CATALOG.finds("test_collectibles", RED).isEmpty());
        assertTrue(CATALOG.finds("crate", RED).stream().noneMatch(CATALOG::jackpot));
    }

    @Test void naturalGoldResetsPityAndRedisplayCannotResetItTwice() {
        p.luck.pity.put("GOLD", 29);
        var session = start(p);
        var natural = new Crate(() -> List.of(new ItemRecord(CATALOG.finds("crate", GOLD).getFirst(), 1)));
        assertEquals(1, natural.view(session, "crate", 0, rng, NOW).items().size());
        box.view(session, "crate", 0, rng, NOW);
        natural.view(session, "crate", 0, rng, NOW);
        assertEquals(1, finish(session, false).pity.get("GOLD"));
    }

    @Test void takingTheFirstGoldBeforeCompletionCannotAlsoAwardGoldPity() {
        p.luck.pity.put("GOLD", 29);
        var session = start(p);
        var gold = new ItemRecord(CATALOG.finds("crate", GOLD).getFirst(), 1);
        var natural = new Crate(() -> List.of(gold, new ItemRecord("screws", 1)));
        var clock = natural.clock(CATALOG, "crate");
        int tick = 0;
        while (clock.revealed() == 0) clock.advance(++tick, null);
        assertNull(natural.preview(session, v -> false));
        assertEquals(29, finish(session, false).pity.get("GOLD"));
        var view = natural.preview(session, v -> true);
        assertTrue(view.firstDisplay());
        assertEquals(0, finish(session, false).pity.get("GOLD"));
        assertEquals(1, view.collect(0, true, item -> item.amount));
        box.view(session, "crate", 0, rng, NOW);
        while (!clock.ready()) clock.advance(++tick, null);
        var finalView = natural.view(session, "crate", 0, rng, NOW);
        assertFalse(finalView.firstDisplay());
        assertEquals(List.of("screws"), finalView.items().stream().map(item -> item.id).toList());
        assertEquals(1, finish(session, false).pity.get("GOLD"));
    }

    @Test void teammateTakingHalfOfARevealedGoldStackDoesNotResetLaterPity() {
        var a = start(p);
        var b = start(new Profile(UUID.randomUUID(), "Other"));
        var crate = new Crate(() -> List.of(new ItemRecord("gold_bar", 2), new ItemRecord("tape", 1)));
        var clock = crate.clock(CATALOG, "crate");
        int tick = 0;
        while (clock.revealed() == 0) clock.advance(++tick, null);
        var first = crate.preview(a, view -> true);
        box.view(a, "crate", 0, rng, NOW);
        var other = crate.preview(b, view -> true);
        assertEquals(1, other.collect(0, false, item -> 1));
        assertTrue(first.stale());
        var again = crate.preview(a, view -> true);
        assertEquals(1, again.items().getFirst().amount);
        assertSame(first.items().getFirst(), crate.discovery(again.items().getFirst()));
        while (!clock.ready()) clock.advance(++tick, null);
        assertEquals(2, crate.view(a, "crate", 0, rng, NOW).items().size());
        assertEquals(1, finish(a, false).pity.get("GOLD"));
    }

    @Test void delayedPickupOfPrivateAwardPreservesLaterPity() {
        p.luck.pity.put("GOLD", 29);
        var session = start(p);
        var first = box.view(session, "crate", 0, rng, NOW);
        assertEquals(2, first.items().size());
        assertTrue(CATALOG.countsAs(first.items().getLast(), GOLD));
        assertFalse(first.transfer(1, item -> false));
        new Crate(List::of).view(session, "crate", 0, rng, NOW);
        var again = box.view(session, "crate", 0, rng, NOW);
        assertTrue(again.transfer(1, item -> true));
        assertFalse(first.transfer(1, item -> true));
        assertEquals(1, finish(session, false).pity.get("GOLD"));
        assertEquals(2, session.searches());
    }

    @Test void delayedPickupOfSharedFindPreservesLaterPityForEachPlayer() {
        var natural = new Crate(() -> List.of(new ItemRecord("helmet_6", 1)));
        var session = start(p);
        var other = start(new Profile(UUID.randomUUID(), "other"));
        natural.view(session, "crate", 0, rng, NOW);
        var old = natural.view(other, "crate", 0, rng, NOW);
        box.view(session, "crate", 0, rng, NOW);
        var again = natural.view(session, "crate", 0, rng, NOW);
        assertTrue(again.transfer(0, item -> true));
        assertFalse(old.transfer(0, item -> true));
        assertEquals(1, finish(session, false).pity.get("RED"));
        assertEquals(2, session.searches());
    }

    @Test void onlyOneJackpotPerRaidAndUnkeptRewardsReturnHalf() {
        p.luck.jackpots.putAll(Map.of("master_chip", 1000, "gold_crown", 1000));
        var session = start(p);
        box.view(session, "crate", 0, rng, NOW);
        var second = new Crate(List::of).view(session, "crate", 0, new Random(13), NOW);
        assertTrue(second.items().isEmpty());
        var luck = finish(session, false);
        assertEquals(900_000, luck.quota);
        assertEquals(0, luck.jackpots.get("master_chip"));
        assertEquals(700, luck.jackpots.get("gold_crown"));
        assertEquals(1000, p.luck.jackpots.get("master_chip"));
    }

    @Test void hiddenInNestedSecureOrOverflowCountsAsKept() {
        p.luck.pity.put("RED", 239);
        var session = start(p);
        var award = box.view(session, "crate", 0, rng, NOW).items().getLast();
        assertTrue(CATALOG.countsAs(award, RED));
        var bag = new ItemRecord("pack_1", 1);
        bag.contents = List.of(award.copy());
        p.secure.add(bag);
        var death = finish(session, false);
        assertEquals(0, death.quota);
        assertFalse(death.raids.getFirst().red);
        p.secure.clear();
        p.mailbox.add(bag);
        var out = finish(session, true);
        assertEquals(0, out.quota);
        assertTrue(out.raids.getFirst().red);
    }

    @Test void quotaNeverSpendsTwiceAndVoidLeavesOriginalCounters() {
        p.luck.quota = 1_200_000;
        var session = start(p);
        var zero = new Random() { @Override public double nextDouble() { return 0; } };
        var award = box.view(session, "crate", 0, zero, NOW).items().getLast();
        long price = CATALOG.value(award.id);
        assertTrue(price >= 100000 && price <= p.luck.quota);
        for (int i = 0; i < 5; i++) assertSame(award, box.view(session, "crate", 0, zero, NOW).items().getLast());
        var lost = finish(session, false);
        assertEquals(1_200_000 - price + Math.round(price * .5), lost.quota);
        assertTrue(RaidRecovery.voidRaid(p, 5000));
        assertEquals(1_200_000, p.luck.quota);
        assertTrue(p.luck.pity.isEmpty());
        assertTrue(p.luck.raids.isEmpty());
    }

    @Test void compensationOnlyChangesPersonalOverlayAndHasNoRefund() {
        p.luck.boostRaids = 2;
        var session = start(p);
        var zero = new Random() { @Override public double nextDouble() { return 0; } };
        var view = box.view(session, "vault", 2, zero, NOW);
        assertTrue(CATALOG.countsAs(view.items().getLast(), RED));
        assertEquals(1, box.search().size());
        assertTrue(CATALOG.rate("vault", 2, RED) > CATALOG.rate("vault", 0, RED));
        var lost = finish(session, false);
        assertEquals(1, lost.boostRaids);
        assertEquals(0, lost.quota);
    }

    @Test void currentInsuranceOffsetsLossBeforeIncomeAndCompensationWithoutDoubleCounting() {
        var helmet = new ItemRecord("helmet_6", 1);
        helmet.uid = "current";
        p.loadout.put(39, helmet);
        p.money = 7000;
        RaidRecovery.begin(p, "r", "rustport", "NORMAL", false, 5000, 2000);
        var session = new PersonalLuck(CATALOG, p.uuid, "r", "NORMAL", 100, p.luck);
        for (int i = 0; i < 3; i++) new Crate(List::of).view(session, "crate", 0, rng, NOW);
        p.loadout.clear();
        p.claims.add(new Profile.Claim(new ItemRecord("armor_5", 1), NOW + 60000));
        var returned = helmet.copy();
        returned.dura = 30.0; // Half durability returns 62.5% of 220,000.
        var pending = new Profile.Claim(returned, NOW + 60000);
        p.claims.add(pending);
        var uninsured = session.settle(p, p.deployment, 0, false, 0, 0, 4900, NOW);
        assertEquals(-227000, uninsured.raids.getFirst().net);
        assertEquals(3, uninsured.boostRaids);
        var result = session.settle(p, p.deployment, 0, false, 0, 0, 4900, NOW,
                List.of(pending, new Profile.Claim(returned.copy(), NOW + 60000)));
        assertEquals(-89500, result.raids.getFirst().net);
        assertEquals(0, result.boostRaids);
        assertFalse(result.raids.getFirst().compensated);
        assertFalse(result.raids.getFirst().red);
        assertEquals(CATALOG.luck().income("NORMAL", 0, 240, 3, CATALOG.luck().multiplier(result)), result.quota);
        assertTrue(result.quota < uninsured.quota);
        assertEquals(0, p.money);
        assertEquals(2, p.claims.size());
    }

    @Test void insuranceCannotIncreaseGainsOrCountGearAlreadyKept() {
        var helmet = new ItemRecord("helmet_6", 1);
        helmet.uid = "kept";
        p.loadout.put(39, helmet);
        p.loadout.put(38, new ItemRecord("armor_5", 1));
        var session = start(p);
        p.loadout.clear();
        p.secure.add(helmet);
        var duplicate = new Profile.Claim(helmet.copy(), NOW);
        var unchanged = session.settle(p, p.deployment, 0, false, 0, 0, 120, NOW, List.of(duplicate));
        assertEquals(-130000, unchanged.raids.getFirst().net);
        var active = List.of(new Profile.Claim(new ItemRecord("helmet_6", 1), NOW));
        var covered = session.settle(p, p.deployment, 0, false, 0, 0, 120, NOW, active);
        assertEquals(0, covered.raids.getFirst().net);
        assertEquals(0, covered.quota);
        p.secure.add(new ItemRecord("gold_crown", 1));
        var profit = session.settle(p, p.deployment, 0, false, 0, 0, 120, NOW, active);
        assertEquals(1070000, profit.raids.getFirst().net);
    }

    @Test void compensationRatesMatchThePaperReferenceDistribution() {
        // Expected singles per roll from tools/econ/luck.py Loot.rate with the bundled tables.
        assertEquals(.046808913934426225, CATALOG.rate("crate", 0, GOLD), 1e-12);
        assertEquals(.000719262295081967, CATALOG.rate("crate", 0, RED), 1e-12);
        assertEquals(.408583659512882, CATALOG.rate("crate", 2, GOLD), 1e-12);
        assertEquals(.011802036208511581, CATALOG.rate("crate", 2, RED), 1e-12);
        assertEquals(1.7785993325257952, CATALOG.rate("vault", 2, GOLD), 1e-12);
        assertEquals(.516784309692725, CATALOG.rate("vault", 2, RED), 1e-12);
        assertEquals(0, CATALOG.rate("med_box", 0, RED));
    }

    @Test void seededBaseLootIsIdenticalBeforeAndAfterThePrivateRoll() {
        p.luck.boostRaids = 3;
        p.luck.quota = 1_500_000;
        p.luck.pity.put("RED", 239);
        var session = start(p);
        var normal = new Random(285);
        var boosted = new Random(285);
        int bonuses = 0;
        for (var type : List.of("vault", "safe", "crate", "ammo_box", "med_box")) {
            for (int i = 0; i < 50; i++) {
                int zone = i % 3;
                var expected = CATALOG.roll(type, "NORMAL", zone, normal);
                Crate crate = new Crate(() -> CATALOG.roll(type, "NORMAL", zone, boosted));
                var view = crate.view(session, type, zone, rng, NOW);
                var base = crate.search();
                assertEquals(expected.size(), base.size());
                assertEquals(base, view.items().subList(0, base.size()));
                for (int j = 0; j < base.size(); j++) {
                    var a = expected.get(j);
                    var b = base.get(j);
                    assertEquals(a.id, b.id);
                    assertEquals(a.amount, b.amount);
                    assertEquals(a.dura, b.dura);
                    assertEquals(a.ammo, b.ammo);
                    assertEquals(a.ammoType, b.ammoType);
                }
                assertTrue(view.items().size() <= base.size() + 1);
                bonuses += view.items().size() - base.size();
            }
        }
        assertTrue(bonuses > 0);
    }
}
