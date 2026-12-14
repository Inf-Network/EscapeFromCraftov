package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

final class SecureOverflowTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private final UUID id = UUID.randomUUID();
    private final Profile profile = new Profile(id, "secure");

    private static ItemRecord legacy() {
        var item = new ItemRecord("retired", 23);
        item.uid = "old-id";
        item.kit = true;
        item.dura = 0.125;
        item.extraJson = "{\"future\":[null,9007199254740993]}";
        var nested = new ItemRecord("old_child", 7);
        nested.extraJson = "{\"v\":4}";
        item.contents = List.of(nested);
        return item;
    }

    private static void assertLegacy(ItemRecord item) {
        assertEquals("retired", item.id);
        assertEquals(23, item.amount);
        assertEquals("old-id", item.uid);
        assertTrue(item.isKit());
        assertEquals(0.125, item.dura);
        assertEquals(legacy().extraJson, item.extraJson);
        assertEquals(1, item.contents.size());
        assertEquals("old_child", item.contents.getFirst().id);
        assertEquals(7, item.contents.getFirst().amount);
        assertEquals("{\"v\":4}", item.contents.getFirst().extraJson);
    }

    private Cargo raid() {
        RaidRecovery.begin(profile, "raid", "proving", "NORMAL", false, 0, 0);
        return new Cargo(CATALOG, profile, true);
    }

    @Test void mailboxKeepsTheRecordAndAnOldClickCannotTakeItsNeighbour() {
        profile.secure.add(legacy());
        profile.secure.add(new ItemRecord("second_missing", 3));
        profile.stashCapacity = 0;
        var bag = new Cargo(CATALOG, profile, false);
        var displayed = bag.secure().getFirst();
        assertTrue(bag.secureToMailbox(displayed));
        assertTrue(bag.unprotect(0, displayed));
        assertFalse(bag.unprotect(0, displayed));
        assertFalse(bag.claim(0));
        assertEquals(2, profile.secure.size());
        assertTrue(profile.mailbox.isEmpty());
        bag.saveLobby(profile);
        new Cargo(CATALOG, profile, false).saveLobby(profile);
        assertEquals("second_missing", profile.secure.getFirst().id);
        assertEquals(1, profile.mailbox.size());
        assertLegacy(profile.mailbox.getFirst());
        assertNotSame(displayed.contents, profile.mailbox.getFirst().contents);
    }

    @Test void partialMergeMovesExactlyWhatFitsAndFailedRetryIsInert() {
        for (int i = 3; i <= 7; i++) profile.loadout.put(i, new ItemRecord("screws", i <= 4 ? 4 : 5));
        profile.secure.add(new ItemRecord("screws", 5));
        var bag = new Cargo(CATALOG, profile, false);
        var displayed = bag.secure().getFirst();
        assertTrue(bag.unprotect(0, displayed));
        assertEquals(5, displayed.amount);
        assertEquals(4, profile.loadout.get(3).amount);
        var left = bag.secure().getFirst();
        assertEquals(3, left.amount);
        assertFalse(bag.unprotect(0));
        assertSame(left, bag.secure().getFirst());
        for (int i = 3; i <= 7; i++) assertEquals(5, bag.at(i).amount);
        assertTrue(bag.deposit(3));
        assertFalse(bag.unprotect(0, displayed));
        assertTrue(bag.unprotect(0, left));
        assertFalse(bag.unprotect(0));
        assertEquals(3, bag.at(3).amount);
        assertTrue(bag.secure().isEmpty());
        assertTrue(bag.mailbox().isEmpty());
    }

    @Test void oversizedStackUsesOneCarryStackPerClickAndPreservesTheRemainder() {
        var record = new ItemRecord("screws", 13);
        record.extraJson = "{\"batch\":7}";
        profile.secure.add(record);
        profile.loadout.put(3, new ItemRecord("screws", 4));
        var bag = new Cargo(CATALOG, profile, false);
        for (int left : List.of(8, 3, 0)) {
            assertTrue(bag.unprotect(0));
            if (left > 0) {
                assertEquals(left, bag.secure().getFirst().amount);
                assertEquals(record.extraJson, bag.secure().getFirst().extraJson);
            }
        }
        assertEquals(4, bag.at(3).amount);
        assertEquals(5, bag.at(4).amount);
        assertEquals(5, bag.at(5).amount);
        assertEquals(3, bag.at(6).amount);
        assertEquals(record.extraJson, bag.at(6).extraJson);
        assertTrue(bag.secure().isEmpty());
        assertEquals(13, record.amount);
    }

    @Test void incompatibleLegacyFieldsCannotDisappearInAMerge() {
        var record = new ItemRecord("screws", 1);
        record.attach = java.util.Map.of("legacy", "custom");
        record.contents = List.of();
        profile.secure.add(record);
        for (int i = 3; i <= 7; i++) profile.loadout.put(i, new ItemRecord("screws", 4));
        var bag = new Cargo(CATALOG, profile, false);
        assertFalse(bag.unprotect(0));
        assertTrue(bag.deposit(3));
        assertTrue(bag.unprotect(0));
        assertEquals(record.attach, bag.at(3).attach);
        assertEquals(record.contents, bag.at(3).contents);
        assertEquals(1, bag.at(3).amount);
        assertEquals(4, bag.at(4).amount);
    }

    @Test void overCapacityAndInvalidQuantitiesCannotCreateOrConsumeItems() {
        var indivisible = new ItemRecord("screws", 6);
        indivisible.uid = "single";
        profile.secure.add(new ItemRecord("lion_statue", Integer.MAX_VALUE));
        profile.secure.add(new ItemRecord("screws", 0));
        profile.secure.add(indivisible);
        profile.loadout.put(3, new ItemRecord("screws", 4));
        var bag = new Cargo(CATALOG, profile, false);
        assertEquals(Integer.MAX_VALUE, bag.secureUsed());
        assertFalse(bag.protect(3));
        assertTrue(bag.unprotect(1));
        assertFalse(bag.claim(0));
        assertEquals(0, bag.mailbox().getFirst().amount);
        assertTrue(bag.unprotect(1));
        assertEquals(6, bag.mailbox().getLast().amount);
        assertEquals("single", bag.mailbox().getLast().uid);
        assertEquals(4, bag.at(3).amount);
        assertTrue(bag.unprotect(0));
        assertEquals(Integer.MAX_VALUE - 1, bag.secure().getFirst().amount);
    }

    @Test void extractedReturnsCountOnceAndLeaveProfitUnchanged() {
        profile.secure.add(legacy());
        profile.secure.add(new ItemRecord("screws", 12));
        var bag = raid();
        assertTrue(bag.unprotect(0));
        assertTrue(bag.unprotect(0));
        assertEquals(0, bag.settle(profile, true).profit());
        assertEquals(1, profile.mailbox.size());
        assertLegacy(profile.mailbox.getFirst());
        assertEquals(7, profile.secure.getFirst().amount);
        assertEquals(5, profile.loadout.get(3).amount);
        assertThrows(IllegalStateException.class, () -> bag.settle(profile, true));
    }

    @Test void deathKeepsOnlyProtectedReturnsAndTheUntakenRemainder() {
        profile.secure.add(legacy());
        profile.secure.add(new ItemRecord("screws", 12));
        profile.loadout.put(40, new ItemRecord("unprotected_overflow", 3));
        var bag = raid();
        assertTrue(bag.unprotect(0));
        assertTrue(bag.unprotect(0));
        assertEquals(2, bag.mailbox().size());
        assertTrue(profile.mailbox.isEmpty());
        bag.settle(profile, false);
        assertEquals(1, profile.mailbox.size());
        assertLegacy(profile.mailbox.getFirst());
        assertEquals(7, profile.secure.getFirst().amount);
        assertTrue(profile.loadout.isEmpty());
    }

    @Test void voidRestoresTheOriginalInsteadOfAlsoDeliveringMail() {
        profile.secure.add(legacy());
        profile.secure.add(new ItemRecord("screws", 12));
        var bag = raid();
        assertTrue(bag.unprotect(0));
        assertTrue(bag.unprotect(0));
        assertTrue(RaidRecovery.voidRaid(profile, 0));
        assertFalse(RaidRecovery.voidRaid(profile, 0));
        assertTrue(profile.mailbox.isEmpty());
        assertLegacy(profile.secure.getFirst());
        assertEquals(12, profile.secure.getLast().amount);
    }

    @Test void failedSettlementRollsBackMemoryAndDiskThenVoidsOnce(@TempDir Path root) throws IOException {
        var accounts = new Accounts(root, 1234, CATALOG);
        Path file = root.resolve("minestom-data/players/" + id + ".json");
        Path journal = Path.of(file + ".unsaved");
        try {
            var p = accounts.load(id, "secure").join();
            accounts.attach(p);
            TestContracts.prepare(p);
            p.secure.add(legacy());
            p.secure.add(new ItemRecord("screws", 13));
            accounts.begin(id, "r", new Pool("proving", "NORMAL")).join();
            var bag = accounts.cargo(id, true);
            assertTrue(bag.unprotect(0));
            assertTrue(bag.unprotect(0));
            var original = Files.readAllBytes(file);
            Files.createFile(journal);
            assertThrows(CompletionException.class, () -> accounts.settle(id, "r", null, false, false, bag).join());
            assertArrayEquals(original, Files.readAllBytes(file));
            assertEquals("r", p.activeRaid);
            assertTrue(p.mailbox.isEmpty());
            assertLegacy(p.secure.getFirst());
            assertEquals(13, p.secure.getLast().amount);
            accounts.release(id);
        } finally {
            accounts.shutdown();
        }
        Files.delete(journal);
        for (int i = 0; i < 2; i++) {
            var next = new Accounts(root, 1234, CATALOG);
            try {
                var p = next.load(id, "secure").join();
                assertNull(p.activeRaid);
                assertTrue(p.mailbox.isEmpty());
                assertLegacy(p.secure.getFirst());
                assertEquals(13, p.secure.getLast().amount);
                assertEquals(1, p.mail.size());
            } finally {
                next.shutdown();
            }
        }
    }
}
