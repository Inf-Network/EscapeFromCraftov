package net.infnetwork.snowball.craftov.minestom.hud;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.minestom.server.coordinate.Pos;

/** Independent 30-tick HUD arcs. Only screen sectors are retained, never the other actor. */
final class IncomingArcs {
    private static final Key FONT = Key.key("craftov:incoming");
    // Vanilla measures up to the last nontransparent column, then adds a pixel of tracking.
    private static final int[] ADVANCES = {62, 87, 93, 87, 62, 33, 18, 33};
    private final long[] until = new long[8];
    private int mask;

    static int side(Pos viewer, Pos origin) {
        double dx = origin.x() - viewer.x(), dz = origin.z() - viewer.z();
        if (!Double.isFinite(dx) || !Double.isFinite(dz) || !Float.isFinite(viewer.yaw()) || dx * dx + dz * dz < .01) return -1;
        double delta = Math.atan2(-dx, dz) - Math.toRadians(viewer.yaw() % 360);
        return Math.floorMod(Math.round(delta / (Math.PI / 4)), 8);
    }

    void show(int side, long now) {
        mask |= 1 << side;
        until[side] = now + 30;
    }

    boolean expire(long now) {
        int before = mask;
        for (int i = 0; i < until.length; i++) if (now >= until[i]) mask &= ~(1 << i);
        return before != mask;
    }

    int mask() { return mask; }

    static void draw(OverlayAtlas atlas, int mask) {
        for (int i = 0; i < ADVANCES.length; i++) {
            if ((mask & (1 << i)) != 0) atlas.glyph(-48, Component.text(Character.toString(0xe600 + i)).font(FONT), ADVANCES[i]);
        }
    }
}
