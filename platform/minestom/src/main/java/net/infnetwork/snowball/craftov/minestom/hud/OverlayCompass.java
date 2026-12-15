package net.infnetwork.snowball.craftov.minestom.hud;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;

/** The original top-centred compass tape scrolls beneath a fixed gold pointer. */
final class OverlayCompass {
    private static final Key FONT = Key.key("betterhud:compass_craftov_compass");
    private static final int LIMIT = 44, STEP = 11;
    // First (full-size) frame of each direction in the exported atlas. Minecraft yaw
    // increases clockwise from south, so west passes the pointer at +90 degrees.
    private static final Mark[] HEADINGS = {
            new Mark(0xc0014, 10), new Mark(0xc003c, 17), new Mark(0xc001e, 15), new Mark(0xc0028, 18),
            new Mark(0xc0000, 12), new Mark(0xc0032, 15), new Mark(0xc000a, 10), new Mark(0xc0046, 14)
    };
    private static final Mark TICK = new Mark(0xc0050, 1);
    private static final Mark POINTER = new Mark(0xc005a, 7);

    private record Mark(Component glyph, int width) {
        Mark(int codePoint, int width) {
            this(Component.text(Character.toString(codePoint)).font(FONT), width);
        }

        void draw(OverlayAtlas layer, int center) {
            int left = center - width / 2;
            // Clip whole labels, including the wide NW glyph. Bitmap advance includes a gap.
            if (left >= -LIMIT && left + width <= LIMIT) layer.glyph(left, glyph, width + 1);
        }
    }

    private OverlayCompass() {}

    static void draw(OverlayAtlas layer, float yaw) {
        if (!Float.isFinite(yaw)) return;
        int offset = Math.round((yaw % 360f) * STEP / 15f);
        int first = Math.floorDiv(offset - LIMIT, STEP);
        for (int i = first; i * STEP <= offset + LIMIT; i++) {
            Mark mark = i % 3 == 0 ? HEADINGS[Math.floorMod(i / 3, 8)] : TICK;
            mark.draw(layer, i * STEP - offset);
        }
        POINTER.draw(layer, 0);
    }
}
