package net.infnetwork.snowball.craftov.storage;

import com.google.gson.JsonObject;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.profile.ProfileRecord;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** An isolated market revision. Only the store's writer may edit the draft of an exchange. */
public final class MarketBook extends ProfileRecord {
    public long revision;
    public Map<String, Listing> listings = new LinkedHashMap<>();
    public Map<String, Double> reference = new HashMap<>();
    public Map<String, List<Long>> history = new HashMap<>();
    public Map<String, Integer> virtualSales = new HashMap<>();
    public long virtualDay = -1;

    public static final class Listing extends ProfileRecord {
        public String id;
        public UUID seller;
        public String sellerName;
        public ItemRecord item;
        public long price;
        public long created;
        public long expires;
    }

    @FunctionalInterface
    public interface Order {
        /** Runs on detached copies, never on live game state. A refusal discards all edits. */
        @Nullable String apply(MarketBook book, Map<UUID, Profile> parties);
    }

    public record Result(@Nullable MarketBook book, Map<UUID, Profile> parties, @Nullable String refusal) {}

    public static boolean same(ItemRecord expected, ItemRecord actual) {
        return ProfileJson.comparisonKey(expected).equals(ProfileJson.comparisonKey(actual));
    }

    static MarketBook decode(String json) throws IOException {
        JsonObject header = ProfileJson.document(json, JsonObject.class);
        if (!header.has("listings") || !header.get("listings").isJsonObject()) throw new IOException("Missing listings");
        MarketBook book = ProfileJson.document(json, MarketBook.class);
        if (book.revision < 1) throw new IOException("Missing market revision");
        for (var entry : book.listings.entrySet()) {
            Listing l = entry.getValue();
            if (l == null || !entry.getKey().equals(l.id) || l.id.isBlank() || l.seller == null || l.sellerName == null
                    || l.item == null || l.item.id == null || l.item.id.isBlank() || l.item.amount <= 0
                    || l.price <= 0 || l.created < 0 || l.expires <= l.created) throw new IOException("Invalid market listing");
        }
        return book;
    }
}
