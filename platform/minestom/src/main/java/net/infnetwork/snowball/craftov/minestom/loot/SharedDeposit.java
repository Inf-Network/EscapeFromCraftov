package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** One per shared crate, for its entire raid. The menu still owns distance, seat and window checks. */
public final class SharedDeposit {
    private final Crate crate;
    private final int capacity;
    private final Origins origins;

    static final class Origins {
        private final Set<ItemRecord> deposited = Collections.newSetFromMap(new IdentityHashMap<>());

        void add(ItemRecord item) { deposited.add(item); }
        boolean contains(ItemRecord item) { return deposited.contains(item); }

        List<ItemRecord> natural(List<ItemRecord> shared) {
            if (deposited.isEmpty()) return shared;
            return shared.stream().filter(item -> !deposited.contains(item)).toList();
        }

        void replace(ItemRecord previous, @Nullable ItemRecord remainder) {
            if (previous == remainder || !deposited.remove(previous)) return;
            if (remainder != null) deposited.add(remainder);
        }
    }

    /** Use the authored number of shared cells, excluding UI controls and personal offers. */
    public SharedDeposit(Crate crate, int capacity) {
        this.crate = Objects.requireNonNull(crate);
        if (capacity <= 0) throw new IllegalArgumentException("Empty container layout");
        this.capacity = capacity;
        this.origins = crate.depositOrigins();
    }

    /** New deposits are already visible. Their item identity follows index shifts within the crate. */
    public boolean deposited(ItemRecord item) { return origins.contains(item); }

    /** Use only for luck eligibility and discoveries. The shared display still shows all stacks. */
    public List<ItemRecord> natural(List<ItemRecord> shared) { return origins.natural(shared); }

    /** After a successful collection, move the origin to the actual remaining stack, or null if empty. */
    public void replace(ItemRecord previous, @Nullable ItemRecord remainder) { origins.replace(previous, remainder); }

    /** Capture at render time, never after a queued click arrives. Slots are authoritative Cargo indices. */
    public Snapshot snapshot(Cargo bag) { return new Snapshot(bag); }

    private record Stack(ItemRecord item, String id, int amount, @Nullable Double durability) {
        Stack(ItemRecord item) { this(item, item.id, item.amount, item.dura); }

        boolean unchanged() {
            return amount == item.amount && id.equals(item.id) && Objects.equals(durability, item.dura);
        }
    }

    public final class Snapshot {
        private final int revision = crate.revision();
        private final Cargo source;
        private final Stack[] cells = new Stack[Cargo.PACK];
        private int placed = -1;

        private Snapshot(Cargo bag) {
            source = bag;
            for (int slot = 0; slot < cells.length; slot++) {
                var item = bag.at(slot);
                if (item != null && bag.shareable(slot, item)) cells[slot] = new Stack(item);
            }
        }

        public boolean selectable(int slot) { return slot >= 0 && slot < cells.length && cells[slot] != null; }

        /** Index for the reveal callback on the successful click only. */
        public int placedSlot() { return placed; }

        boolean insert(Crate target, Cargo bag, int slot, List<ItemRecord> contents) {
            return selectable(slot) && insert(target, bag, slot, contents, cells[slot].amount);
        }

        boolean insert(Crate target, Cargo bag, int slot, List<ItemRecord> contents, int amount) {
            if (placed >= 0 || target != crate || bag != source || revision != target.revision() || !selectable(slot)) return false;
            // Dense storage reclaims a slot on removal. A fixed layout can have holes instead.
            int free = contents.indexOf(null);
            if (free < 0) free = contents.size();
            if (free >= capacity) return false;
            Stack stack = cells[slot];
            if (!stack.unchanged() || !bag.shareable(slot, stack.item) || amount <= 0 || amount > stack.amount
                    || amount < stack.amount && !Cargo.divisible(stack.item)) return false;
            // No callback or yield between publishing the copy and removing the original.
            var moved = stack.item.copy();
            moved.amount = amount;
            origins.deposited.retainAll(contents);
            boolean append = free == contents.size();
            if (append) {
                free = target.depositPosition(free);
                contents.add(free, moved);
            }
            else contents.set(free, moved);
            if (!bag.consume(slot, stack.item, amount)) {
                if (append) contents.remove(free);
                else contents.set(free, null);
                return false;
            }
            origins.add(moved);
            placed = free;
            return true;
        }
    }
}
