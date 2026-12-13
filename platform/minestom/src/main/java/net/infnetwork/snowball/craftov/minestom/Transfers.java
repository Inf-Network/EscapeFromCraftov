package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.coordinate.ChunkRange;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Preload before moving. Minestom cannot cancel a pending setInstance on logout or map failure. */
final class Transfers {
    private final Map<Player, Object> pending = new HashMap<>();

    static CompletableFuture<Void> load(Instance world, Pos target, int range) {
        return load(world, target, range, List.of());
    }

    private static CompletableFuture<Void> load(Instance world, Pos target, int range, List<Pos> extra) {
        var chunks = new ArrayList<CompletableFuture<?>>();
        ChunkRange.chunksInRange(target, range, (x, z) -> chunks.add(world.loadChunk(x, z)));
        for (Pos point : extra) chunks.add(world.loadChunk(point));
        return CompletableFuture.allOf(chunks.toArray(CompletableFuture[]::new)).orTimeout(20, TimeUnit.SECONDS);
    }

    void go(Player player, Instance world, Pos target, Runnable success, Consumer<Throwable> failure) {
        go(player, world, target, List.of(), success, failure);
    }

    void go(Player player, Instance world, Pos target, List<Pos> extra, Runnable success, Consumer<Throwable> failure) {
        Object ticket = new Object();
        pending.put(player, ticket);
        try {
            // Cover every allowed client view distance, even if it changes while loading.
            load(world, target, player.getInstance().viewDistance() + 1, extra).whenComplete((ignored, error) ->
                    Server.next(() -> {
                        if (!pending.remove(player, ticket) || player.isRemoved() || !player.isOnline()) return;
                        if (error != null) {
                            failure.accept(error);
                            return;
                        }
                        try {
                            if (!world.isRegistered()) throw new IllegalStateException("Unregistered destination");
                            if (world != player.getInstance()) {
                                // These read-only templates never evict chunks while a seat is held.
                                // With no outstanding loads, setInstance runs entirely on this tick.
                                var move = player.setInstance(world, target);
                                if (!move.isDone()) throw new IllegalStateException("Unprepared destination");
                                move.getNow(null);
                            }
                        } catch (RuntimeException ex) {
                            failure.accept(ex);
                            return;
                        }
                        success.run();
                    }));
        } catch (RuntimeException error) {
            pending.remove(player, ticket);
            failure.accept(error);
        }
    }

    void cancel(Player player) { pending.remove(player); }
    boolean busy(Player player) { return pending.containsKey(player); }
}
