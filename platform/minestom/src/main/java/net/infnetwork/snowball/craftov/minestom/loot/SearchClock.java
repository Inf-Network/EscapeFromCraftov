package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import org.jspecify.annotations.Nullable;

/** Shared progress pauses with no searchers. Multiple viewers never multiply a tick. */
final class SearchClock {
    private final int[] milliseconds;
    private long last = -1;
    private int index;
    private int elapsed;

    SearchClock(int... milliseconds) { this.milliseconds = milliseconds; }

    boolean ready() { return index == milliseconds.length; }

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

    String status() { return "搜索中 · " + index + "/" + milliseconds.length; }
}
