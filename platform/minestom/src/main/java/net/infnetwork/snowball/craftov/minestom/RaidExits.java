package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Lever;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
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
        private @Nullable Window window;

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
            window = null;
        }

        void release() {
            used--;
            window = null;
        }
    }

    /** Public state is shared by the marker, announcements and all players on this tick. */
    record Window(long tick, @Nullable Long departure, State state, @Nullable String blocked, long closesIn) {}

    /** A player's eligibility, including restrictions that do not change the public marker. */
    record Option(Gate gate, Window window, @Nullable String blocked) {}

    record Step(Option point, long ticksLeft, boolean started) {
        Gate gate() { return point.gate(); }
        @Nullable String blocked() { return point.blocked(); }
        boolean ready() { return blocked() == null && ticksLeft <= 0; }
    }

    /** Both the game and the HUD consume the result of one pass over the exits. */
    record Update(@Nullable Step step, @Nullable Option nearest, List<Option> points, boolean left) {}

    final List<Gate> gates;
    final Map<BlockVec, Lever> switches;
    private long blackoutUntil;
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

    void blackout(long until) {
        blackoutUntil = Math.max(blackoutUntil, until);
        gates.forEach(gate -> gate.window = null);
    }

    long outage(long now) { return Math.max(0, blackoutUntil - now + 19) / 20; }

    boolean pull(Lever lever, long now, int seconds) {
        if (outage(now) > 0) return false;
        return departures.putIfAbsent(lever.id(), now + seconds * 20L) == null;
    }

    @Nullable Long departure(Lever lever) { return departures.get(lever.id()); }

    // Keep the deadline visible to every player through the whole departure tick.
    void endTick(long now) { departures.values().removeIf(until -> until <= now); }

    long elapsed(long now) { return (now - start) / 20; }

    private Window window(Gate gate, long now) {
        // A lever can change in the same tick. Reservations and releases also invalidate this cache.
        Long until = gate.lever == null ? null : departure(gate.lever);
        Window cached = gate.window;
        if (cached != null && cached.tick() == now && java.util.Objects.equals(cached.departure(), until)) return cached;
        Exit exit = gate.exit;
        long elapsed = elapsed(now);
        long closesIn = Math.max(0, exit.closes() - elapsed);
        State state = State.SHUT;
        String reason;
        if (!gate.available) reason = "本局未开放";
        else if (exit.closes() > 0 && closesIn == 0) reason = "已关闭";
        else if (gate.full()) reason = "名额已满";
        else if (elapsed < exit.opens()) {
            state = State.WAITING;
            reason = (exit.opens() - elapsed) + " 秒后开放";
        } else if (gate.lever != null && until == null) {
            state = State.WAITING;
            reason = outage(now) > 0 ? "电网故障 · " + outage(now) + " 秒后恢复" : "需要先开启" + gate.lever.name();
        } else {
            state = State.OPEN;
            reason = null;
        }
        gate.window = new Window(now, until, state, reason, closesIn);
        return gate.window;
    }

    State state(Gate gate, long now) { return window(gate, now).state(); }

    boolean justOpened(Gate gate, long now) {
        if (gate.announced || gate.exit.opens() == 0 || elapsed(now) < gate.exit.opens() || state(gate, now) == State.SHUT) {
            return false;
        }
        gate.announced = true;
        return true;
    }

    Option option(Gate gate, long now, Access access) {
        Window window = window(gate, now);
        String reason = window.blocked();
        Exit exit = gate.exit;
        if (reason == null && exit.type() == Type.PAID && access.balance < exit.cost()) {
            reason = "余额不足，撤离需要支付 ◈" + exit.cost();
        }
        if (reason == null && exit.type() == Type.NO_BACKPACK && access.backpack) {
            reason = "此撤离点无法携带背包通过";
        }
        return new Option(gate, window, reason);
    }

    Update advance(Hold hold, Pos feet, long now, Access access) {
        List<Option> points = new ArrayList<>(gates.size());
        Option inside = null, nearest = null;
        double best = Double.POSITIVE_INFINITY;
        for (Gate gate : gates) {
            if (!gate.available) continue;
            Option point = option(gate, now, access);
            points.add(point);
            if (point.blocked() == null) {
                double distance = feet.distanceSquared(gate.exit.center());
                if (distance < best) {
                    best = distance;
                    nearest = point;
                }
            }
            if (!gate.exit.contains(feet)) continue;
            // A departing vehicle takes precedence in overlapping circles. Prefer a usable
            // point to a blocked one, preserving map order otherwise.
            if (inside == null || inside.blocked() != null && point.blocked() == null
                    || !departing(inside) && departing(point)) inside = point;
        }
        boolean left = inside == null && hold.active();
        Step step = progress(hold, inside, now);
        return new Update(step, nearest, List.copyOf(points), left);
    }

    private static boolean departing(Option point) {
        Long until = point.window().departure();
        return until != null && until <= point.window().tick() && point.blocked() == null;
    }

    private static @Nullable Step progress(Hold hold, @Nullable Option inside, long now) {
        if (inside == null || inside.blocked() != null) {
            hold.reset();
            return inside == null ? null : new Step(inside, 0, false);
        }
        boolean first = hold.gate != inside.gate();
        if (first) {
            hold.gate = inside.gate();
            hold.since = now;
        }
        Long until = inside.window().departure();
        long deadline = until != null ? until : hold.since + inside.gate().exit.seconds() * 20L;
        return new Step(inside, Math.max(0, deadline - now), first);
    }
}
