package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.MarketBook;
import org.jspecify.annotations.Nullable;

import java.util.List;

/** Bind one visible stash cell to its live owner and the exact record quoted to the seller. */
final class StashListing {
    private final Profile owner;
    private final List<ItemRecord> stash;
    private final int index;
    private final ItemRecord original;
    private final ItemRecord expected;

    StashListing(Profile owner, int index, ItemRecord shown) {
        this.owner = owner;
        this.stash = owner.stash;
        this.index = index;
        this.original = stash.get(index);
        this.expected = shown.copy();
    }

    int index() { return index; }
    ItemRecord item() { return expected.copy(); }

    boolean matches(@Nullable Profile current) {
        // Even a byte-identical replacement at the same index requires a new selection.
        return owner == current && owner.stash == stash && index < stash.size() && stash.get(index) == original
                && MarketBook.same(expected, original);
    }

    boolean matches(@Nullable Profile current, ItemRecord shown) {
        return matches(current) && MarketBook.same(expected, shown);
    }
}
