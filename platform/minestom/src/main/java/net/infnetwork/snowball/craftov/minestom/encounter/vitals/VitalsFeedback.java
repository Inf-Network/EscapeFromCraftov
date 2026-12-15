package net.infnetwork.snowball.craftov.minestom.encounter.vitals;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.WorldBorder;
import net.minestom.server.network.packet.server.play.WorldBorderWarningReachPacket;
import org.jspecify.annotations.Nullable;

/** The current occupant of one raid seat sees the last impact and hears their own pulse. */
public final class VitalsFeedback {
    private static final System.Logger LOG = System.getLogger(VitalsFeedback.class.getName());
    private static final Key HEART = Key.key("craftov:status.heartbeat");
    private static final Key VANILLA = Key.key("minecraft:entity.warden.heartbeat");

    /** The connection owns the projection so a shared equipment packet can never carry it. */
    public interface Viewer {
        void vitalsOverlay(@Nullable String texture);
    }

    private enum Picture {
        CLEAR(null, 0), HIT("craftov:misc/hit", .85), LIGHT("craftov:misc/blood_1", .3),
        MEDIUM("craftov:misc/blood_2", .5), STRONG("craftov:misc/blood_3", .7);

        final @Nullable String texture;
        final double tint;

        Picture(@Nullable String texture, double tint) {
            this.texture = texture;
            this.tint = tint;
        }
    }

    private boolean visible;
    private long hitUntil;
    private long lastBeat = -20;
    private Picture warning = Picture.CLEAR;

    VitalsFeedback() {}

    void hurt(long now) { hitUntil = now + 6; }

    void update(RaidAccess access, Player player, long now, double hp, boolean down, boolean rescuing) {
        if (down) hitUntil = 0;
        var picture = now < hitUntil ? Picture.HIT : hp < 12 ? Picture.STRONG : hp < 24 ? Picture.MEDIUM
                : hp < 35 ? Picture.LIGHT : Picture.CLEAR;
        if (picture == Picture.CLEAR && !visible) return;
        try {
            boolean packed = picture != Picture.CLEAR && access.vitalsPack(player);
            if (player instanceof Viewer viewer) viewer.vitalsOverlay(packed ? picture.texture : null);
            warning(player, packed ? Picture.CLEAR : picture);
            visible = picture != Picture.CLEAR;
            if (hp < 35 && !rescuing && now - lastBeat >= (!down && hp < 18 ? 10 : 20)) {
                lastBeat = now;
                player.playSound(Sound.sound(packed ? HEART : VANILLA, Sound.Source.PLAYER, down ? .6f : .9f, 1f));
            }
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.DEBUG, "Could not show personal health feedback", error);
        }
    }

    // Vanilla derives the red edge from 1 - distance / warningBlocks. Leave every
    // physical border parameter alone and yield to maps using a custom border.
    private void warning(Player player, Picture picture) {
        if (picture == Picture.CLEAR && warning == Picture.CLEAR) return;
        var border = player.getInstance().getWorldBorder();
        if (!border.equals(WorldBorder.DEFAULT_BORDER)) picture = Picture.CLEAR;
        if (warning == picture) return;
        int reach = picture == Picture.CLEAR ? border.warningDistance()
                : (int) (border.diameter() / 2 / (1 - picture.tint));
        player.sendPacket(new WorldBorderWarningReachPacket(reach));
        warning = picture;
    }

    void clear(Player player) {
        hitUntil = 0;
        lastBeat = -20;
        visible = false;
        try {
            if (player instanceof Viewer viewer) viewer.vitalsOverlay(null);
            // A same-dimension transfer can finish before detach, without a border reset.
            // Restore the destination's warning distance on this connection only.
            if (player.getInstance() != null && !player.isRemoved()) warning(player, Picture.CLEAR);
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.DEBUG, "Could not clear personal health feedback", error);
        } finally {
            warning = Picture.CLEAR;
        }
    }
}
