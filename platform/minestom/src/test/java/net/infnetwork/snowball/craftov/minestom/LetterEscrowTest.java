package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.market.MarketRules;
import net.infnetwork.snowball.craftov.minestom.trader.Letters;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import net.infnetwork.snowball.craftov.storage.ProfileStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
final class LetterEscrowTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final MarketRules MARKET = new MarketRules(CATALOG);
    private static final Letters LETTERS = new Letters(CATALOG);
    private final UUID seller = UUID.randomUUID(), receiver = UUID.randomUUID(), buyer = UUID.randomUUID();
    private final ItemRecord item = new ItemRecord("screws", 1);
    @TempDir Path root;
    private Accounts accounts;

    @BeforeEach void setup() throws IOException {
        item.uid = UUID.randomUUID().toString();
        start();
        for (var id : List.of(seller, receiver, buyer)) {
            var p = account(id);
            p.money = 5000;
            p.level = 5;
            p.stash.clear();
            p.mail.clear();
            p.mailbox.clear();
            if (id.equals(seller)) p.stash.add(item.copy());
            save(id);
        }
    }

    private void start() throws IOException {
        accounts = new Accounts(root, 5000, CATALOG);
        for (var id : List.of(seller, receiver, buyer)) accounts.attach(accounts.load(id, "test").join());
    }

    private Profile account(UUID id) { return accounts.lobbyProfile(id); }
    private void save(UUID id) { accounts.save(id, accounts.cargo(id, false)).join(); }
    @AfterEach void stop() { accounts.shutdown(); }
    private void restart() throws IOException { stop(); start(); }

    private void letter(UUID owner, String name, ItemRecord... items) {
        var mail = new Profile.Mail();
        mail.id = name;
        mail.items.addAll(List.of(items));
        mail.money = 100;
        account(owner).mail.add(mail);
    }

    private MarketBook.Listing list() {
        var listed = accounts.exchange(Set.of(seller), (book, owners) ->
                MARKET.list(book, owners.get(seller), 0, item, 300, System.currentTimeMillis())).join();
        assertNull(listed.refusal());
        return listed.book().listings.values().iterator().next();
    }

    private MarketBook.Result releaseListing(String key, boolean sold) {
        if (sold) return accounts.exchange(Set.of(seller, buyer), (book, owners) ->
                MARKET.buy(book, owners.get(buyer), owners.get(seller), key, System.currentTimeMillis())).join();
        return accounts.exchange(Set.of(seller), (book, owners) -> MARKET.cancel(book, owners.get(seller), key)).join();
    }

    private void cancel(String key) {
        assertNull(releaseListing(key, false).refusal());
    }

    private void assertReleased(boolean sold) {
        assertTrue(accounts.market().join().listings.isEmpty());
        assertEquals(5000 - MARKET.fee(300) + (sold ? MARKET.payout(300) : 0), account(seller).money);
        assertEquals(sold ? 4700 : 5000, account(buyer).money);
        assertTrue(account(seller).stash.isEmpty());
        assertTrue(account(buyer).mailbox.isEmpty());
        assertEquals(sold ? 1 : 0, account(buyer).stash.size());
        assertEquals(sold ? 0 : 1, account(seller).mailbox.size());
        assertTrue(MarketBook.same(item, (sold ? account(buyer).stash : account(seller).mailbox).getFirst()));
    }

    private Path profileFile(UUID id) {
        return root.resolve("minestom-data/players/" + id + ".json");
    }

    private Path reviewFile() {
        return root.resolve("minestom-data/mail-review.pending");
    }

    private void assertUnpaid(boolean prefix) {
        var owner = account(receiver);
        assertEquals(5000, owner.money);
        assertTrue(owner.stash.isEmpty());
        assertTrue(owner.mailbox.isEmpty());
        assertEquals(prefix ? 2 : 1, owner.mail.size());
        assertEquals(owner.mail.size(), Letters.unread(owner));
        var held = owner.mail.getLast();
        assertEquals("held", held.id);
        assertEquals(100, held.money);
        assertEquals(1, held.items.size());
        assertTrue(MarketBook.same(item, held.items.getFirst()));
        if (prefix) {
            var earlier = owner.mail.getFirst();
            assertEquals("before", earlier.id);
            assertNull(earlier.escrowReviewUid);
            assertEquals(100, earlier.money);
            assertTrue(MarketBook.same(new ItemRecord("tape", 2), earlier.items.getFirst()));
        }
    }

    private void assertRecoveredHold(boolean prefix) throws IOException {
        assertTrue(Files.notExists(reviewFile()));
        assertUnpaid(prefix);
        var owner = account(receiver);
        assertEquals(item.uid, owner.mail.getLast().escrowReviewUid);
        var stored = JsonParser.parseString(Files.readString(profileFile(receiver))).getAsJsonObject();
        var held = stored.getAsJsonArray("mail").get(prefix ? 1 : 0).getAsJsonObject();
        assertEquals(item.uid, held.get("escrowReviewUid").getAsString());
        assertFalse(held.get("claimed").getAsBoolean());
        assertEquals(5000, stored.get("money").getAsLong());
        var retry = new Trade(owner, p -> LETTERS.open(p, "held", false));
        assertFalse(retry.result().changed());
        assertTrue(retry.result().message().contains("待核对"), retry.result().message());
    }

    private void failReviewWhileJournalExists(boolean prefix) throws IOException {
        var file = profileFile(receiver);
        var original = Files.readAllBytes(file);
        var claim = new Trade(account(receiver), LETTERS::claimAll);
        assertTrue(claim.result().changed());
        assertThrows(CompletionException.class, () -> accounts.trade(receiver, claim).join());
        assertTrue(Files.isRegularFile(reviewFile()));
        assertArrayEquals(original, Files.readAllBytes(file));
        assertNull(account(receiver).mail.getLast().escrowReviewUid);
        assertUnpaid(prefix);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void failedHoldBlocksCancellationOrSaleUntilTheNextExchangeCanRecover(boolean sold) throws Exception {
        var listing = list();
        letter(receiver, "held", item.copy());
        save(receiver);
        var marketFile = root.resolve("minestom-data/market.json");
        var marketBefore = Files.readAllBytes(marketFile);
        var sellerBefore = Files.readAllBytes(profileFile(seller));
        var buyerBefore = Files.readAllBytes(profileFile(buyer));
        var receiverBefore = Files.readAllBytes(profileFile(receiver));
        var pending = Files.createFile(Path.of(profileFile(receiver) + ".unsaved"));
        try {
            failReviewWhileJournalExists(false);
            var intent = Files.readAllBytes(reviewFile());
            try {
                var refused = releaseListing(listing.id, sold);
                assertNotNull(refused.refusal(), "escrow left the market before the hold could be saved");
            } catch (CompletionException failure) {
                assertTrue(failure.getCause() instanceof IOException || failure.getCause() instanceof IllegalStateException,
                        () -> "Unexpected exchange failure: " + failure.getCause());
            }
            // A store read could itself attempt recovery. Inspect the durable files directly.
            assertArrayEquals(intent, Files.readAllBytes(reviewFile()));
            assertArrayEquals(marketBefore, Files.readAllBytes(marketFile));
            assertArrayEquals(sellerBefore, Files.readAllBytes(profileFile(seller)));
            assertArrayEquals(buyerBefore, Files.readAllBytes(profileFile(buyer)));
            assertArrayEquals(receiverBefore, Files.readAllBytes(profileFile(receiver)));
            assertEquals(5000 - MARKET.fee(300), account(seller).money);
            assertTrue(account(seller).mailbox.isEmpty() && account(seller).stash.isEmpty());
            assertEquals(5000, account(buyer).money);
            assertTrue(account(buyer).stash.isEmpty());
            assertUnpaid(false);
        } finally { Files.delete(pending); }

        // No intervening login, market read or retry of the letter may be needed.
        assertNull(releaseListing(listing.id, sold).refusal());
        assertRecoveredHold(false);
        assertReleased(sold);
        restart();
        assertRecoveredHold(false);
        assertReleased(sold);
        assertFalse(LETTERS.claimAll(account(receiver)).changed());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void restartAfterFailedHoldRestoresOnlyTheReviewNotTheBatchPayout(boolean prefix) throws Exception {
        var listing = list();
        if (prefix) letter(receiver, "before", new ItemRecord("tape", 2));
        letter(receiver, "held", item.copy());
        save(receiver);
        var marketFile = root.resolve("minestom-data/market.json");
        var marketBefore = Files.readAllBytes(marketFile);
        var pending = Files.createFile(Path.of(profileFile(receiver) + ".unsaved"));
        try {
            failReviewWhileJournalExists(prefix);
        } finally { Files.delete(pending); }

        restart();
        assertRecoveredHold(prefix);
        assertArrayEquals(marketBefore, Files.readAllBytes(marketFile));
        assertEquals(5000 - MARKET.fee(300), account(seller).money);
        assertTrue(account(seller).stash.isEmpty() && account(seller).mailbox.isEmpty());
        assertEquals(5000, account(buyer).money);
        assertTrue(account(buyer).stash.isEmpty());
        cancel(listing.id);
        restart();
        assertRecoveredHold(prefix);
        assertReleased(false);
    }

    @Test void coldStartRecoversOnlyTheHoldWithoutAnyShutdownFlush(@TempDir Path image) throws Exception {
        list();
        letter(receiver, "before", new ItemRecord("tape", 2));
        letter(receiver, "held", item.copy());
        save(receiver);
        var pending = Files.createFile(Path.of(profileFile(receiver) + ".unsaved"));
        var market = root.resolve("minestom-data/market.json");
        var original = profileFile(receiver);
        var expected = JsonParser.parseString(Files.readString(original)).getAsJsonObject();
        expected.getAsJsonArray("mail").get(1).getAsJsonObject().addProperty("escrowReviewUid", item.uid);
        try {
            failReviewWhileJournalExists(true);
            // Copy the crash image before close() can recover the original. Omit the injected fault.
            Files.createDirectories(image.resolve("minestom-data/players"));
            for (var file : List.of(original, profileFile(seller), profileFile(buyer), market, reviewFile())) {
                Files.copy(file, image.resolve(root.relativize(file)));
            }
        } finally { Files.delete(pending); }

        try (var store = ProfileStore.open(image, 5000)) {
            assertTrue(Files.notExists(image.resolve(root.relativize(reviewFile()))));
            assertEquals(expected, JsonParser.parseString(Files.readString(image.resolve(root.relativize(original)))));
            for (var file : List.of(profileFile(seller), profileFile(buyer), market)) {
                assertArrayEquals(Files.readAllBytes(file), Files.readAllBytes(image.resolve(root.relativize(file))));
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void fullStashStillRecordsEscrowBeforeTheListingDisappears(boolean prefix) throws Exception {
        var listing = list();
        var p = account(receiver);
        p.stashCapacity = 1;
        if (prefix) letter(receiver, "before", new ItemRecord("tape", 1));
        else p.stash.add(new ItemRecord("tape", 1));
        letter(receiver, "held", item.copy());
        save(receiver);
        var claim = new Trade(p, LETTERS::claimAll);
        assertEquals(prefix, claim.result().changed());
        assertTrue(claim.result().message().contains("仓库空间不足"));
        assertNotNull(claim.result().marketCheck());
        accounts.trade(receiver, claim).join();
        assertEquals(item.uid, p.mail.getLast().escrowReviewUid);
        assertFalse(p.mail.getLast().claimed);
        assertEquals(prefix ? 5100 : 5000, p.money);
        assertEquals("tape", p.stash.getFirst().id);
        assertNull(releaseListing(listing.id, prefix).refusal());
        p.stashCapacity = 2;
        save(receiver);
        restart();
        assertFalse(LETTERS.claimAll(account(receiver)).changed());
        assertEquals(prefix ? 5100 : 5000, account(receiver).money);
        assertEquals(1, account(receiver).stash.size());
        assertEquals(item.uid, account(receiver).mail.getLast().escrowReviewUid);
        assertReleased(prefix);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void balanceOverflowCannotBypassEscrowReview(boolean batch) throws Exception {
        var listing = list();
        var recipient = account(receiver);
        recipient.money = Long.MAX_VALUE - (batch ? 150 : 50);
        if (batch) letter(receiver, "before");
        letter(receiver, "held", item.copy());
        save(receiver);
        var claim = new Trade(recipient, p -> batch ? LETTERS.claimAll(p) : LETTERS.open(p, "held", false));
        assertTrue(claim.result().needsCommit());
        assertEquals(batch, claim.result().changed());
        assertTrue(claim.result().message().contains("超出范围"));
        accounts.trade(receiver, claim).join();
        assertEquals(Long.MAX_VALUE - 50, recipient.money);
        assertEquals(item.uid, recipient.mail.getLast().escrowReviewUid);
        assertFalse(recipient.mail.getLast().claimed);
        assertNull(releaseListing(listing.id, true).refusal());
        recipient.money = 5000;
        save(receiver);
        restart();
        assertFalse(LETTERS.open(account(receiver), "held", false).changed());
        assertEquals(5000, account(receiver).money);
        assertTrue(account(receiver).stash.isEmpty());
        assertReleased(true);
    }

    @Test void ordinaryFullStashRefusalDoesNotCreateAnOwnershipHold() throws Exception {
        var p = account(receiver);
        p.stashCapacity = 1;
        p.stash.add(new ItemRecord("tape", 1));
        var separate = item.copy();
        separate.uid = UUID.randomUUID().toString();
        letter(receiver, "full", separate);
        save(receiver);
        var prior = Files.readAllBytes(profileFile(receiver));
        var claim = new Trade(p, draft -> LETTERS.open(draft, "full", false));
        assertFalse(claim.result().changed());
        assertNotNull(claim.result().marketCheck());
        accounts.trade(receiver, claim).join();
        assertFalse(claim.result().changed());
        assertTrue(claim.result().message().contains("仓库空间不足"));
        assertNull(p.mail.getFirst().escrowReviewUid);
        assertFalse(p.mail.getFirst().claimed);
        assertFalse(Files.exists(reviewFile()));
        assertArrayEquals(prior, Files.readAllBytes(profileFile(receiver)));
        p.stashCapacity = 2;
        save(receiver);
        accounts.trade(receiver, new Trade(p, LETTERS::claimAll)).join();
        assertEquals(5100, p.money);
        assertEquals(separate.uid, p.stash.getLast().uid);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void foreignConflictStaysUnreadAfterCancelOrThirdPartySale(boolean sold) throws Exception {
        var listing = list();
        var pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(item.copy());
        letter(receiver, "blocked", pack);
        var mail = account(receiver).mail.getFirst();
        mail.extraJson = "{\"future\":true}";
        save(receiver);
        var refused = new Trade(account(receiver), draft -> LETTERS.open(draft, "blocked", false));
        accounts.trade(receiver, refused).join();
        assertFalse(refused.result().changed());
        assertEquals(item.uid, account(receiver).mail.getFirst().escrowReviewUid);
        assertEquals(1, Letters.unread(account(receiver)));
        assertNull(releaseListing(listing.id, sold).refusal());
        for (int i = 0; i < 2; i++) {
            restart();
            var owner = account(receiver);
            var retry = new Trade(owner, draft -> LETTERS.open(draft, "blocked", false));
            if (retry.result().changed()) accounts.trade(receiver, retry).join();
            assertEquals(5000, owner.money);
            assertFalse(retry.result().changed());
            assertTrue(retry.result().message().contains("待核对"));
            assertFalse(LETTERS.claimAll(owner).changed());
            assertFalse(LETTERS.clearRead(owner).changed());
            assertFalse(LETTERS.open(owner, "blocked", true).changed());
            assertTrue(owner.stash.isEmpty());
            assertEquals(1, Letters.unread(owner));
            var saved = owner.mail.getFirst();
            assertFalse(saved.claimed);
            assertEquals(item.uid, saved.escrowReviewUid);
            assertEquals(100, saved.money);
            assertEquals(mail.extraJson, saved.extraJson);
            assertTrue(MarketBook.same(pack, saved.items.getFirst()));
            assertReleased(sold);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void ownConflictStaysHeldAfterCancellationOrSale(boolean sold) throws Exception {
        letter(seller, "old", item.copy());
        save(seller);
        var listing = list();
        long paid = 5000 - MARKET.fee(300);
        restart();
        var claim = new Trade(account(seller), p -> LETTERS.open(p, "old", false));
        accounts.trade(seller, claim).join();
        assertFalse(claim.result().changed());
        assertTrue(claim.result().message().contains("交易行"));
        assertEquals(paid, account(seller).money);
        assertTrue(account(seller).stash.isEmpty());
        assertFalse(account(seller).mail.getFirst().claimed);
        assertEquals(item.uid, account(seller).mail.getFirst().escrowReviewUid);
        var stored = JsonParser.parseString(Files.readString(profileFile(seller))).getAsJsonObject();
        var held = stored.getAsJsonArray("mail").get(0).getAsJsonObject();
        assertEquals(item.uid, held.get("escrowReviewUid").getAsString());
        assertFalse(held.get("claimed").getAsBoolean());
        assertNull(releaseListing(listing.id, sold).refusal());
        for (int i = 0; i < 2; i++) {
            restart();
            var owner = account(seller);
            var retry = new Trade(owner, p -> LETTERS.open(p, "old", false));
            if (retry.result().changed()) accounts.trade(seller, retry).join();
            assertReleased(sold);
            assertFalse(retry.result().changed());
            assertTrue(retry.result().message().contains("待核对"), retry.result().message());
            assertEquals(item.uid, owner.mail.getFirst().escrowReviewUid);
            assertEquals(1, Letters.unread(owner));
            assertEquals(100, owner.mail.getFirst().money);
            assertTrue(MarketBook.same(item, owner.mail.getFirst().items.getFirst()));
            assertFalse(LETTERS.claimAll(owner).changed());
            assertEquals(5000, account(receiver).money);
        }
    }

    @Test void anotherSellerListingAfterPreviewStopsBatchAtTheFirstConflictingParcel() throws Exception {
        var pack = new ItemRecord("pack_1", 1);
        pack.contents = List.of(item.copy());
        letter(receiver, "before", new ItemRecord("screws", 6));
        letter(receiver, "conflict", pack);
        letter(receiver, "after");
        save(receiver);
        var batch = new Trade(account(receiver), LETTERS::claimAll);
        // The queued listing must be visible to the claim even though the caller
        // still sees an empty market at the time it submits the claim.
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var submit = accounts.exchange(Set.of(seller), (book, owners) -> {
            entered.complete(null);
            release.orTimeout(5, TimeUnit.SECONDS).join();
            return MARKET.list(book, owners.get(seller), 0, item, 300, System.currentTimeMillis());
        });
        CompletableFuture<Void> checked;
        try {
            entered.get(5, TimeUnit.SECONDS);
            checked = accounts.trade(receiver, batch);
            assertFalse(checked.isDone());
            assertEquals(5000, account(receiver).money);
            assertEquals(3, Letters.unread(account(receiver)));
            assertTrue(account(receiver).stash.isEmpty());
        } finally {
            release.complete(null);
        }
        var listed = submit.get(5, TimeUnit.SECONDS);
        assertNull(listed.refusal());
        var listing = listed.book().listings.values().iterator().next();
        checked.get(5, TimeUnit.SECONDS);
        assertTrue(batch.result().message().contains("交易行"));
        restart();
        assertEquals(5100, account(receiver).money);
        assertEquals(List.of(5, 1), account(receiver).stash.stream().map(i -> i.amount).toList());
        assertEquals(List.of(true, false, false), account(receiver).mail.stream().map(m -> m.claimed).toList());
        assertEquals(item.uid, accounts.market().join().listings.get(listing.id).item.uid);
        assertEquals(listed.book().revision, accounts.market().join().revision);
        assertEquals(item.uid, account(receiver).mail.get(1).escrowReviewUid);
        cancel(listing.id);
        // A different successful letter rewrites the list through the ordinary lobby draft.
        accounts.trade(receiver, new Trade(account(receiver), p -> LETTERS.open(p, "after", false))).join();
        restart();
        var held = account(receiver).mail.get(1);
        assertEquals(item.uid, held.escrowReviewUid);
        assertTrue(MarketBook.same(pack, held.items.getFirst()));
        assertFalse(LETTERS.claimAll(account(receiver)).changed());
        assertEquals(5200, account(receiver).money);
        assertEquals(List.of(5, 1), account(receiver).stash.stream().map(i -> i.amount).toList());
        assertEquals(1, Letters.unread(account(receiver)));
        assertEquals(item.uid, account(seller).mailbox.getFirst().uid);
    }

    @Test void failedReviewWriteDoesNotPublishOrPayAndCanBeRetried() throws Exception {
        var listing = list();
        letter(receiver, "held", item.copy());
        save(receiver);
        var owner = account(receiver);
        var file = root.resolve("minestom-data/players/" + receiver + ".json");
        var original = Files.readAllBytes(file);
        var pending = Files.createFile(Path.of(file + ".unsaved"));
        try {
            var refused = new Trade(owner, LETTERS::claimAll);
            assertThrows(CompletionException.class, () -> accounts.trade(receiver, refused).join());
            assertArrayEquals(original, Files.readAllBytes(file));
            assertNull(owner.mail.getFirst().escrowReviewUid);
            assertFalse(owner.mail.getFirst().claimed);
            assertEquals(5000, owner.money);
            assertTrue(owner.stash.isEmpty());
        } finally { Files.delete(pending); }
        accounts.trade(receiver, new Trade(owner, LETTERS::claimAll)).join();
        assertTrue(Files.readString(file).contains("\"escrowReviewUid\""));
        cancel(listing.id);
        restart();
        assertEquals(item.uid, account(receiver).mail.getFirst().escrowReviewUid);
        assertFalse(LETTERS.claimAll(account(receiver)).changed());
        assertEquals(5000, account(receiver).money);
        assertEquals(item.uid, account(seller).mailbox.getFirst().uid);

        // An offline reconciliation can correct the attachment and clear this one hold.
        // Simulate that repair only on the closed synthetic profile.
        stop();
        var document = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var repaired = document.getAsJsonArray("mail").get(0).getAsJsonObject();
        assertEquals(item.uid, repaired.remove("escrowReviewUid").getAsString());
        String newUid = UUID.randomUUID().toString();
        repaired.getAsJsonArray("items").get(0).getAsJsonObject().addProperty("uid", newUid);
        Files.writeString(file, document.toString());
        start();
        accounts.trade(receiver, new Trade(account(receiver), LETTERS::claimAll)).join();
        restart();
        assertEquals(5100, account(receiver).money);
        assertEquals(1, account(receiver).stash.size());
        assertEquals(newUid, account(receiver).stash.getFirst().uid);
        assertEquals(item.uid, account(seller).mailbox.getFirst().uid);
        assertFalse(LETTERS.claimAll(account(receiver)).changed());
    }

    @Test void queuedOldSnapshotDoesNotClearTheHoldOrLoseUnrelatedChanges() throws Exception {
        var listing = list();
        letter(receiver, "held", item.copy());
        save(receiver);
        var owner = account(receiver);
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var barrier = accounts.exchange(Set.of(seller), (book, owners) -> {
            entered.complete(null);
            release.orTimeout(5, TimeUnit.SECONDS).join();
            return "no changes";
        });
        CompletableFuture<Void> hold, save;
        var stale = new Trade(owner, LETTERS::claimAll);
        try {
            entered.get(5, TimeUnit.SECONDS);
            hold = accounts.trade(receiver, new Trade(owner, LETTERS::claimAll));
            assertFalse(hold.isDone());
            assertNull(owner.mail.getFirst().escrowReviewUid);
            owner.money += 27;
            owner.stash.add(new ItemRecord("tape", 2));
            letter(receiver, "later");
            save = accounts.save(receiver, accounts.cargo(receiver, false));
            assertFalse(save.isDone());
        } finally { release.complete(null); }
        barrier.get(5, TimeUnit.SECONDS);
        CompletableFuture.allOf(hold, save).get(5, TimeUnit.SECONDS);
        assertThrows(CompletionException.class, () -> accounts.trade(receiver, stale).join());
        assertEquals(5027, owner.money);
        assertEquals(item.uid, owner.mail.getFirst().escrowReviewUid);
        assertEquals(2, Letters.unread(owner));
        cancel(listing.id);
        restart();
        assertEquals(5027, account(receiver).money);
        assertEquals(2, Letters.unread(account(receiver)));
        assertEquals(item.uid, account(receiver).mail.getFirst().escrowReviewUid);
        assertEquals("later", account(receiver).mail.getLast().id);
        assertEquals(1, account(receiver).stash.size());
        assertEquals(2, account(receiver).stash.getFirst().amount);
        assertFalse(LETTERS.claimAll(account(receiver)).changed());
    }

    @Test void legacyEscrowContentsAreCheckedAndUnrelatedOwnedIdsRemainClaimable() throws Exception {
        var listing = list();
        // Real listings can no longer contain records. Restore an older escrow image on the writer.
        accounts.exchange(Set.of(seller), (book, owners) -> {
            var pack = new ItemRecord("pack_1", 1);
            pack.contents = List.of(book.listings.get(listing.id).item);
            book.listings.get(listing.id).item = pack;
            return null;
        }).join();
        var other = new ItemRecord("legacy_part", 1);
        other.uid = UUID.randomUUID().toString();
        letter(receiver, "old", item.copy());
        letter(receiver, "new", other);
        save(receiver);
        var blocked = new Trade(account(receiver), p -> LETTERS.open(p, "old", false));
        accounts.trade(receiver, blocked).join();
        assertFalse(blocked.result().changed());
        var file = root.resolve("minestom-data/players/" + receiver + ".json");
        var original = Files.readAllBytes(file);
        var failed = new Trade(account(receiver), p -> LETTERS.open(p, "new", false));
        var pending = Files.createFile(Path.of(file + ".unsaved"));
        try {
            assertThrows(CompletionException.class, () -> accounts.trade(receiver, failed).join());
            assertArrayEquals(original, Files.readAllBytes(file));
            assertEquals(5000, account(receiver).money);
            assertTrue(account(receiver).stash.isEmpty());
            assertEquals(2, Letters.unread(account(receiver)));
        } finally { Files.delete(pending); }
        var accepted = new Trade(account(receiver), p -> LETTERS.open(p, "new", false));
        accounts.trade(receiver, accepted).join();
        restart();
        assertEquals(5100, account(receiver).money);
        assertEquals(1, account(receiver).stash.size());
        assertEquals(other.uid, account(receiver).stash.getFirst().uid);
        assertEquals(1, Letters.unread(account(receiver)));
        assertEquals(item.uid, accounts.market().join().listings.get(listing.id).item.contents.getFirst().uid);
    }
}
