package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.cosmetic.Looks;
import net.infnetwork.snowball.craftov.minestom.cosmetic.Presets;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Letters;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
final class TradeTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final Trader SHOP = new Trader(CATALOG);
    private static final Letters LETTERS = new Letters(CATALOG);
    private final UUID id = UUID.randomUUID();
    private Accounts accounts;
    private Profile p;
    @TempDir Path root;

    @BeforeEach void open() throws IOException {
        accounts = new Accounts(root, 5000, CATALOG);
        p = accounts.load(id, "Example").join();
        accounts.attach(p);
    }

    @AfterEach void close() { accounts.shutdown(); }

    private Profile.Mail letter(String key, long amount, ItemRecord... items) {
        var mail = new Profile.Mail();
        mail.id = key;
        mail.money = amount;
        mail.items.addAll(List.of(items));
        p.mail.add(mail);
        return mail;
    }

    @Test void purchaseIsAppliedOnceAndSurvivesReopen() throws Exception {
        long money = p.money;
        var first = new Trade(p, actor -> SHOP.buy(actor, "bandage", false));
        var duplicate = new Trade(p, actor -> SHOP.buy(actor, "bandage", false));
        assertEquals(money, p.money);
        assertEquals(2, p.loadout.get(3).amount);
        var write = accounts.trade(id, first);
        assertThrows(CompletionException.class, () -> accounts.trade(id, duplicate).join());
        write.join();
        assertThrows(CompletionException.class, () -> accounts.trade(id, first).join());
        close();
        open();
        assertEquals(3, p.loadout.get(3).amount);
        assertEquals(money - 920, p.money);
        assertThrows(CompletionException.class, () -> accounts.trade(id, duplicate).join());
    }

    @Test void aLetterNeedsSpaceForAllChildrenAndCreditsOnlyOnce() throws Exception {
        ItemRecord pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(new ItemRecord("screws", 3));
        var letter = letter("parcel", 1234, pack);
        letter.extraJson = "{\"extra\":true}";
        long money = p.money;
        p.stashCapacity = p.stashUsed() + 1;
        var failed = new Trade(p, draft -> LETTERS.open(draft, "parcel", false));
        assertFalse(failed.result().changed());
        assertFalse(letter.claimed);
        assertEquals(money, p.money);
        p.stashCapacity++;
        var first = new Trade(p, draft -> LETTERS.open(draft, "parcel", false));
        var again = new Trade(p, draft -> LETTERS.open(draft, "parcel", false));
        accounts.trade(id, first).join();
        assertThrows(CompletionException.class, () -> accounts.trade(id, again).join());
        assertNotSame(p.mail.getFirst().items.getFirst(), p.stash.getLast());
        close();
        open();
        assertEquals(money + 1234, p.money);
        assertEquals(3, p.stash.getLast().contents.getFirst().amount);
        assertEquals(p.stashCapacity, p.stashUsed());
        assertEquals(letter.extraJson, p.mail.getFirst().extraJson);
        assertFalse(LETTERS.open(p, "parcel", false).changed());
    }

    @Test void claimAllStopsAtFirstFullLetterAndDeletionLeavesUnreadMail() {
        long money = p.money;
        p.stashCapacity = p.stashUsed();
        letter("plain", 0);
        letter("paid", 700);
        letter("full", 123, new ItemRecord("screws", 1));
        letter("last", 456);
        assertFalse(LETTERS.open(p, "paid", true).changed());
        accounts.trade(id, new Trade(p, LETTERS::claimAll)).join();
        assertEquals(money + 700, p.money);
        assertEquals(2, Letters.unread(p));
        accounts.trade(id, new Trade(p, LETTERS::clearRead)).join();
        assertEquals(List.of("full", "last"), p.mail.stream().map(x -> x.id).toList());
    }

    @Test void entryRefusesTemporaryOrActiveProfiles() {
        Profile impostor = new Profile(id, "Example");
        impostor.money = 5000;
        var fake = new Trade(impostor, draft -> SHOP.buy(draft, "bandage", false));
        assertThrows(CompletionException.class, () -> accounts.trade(id, fake).join());
        var valid = new Trade(p, draft -> SHOP.sell(draft, 3));
        p.activeRaid = "test";
        assertNull(accounts.lobbyProfile(id));
        assertThrows(CompletionException.class, () -> accounts.trade(id, valid).join());
        p.activeRaid = null;
    }

    @Test void failedWriteRestoresBalancesContentsAndUnclaimedFlag() throws Exception {
        var letter = letter("unpaid", 1234, new ItemRecord("screws", 2));
        accounts.save(id, accounts.cargo(id, false)).join();
        var trade = new Trade(p, draft -> LETTERS.open(draft, "unpaid", false));
        var saved = root.resolve("minestom-data/players/" + id + ".json");
        byte[] original = Files.readAllBytes(saved);
        var journal = Files.createFile(Path.of(saved + ".unsaved"));
        long money = p.money;
        var stash = p.stash;
        var stats = p.stats;
        var loadout = p.loadout;
        assertThrows(CompletionException.class, () -> accounts.trade(id, trade).join());
        assertEquals(money, p.money);
        assertSame(stash, p.stash);
        assertSame(stats, p.stats);
        assertSame(loadout, p.loadout);
        assertSame(letter, p.mail.getFirst());
        assertFalse(letter.claimed);
        assertArrayEquals(original, Files.readAllBytes(saved));
        Files.delete(journal);
        accounts.trade(id, new Trade(p, draft -> LETTERS.open(draft, "unpaid", false))).join();
        assertEquals(money + 1234, p.money);
    }

    @Test void untypedLegacyRewardAndMoneySurviveRollbackRetryAndRestart() throws Exception {
        var item = new ItemRecord("retired_reward", 2);
        item.extraJson = "{\"future\":{\"opaque\":true,\"keep\":null}}";
        var mail = letter("legacy", 700, new ItemRecord("bandage", 2), item);
        p.stashCapacity = p.stashUsed() + 2;
        accounts.save(id, accounts.cargo(id, false)).join();
        long balance = p.money;
        int size = p.stash.size();
        var file = root.resolve("minestom-data/players/" + id + ".json");
        var original = Files.readAllBytes(file);
        var first = new Trade(p, draft -> LETTERS.open(draft, mail.id, false));
        assertTrue(first.result().changed());
        var journal = Files.createFile(Path.of(file + ".unsaved"));
        try {
            assertThrows(CompletionException.class, () -> accounts.trade(id, first).join());
            assertSame(mail, p.mail.getFirst());
            assertFalse(mail.claimed);
            assertEquals(balance, p.money);
            assertEquals(size, p.stash.size());
            assertArrayEquals(original, Files.readAllBytes(file));
        } finally {
            Files.delete(journal);
        }
        var duplicate = new Trade(p, draft -> LETTERS.open(draft, mail.id, false));
        accounts.trade(id, new Trade(p, draft -> LETTERS.open(draft, mail.id, false))).join();
        assertThrows(CompletionException.class, () -> accounts.trade(id, duplicate).join());
        close();
        open();
        assertEquals(balance + 700, p.money);
        assertEquals(size + 2, p.stash.size());
        assertEquals("retired_reward", p.stash.getLast().id);
        assertEquals(2, p.stash.getLast().amount);
        assertEquals(item.extraJson, p.stash.getLast().extraJson);
        assertEquals(item.extraJson, p.mail.getFirst().items.getLast().extraJson);
        assertFalse(LETTERS.claimAll(p).changed());
    }

    @Test void invalidUnknownAttachmentRejectsTheWholeLetterWithoutChangingTheOriginal() {
        var first = new ItemRecord("bandage", 2);
        var unknown = new ItemRecord("retired_reward", 1);
        unknown.insured = "old-raid";
        var mail = letter("retired", 700, first, unknown);
        long balance = p.money;
        var stash = List.copyOf(p.stash);
        for (int attempt = 0; attempt < 2; attempt++) {
            assertFalse(LETTERS.open(p, mail.id, false).changed());
            assertFalse(mail.claimed);
            assertSame(mail, p.mail.getFirst());
            assertEquals(700, mail.money);
            assertEquals(List.of(first, unknown), mail.items);
            assertEquals(2, first.amount);
            assertEquals(balance, p.money);
            assertEquals(stash, p.stash);
        }
    }

    @Test void nestedLegacyRewardFillsLastCellBeforeBatchStopsAtFirstConflict() throws Exception {
        var unknown = new ItemRecord("retired_nested_reward", 3);
        unknown.extraJson = "{\"future\":true}";
        var rig = new ItemRecord("rig_1", 1);
        rig.contents = List.of(new ItemRecord("screws", 1), unknown);
        var pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(rig);
        letter("nested", 1234, pack);
        letter("blocked", 333, new ItemRecord("retired_other", 1));
        letter("later", 500);
        p.stashCapacity = p.stashUsed() + 4;
        long balance = p.money;
        accounts.trade(id, new Trade(p, LETTERS::claimAll)).join();
        assertNotSame(unknown, p.stash.getLast().contents.getFirst().contents.getLast());
        close();
        open();
        assertEquals(List.of(true, false, false), p.mail.stream().map(m -> m.claimed).toList());
        assertEquals(balance + 1234, p.money);
        assertEquals(p.stashCapacity, p.stashUsed());
        var child = p.stash.getLast().contents.getFirst().contents.getLast();
        assertEquals(unknown.id, child.id);
        assertEquals(unknown.amount, child.amount);
        assertEquals(unknown.extraJson, child.extraJson);
        assertFalse(LETTERS.claimAll(p).changed());
    }

    @Test void invalidNestedAttachmentStopsBatchAndRemainsIntactAfterRestart() throws Exception {
        var unknown = new ItemRecord("retired_nested_reward", 3);
        unknown.extraJson = "{\"future\":true}";
        unknown.dura = -1.0;
        var rig = new ItemRecord("rig_1", 1);
        rig.contents = List.of(new ItemRecord("screws", 1), unknown);
        var pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(rig);
        var mail = letter("nested", 1234, pack);
        letter("later", 500);
        accounts.save(id, accounts.cargo(id, false)).join();
        long balance = p.money;
        int used = p.stashUsed();
        var file = root.resolve("minestom-data/players/" + id + ".json");
        byte[] original = Files.readAllBytes(file);
        var claim = new Trade(p, LETTERS::claimAll);
        assertFalse(claim.result().changed());
        assertThrows(CompletionException.class, () -> accounts.trade(id, claim).join());
        assertSame(mail, p.mail.getFirst());
        assertSame(unknown, mail.items.getFirst().contents.getFirst().contents.getLast());
        assertArrayEquals(original, Files.readAllBytes(file));
        close();
        open();
        assertEquals(2, Letters.unread(p));
        assertEquals(balance, p.money);
        assertEquals(used, p.stashUsed());
        var saved = p.mail.getFirst();
        assertEquals(1234, saved.money);
        var child = saved.items.getFirst().contents.getFirst().contents.getLast();
        assertEquals("retired_nested_reward", child.id);
        assertEquals(3, child.amount);
        assertEquals(unknown.extraJson, child.extraJson);
    }

    @Test void anAlreadyOwnedUidCannotPayAnOtherwiseValidLetter() {
        var item = new ItemRecord("screws", 1);
        item.uid = UUID.randomUUID().toString();
        p.secure.add(item);
        var mail = letter("duplicate", 500, item.copy());
        assertFalse(LETTERS.open(p, mail.id, false).changed());
        assertFalse(mail.claimed);
        assertEquals(150_000, p.money);
    }

    @Test void badAttachmentsAndOverflowCannotPayOut() {
        var bad = new ItemRecord("screws", 1);
        bad.test = true;
        var pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(bad);
        letter("trial", 1, pack);
        assertFalse(LETTERS.open(p, "trial", false).changed());
        letter("overflow", Long.MAX_VALUE);
        assertThrows(ArithmeticException.class, () -> new Trade(p, draft -> LETTERS.open(draft, "overflow", false)));
        assertEquals(2, Letters.unread(p));
        assertEquals(150_000, p.money);
    }

    @Test void cosmeticAndPresetDraftsRollbackAndRejectReplay() throws Exception {
        p.money = 30_000_000;
        p.points = 123;
        var presets = new Presets(CATALOG, SHOP);
        var before = new Trade(p, draft -> presets.capture(draft, 0));
        var equip = new Trade(p, draft -> Looks.STANDARD.wear(draft, Looks.STARTER, "starter_hazard"));
        accounts.trade(id, equip).join();
        assertThrows(CompletionException.class, () -> accounts.trade(id, equip).join());
        assertThrows(CompletionException.class, () -> accounts.trade(id, before).join());
        assertEquals(30_000_000, p.money);
        assertEquals(123, p.points);
        assertTrue(p.presets.isEmpty());
        var journal = Files.createFile(root.resolve("minestom-data/players/" + id + ".json.unsaved"));
        var failed = new Trade(p, draft -> {
            draft.points--;
            draft.knives.add("knife_tactical");
            draft.knife = "knife_tactical";
            draft.skins.clear();
            draft.knifeSkins.clear();
            return presets.capture(draft, 0);
        });
        assertThrows(CompletionException.class, () -> accounts.trade(id, failed).join());
        assertEquals(123, p.points);
        assertNull(p.knife);
        assertTrue(p.knives.isEmpty() && p.presets.isEmpty());
        assertTrue(p.skins.isEmpty());
        assertEquals("starter_hazard", p.knifeSkins.get(Looks.STARTER));
        Files.delete(journal);
        accounts.trade(id, new Trade(p, draft -> presets.capture(draft, 0))).join();
        close();
        open();
        assertEquals(1, p.presets.size());
        assertEquals("starter_hazard", p.knifeSkins.get(Looks.STARTER));
    }
}
