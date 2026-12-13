package net.infnetwork.snowball.craftov.minestom.operator;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Game-clock deadlines survive reconnects and redeploys, including a change of operator. */
public final class Cooldowns {
    private final Map<UUID, Long> until = new HashMap<>();

    public int left(UUID id, long now) {
        return (int) Math.max(0, (until.getOrDefault(id, 0L) - now + 19) / 20);
    }

    int activate(UUID id, Operator op, long now) {
        int left = left(id, now);
        if (left == 0) until.put(id, now + op.seconds * 20L);
        return left;
    }

    public void prune(long now) { until.values().removeIf(end -> end <= now); }
}
