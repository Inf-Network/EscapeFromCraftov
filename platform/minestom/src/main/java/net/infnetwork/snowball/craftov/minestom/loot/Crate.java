package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/** Rerender stale searches instead of letting two players take the same entry. */
public final class Crate {
    private boolean searchCredited;
    private final Supplier<List<ItemRecord>> roll;
    private @Nullable List<ItemRecord> contents;
    private int revision;

    public Crate(Supplier<List<ItemRecord>> roll) { this.roll = roll; }

    public int revision() { return revision; }

    public List<ItemRecord> search() {
        if (contents == null) contents = new ArrayList<>(roll.get());
        return List.copyOf(contents);
    }

    /** A private reward is never inserted into the mutable list shared by the whole match. */
    public final class View {
        private final int expected = revision;
        private final @Nullable PersonalLuck owner;
        private final @Nullable ItemRecord personal;
        private final List<ItemRecord> items;

        private View(List<ItemRecord> base, @Nullable PersonalLuck owner, @Nullable ItemRecord personal) {
            this.owner = owner;
            this.personal = personal;
            if (personal == null) items = base;
            else {
                var combined = new ArrayList<>(base);
                combined.add(personal);
                items = List.copyOf(combined);
            }
        }

        public List<ItemRecord> items() { return items; }
        public boolean stale() { return expected != revision; }

        public boolean transfer(int index, Predicate<ItemRecord> accept) {
            if (stale() || index < 0 || index >= items.size()) return false;
            ItemRecord selected = items.get(index);
            if (owner != null && selected == personal) return owner.take(Crate.this, selected, accept);
            return Crate.this.transfer(expected, index, accept);
        }
    }

    public View view(@Nullable PersonalLuck owner, String type, int zone, RandomGenerator random, long now) {
        boolean fresh = contents == null;
        List<ItemRecord> base = search();
        ItemRecord personal = owner == null ? null : owner.offer(this, type, zone, base, fresh, random, now);
        return new View(base, owner, personal);
    }

    /** Shared by all viewers. Preparing a roll or a preview never consumes the first search. */
    boolean firstDisplay() {
        if (searchCredited) return false;
        searchCredited = true;
        return true;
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
