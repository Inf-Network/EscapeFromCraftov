package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Map;

/** Vanilla reports Shift later in the swap frame and a new hotbar slot in the next frame. */
final class SwapKeys {
    interface Sink {
        void accept(Player player, Instance source, Game.Input action);
    }

    private static final int LIMIT = 4;
    private static final int NO_FRAME = 3, LATE_FRAME = 10;
    private final Map<Player, ArrayDeque<Press>> pending = new IdentityHashMap<>();
    private final Sink sink;
    private long clock;
    private volatile boolean idle = true;

    SwapKeys(Sink sink) { this.sink = sink; }

    private static final class Press {
        final Instance world;
        final long arrived;
        boolean framed;
        boolean shift;

        Press(Instance world, long arrived) {
            this.world = world;
            this.arrived = arrived;
        }
    }

    // Packet callbacks and the game clock may run on separate threads. The sink only queues
    // an intent. All effects and seat checks run later on the game thread.
    synchronized void press(Player player) {
        if (player.getOpenInventory() != null) return;
        var keys = pending.computeIfAbsent(player, ignored -> new ArrayDeque<>(LIMIT));
        if (keys.size() < LIMIT) keys.addLast(new Press(player.getInstance(), clock));
        idle = false;
    }

    void frame(Player player) {
        if (idle) return;
        synchronized (this) {
            var keys = pending.get(player);
            if (keys == null) return;
            while (!keys.isEmpty() && keys.getFirst().framed) deliver(player, keys.removeFirst());
            for (var press : keys) {
                press.framed = true;
                press.shift = player.isSneaking();
            }
            if (keys.isEmpty()) quit(player);
        }
    }

    synchronized void tick(long now) {
        clock = now;
        if (idle) return;
        var entries = pending.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            var keys = entry.getValue();
            while (!keys.isEmpty()) {
                var key = keys.getFirst();
                if (now - key.arrived < (key.framed ? LATE_FRAME : NO_FRAME)) break;
                deliver(entry.getKey(), keys.removeFirst());
            }
            if (keys.isEmpty()) entries.remove();
        }
        idle = pending.isEmpty();
    }

    synchronized void quit(Player player) {
        pending.remove(player);
        idle = pending.isEmpty();
    }

    private void deliver(Player player, Press press) {
        if (player.getInstance() != press.world || player.getOpenInventory() != null) return;
        boolean shift = press.framed ? press.shift : player.isSneaking();
        sink.accept(player, press.world, shift ? Game.Input.SKILL : Game.Input.INSPECT);
    }
}
