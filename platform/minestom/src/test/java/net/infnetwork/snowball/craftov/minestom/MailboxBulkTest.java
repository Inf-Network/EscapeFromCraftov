package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

final class MailboxBulkTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final Profile p = new Profile(UUID.randomUUID(), "Mailbox");

    private static ItemRecord screws(int count) { return new ItemRecord("screws", count); }

    private static Trade order(Cargo cargo, Profile p) {
        return new Trade(p, draft -> {
            var result = cargo.claimMailbox(draft, null);
            return new Trader.Result(result.claimed() > 0, result.toString());
        });
    }

    @Test void fullStashDoesNotCommitPartialTopUpsOrSkipTheOldestRecord() {
        p.stashCapacity = 1;
        p.stash.add(screws(4));
        p.mailbox.add(screws(2));
        p.mailbox.add(screws(1));
        var cargo = new Cargo(CATALOG, p, false);
        assertEquals(new Cargo.MailClaim(0, 2, Cargo.MailStop.FULL), cargo.claimMailbox(p, null));
        assertEquals(4, p.stash.getFirst().amount);
        assertEquals(2, p.mailbox.getFirst().amount);
        assertEquals(1, cargo.claimMailbox(p, 1).claimed());
        assertEquals(5, p.stash.getFirst().amount);
        assertEquals(2, p.mailbox.getFirst().amount);
        assertFalse(cargo.claim(0));
    }

    @Test void bulkChecksTheOriginalFootprintButAnIndividualMergeCanStillFit() {
        p.stashCapacity = 1;
        p.stash.add(screws(4));
        p.mailbox.add(screws(1));
        var cargo = new Cargo(CATALOG, p, false);
        assertEquals(new Cargo.MailClaim(0, 1, Cargo.MailStop.FULL), cargo.claimMailbox(p, null));
        assertEquals(4, p.stash.getFirst().amount);
        assertEquals(1, cargo.claimMailbox(p, 0).claimed());
        assertEquals(5, p.stash.getFirst().amount);
        assertTrue(p.mailbox.isEmpty());
    }

    @Test void splitLegacyStacksAndCountEveryNestedCellBeforeRemovingAnything() {
        p.stashCapacity = 4;
        p.stash.add(screws(4));
        p.mailbox.add(screws(11));
        var pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(new ItemRecord("tape", 1));
        p.mailbox.add(pack);
        p.mailbox.add(screws(1));
        var result = new Cargo(CATALOG, p, false).claimMailbox(p, null);
        assertEquals(new Cargo.MailClaim(1, 2, Cargo.MailStop.FULL), result);
        assertEquals(List.of(5, 5, 5), p.stash.stream().map(i -> i.amount).toList());
        assertSame(pack, p.mailbox.getFirst());
        assertEquals(1, p.mailbox.getLast().amount);
        p.stashCapacity = 6;
        assertEquals(2, new Cargo(CATALOG, p, false).claimMailbox(p, null).claimed());
        assertEquals(6, p.stashUsed());
        assertTrue(p.mailbox.isEmpty());
    }

    @Test void unknownIdsRemainWholeAndUidConflictsCannotConsumeLaterEntries() {
        var legacy = new ItemRecord("missing_item", 23);
        legacy.uid = "old-parent";
        legacy.extraJson = "{\"future\":[true,null]}";
        var child = new ItemRecord("retired_child", 7);
        child.uid = "child-id";
        child.dura = 0.125;
        child.kit = true;
        legacy.contents = List.of(child);
        var conflict = screws(1);
        conflict.uid = child.uid;
        p.mailbox.addAll(List.of(legacy, conflict, screws(2)));
        var result = new Cargo(CATALOG, p, false).claimMailbox(p, null);
        assertEquals(new Cargo.MailClaim(1, 2, Cargo.MailStop.INVALID), result);
        assertEquals(1, p.stash.size());
        var kept = p.stash.getFirst();
        assertEquals(23, kept.amount);
        assertEquals(legacy.uid, kept.uid);
        assertEquals(legacy.extraJson, kept.extraJson);
        assertNotSame(child, kept.contents.getFirst());
        assertEquals(child.uid, kept.contents.getFirst().uid);
        assertTrue(kept.contents.getFirst().isKit());
        assertEquals(child.dura, kept.contents.getFirst().dura);
        assertSame(conflict, p.mailbox.getFirst());
    }

    @Test void aSecondClaimCannotFollowAnItemFromStashToPocketOrSecureStorage() {
        var original = screws(1);
        original.uid = "same-instance";
        p.mailbox.addAll(List.of(original, original.copy()));
        var cargo = new Cargo(CATALOG, p, false);
        assertTrue(cargo.claim(0));
        assertFalse(cargo.claim(0));
        assertTrue(cargo.withdraw(0, false));
        assertTrue(cargo.move(3, 5));
        assertEquals(original.uid, cargo.at(5).uid);
        assertFalse(cargo.claim(0));
        assertTrue(cargo.protect(5));
        assertFalse(cargo.claim(0));
        assertTrue(cargo.stash().isEmpty());
        assertEquals(original.uid, cargo.secure().getFirst().uid);
        assertEquals(original.uid, cargo.mailbox().getFirst().uid);
    }

    @Test void draftChecksWornGearAndNestedOwnershipBeforeMovingTheWholeParcel() {
        // The profile, not an older menu's cargo, owns the transaction's current inventory.
        var cargo = new Cargo(CATALOG, p, false);
        var pack = new ItemRecord("pack_1", 1);
        pack.uid = "worn";
        p.loadout.put(Cargo.PACK, pack);
        var pocket = screws(1);
        pocket.uid = "pocket";
        p.loadout.put(3, pocket);
        var child = screws(1);
        child.uid = "packed";
        var inner = new ItemRecord("rig_1", 1);
        inner.contents = List.of(child);
        var outer = new ItemRecord("pack_1", 1);
        outer.contents = List.of(inner);
        p.loadout.put(18, outer);
        var secure = new ItemRecord("legacy_case", 1);
        secure.uid = "secure";
        var kept = screws(1);
        kept.uid = "protected-child";
        secure.contents = List.of(kept);
        p.secure.add(secure);
        for (var owned : List.of(pack, pocket, child, secure, kept)) {
            var parcel = new ItemRecord("legacy_parcel", 1);
            parcel.contents = List.of(owned.copy());
            p.mailbox.clear();
            p.mailbox.addAll(List.of(parcel, screws(1)));
            assertFalse(order(cargo, p).result().changed(), owned.uid);
            assertEquals(new Cargo.MailClaim(0, 2, Cargo.MailStop.INVALID), cargo.claimMailbox(p, 0));
            assertSame(parcel, p.mailbox.getFirst());
            assertTrue(p.stash.isEmpty());
        }
        assertEquals(1, cargo.claimMailbox(p, 1).claimed());
        assertEquals(1, p.stash.size());
        assertEquals(1, p.mailbox.size());
    }

    @Test void cannotSplitUniqueRecordsOrAllocateAnUnboundedNumberOfStacks() {
        var unique = screws(6);
        unique.uid = "unique";
        var opaque = screws(6);
        opaque.extraJson = "{\"future\":1}";
        var nested = new ItemRecord("pack_1", 1);
        nested.contents = List.of(unique);
        p.stash.add(screws(4));
        for (var record : List.of(unique, opaque, nested, screws(0), screws(-1), screws(Integer.MAX_VALUE))) {
            p.mailbox.clear();
            p.mailbox.add(record);
            var cargo = new Cargo(CATALOG, p, false);
            assertEquals(0, cargo.claimMailbox(p, null).claimed());
            assertFalse(cargo.claim(0));
            assertSame(record, p.mailbox.getFirst());
            assertEquals(4, p.stash.getFirst().amount);
        }
        p.mailbox.clear();
        p.mailbox.add(screws(1));
        assertEquals(0, new Cargo(CATALOG, p, true).claimMailbox(p, null).claimed());
        assertEquals(1, p.mailbox.size());
    }

    @Test void pendingClaimHintUsesTheEarliestActualTimerAndDoesNotDeliver() {
        var later = new Profile.Claim(screws(1), 181_000);
        var soon = new Profile.Claim(screws(1), 61_001);
        var waiting = new Profile.Claim(screws(1), 100);
        waiting.waitingFor = "active-raid";
        assertEquals("", CargoMenu.claimHint(List.of(), 1000));
        assertTrue(CargoMenu.claimHint(List.of(waiting), 1000).contains("等待原对局结束"));
        p.claims.addAll(List.of(later, waiting, soon));
        var hint = CargoMenu.claimHint(p.claims, 1000);
        assertTrue(hint.contains("理赔途中 3 件"));
        assertTrue(hint.contains("最早约 2 分钟"));
        assertTrue(CargoMenu.claimHint(p.claims, 61_001).contains("已到期"));
        assertEquals(List.of(later, waiting, soon), p.claims);
        assertTrue(p.mailbox.isEmpty());
    }

    @Test void failedSaveRollsBackBothListsAndOnlyOneDraftCanCommit(@TempDir Path root) throws Exception {
        var accounts = new Accounts(root, 5000, CATALOG);
        try {
            var p = accounts.load(UUID.randomUUID(), "MailRollback").join();
            p.stash.clear();
            p.mailbox.clear();
            p.stash.add(screws(4));
            p.mailbox.add(screws(3));
            accounts.attach(p);
            var cargo = accounts.cargo(p.uuid, false);
            accounts.save(p.uuid, cargo).join();
            var file = root.resolve("minestom-data/players/" + p.uuid + ".json");
            byte[] before = Files.readAllBytes(file);
            var oldStash = p.stash;
            var oldBox = p.mailbox;
            var journal = Files.createFile(Path.of(file + ".unsaved"));
            var failed = order(cargo, p);
            assertTrue(failed.result().changed());
            assertEquals(4, oldStash.getFirst().amount);
            assertThrows(CompletionException.class, () -> accounts.trade(p.uuid, failed).join());
            assertSame(oldBox, p.mailbox);
            assertSame(oldStash, p.stash);
            assertEquals(3, p.mailbox.getFirst().amount);
            assertEquals(4, p.stash.getFirst().amount);
            assertEquals(4, cargo.stash().getFirst().amount);
            assertEquals(3, cargo.mailbox().getFirst().amount);
            assertArrayEquals(before, Files.readAllBytes(file));
            Files.delete(journal);
            var first = order(cargo, p);
            var stale = order(cargo, p);
            accounts.trade(p.uuid, first).join();
            assertThrows(CompletionException.class, () -> accounts.trade(p.uuid, stale).join());
            assertThrows(CompletionException.class, () -> accounts.trade(p.uuid, first).join());
            assertTrue(p.mailbox.isEmpty());
            assertEquals(List.of(5, 2), p.stash.stream().map(i -> i.amount).toList());
        } finally {
            accounts.shutdown();
        }
    }
}
