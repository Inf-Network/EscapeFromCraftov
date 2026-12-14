package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import org.jspecify.annotations.Nullable;

/** Shared progress pauses with no searchers. Multiple viewers never multiply a tick. */
final class SearchClock {
    private int[] milliseconds;
    private int size;
    private long last = -1;
    private int index;
    private int elapsed;

    SearchClock(int... milliseconds) {
        this.milliseconds = milliseconds;
        size = milliseconds.length;
    }

    boolean ready() { return index == size; }
    int revealed() { return index; }
    int hidden() { return size - index; }

    /** A returned item is visible immediately. Insert before the first unrevealed
     * record so the time already spent on that record still applies to it. */
    void insertVisible() {
        if (ready()) return;
        if (size == milliseconds.length) milliseconds = java.util.Arrays.copyOf(milliseconds, size + 8);
        System.arraycopy(milliseconds, index, milliseconds, index + 1, size - index);
        milliseconds[index++] = 0;
        size++;
    }

    /** Keep progress attached to the same surviving item when a rival takes a stack. */
    void remove(int slot) {
        if (slot >= size) return; // Fixed, instantly visible contents have no timed entries.
        if (slot < index) index--;
        else if (slot == index) elapsed = 0;
        size--;
        System.arraycopy(milliseconds, slot + 1, milliseconds, slot, size - slot);
    }

    boolean advance(long tick, @Nullable Operator operator) {
        if (!ready() && tick > last) {
            last = tick;
            elapsed += operator == Operator.RECON ? 60 : 50;
            if (elapsed >= milliseconds[index]) {
                elapsed = 0;
                index++;
            }
        }
        return ready();
    }

    String status() { return "搜索中 · " + index + "/" + size; }
}
