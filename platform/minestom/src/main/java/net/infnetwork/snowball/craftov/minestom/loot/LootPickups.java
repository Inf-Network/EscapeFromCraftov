package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/** Immutable observations from a successful crate action. No live stack escapes to listeners. */
public final class LootPickups {
    public record Find(String id, String origin) {}

    private static final System.Logger LOG = System.getLogger(LootPickups.class.getName());
    private static final long HANDOFF = 0;
    // Crate.discovery keeps the first record alive until the last remainder is removed.
    // ItemRecord has identity equality. Never write an identifier into the actual loot.
    private final Map<ItemRecord, Long> origins = new WeakHashMap<>();
    private long sequence;

    // Settlement copies and may merge previously carried stacks. An unnumbered player
    // handoff cannot establish a new discovery. Numbered items keep their per-squad key.
    void playerRemains(List<ItemRecord> contents) {
        for (var item : contents) {
            if (item.uid == null || item.uid.isBlank()) origins.put(item, HANDOFF);
        }
    }

    // Guards carry the actual record. Preserve a deposit or a split's origin before
    // removal clears the source crate's bookkeeping. Fresh guard rolls stay independent.
    void scavenged(Crate crate, ItemRecord item) {
        if (crate.natural(List.of(item)).isEmpty()) origins.put(item, HANDOFF);
        else {
            Long first = origins.get(crate.discovery(item));
            if (first != null) origins.put(item, first);
        }
    }

    int collect(Crate crate, Crate.View view, int index, boolean all, ToIntFunction<ItemRecord> receiver,
                Consumer<List<Find>> observer) {
        return collect(crate, view, index, all, receiver, observer, null);
    }

    int collect(Crate crate, Crate.View view, int index, boolean all, ToIntFunction<ItemRecord> receiver,
                Consumer<List<Find>> observer, @Nullable ItemRecord exchange) {
        var picked = new ArrayList<Find>();
        int moved = view.collect(index, all, item -> {
            int count = receiver.applyAsInt(item);
            if (count > 0 && !item.isTest() && !crate.natural(List.of(item)).isEmpty()) {
                // Capture before collect replaces a partial stack or releases its original key.
                if (item.uid != null && !item.uid.isBlank()) picked.add(new Find(item.id, "uid:" + item.uid));
                else {
                    long origin = origins.computeIfAbsent(crate.discovery(item), ignored -> ++sequence);
                    if (origin != HANDOFF) picked.add(new Find(item.id, "roll:" + origin));
                }
            }
            return count;
        }, exchange);
        if (moved > 0 && !picked.isEmpty()) {
            try {
                observer.accept(List.copyOf(picked));
            } catch (RuntimeException failure) {
                // The transfer is committed. A presentation failure must never make it retryable.
                LOG.log(System.Logger.Level.WARNING, "Publishing loot notices", failure);
            }
        }
        return moved;
    }
}
