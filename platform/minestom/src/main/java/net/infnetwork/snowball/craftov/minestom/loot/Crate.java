package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Rerender stale searches instead of letting two players take the same entry. */
public final class Crate {
    private final Supplier<List<ItemRecord>> roll;
    private @Nullable List<ItemRecord> contents;
    private int revision;

    public Crate(Supplier<List<ItemRecord>> roll) { this.roll = roll; }

    public int revision() { return revision; }

    public List<ItemRecord> search() {
        if (contents == null) contents = new ArrayList<>(roll.get());
        return List.copyOf(contents);
    }

    public boolean take(int expected, int index, List<ItemRecord> bag) {
        return transfer(expected, index, bag::add);
    }

    /** Both sides commit on the same game tick, only if the whole stack fits. */
    public boolean transfer(int expected, int index, Predicate<ItemRecord> accept) {
        if (contents == null || revision != expected || index < 0 || index >= contents.size()) return false;
        if (!accept.test(contents.get(index))) return false;
        contents.remove(index);
        revision++;
        return true;
    }
}
