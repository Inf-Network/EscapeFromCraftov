package net.infnetwork.snowball.craftov.minestom.encounter;

import net.infnetwork.snowball.craftov.minestom.hud.HitMarker;
import org.jspecify.annotations.Nullable;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;

/** Immediate feedback for confirmed game actions. Only the primary sound has a nearby mix. */
public final class ActionCues {
    private static final System.Logger LOG = System.getLogger(ActionCues.class.getName());
    private static final Particle GOLD = Particle.DUST.withProperties(TextColor.color(0xF2B544), .42f);
    private static final Particle CYAN = Particle.DUST.withProperties(TextColor.color(0x57F5EB), .50f);

    private ActionCues() {}

    /** Optional observer-only animation on the already accepted action. */
    public interface PeerAnimation { void showPrimaryPose(); }

    private enum Cue {
        PRIMARY("entity.firework_rocket.blast", .55f, 1.6f),
        FOCUS("block.lever.click", .35f, 1.5f),
        RESTORED("block.note_block.chime", .55f, 1.6f),
        HIT("entity.experience_orb.pickup", .7f, 1.3f);

        final String fallback;
        final float volume, pitch;

        Cue(String fallback, float volume, float pitch) {
            this.fallback = fallback;
            this.volume = volume;
            this.pitch = pitch;
        }
    }

    public static void primary(RaidAccess access, Player player, String audio) {
        send(access, player, Cue.PRIMARY, "gun." + audio + ".fp");
        if (player instanceof PeerAnimation animation) animation.showPrimaryPose();
        PeerAudio.primary(access, player, audio);
    }

    public static void focus(RaidAccess access, Player player) {
        send(access, player, Cue.FOCUS, "gun.ads");
    }

    public static void restored(RaidAccess access, Player player) {
        send(access, player, Cue.RESTORED, "gun.reload_done");
    }

    public static void hit(RaidAccess access, Player player) {
        hit(access, player, HitMarker.HIT);
    }

    public static void hit(RaidAccess access, Player player, HitMarker marker) {
        send(access, player, Cue.HIT, "hit.body", marker);
    }

    private static void send(RaidAccess access, Player player, Cue cue, String custom) {
        send(access, player, cue, custom, null);
    }

    private static void send(RaidAccess access, Player player, Cue cue, String custom, @Nullable HitMarker marker) {
        if (!access.active(player) || player.getInstance() == null || player.getInstance() != access.world()) return;
        try {
            boolean packed = access.packLoaded(player);
            var key = packed ? Key.key("craftov", custom) : Key.key("minecraft", cue.fallback);
            player.playSound(Sound.sound(key, Sound.Source.PLAYER, cue.volume, packed ? 1f : cue.pitch));
            if (cue != Cue.PRIMARY && cue != Cue.HIT) return;
            if (marker != null && access.marker(player, marker)) return;
            var eye = player.getPosition().add(0, player.getEyeHeight(), 0);
            var particle = cue == Cue.HIT ? CYAN : GOLD;
            for (Pos mark : marks(eye, cue == Cue.HIT)) {
                player.sendPacket(new ParticlePacket(particle, true, true, mark, Vec.ZERO, 0, 1));
            }
        } catch (RuntimeException error) {
            // Presentation failures must not interrupt the action or settlement that owns it.
            LOG.log(System.Logger.Level.DEBUG, "Could not present action cue", error);
        }
    }

    // A small plane in front of the viewer. Use yaw even at vertical pitch. No target
    // position, identity or health information is encoded in these packets.
    static Pos[] marks(Pos eye, boolean hit) {
        var forward = eye.direction();
        double yaw = Math.toRadians(eye.yaw());
        var side = new Vec(Math.cos(yaw), 0, Math.sin(yaw));
        var up = forward.cross(side);
        var center = eye.add(forward.mul(1.6));
        if (!hit) {
            var low = center.sub(up.mul(.105));
            var gap = side.mul(.055);
            return new Pos[]{low.sub(gap), low.add(gap)};
        }
        var a = up.add(side).mul(.056);
        var b = up.sub(side).mul(.056);
        return new Pos[]{center.sub(a), center.add(a), center.sub(b), center.add(b)};
    }
}
