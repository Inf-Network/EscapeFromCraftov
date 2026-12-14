package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;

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
    // Crate.discovery keeps the first record alive until the last remainder is removed.
    // ItemRecord has identity equality. Never write an identifier into the actual loot.
    private final Map<ItemRecord, Long> origins = new WeakHashMap<>();
    private long sequence;

    int collect(Crate crate, Crate.View view, int index, boolean all, ToIntFunction<ItemRecord> receiver,
                Consumer<List<Find>> observer) {
        var picked = new ArrayList<Find>();
        int moved = view.collect(index, all, item -> {
            int count = receiver.applyAsInt(item);
            if (count > 0 && !item.isTest() && !crate.natural(List.of(item)).isEmpty()) {
                // Capture before collect replaces a partial stack or releases its original key.
                String key = item.uid == null || item.uid.isBlank()
                        ? "roll:" + origins.computeIfAbsent(crate.discovery(item), ignored -> ++sequence)
                        : "uid:" + item.uid;
                picked.add(new Find(item.id, key));
            }
            return count;
        });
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
