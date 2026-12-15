package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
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
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/** Each viewer keeps their own tab list without losing the profiles needed to render other players. */
final class SquadTab {
    private static final Map<?, ?> RAID = ContentTables.CONFIG.get("raid") instanceof Map<?, ?> raid ? raid : Map.of();
    private static final boolean GLOW = !Boolean.FALSE.equals(RAID.get("squad-glow"));
    private static final boolean TAGS = !Boolean.FALSE.equals(RAID.get("squad-name-tags"));

    void install(InventoryIcons icons) {
        MinecraftServer.getConnectionManager().setPlayerProvider((connection, profile) -> new SquadPlayer(connection, profile, icons));
    }

    void deploy(Player player, Instance world, int squad, List<UUID> members) {
        if (player instanceof SquadPlayer p) p.view(new SquadView(p, world, squad, members, GLOW, TAGS));
    }

    void avatars(Collection<Player> online, ToIntFunction<Entity> resolve) {
        // The same immovable model can be in range of every participant in its instance.
        var squads = new IdentityHashMap<Entity, Integer>();
        for (var player : online) {
            if (player instanceof SquadPlayer p) {
                var view = p.squadView();
                if (view != null && view.hasAvatars()) {
                    view.refreshAvatars(entity -> squads.computeIfAbsent(entity, resolve::applyAsInt));
                }
            }
        }
    }

    void clear(Player player) {
        if (player instanceof SquadPlayer p) p.view(null);
    }

    // Minestom sends the global listed flag on login. A reconnect resets both directions of every
    // pair involving that connection, even if the UUID and the squad have stayed the same.
    private final Map<Player, Map<Player, Component>> sent = new IdentityHashMap<>();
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

    /** Minestom setDisplayName broadcasts to every connection, including unrelated raids. */
    void names(Collection<Player> online, BiPredicate<Player, Player> visible, Function<Player, Component> labels) {
        var current = new IdentityHashMap<Player, Component>();
        for (Player target : online) {
            if (!target.isOnline() || target.isRemoved()) continue;
            var label = labels.apply(target);
            if (!label.equals(Component.text(target.getUsername()))) current.put(target, label);
        }
        if (current.isEmpty() && sent.isEmpty()) return;
        for (Player viewer : online) {
            if (!viewer.isOnline() || viewer.isRemoved()) continue;
            var known = sent.computeIfAbsent(viewer, ignored -> new IdentityHashMap<>());
            List<Entry> changes = new ArrayList<>();
            for (Player target : online) {
                var label = viewer == target || visible.test(viewer, target) ? current.get(target) : null;
                if (Objects.equals(known.get(target), label)) continue;
                if (label == null) known.remove(target);
                else known.put(target, label);
                changes.add(new Entry(target.getUuid(), "", List.of(), false, 0, target.getGameMode(), label, null, 0, false));
                if (changes.size() == PlayerInfoUpdatePacket.MAX_ENTRIES) publish(viewer, changes);
            }
            if (!changes.isEmpty()) publish(viewer, changes);
            if (known.isEmpty()) sent.remove(viewer);
        }
    }

    /** A delayed proxy reset may follow the first alias after a transfer. Replay just this
     * connection's published label, subject to current visibility and identity checks. */
    void repeatLabel(Player target, BiPredicate<Player, Player> visible, Component current) {
        if (!target.isOnline() || target.isRemoved()) return;
        var update = new PlayerInfoUpdatePacket(EnumSet.of(Action.UPDATE_DISPLAY_NAME), List.of(
                new Entry(target.getUuid(), "", List.of(), false, 0, target.getGameMode(), current, null, 0, false)));
        sent.forEach((viewer, known) -> {
            if (viewer.isOnline() && !viewer.isRemoved() && current.equals(known.get(target))
                    && (viewer == target || visible.test(viewer, target))) viewer.sendPacket(update);
        });
    }

    private static void publish(Player viewer, List<Entry> changes) {
        viewer.sendPacket(new PlayerInfoUpdatePacket(EnumSet.of(Action.UPDATE_DISPLAY_NAME), changes));
        changes.clear();
    }

    private static void flush(Player viewer, List<Entry> updates) {
        viewer.sendPacket(new PlayerInfoUpdatePacket(EnumSet.of(Action.UPDATE_LISTED), updates));
        updates.clear(); // The packet takes an immutable copy.
    }

    void quit(Player player) {
        clear(player);
        sent.remove(player);
        for (var names : sent.values()) names.remove(player);
        overrides.remove(player);
        for (Set<Player> changed : overrides.values()) changed.remove(player);
    }
}
