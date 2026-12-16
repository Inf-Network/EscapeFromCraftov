package net.infnetwork.snowball.craftov.minestom.encounter;

import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** The public sound mix and its short arrival queue belong to exactly one raid. */
public final class PeerAudio {
    private static final System.Logger LOG = System.getLogger(PeerAudio.class.getName());
    private static final Key VANILLA = Key.key("minecraft:entity.firework_rocket.large_blast");
    private static final double AUDIBLE = .012;
    private static final double BLOCKS_PER_TICK = 17.15;
    private static final Band NEAR_MID = band("near-mid", 20, 32);
    private static final Band MID_FAR = band("mid-far", 70, 110);
    private static final Map<String, Clips> CLIPS = clips();
    private static final Clips FALLBACK = new Clips(1, VANILLA, VANILLA, VANILLA, VANILLA, VANILLA);

    private record Clips(double scale, Key near, Key mid, Key far, Key quietNear, Key quietMid) {}
    private record Band(double from, double end) {
        double progress(double distance) {
            if (distance < from) return 0;
            return distance >= end ? 1 : (distance - from) / (end - from);
        }
    }
    private record Arrival(Player actor, Player listener, Pos source, Clips clips, boolean quiet, double distance,
                           double gain) {}
    private final RaidAccess access;
    private final TreeMap<Long, List<Arrival>> pending = new TreeMap<>();

    public PeerAudio(RaidAccess access) { this.access = access; }

    // Only public sound sets declared by the bundled item table can appear on the wire.
    private static Map<String, Clips> clips() {
        var clips = new HashMap<String, Clips>();
        var items = (Map<?, ?>) ContentTables.ITEMS.get("items");
        items.forEach((id, value) -> {
            if (value instanceof Map<?, ?> item && item.get("gun") instanceof Map<?, ?> action) {
                String name = action.get("audio") instanceof String alias ? alias : id.toString();
                double scale = action.get("volume") instanceof Number volume ? volume.doubleValue() / 5 : 1;
                String prefix = "gun." + name + ".";
                clips.put(name, new Clips(scale, Key.key("craftov", prefix + "near"), Key.key("craftov", prefix + "mid"),
                        Key.key("craftov", prefix + "far"), Key.key("craftov", prefix + "near_s"), Key.key("craftov", prefix + "mid_s")));
            }
        });
        return Map.copyOf(clips);
    }

    private static Band band(String name, double from, double end) {
        if (ContentTables.CONFIG.get("weapons") instanceof Map<?, ?> settings
                && settings.get("audio") instanceof Map<?, ?> audio
                && audio.get(name) instanceof List<?> band && band.size() == 2
                && band.getFirst() instanceof Number a && band.getLast() instanceof Number b
                && a.doubleValue() >= 0 && a.doubleValue() <= b.doubleValue() && Double.isFinite(b.doubleValue())) {
            return new Band(a.doubleValue(), b.doubleValue());
        }
        return new Band(from, end);
    }

    private boolean present(Instance world, Player player) {
        return player.getInstance() == world && player.getGameMode() != GameMode.SPECTATOR && access.active(player);
    }

    public void primary(Player actor, String audio, boolean quiet, long tick) {
        var world = actor.getInstance();
        if (world == null || world != access.world() || "TRAINING".equals(access.tier()) || !present(world, actor)) return;
        var source = actor.getPosition();
        Clips clips = CLIPS.getOrDefault(audio, FALLBACK);
        double reference = quiet ? 6 : Math.max(4, 30 * clips.scale);
        double level = quiet ? .6 : Math.min(1.2, clips.scale);
        for (var listener : access.players()) {
            if (listener == actor || listener.getUuid().equals(actor.getUuid())) continue;
            try {
                if (!present(world, listener)) continue;
                double distance = listener.getPosition().distance(source);
                double gain = level / (1 + Math.pow(distance / reference, 1.5));
                if (!(gain >= AUDIBLE)) continue;
                var event = new Arrival(actor, listener, source, clips, quiet, distance, gain);
                long delay = Math.round(distance / BLOCKS_PER_TICK);
                if (delay == 0) play(event);
                else pending.computeIfAbsent(tick + delay, ignored -> new ArrayList<>()).add(event);
            } catch (RuntimeException error) {
                LOG.log(System.Logger.Level.DEBUG, "Could not queue peer audio", error);
            }
        }
    }

    public void tick(long tick) {
        while (!pending.isEmpty() && pending.firstKey() <= tick) {
            for (Arrival event : pending.pollFirstEntry().getValue()) {
                try {
                    // Never redirect an old event to a replacement connection or another map.
                    if (present(access.world(), event.actor) && present(access.world(), event.listener)) play(event);
                } catch (RuntimeException error) {
                    LOG.log(System.Logger.Level.DEBUG, "Could not play peer audio", error);
                }
            }
        }
    }

    private void play(Arrival event) {
        var listener = event.listener;
        // Keep the virtual emitter inside vanilla attenuation. The public packet needs
        // only a bearing relative to the current ear, even if the listener has moved.
        var feet = listener.getPosition();
        var ear = feet.add(0, listener.getEyeHeight(), 0);
        double current = feet.distance(event.source);
        Pos origin = current == 0 ? ear : ear.add(event.source.sub(feet).asVec().mul(4 / current));
        var clips = event.clips;
        if (clips == FALLBACK || !access.packLoaded(listener)) {
            emit(listener, origin, VANILLA, event.gain);
            return;
        }
        double mid = NEAR_MID.progress(event.distance);
        double far = event.quiet ? 0 : MID_FAR.progress(event.distance);
        // Different samples add in energy. Their squared levels sum to the same gain
        // on either side of a transition. Quiet sets have no third sample.
        emit(listener, origin, event.quiet ? clips.quietNear : clips.near, event.gain * Math.sqrt(1 - mid));
        emit(listener, origin, event.quiet ? clips.quietMid : clips.mid, event.gain * Math.sqrt(mid * (1 - far)));
        emit(listener, origin, clips.far, event.gain * Math.sqrt(mid * far));
    }

    private static void emit(Player listener, Pos origin, Key key, double level) {
        if (level >= AUDIBLE / 2) listener.playSound(Sound.sound(key, Sound.Source.PLAYER, (float) level,
                key.equals(VANILLA) ? 1.4f : 1f), origin);
    }

    public void remove(UUID id) {
        pending.values().removeIf(batch -> {
            batch.removeIf(event -> event.listener.getUuid().equals(id) || event.actor.getUuid().equals(id));
            return batch.isEmpty();
        });
    }

    public void clear() { pending.clear(); }
}
