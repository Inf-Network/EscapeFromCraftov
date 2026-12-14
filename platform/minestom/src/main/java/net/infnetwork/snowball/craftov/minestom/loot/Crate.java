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
    private final Supplier<List<ItemRecord>> roll;
    private @Nullable List<ItemRecord> contents;
    private int revision;
    private @Nullable SearchClock clock;
    private SharedDeposit.@Nullable Origins origins;
    private boolean presented;

    public Crate(Supplier<List<ItemRecord>> roll) { this.roll = roll; }

    public int revision() { return revision; }

    // Every menu for this crate must see the same origins, even after a redraw or reconnect.
    SharedDeposit.Origins depositOrigins() {
        if (origins == null) origins = new SharedDeposit.Origins();
        return origins;
    }

    List<ItemRecord> natural(List<ItemRecord> shared) {
        return origins == null ? shared : origins.natural(shared);
    }

    boolean depleted() { return contents != null && contents.isEmpty(); }

    /** Rank only shared stacks. Never sort the list behind a player's clock or open menu. */
    List<ItemRecord> takeBest(LootCatalog catalog) {
        var base = generated();
        var taken = new ArrayList<ItemRecord>(3);
        for (int n = 0; n < 3 && !base.isEmpty(); n++) {
            int best = 0;
            long highest = -1;
            for (int slot = 0; slot < base.size(); slot++) {
                long value = catalog.stackValue(base.get(slot), false);
                if (value > highest) {
                    highest = value;
                    best = slot;
                }
            }
            transfer(revision, best, taken::add);
        }
        return taken;
    }

    SearchClock clock(LootCatalog catalog, String type) {
        if (clock == null) {
            // Preparing the base roll must not issue a private award or count a discovery.
            clock = catalog.rolled(type) ? new SearchClock(search().stream().mapToInt(catalog::searchTime).toArray())
                    : new SearchClock();
        }
        return clock;
    }

    private List<ItemRecord> generated() {
        if (contents == null) contents = new ArrayList<>(roll.get());
        return contents;
    }

    public List<ItemRecord> search() { return List.copyOf(generated()); }

    /** A private reward is never inserted into the mutable list shared by the whole match. */
    public final class View {
        private final int expected = revision;
        private final boolean first;
        private boolean displayed;
        private final @Nullable PersonalLuck owner;
        private final @Nullable ItemRecord personal;
        private final List<ItemRecord> items;

        private View(boolean first, List<ItemRecord> base, @Nullable PersonalLuck owner, @Nullable ItemRecord personal) {
            this.first = first;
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
        boolean firstDisplay() { return displayed && first; }
        public boolean stale() { return expected != revision; }

        public boolean transfer(int index, Predicate<ItemRecord> accept) {
            if (!displayed || stale() || index < 0 || index >= items.size()) return false;
            ItemRecord selected = items.get(index);
            if (owner != null && selected == personal) return owner.take(Crate.this, selected, accept);
            return Crate.this.transfer(expected, index, accept);
        }
    }

    public View view(@Nullable PersonalLuck owner, String type, int zone, RandomGenerator random, long now) {
        return java.util.Objects.requireNonNull(open(owner, type, zone, random, now, view -> true));
    }

    /** The search clock can roll contents long before any player sees a result. */
    @Nullable View open(@Nullable PersonalLuck owner, String type, int zone, RandomGenerator random, long now,
                        Predicate<View> display) {
        if (clock != null && !clock.ready()) return null;
        List<ItemRecord> base = search();
        // Keep the displayed indices intact. Only rolled items can count as discoveries.
        List<ItemRecord> rolled = natural(base);
        // Only a genuinely empty roll counts once. Filtering out a handoff can also leave zero finds.
        boolean naturalEmpty = revision == 0 && base.isEmpty();
        boolean first = !presented && (naturalEmpty || !rolled.isEmpty());
        var offer = owner == null ? null : owner.prepare(this, type, zone, rolled, first, random, now);
        var view = new View(first, base, owner, offer == null ? null : offer.item());
        if (!display.test(view)) return null;
        if (offer != null) offer.commit().run();
        view.displayed = true;
        presented = true;
        return view;
    }

    public boolean take(int expected, int index, List<ItemRecord> bag) {
        return transfer(expected, index, bag::add);
    }

    /** Deposit one displayed carry stack on the game tick. No roll, private award or search tick. */
    public boolean deposit(SharedDeposit.Snapshot snapshot, Cargo bag, int slot) {
        if (!presented || contents == null || !snapshot.insert(this, bag, slot, contents)) return false;
        revision++;
        return true;
    }

    /** Both sides commit on the same game tick, only if the whole stack fits. */
    public boolean transfer(int expected, int index, Predicate<ItemRecord> accept) {
        if (contents == null || revision != expected || index < 0 || index >= contents.size()) return false;
        if (!accept.test(contents.get(index))) return false;
        contents.remove(index);
        if (clock != null) clock.remove(index);
        revision++;
        return true;
    }
}
