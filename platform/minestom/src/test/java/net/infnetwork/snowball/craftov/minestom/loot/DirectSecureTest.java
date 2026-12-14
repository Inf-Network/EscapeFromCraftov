package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Game-thread destination tests. Crate ownership and reveal checks precede the callback. */
final class DirectSecureTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final long NOW = 1_800_000_000_000L;
    private final Profile profile = new Profile(UUID.randomUUID(), "Direct");

    private Cargo start() {
        RaidRecovery.begin(profile, "r", "rustport", "NORMAL", false, 0, 0);
        return new Cargo(CATALOG, profile, true);
    }

    private static ItemRecord screws(int amount) { return new ItemRecord("screws", amount); }

    @Test void aFullBagNeverParticipatesInTheDirectPickup() {
        CATALOG.starter(profile);
        profile.loadout.keySet().removeIf(slot -> slot >= 2);
        for (int slot = 3; slot < 8; slot++) profile.loadout.put(slot, new ItemRecord("tape", 5));
        var bag = start();
        var source = screws(4);
        assertEquals(bag.capacity(), bag.used());
        assertFalse(bag.accept(source, 3));
        var held = bag.at(3);
        assertEquals(4, bag.protectFromCrate(source));
        assertSame(held, bag.at(3));
        assertEquals(bag.capacity(), bag.used());
        assertTrue(bag.mailbox().isEmpty());
        assertTrue(bag.stash().isEmpty());
        assertTrue(profile.secure.isEmpty());
        assertEquals(4, source.amount);
        var stored = bag.secure().getFirst();
        assertNotSame(source, stored);
        source.amount = 1;
        assertEquals(4, stored.amount);
        bag.settle(profile, false);
        assertEquals(4, profile.secure.getFirst().amount);
        assertTrue(profile.loadout.isEmpty());
    }

    @Test void fullContainerCanOnlyFillPaidCellsOfTheSameOrigin() {
        var free = screws(2);
        free.kit = true;
        profile.secure.addAll(List.of(free, screws(4), screws(3)));
        var bag = start();
        var source = screws(5);
        var before = bag.secure();
        int moved = bag.protectFromCrate(source);
        assertEquals(3, moved);
        assertEquals(List.of(2, 5, 5), bag.secure().stream().map(i -> i.amount).toList());
        assertSame(before.getFirst(), bag.secure().getFirst());
        assertEquals(4, before.get(1).amount);
        assertEquals(5, source.amount);
        var rest = source.copy();
        rest.amount -= moved;
        assertEquals(2, rest.amount);
        assertEquals(0, bag.protectFromCrate(rest));
        assertEquals(2, rest.amount);
        rest.kit = true;
        assertEquals(2, bag.protectFromCrate(rest));
        assertTrue(bag.secure().getFirst().isKit());
        assertEquals(4, bag.secure().getFirst().amount);
        assertEquals(3, bag.secureUsed());
    }

    @Test void everyTierConservesQuantityWithPartialAndOversizedPlainStacks() {
        for (int tier = 1; tier <= 4; tier++) {
            int capacity = (tier * 2 + 1) * CATALOG.stack("screws");
            for (int filled = 0; filled <= capacity; filled++) {
                var owner = new Profile(UUID.randomUUID(), "Capacity");
                owner.secureTier = tier;
                for (int left = filled; left > 0; left -= 5) owner.secure.add(screws(Math.min(5, left)));
                RaidRecovery.begin(owner, "capacity", "rustport", "NORMAL", false, 0, 0);
                for (int offered : List.of(1, 4, 5, 6, 13, Integer.MAX_VALUE)) {
                    var bag = new Cargo(CATALOG, owner, true);
                    var source = screws(offered);
                    int moved = bag.protectFromCrate(source);
                    int remaining = source.amount - moved;
                    assertEquals(offered, source.amount);
                    assertEquals(Math.min(offered, capacity - filled), moved);
                    assertTrue(bag.secureUsed() <= bag.secureLimit());
                    assertTrue(bag.secure().stream().allMatch(i -> i.amount > 0 && i.amount <= 5));
                    assertEquals((long) filled + offered, remaining + bag.secure().stream().mapToLong(i -> i.amount).sum());
                }
            }
        }
    }

    @Test void onlyTheMovedQuantityContributesToExtraction() {
        profile.secure.addAll(List.of(new ItemRecord("radio", 1), screws(3)));
        var bag = start();
        var source = screws(5);
        int moved = bag.protectFromCrate(source);
        assertEquals(2, moved);
        var rest = source.copy();
        rest.amount -= moved;
        assertEquals(0, bag.protectFromCrate(rest));
        var haul = bag.settle(profile, true);
        assertEquals(3, rest.amount);
        assertEquals(5, profile.secure.getLast().amount);
        assertEquals(CATALOG.gearValue(screws(2)), haul.profit());
        assertEquals(haul.profit(), profile.stat("extracted_value"));
        assertTrue(profile.loadout.isEmpty());
    }

    @Test void inheritedStackUsesTheSameCellSizesAsProtectAndKeepsItsSource() {
        CATALOG.starter(profile);
        var source = profile.loadout.get(9).copy();
        source.kit = true;
        var prior = source.copy();
        prior.amount = 21;
        profile.secure.addAll(List.of(prior, new ItemRecord("pocket_watch", 1)));
        profile.loadout.put(9, source.copy());
        var bag = start();
        var carried = new Cargo(CATALOG, profile, true);
        assertEquals(60, source.amount);
        int moved = bag.protectFromCrate(source);
        assertEquals(39, moved);
        assertTrue(carried.protect(9));
        assertEquals(List.of(30, 1, 30), bag.secure().stream().map(i -> i.amount).toList());
        assertEquals(carried.secure().stream().map(i -> i.amount).toList(), bag.secure().stream().map(i -> i.amount).toList());
        assertTrue(bag.secure().getFirst().isKit() && bag.secure().getLast().isKit());
        assertEquals(60, bag.at(9).amount);
        assertEquals(21, carried.at(9).amount);
        assertTrue(carried.at(9).isKit());
        var rest = source.copy();
        rest.amount -= moved;
        assertTrue(rest.isKit());
        assertEquals(21, rest.amount);
        assertEquals(60, source.amount);
        assertEquals(21, prior.amount);
    }

    @Test void invalidOrDisallowedRecordsNeverConsumeACell() {
        var lobby = new Cargo(CATALOG, profile, false);
        assertEquals(0, lobby.protectFromCrate(screws(1)));
        var bag = start();
        assertEquals(0, bag.protectFromCrate(null));
        for (String id : List.of("retired", "", "knife_starter", "pack_1", "rig_1", "helmet_2", "armor_2", "k47")) {
            assertEquals(0, bag.protectFromCrate(new ItemRecord(id, 1)), id);
        }
        var sample = screws(1);
        sample.test = true;
        var nested = screws(1);
        nested.contents = List.of(screws(2));
        var blank = screws(1);
        blank.uid = " ";
        for (var source : List.of(sample, nested, blank, screws(0), screws(-1), new ItemRecord(null, 1),
                new ItemRecord("pocket_watch", 2), new ItemRecord("lion_statue", 1))) {
            assertEquals(0, bag.protectFromCrate(source));
        }
        assertTrue(bag.secure().isEmpty());
        assertEquals(0, bag.used());
        assertTrue(bag.mailbox().isEmpty());
    }

    @Test void anOverfilledOldContainerCannotEvenTopUpExistingStacks() {
        profile.secure.addAll(List.of(screws(2), new ItemRecord("laptop", 1)));
        var bag = start();
        var original = bag.secure();
        assertEquals(4, bag.secureUsed());
        assertEquals(0, bag.protectFromCrate(screws(3)));
        assertEquals(original, bag.secure());
        assertEquals(2, original.getFirst().amount);
    }

    @Test void anInstanceIsNeverSplitEvenWhenOrdinaryItemsWouldFit() {
        var bag = start();
        var unique = screws(6);
        unique.uid = "once";
        var valued = screws(6);
        valued.attach = Map.of("legacy", "gold_bar");
        var opaque = screws(6);
        opaque.extraJson = "{\"future\":42}";
        var condition = screws(6);
        condition.dura = 2.5;
        var covered = screws(6);
        covered.insured = "original:r";
        covered.insuredAs = screws(2);
        for (var source : List.of(unique, valued, opaque, condition, covered)) {
            assertEquals(0, bag.protectFromCrate(source));
            assertEquals(6, source.amount);
            assertTrue(bag.secure().isEmpty());
        }
        assertEquals(1, bag.protectFromCrate(screws(1)));
        assertEquals(1, bag.protectFromCrate(new ItemRecord("radio", 1)));
        assertEquals(3, bag.secureUsed());
        unique.amount = 3;
        assertEquals(0, bag.protectFromCrate(unique));
        assertEquals(1, bag.secure().getFirst().amount);
        assertEquals(3, unique.amount);
    }

    @Test void wholeRecordKeepsProvenanceAndDoesNotAliasTheCrate() {
        var bag = start();
        var item = screws(3);
        item.uid = "salvage-id";
        item.insured = UUID.randomUUID() + ":r";
        item.insuredAs = screws(3);
        item.extraJson = "{\"future\":[null,9007199254740993]}";
        item.dura = 0.125;
        item.kit = true;
        assertEquals(3, bag.protectFromCrate(item));
        var kept = bag.secure().getFirst();
        assertNotSame(item, kept);
        assertEquals(item.uid, kept.uid);
        assertEquals(item.extraJson, kept.extraJson);
        assertEquals(item.insured, kept.insured);
        assertNotSame(item.insuredAs, kept.insuredAs);
        assertEquals(item.dura, kept.dura);
        assertTrue(kept.isKit());
        item.insuredAs.amount = 1;
        assertEquals(3, kept.insuredAs.amount);
        assertEquals(0, bag.protectFromCrate(item.copy()));
        assertTrue(bag.unprotect(0));
        assertEquals(0, bag.protectFromCrate(item.copy()));
        assertTrue(bag.secure().isEmpty());
        assertEquals(3, bag.at(3).amount);
    }

    @Test void pickupAndVoidNeverChangeTheDepartureSnapshot() {
        profile.secure.add(screws(4));
        var bag = start();
        var source = screws(3);
        assertEquals(3, bag.protectFromCrate(source));
        assertEquals(4, profile.deployment.secure.getFirst().amount);
        assertEquals(4, profile.secure.getFirst().amount);
        assertTrue(RaidRecovery.voidRaid(profile, 0));
        assertFalse(RaidRecovery.voidRaid(profile, 0));
        assertEquals(1, profile.secure.size());
        assertEquals(4, profile.secure.getFirst().amount);
    }

    @Test void personalOfferStaysPrivateOnFailureAndIsCreditedOnceOnSuccess() {
        profile.luck.jackpots.put("master_chip", 1000);
        profile.secure.add(new ItemRecord("radio", 1));
        var bag = start();
        var luck = new PersonalLuck(CATALOG, profile.uuid, "r", "NORMAL", 100, profile.luck);
        var box = new Crate(() -> List.of(screws(1)));
        var rng = new Random(318);
        var view = box.view(luck, "crate", 0, rng, NOW);
        var reward = view.items().getLast();
        assertEquals("master_chip", reward.id);
        assertNotNull(reward.uid);
        // Personal offers are singletons. Only an exact full transfer can consume one.
        assertFalse(view.transfer(1, item -> item.amount == 1 && bag.protectFromCrate(item) == 1));
        assertSame(reward, box.view(luck, "crate", 0, rng, NOW).items().getLast());
        assertTrue(bag.unprotect(0));
        var rival = box.view(null, "crate", 0, rng, NOW);
        assertEquals(1, rival.items().size());
        assertTrue(rival.transfer(0, item -> true));
        assertTrue(view.stale());
        assertFalse(view.transfer(1, item -> fail("stale callback")));
        var fresh = box.view(luck, "crate", 0, rng, NOW);
        assertTrue(fresh.transfer(0, item -> item.amount == 1 && bag.protectFromCrate(item) == 1));
        assertFalse(fresh.transfer(0, item -> fail("replayed callback")));
        assertTrue(box.view(luck, "crate", 0, rng, NOW).items().isEmpty());
        assertEquals(1, luck.searches());
        assertEquals(1, box.revision());
        assertEquals(reward.uid, bag.secure().getFirst().uid);
        var deployment = profile.deployment;
        bag.settle(profile, false);
        var settled = luck.settle(profile, deployment, 0, false, 0, 0, 120, NOW);
        assertEquals(0, settled.quota);
        assertEquals(0, settled.jackpots.get("master_chip"));
        assertEquals(1, profile.secure.size());
        assertEquals(reward.uid, profile.secure.getFirst().uid);
    }
}
