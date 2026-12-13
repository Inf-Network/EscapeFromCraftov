package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Lever;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/** One raid's rolls, shared departure clocks and seats. All decisions run on the game tick. */
final class RaidExits {
    enum State { SHUT, WAITING, OPEN }

    record Access(long balance, boolean backpack) {}

    /** Personal holds reset on leaving, disconnecting, changing points or losing eligibility. */
    static final class Hold {
        private @Nullable Gate gate;
        private long since;

        boolean active() { return gate != null; }
        void reset() { gate = null; }
    }

    static final class Gate {
        final Exit exit;
        final boolean available;
        final @Nullable Lever lever;
        private int used;
        private boolean announced;

        private Gate(Exit exit, @Nullable Lever lever, RandomGenerator random) {
            this.exit = exit;
            this.lever = lever;
            available = (exit.type() != Type.SWITCH || lever != null) && random.nextDouble() < exit.chance();
        }

        boolean full() { return exit.capacity() > 0 && used >= exit.capacity(); }
        int remaining() { return exit.capacity() - used; }

        // Count pending saves immediately so two players cannot take the last seat on the same tick.
        void reserve() {
            if (full()) throw new IllegalStateException("Extract full");
            used++;
        }

        void release() { used--; }
    }

    record Step(Gate gate, @Nullable String blocked, long ticksLeft, boolean started) {
        boolean ready() { return blocked == null && ticksLeft <= 0; }
    }

    final List<Gate> gates;
    final Map<BlockVec, Lever> switches;
    private final long start;
    private final Map<String, Long> departures = new HashMap<>();

    RaidExits(ExitLayout layout, long start, RandomGenerator random) {
        this.start = start;
        switches = layout.switches();
        gates = layout.points().stream().map(exit -> {
            Lever lever = exit.type() == Type.SWITCH && !exit.switchId().isBlank() ? switches.values().stream()
                    .filter(sw -> sw.id().equals(exit.switchId())).findFirst().orElse(null) : null;
            return new Gate(exit, lever, random);
        }).toList();
    }

    boolean pull(Lever lever, long now, int seconds) {
        return departures.putIfAbsent(lever.id(), now + seconds * 20L) == null;
    }

    @Nullable Long departure(Lever lever) { return departures.get(lever.id()); }

    // Keep the deadline visible to every player through the whole departure tick.
    void endTick(long now) { departures.values().removeIf(until -> until <= now); }

    long elapsed(long now) { return (now - start) / 20; }

    State state(Gate gate, long now) {
        Exit exit = gate.exit;
        if (!gate.available || gate.full() || exit.closes() > 0 && elapsed(now) >= exit.closes()) return State.SHUT;
        if (elapsed(now) < exit.opens() || gate.lever != null && departure(gate.lever) == null) return State.WAITING;
        return State.OPEN;
    }

    boolean justOpened(Gate gate, long now) {
        if (gate.announced || gate.exit.opens() == 0 || elapsed(now) < gate.exit.opens() || state(gate, now) == State.SHUT) {
            return false;
        }
        gate.announced = true;
        return true;
    }

    @Nullable String blocker(Gate gate, long now, Access access) {
        Exit exit = gate.exit;
        if (!gate.available) return "本局未开放";
        if (elapsed(now) < exit.opens()) return (exit.opens() - elapsed(now)) + " 秒后开放";
        if (exit.closes() > 0 && elapsed(now) >= exit.closes()) return "已关闭";
        if (gate.full()) return "名额已满";
        if (gate.lever != null && departure(gate.lever) == null) return "需要先开启" + gate.lever.name();
        if (exit.type() == Type.PAID && access.balance < exit.cost()) return "余额不足，撤离需要支付 ◈" + exit.cost();
        if (exit.type() == Type.NO_BACKPACK && access.backpack) return "此撤离点无法携带背包通过";
        return null;
    }

    @Nullable Step advance(Hold hold, Pos feet, long now, Access access) {
        Gate inside = null;
        for (Gate gate : gates) {
            if (!gate.available || !gate.exit.contains(feet)) continue;
            // A simultaneous departure also picks up someone standing in overlapping circles.
            Long until = gate.lever == null ? null : departure(gate.lever);
            if (until != null && now >= until && blocker(gate, now, access) == null) {
                inside = gate;
                break;
            }
            if (inside == null) inside = gate;
        }
        if (inside == null) {
            hold.reset();
            return null;
        }
        String why = blocker(inside, now, access);
        if (why != null) {
            hold.reset();
            return new Step(inside, why, 0, false);
        }
        boolean first = hold.gate != inside;
        if (first) {
            hold.gate = inside;
            hold.since = now;
        }
        long deadline = inside.lever != null ? departure(inside.lever) : hold.since + inside.exit.seconds() * 20L;
        return new Step(inside, null, Math.max(0, deadline - now), first);
    }
}
