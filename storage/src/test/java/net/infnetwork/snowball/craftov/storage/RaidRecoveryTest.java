package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class RaidRecoveryTest {
    private final Profile p = new Profile(UUID.randomUUID(), "player");

    @Test
    void rollbackRestoresTheLedgerAndGearExactlyOnce() {
        p.money = 4000;
        p.statInRaid("raids", 7);
        p.level = 12;
        p.xp = 240;
        p.seasonId = "S2";
        p.seasonXp = 120;
        p.taskDay = 37;
        p.tasks.add(new Profile.TaskState());
        p.luck.pity.put("red", 6);
        p.luck.jackpots.put("rare", 17);
        p.luck.quota = 400;
        p.mailbox.add(new ItemRecord("reward", 1));
        ItemRecord bag = new ItemRecord("bag", 1);
        ItemRecord cargo = new ItemRecord("item", 3);
        cargo.insured = p.uuid + ":test";
        cargo.insuredAs = new ItemRecord("item", 3);
        bag.contents = List.of(cargo);
        p.claims.add(new Profile.Claim(cargo.copy(), 50));
        p.claims.add(new Profile.Claim(new ItemRecord("old", 1), 48));
        p.loadout.put(9, bag);
        p.secure.add(new ItemRecord("key", 1));
        RaidRecovery.begin(p, "test", "地图", "普通", false, 500, 100);
        assertEquals(3400, p.money);
        assertEquals(8, p.stat("raids"));
        assertNotNull(cargo.insured);
        cargo.amount = 1;
        p.loadout.clear();
        p.secure.getFirst().amount = 5;
        p.money += 800;
        p.earnedInRaid(800);
        p.statInRaid("tasks", 1);
        p.tasks.getFirst().done = true;
        p.taskDay++;
        p.level++;
        p.xp = 42;
        p.seasonXp += 18;
        p.luck.pity.clear();
        p.luck.jackpots.clear();
        p.luck.quota -= 50;
        p.luck.deployed.quotaSpent = 50;
        p.mailbox.add(new ItemRecord("reward", 1));
        p.deployment.mailed.add(new ItemRecord("reward", 1));

        assertTrue(RaidRecovery.voidRaid(p, 300));
        assertFalse(RaidRecovery.voidRaid(p, 300));
        assertNull(p.deployment);
        assertNull(p.activeRaid);
        ItemRecord restored = p.loadout.get(9).contents.getFirst();
        assertEquals(3, restored.amount);
        assertNull(restored.insured);
        assertNull(restored.insuredAs);
        assertEquals(1, p.secure.getFirst().amount);
        assertEquals(4000, p.money);
        assertEquals(Map.of("raids", 7L), p.stats);
        assertEquals(12, p.level);
        assertEquals(240, p.xp);
        assertEquals(120, p.seasonXp);
        assertEquals(37, p.taskDay);
        assertFalse(p.tasks.getFirst().done);
        assertEquals(6, p.luck.pity.get("red"));
        assertEquals(17, p.luck.jackpots.get("rare"));
        assertEquals(400, p.luck.quota);
        assertNull(p.luck.deployed);
        assertEquals(1, p.mailbox.size());
        assertEquals(1, p.claims.size());
        assertEquals("old", p.claims.getFirst().item.id);
        assertEquals(1, p.mail.size());
        assertFalse(p.mail.getFirst().claimed);
        assertEquals(300, p.mail.getFirst().money);
    }

    @Test
    void unmarkedInsuranceReturnsCannotDuplicateTheSameInstance() {
        ItemRecord bag = new ItemRecord("bag", 1);
        bag.uid = "current";
        ItemRecord previous = new ItemRecord("bag", 1);
        previous.uid = "prior";
        p.secure.add(bag);
        RaidRecovery.begin(p, "r", "m", "t", false, 0, 0);
        p.claims.add(new Profile.Claim(bag.copy(), 20));
        p.claims.add(new Profile.Claim(previous, 20));
        p.mailbox.add(bag.copy());
        RaidRecovery.voidRaid(p, 1);
        assertEquals("current", p.secure.getFirst().uid);
        assertTrue(p.mailbox.isEmpty());
        assertEquals(1, p.claims.size());
        assertEquals("prior", p.claims.getFirst().item.uid);
    }

    @Test
    void gearAndStackCountsCarriedAwayAreNotDuplicated() {
        ItemRecord bag = new ItemRecord("bag", 1);
        ItemRecord gone = new ItemRecord("case", 1);
        gone.uid = "taken";
        ItemRecord temporary = new ItemRecord("temporary", 1);
        temporary.test = true;
        bag.contents = List.of(gone, temporary, new ItemRecord("stack", 4));
        p.loadout.put(1, bag);
        p.loadout.put(3, new ItemRecord("stack", 6));
        ItemRecord other = new ItemRecord("other", 1);
        other.ammo = 10;
        other.ammoType = "stack";
        p.loadout.put(2, other);
        p.secure.add(new ItemRecord("stack", 2));
        RaidRecovery.begin(p, "r1", "m", "t", false, 0, 0);
        assertEquals(2, p.deployment.loadout.get(1).contents.size());
        p.deployment.gone.add("taken");
        p.deployment.goneStacks.put("stack", 15L);
        RaidRecovery.voidRaid(p, 0);
        assertTrue(p.loadout.get(1).contents.isEmpty());
        assertFalse(p.loadout.containsKey(3));
        assertTrue(p.secure.isEmpty());
        assertEquals(7, p.loadout.get(2).ammo);
        assertFalse(p.mail.getFirst().hasAttachments());
    }

    @Test
    void noChargesOrLettersForTrainingAndNoChangesAfterSettlement() {
        p.money = 7;
        RaidRecovery.begin(p, "t1", "m", "t", true, 50, 30);
        assertEquals(7, p.money);
        assertEquals(0, p.stat("raids"));
        assertTrue(RaidRecovery.voidRaid(p, 5000));
        assertTrue(p.mail.isEmpty());
        RaidRecovery.begin(p, "r2", "m", "t", false, 1, 2);
        p.leaveRaid();
        assertFalse(RaidRecovery.voidRaid(p, 5000));
        assertEquals(4, p.money);
        assertEquals(1, p.stat("raids"));
        assertTrue(p.mail.isEmpty());
    }

    @Test
    void invalidOrRepeatedDebitsAndMismatchesDoNotMutateTheProfile() {
        p.money = 20;
        assertThrows(IllegalArgumentException.class, () -> RaidRecovery.begin(p, "r", "", "", false, 20, 1));
        assertThrows(IllegalArgumentException.class, () -> RaidRecovery.begin(p, "r", "", "", false, -1, 0));
        assertThrows(ArithmeticException.class, () -> RaidRecovery.begin(p, "r", "", "", false, Long.MAX_VALUE, 1));
        assertNull(p.activeRaid);
        RaidRecovery.begin(p, "r", "", "", false, 5, 2);
        assertThrows(IllegalStateException.class, () -> RaidRecovery.begin(p, "r2", "", "", false, 1, 1));
        p.activeRaid = "r2";
        assertThrows(IllegalStateException.class, () -> RaidRecovery.voidRaid(p, 5000));
        assertEquals(13, p.money);
        assertTrue(p.mail.isEmpty());
        assertEquals("r", p.deployment.raid);
    }

    @Test
    void unsupportedCrossProfileReversalAndTrainingFeesFailBeforeAnyMutation() {
        RaidRecovery.begin(p, "r", "m", "t", false, 0, 0);
        var claim = new Profile.BountyClaim();
        claim.victim = UUID.randomUUID();
        claim.house = true;
        p.deployment.bounties.add(claim);
        String before = ProfileJson.write(p);
        assertThrows(IllegalStateException.class, () -> RaidRecovery.voidRaid(p, 100));
        assertEquals(before, ProfileJson.write(p));
        p.deployment.bounties.clear();
        p.deployment.training = true;
        p.deployment.premium = 100;
        before = ProfileJson.write(p);
        assertThrows(IllegalStateException.class, () -> RaidRecovery.voidRaid(p, 100));
        assertEquals(before, ProfileJson.write(p));
    }

    @Test
    void reversesOneMatchingMailPerEntryRegardlessOfObjectOrder() throws Exception {
        Profile profile = ProfileJson.read(p.uuid, """
                {"uuid":"%s","activeRaid":"r","deployment":{"raid":"r","mailed":[
                    {"id":"x","attach":{"a":"1","b":"2"},"future":{"a":1,"b":2}},
                    {"id":"y","uid":"current"}, {"id":"z","future":9223372036854775808}]},
                 "mailbox":[{"id":"x","attach":{"b":"2","a":"1"},"future":{"b":2,"a":1}},
                    {"id":"x","attach":{"b":"2","a":"1"},"future":{"b":2,"a":1}},
                    {"id":"y","uid":"prior"}, {"id":"y","uid":"current","other":1},
                    {"id":"z","future":9223372036854775809}]}
                """.formatted(p.uuid));
        assertTrue(RaidRecovery.voidRaid(profile, 1));
        assertEquals(List.of("x", "y", "z"), profile.mailbox.stream().map(item -> item.id).toList());
        assertEquals("prior", profile.mailbox.get(1).uid);
        assertTrue(profile.mailbox.get(2).extraJson.contains("9223372036854775809"));
    }

    @Test
    void nestedReturnsRemoveOnlyVoidedItemsAndKeepOriginalObjectsIntact() {
        ItemRecord item = new ItemRecord("gear", 1);
        item.uid = "restored";
        p.loadout.put(2, item);
        RaidRecovery.begin(p, "r", "m", "t", false, 0, 0);
        ItemRecord marked = new ItemRecord("marked", 1);
        marked.insured = p.uuid + ":r";
        ItemRecord other = new ItemRecord("gear", 1);
        other.uid = "older";
        ItemRecord inner = new ItemRecord("inner", 1);
        inner.contents = List.of(item.copy(), marked, other);
        ItemRecord bag = new ItemRecord("bag", 1);
        bag.contents = List.of(inner);
        bag.extraJson = "{\"custom\":true}";
        p.mailbox.add(bag);
        var claim = new Profile.Claim(bag, 999);
        claim.extraJson = "{\"extension\":42}";
        p.claims.add(claim);
        assertTrue(RaidRecovery.voidRaid(p, 100));
        assertEquals(3, inner.contents.size());
        for (var returned : List.of(p.mailbox.getFirst(), p.claims.getFirst().item)) {
            assertEquals(bag.extraJson, returned.extraJson);
            var children = returned.contents.getFirst().contents;
            assertEquals(1, children.size());
            assertEquals("older", children.getFirst().uid);
        }
        assertEquals(999, p.claims.getFirst().readyAt);
        assertEquals(claim.extraJson, p.claims.getFirst().extraJson);
    }

    @Test
    void missingInstanceIdsCannotMatchUnrelatedReturns() throws Exception {
        Profile profile = ProfileJson.read(p.uuid, """
                {"uuid":"%s","activeRaid":"r","deployment":{"raid":"r","gone":[null],
                   "loadout":{"1":{"id":"kit","uid":""}},"mailed":[{"id":"reward","uid":""}]},
                 "claims":[{"item":{"id":"prior"}}],
                 "mailbox":[{"id":"unrelated","uid":""},{"id":"other"}]}
                """.formatted(p.uuid));
        RaidRecovery.voidRaid(profile, 10);
        assertEquals("prior", profile.claims.getFirst().item.id);
        assertEquals(List.of("unrelated", "other"), profile.mailbox.stream().map(item -> item.id).toList());
    }
}
