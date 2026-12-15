package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.random.RandomGenerator;

/** Rerender stale searches instead of letting two players take the same entry. */
public final class Crate {
    private final Supplier<List<ItemRecord>> roll;
    private @Nullable List<ItemRecord> contents;
    private int revision;
    private @Nullable SearchClock clock;
    private SharedDeposit.@Nullable Origins origins;
    // Partial pickup replaces the mutable record for stale-click protection. Preserve the
    // initial discovery identity across all subsequent splits without storing it on disk.
    private @Nullable IdentityHashMap<ItemRecord, ItemRecord> remainders;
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

    ItemRecord discovery(ItemRecord item) {
        return remainders == null ? item : remainders.getOrDefault(item, item);
    }

    private void replaced(ItemRecord before, @Nullable ItemRecord after) {
        if (origins != null) origins.replace(before, after);
        if (after != null && remainders == null) remainders = new IdentityHashMap<>();
        if (remainders == null) return;
        ItemRecord first = remainders.remove(before);
        if (after != null) remainders.put(after, first == null ? before : first);
    }

    // Looking at a container must never roll contents, start a clock or consume discovery credit.
    boolean searched() { return clock != null && clock.ready(); }

    boolean depleted() { return contents != null && contents.isEmpty(); }

    /** Rank only shared stacks. Never sort the list behind a player's clock or open menu. */
    List<ItemRecord> takeBest(LootCatalog catalog) {
        return takeBest(catalog, null);
    }

    List<ItemRecord> takeBest(LootCatalog catalog, @Nullable LootPickups notices) {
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
            if (notices != null) notices.scavenged(this, base.get(best));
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
        private final int hidden = clock == null ? 0 : clock.hidden();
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
        int hidden() { return hidden; }
        boolean firstDisplay() { return displayed && first; }
        public boolean stale() { return expected != revision; }
        boolean shared(int index) {
            return displayed && !stale() && index >= 0 && index < items.size() && items.get(index) != personal;
        }

        /** Only deposited units can be combined without obscuring the original roll. */
        boolean topUp(int index, Cargo bag, int slot, int amount, int limit) {
            if (!shared(index) || contents == null || index >= contents.size() || origins == null) return false;
            var target = items.get(index);
            var source = bag.at(slot);
            if (contents.get(index) != target || !origins.contains(target) || !bag.shareable(slot, source)
                    || !Cargo.canMerge(source, target)) return false;
            int moved = Math.min(amount, limit - target.amount);
            if (moved <= 0) return false;
            var combined = target.copy();
            combined.amount += moved;
            if (!bag.consume(slot, source, moved)) return false;
            contents.set(index, combined);
            replaced(target, combined);
            revision++;
            return true;
        }

        public boolean transfer(int index, Predicate<ItemRecord> accept) {
            if (!displayed || stale() || index < 0 || index >= items.size()) return false;
            ItemRecord selected = items.get(index);
            if (owner != null && selected == personal) return owner.take(Crate.this, selected, accept);
            return Crate.this.transfer(expected, index, accept);
        }

        /** Walk only this page's revealed snapshot. A successful removal shifts the next
         * shared index left, whereas a partial pickup replaces just the original entry. */
        int collect(int index, boolean all, ToIntFunction<ItemRecord> receiver) {
            return collect(index, all, receiver, null);
        }

        int collect(int index, boolean all, ToIntFunction<ItemRecord> receiver, @Nullable ItemRecord exchange) {
            if (!displayed || stale() || index < 0 || index >= items.size()) return 0;
            // A private reward has no shared cell to exchange. Reject before touching the bag.
            if (exchange != null && (all || items.get(index) == personal)) return 0;
            int moved = 0, removed = 0;
            for (int i = index; i < (all ? items.size() : index + 1); i++) {
                ItemRecord item = items.get(i);
                if (item == personal && owner != null) {
                    // Private awards are always individual, uniquely identified records.
                    if (owner.take(Crate.this, item, record -> record.amount == 1 && receiver.applyAsInt(record) == 1)) moved++;
                    continue;
                }
                int slot = i - removed;
                if (contents == null || slot >= contents.size() || contents.get(slot) != item) break;
                int count = receiver.applyAsInt(item);
                if (count == 0) continue;
                if (count < 0 || count > item.amount) throw new IllegalStateException("Invalid transferred quantity");
                if (exchange != null) {
                    // Exact replacement keeps the visible cell and the next search deadline.
                    if (count != item.amount) throw new IllegalStateException("Partial hotbar exchange");
                    contents.set(slot, exchange);
                    replaced(item, null);
                    depositOrigins().add(exchange);
                } else if (count == item.amount) {
                    contents.remove(slot);
                    replaced(item, null);
                    if (clock != null) clock.remove(slot);
                    removed++;
                } else {
                    var rest = item.copy();
                    rest.amount -= count;
                    contents.set(slot, rest);
                    replaced(item, rest);
                }
                revision++;
                moved++;
            }
            return moved;
        }
    }

    public View view(@Nullable PersonalLuck owner, String type, int zone, RandomGenerator random, long now) {
        return java.util.Objects.requireNonNull(open(owner, type, zone, random, now, view -> true));
    }

    /** Credit the first actual reveal, but draw the private offer only on completion.
     * Preview snapshots never contain an unrevealed record, even in a queued click. */
    @Nullable View preview(@Nullable PersonalLuck owner, Predicate<View> display) {
        if (clock == null || clock.ready()) return null;
        var visible = List.copyOf(generated().subList(0, clock.revealed()));
        var rolled = natural(visible);
        var view = new View(!presented && !rolled.isEmpty(), visible, null, null);
        if (!display.test(view)) return null;
        view.displayed = true;
        if (!rolled.isEmpty()) {
            presented = true;
            if (owner != null) owner.observe(this, rolled);
        }
        return view;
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

    int depositPosition(int end) { return clock == null || clock.ready() ? end : clock.revealed(); }

    /** Deposit one displayed carry stack on the game tick. No roll, private award or search tick. */
    public boolean deposit(SharedDeposit.Snapshot snapshot, Cargo bag, int slot) {
        var item = bag.at(slot);
        return item != null && deposit(snapshot, bag, slot, item.amount);
    }

    boolean deposit(SharedDeposit.Snapshot snapshot, Cargo bag, int slot, int amount) {
        if (!presented || contents == null || !snapshot.insert(this, bag, slot, contents, amount)) return false;
        if (clock != null) clock.insertVisible();
        revision++;
        return true;
    }

    /** Both sides commit on the same game tick, only if the whole stack fits. */
    public boolean transfer(int expected, int index, Predicate<ItemRecord> accept) {
        if (contents == null || revision != expected || index < 0 || index >= contents.size()) return false;
        if (!accept.test(contents.get(index))) return false;
        var previous = contents.remove(index);
        replaced(previous, null);
        if (clock != null) clock.remove(index);
        revision++;
        return true;
    }
}
