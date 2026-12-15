package net.infnetwork.snowball.craftov.minestom.hud;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import org.jspecify.annotations.Nullable;

/** The three confirmed outcomes share one short-lived centre slot in the original pack. */
public enum HitMarker {
    HIT("", 15), DOWN("_knock", 19), DEFEAT("_kill", 17);

    private final Component glyph;
    private final int width;

    HitMarker(String suffix, int width) {
        this.width = width;
        glyph = Component.text(Character.toString(0xce002)).font(Key.key("betterhud:popup_craftov_hit" + suffix + "_image"));
    }

    record Flash(HitMarker kind, long until) {}

    Flash start(long now, @Nullable Flash previous) {
        // A late ordinary cue must not hide a higher-priority confirmation already on screen.
        if (previous != null && previous.until > now && previous.kind.ordinal() > ordinal()) return previous;
        return new Flash(this, now + 4);
    }

    void draw(OverlayAtlas layer) { layer.glyph(-width / 2, glyph, width + 1); }
}
