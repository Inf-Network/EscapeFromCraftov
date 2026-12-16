package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.component.UseCooldown;
import net.minestom.server.network.packet.server.play.SetCooldownPacket;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Predicate;

/** Owner-only animation of the profile's fixed cosmetic. No inventory or gameplay timer is changed. */
final class LookInspection {
    private static final String GROUP = "craftov:inspect";
    static final UseCooldown MARKER = new UseCooldown(0.05f, GROUP);
    private static final int LENGTH = duration("inspect-ticks", 50);
    private static final int WAIT = duration("inspect-swing-wait-ticks", 12);
    private static final int ARM_TICKS = 6; // The fixed display stack uses the vanilla arm animation.

    private static int duration(String key, int fallback) {
        if (ContentTables.CONFIG.get("combat") instanceof Map<?, ?> combat
                && combat.get("melee") instanceof Map<?, ?> melee && melee.get(key) instanceof Number number) {
            return Math.max(1, number.intValue());
        }
        return fallback;
    }

    private final Map<Player, Playback> playing = new IdentityHashMap<>();
    private final Predicate<Player> eligible;
    private final Predicate<Player> packed;

    LookInspection(Predicate<Player> eligible, Predicate<Player> packed) {
        this.eligible = eligible;
        this.packed = packed;
    }

    private static final class Playback {
        private final Instance world;
        private final String model;
        private long swingUntil;
        private long pressed;
        private int requests;
        private long end;

        Playback(Player player) {
            world = player.getInstance();
            model = player.getItemInMainHand().get(DataComponents.ITEM_MODEL);
        }

        boolean current(Player player) {
            return world == player.getInstance() && model != null
                    && model.equals(player.getItemInMainHand().get(DataComponents.ITEM_MODEL));
        }

        void clear(Player player) {
            if (end > 0 && player.isOnline()) player.sendPacket(new SetCooldownPacket(GROUP, 0));
            end = 0;
        }
    }

    private static boolean held(Player player) {
        return player.getHeldSlot() == Cargo.KNIFE && player.getOpenInventory() == null
                && MARKER.equals(player.getItemInMainHand().get(DataComponents.USE_COOLDOWN));
    }

    void press(Player player, long now) {
        if (!held(player) || !eligible.test(player)) return;
        if (!packed.test(player)) {
            player.sendActionBar(Component.text("加载资源包后可查看检视动画"));
            return;
        }
        var state = state(player);
        state.pressed = now;
        state.requests = Math.min(4, state.requests + 1);
    }

    void swing(Player player, long now) {
        if (!held(player) || !packed.test(player) || !eligible.test(player)) return;
        var state = state(player);
        state.clear(player);
        state.swingUntil = now + ARM_TICKS;
    }

    private Playback state(Player player) {
        var state = playing.get(player);
        if (state == null || !state.current(player)) {
            if (state != null) state.clear(player);
            state = new Playback(player);
            playing.put(player, state);
        }
        return state;
    }

    void switched(Player player) {
        var state = playing.remove(player);
        if (state != null) state.clear(player);
    }

    void quit(Player player) {
        playing.remove(player);
    }

    void tick(long now) {
        if (playing.isEmpty()) return;
        var entries = playing.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            Player player = entry.getKey();
            var state = entry.getValue();
            if (!held(player) || !state.current(player) || !packed.test(player) || !eligible.test(player)) {
                entries.remove();
                state.clear(player);
                continue;
            }
            // Wait for the input frame to settle. Key repeats restart the existing animation.
            if (state.requests > 0 && now >= state.swingUntil) {
                state.end = now + LENGTH;
                for (int i = 0; i < state.requests; i++) player.sendPacket(new SetCooldownPacket(GROUP, LENGTH));
                state.requests = 0;
            } else if (state.requests > 0 && now - state.pressed >= WAIT) {
                state.requests = 0;
                player.sendActionBar(Component.text("动作中无法检视"));
            }
            if (now >= state.end && now >= state.swingUntil && state.requests == 0) entries.remove();
        }
    }
}
