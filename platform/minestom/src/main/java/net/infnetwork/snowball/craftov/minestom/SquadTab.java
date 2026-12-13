package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.server.play.PlayerInfoUpdatePacket;
import net.minestom.server.network.packet.server.play.PlayerInfoUpdatePacket.Action;
import net.minestom.server.network.packet.server.play.PlayerInfoUpdatePacket.Entry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/** Each viewer keeps their own tab list without losing the profiles needed to render other players. */
final class SquadTab {
    // Minestom sends the global listed flag on login. A reconnect resets both directions of every
    // pair involving that connection, even if the UUID and the squad have stayed the same.
    private final Map<Player, Set<Player>> overrides = new IdentityHashMap<>();

    /** Run on the game tick with the full roster. The predicate receives the viewer first. */
    void refresh(Collection<Player> online, BiPredicate<Player, Player> visible) {
        Set<Player> current = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Player player : online) {
            if (player.isOnline() && !player.isRemoved()) current.add(player);
        }
        overrides.keySet().retainAll(current);
        List<Entry> updates = new ArrayList<>();
        for (Player viewer : current) {
            Set<Player> changed = overrides.computeIfAbsent(viewer,
                    ignored -> Collections.newSetFromMap(new IdentityHashMap<>()));
            changed.retainAll(current);
            for (Player target : current) {
                boolean listed = viewer == target || visible.test(viewer, target);
                boolean dirty = listed == target.isListed() ? changed.remove(target) : changed.add(target);
                if (!dirty) continue;

                // UPDATE_LISTED serializes only the UUID and flag. Never remove the player profile.
                updates.add(new Entry(target.getUuid(), target.getUsername(), List.of(), listed, 0,
                        target.getGameMode(), null, null, 0, true));
                if (updates.size() == PlayerInfoUpdatePacket.MAX_ENTRIES) flush(viewer, updates);
            }
            if (!updates.isEmpty()) flush(viewer, updates);
        }
    }

    private static void flush(Player viewer, List<Entry> updates) {
        viewer.sendPacket(new PlayerInfoUpdatePacket(EnumSet.of(Action.UPDATE_LISTED), updates));
        updates.clear(); // The packet takes an immutable copy.
    }

    void quit(Player player) {
        overrides.remove(player);
        for (Set<Player> changed : overrides.values()) changed.remove(player);
    }
}
