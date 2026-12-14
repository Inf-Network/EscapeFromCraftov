package net.infnetwork.snowball.craftov.minestom.operator;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Game-clock deadlines survive reconnects and redeploys, including a change of operator. */
public final class Cooldowns {
    private record Timer(long until, int duration) {
        int left(long now) { return (int) Math.max(0, Math.ceilDiv(until - now, 20L)); }
    }

    public record Progress(int remaining, int duration) {}

    private final Map<UUID, Timer> timers = new HashMap<>();

    public int left(UUID id, long now) {
        Timer timer = timers.get(id);
        return timer == null ? 0 : timer.left(now);
    }

    /** The skill that started the cooldown owns its duration until it expires, even before pruning. */
    public Progress progress(UUID id, long now, @Nullable Operator current) {
        if (current == null) return new Progress(0, 0);
        Timer timer = timers.get(id);
        if (timer == null || timer.until <= now) return new Progress(0, current.seconds);
        return new Progress(timer.left(now), timer.duration);
    }

    int activate(UUID id, Operator op, long now) {
        int left = left(id, now);
        if (left == 0) timers.put(id, new Timer(now + op.seconds * 20L, op.seconds));
        return left;
    }

    public void prune(long now) { timers.values().removeIf(timer -> timer.until <= now); }
}
