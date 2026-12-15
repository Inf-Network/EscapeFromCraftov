package net.infnetwork.snowball.craftov.minestom.encounter;

import net.infnetwork.snowball.craftov.minestom.ContentTables;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One spatial sound per nearby raid participant, independent of the action's result. */
final class PeerAudio {
    private static final System.Logger LOG = System.getLogger(PeerAudio.class.getName());
    private static final Key VANILLA = Key.key("minecraft:entity.firework_rocket.large_blast");
    private static final Map<String, Key> NEAR = clips();
    static final double RANGE = nearRange();

    private PeerAudio() {}

    // Only public sound sets declared by the bundled item table can appear on the wire.
    private static Map<String, Key> clips() {
        var clips = new HashMap<String, Key>();
        var items = (Map<?, ?>) ContentTables.ITEMS.get("items");
        items.forEach((id, value) -> {
            if (value instanceof Map<?, ?> item && item.get("gun") instanceof Map<?, ?> action) {
                String name = action.get("audio") instanceof String alias ? alias : id.toString();
                clips.put(name, Key.key("craftov", "gun." + name + ".near"));
            }
        });
        return Map.copyOf(clips);
    }

    private static double nearRange() {
        // Paper's near mix fades to zero at the end of the near-mid band.
        if (ContentTables.CONFIG.get("weapons") instanceof Map<?, ?> settings
                && settings.get("audio") instanceof Map<?, ?> audio
                && audio.get("near-mid") instanceof List<?> band && band.size() == 2
                && band.get(1) instanceof Number limit && Double.isFinite(limit.doubleValue()) && limit.doubleValue() > 0) {
            return limit.doubleValue();
        }
        return 32;
    }

    private static boolean present(RaidAccess access, Instance world, Player player) {
        return player.getInstance() == world && player.getGameMode() != GameMode.SPECTATOR && access.active(player);
    }

    static void primary(RaidAccess access, Player actor, String audio) {
        var world = actor.getInstance();
        if (world == null || world != access.world() || "TRAINING".equals(access.tier()) || !present(access, world, actor)) return;
        var source = actor.getPosition();
        var clip = NEAR.getOrDefault(audio, VANILLA);
        for (var listener : access.players()) {
            if (listener == actor || listener.getUuid().equals(actor.getUuid())) continue;
            try {
                if (!present(access, world, listener)) continue;
                // Measure before adding eye height so vertical boundary values stay exact.
                var feet = listener.getPosition();
                double squared = feet.distanceSquared(source);
                if (!(squared < RANGE * RANGE)) continue;
                double distance = Math.sqrt(squared);
                Key key = access.packLoaded(listener) ? clip : VANILLA;
                // Keep the virtual emitter inside vanilla's 16-block attenuation range. It carries
                // direction only. No actor ID, target, name, or real emitter location is needed.
                var ear = feet.add(0, listener.getEyeHeight(), 0);
                Pos origin = distance == 0 ? ear : ear.add(source.sub(feet).asVec().mul(4 / distance));
                float volume = (float) (.8 * (1 - distance / RANGE));
                listener.playSound(Sound.sound(key, Sound.Source.PLAYER, volume, key.equals(VANILLA) ? 1.4f : 1f), origin);
            } catch (RuntimeException error) {
                // A closing connection cannot suppress another listener or interrupt the game action.
                LOG.log(System.Logger.Level.DEBUG, "Could not play nearby action sound", error);
            }
        }
    }
}
