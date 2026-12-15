package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.market.MarketRules;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class StashListingTest {
    private final Profile seller = new Profile(UUID.randomUUID(), "Seller");
    private final ItemRecord original = new ItemRecord("helmet_2", 1);
    private final ItemRecord shown;
    private final StashListing target;

    StashListingTest() {
        original.dura = 10.5;
        original.extraJson = "{\"future\":37}";
        seller.level = 5;
        seller.money = 10000;
        seller.stash.add(original);
        var neighbor = original.copy();
        neighbor.dura = 13.5;
        seller.stash.add(neighbor);
        shown = original.copy();
        target = new StashListing(seller, 0, shown);
    }

    @Test void stillRequiresTheSameOwnerListAndExactRecordEvenForIdenticalCopies() {
        assertTrue(target.matches(seller, shown));
        assertFalse(target.matches(null));
        var other = new Profile(seller.uuid, "Seller");
        other.stash = seller.stash;
        assertFalse(target.matches(other));
        Collections.swap(seller.stash, 0, 1);
        assertFalse(target.matches(seller));
        seller.stash.set(0, original.copy());
        assertFalse(target.matches(seller));
        seller.stash.set(0, original);
        seller.stash = new ArrayList<>(seller.stash);
        assertFalse(target.matches(seller));
    }

    @Test void mutablePreviewsAndChangedExtensionsCannotRewriteTheQuote() {
        shown.dura = 11.0;
        assertFalse(target.matches(seller, shown));
        target.item().dura = 30.0;
        assertEquals(10.5, target.item().dura);
        original.extraJson = "{\"future\":38}";
        assertFalse(target.matches(seller));
        original.extraJson = target.item().extraJson;
        original.dura = 10.50001;
        assertFalse(target.matches(seller));
        seller.stash.clear();
        assertFalse(target.matches(seller));
    }

    @Test void storageChecksTheQuotedCopyBeforeTakingTheListingFee() {
        var rules = new MarketRules(new LootCatalog());
        var book = new MarketBook();
        original.dura = 20.0;
        assertNotNull(rules.list(book, seller, target.index(), target.item(), 2614, 1000));
        assertEquals(10000, seller.money);
        assertTrue(book.listings.isEmpty());
        original.dura = 10.5;
        assertNull(rules.list(book, seller, target.index(), target.item(), 2614, 1000));
        assertNotNull(rules.list(book, seller, target.index(), target.item(), 2614, 1000));
        assertEquals(9948, seller.money);
        assertEquals(1, book.listings.size());
        assertEquals(13.5, seller.stash.getFirst().dura);
    }
}
