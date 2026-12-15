package net.infnetwork.snowball.craftov.minestom.trader;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

final class LettersTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Letters LETTERS = new Letters(CATALOG);
    private static final String UID = "b238f7b3-ca72-40cc-a477-9b821f78ea31";
    private final Profile p = new Profile(UUID.randomUUID(), "Letters");

    private Profile.Mail letter(ItemRecord... items) {
        var mail = new Profile.Mail();
        mail.id = "parcel-" + p.mail.size();
        mail.items.addAll(List.of(items));
        mail.money = 123;
        p.mail.add(mail);
        return mail;
    }

    private static ItemRecord packed(ItemRecord... items) {
        var pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(items);
        return pack;
    }

    private void rejected(Profile.Mail mail) {
        var stash = List.copyOf(p.stash);
        long before = p.money;
        assertFalse(LETTERS.open(p, mail.id, false).changed());
        assertFalse(mail.claimed);
        assertEquals(before, p.money);
        assertEquals(stash, p.stash);
    }

    @ParameterizedTest @ValueSource(strings = {"stash", "mailbox", "secure", "loadout", "claim", "unread", "sibling", "parent"})
    void conflictInAnyOwnedTreePreventsTheWholePayout(String where) {
        var item = new ItemRecord("legacy_part", 1);
        item.uid = UID;
        var nested = packed(item);
        var mail = letter(new ItemRecord("screws", 1), nested);
        var other = packed(item.copy());
        switch (where) {
            case "stash" -> p.stash.add(other);
            case "mailbox" -> p.mailbox.add(other);
            case "secure" -> p.secure.add(item.copy());
            case "loadout" -> p.loadout.put(20, other);
            case "claim" -> p.claims.add(new Profile.Claim(other, Long.MAX_VALUE));
            case "unread" -> rejected(letter(other));
            case "sibling" -> mail.items.add(other);
            case "parent" -> nested.uid = UID;
            default -> fail();
        }
        rejected(mail);
        assertFalse(LETTERS.claimAll(p).changed());
        assertEquals(0, p.money);
    }

    @Test void claimedHistoryIsNotAnAssetAndEqualOrdinaryStacksRemainSeparate() {
        var old = new ItemRecord("legacy_part", 1);
        old.uid = UID;
        letter(old).claimed = true;
        var part = new ItemRecord("retired_reward", 2);
        var next = letter(old.copy(), part, part.copy());
        assertTrue(LETTERS.open(p, next.id, false).changed());
        assertEquals(123, p.money);
        assertEquals(3, p.stashUsed());
        assertEquals(UID, p.stash.getFirst().uid);
        assertEquals(List.of(1, 2, 2), p.stash.stream().map(i -> i.amount).toList());
        assertFalse(LETTERS.claimAll(p).changed());
    }

    @ParameterizedTest @ValueSource(strings = {"retired_reward", "screws"})
    void invalidFieldsAtAnyDepthBlockMoneyAndItems(String id) {
        for (Consumer<ItemRecord> corrupt : List.<Consumer<ItemRecord>>of(
                i -> i.id = null, i -> i.id = " ", i -> i.id = "bad\nid",
                i -> i.amount = -1, i -> i.amount = 0, i -> i.amount = 100,
                i -> i.test = true, i -> i.insured = "owner:raid", i -> i.insuredAs = i.copy(),
                i -> i.uid = "", i -> i.uid = "not-a-uuid", i -> i.uid = UID.toUpperCase(),
                i -> i.uid = new UUID(0, 0).toString(), i -> i.dura = Double.NaN,
                i -> i.dura = Double.POSITIVE_INFINITY, i -> i.dura = -1d, i -> i.dura = 1d,
                i -> i.ammo = -1, i -> i.ammoType = "screws", i -> i.optic = "screws",
                i -> i.attach = Map.of("unknown", "screws"), i -> i.contents = List.of(i.copy()))) {
            var item = new ItemRecord(id, 1);
            corrupt.accept(item);
            rejected(letter(new ItemRecord("bandage", 1), packed(item)));
        }
    }

    @Test void splitTheWholeParcelOnlyAfterAllNewCellsFit() {
        var old = new ItemRecord("screws", 6);
        var mail = letter(old, new ItemRecord("bandage", 4));
        p.stashCapacity = 3;
        rejected(mail);
        p.stashCapacity = 4;
        assertTrue(LETTERS.open(p, mail.id, false).changed());
        assertEquals(List.of(5, 1, 3, 1), p.stash.stream().map(i -> i.amount).toList());
        assertEquals(123, p.money);
        assertEquals(6, old.amount);
        assertEquals(4, mail.items.getLast().amount);
        assertFalse(LETTERS.open(p, mail.id, false).changed());
    }

    @Test void noImplicitSplitForProtectedOrOpaqueStacks() {
        for (Consumer<ItemRecord> tag : List.<Consumer<ItemRecord>>of(i -> i.uid = UID, i -> i.dura = 0d,
                i -> i.kit = true, i -> i.extraJson = "{\"legacy\":1}", i -> i.test = true,
                i -> i.attach = Map.of(), i -> i.insured = "old", i -> i.contents = List.of(i.copy()))) {
            var stack = new ItemRecord("screws", 6);
            tag.accept(stack);
            rejected(letter(stack));
        }
        rejected(letter(new ItemRecord("pack_1", 2)));
        rejected(letter(packed(new ItemRecord("screws", 6))));
    }

    @Test void invalidStacksContainersAndDuplicateObjectsStayUnread() {
        var broken = packed();
        broken.contents = Collections.singletonList(null);
        rejected(letter(broken));
        var large = packed();
        large.contents = java.util.stream.IntStream.rangeClosed(0, CATALOG.slots(large.id))
                .mapToObj(i -> new ItemRecord("screws", 1)).toList();
        rejected(letter(large));
        var repeated = new ItemRecord("retired_reward", 1);
        rejected(letter(repeated, packed(repeated)));
        var cycle = packed();
        cycle.contents = List.of(cycle);
        rejected(letter(cycle));
        var negative = letter();
        negative.money = -1;
        rejected(negative);
    }

    @Test void overflowStopsTheBatchWithoutLosingItsCompletedPrefix() {
        p.money = Long.MAX_VALUE - 123;
        var first = letter(new ItemRecord("retired_reward", 1));
        var blocked = letter(new ItemRecord("bandage", 1));
        var later = letter();
        assertTrue(LETTERS.claimAll(p).changed());
        assertTrue(first.claimed);
        assertFalse(blocked.claimed || later.claimed);
        assertEquals(Long.MAX_VALUE, p.money);
        assertEquals(1, p.stashUsed());
        assertFalse(LETTERS.claimAll(p).changed());
    }
}
