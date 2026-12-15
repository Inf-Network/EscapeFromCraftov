package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.client.HudEditor.Box;
import org.jspecify.annotations.Nullable;

import java.util.List;

/** Native GUI units keep the title shortcut, key labels and footer clickable at high GUI scales. */
record HomeLayout(Box frame, Box scene, int statusY, List<Box> keys, List<Box> actions) {
    static @Nullable Box shortcut(int width, int height, List<Box> occupied) {
        if (!usable(width, height)) return null;
        // Prefer the quiet corners above the logo. Do not replace another mod's title control.
        for (int x : new int[]{6, width - 58}) {
            var entry = new Box(x, 6, 52, 18);
            if (occupied.stream().noneMatch(b -> intersects(entry, b))) return entry;
        }
        return null;
    }

    static boolean intersects(Box a, Box b) {
        return a.x() < b.right() && b.x() < a.right() && a.y() < b.bottom() && b.y() < a.bottom();
    }

    static boolean usable(int width, int height) { return width >= 224 && height >= 108; }

    static HomeLayout fit(int width, int height) {
        int w = Math.min(456, width - 16), h = Math.min(238, height - 16);
        var frame = new Box((width - w) / 2, (height - h) / 2, w, h);
        // Resizing while the screen is open must never leave a negative image or a clipped version.
        if (height < 158) {
            int buttons = frame.bottom() - 30;
            int keyHeight = Math.min(42, h - 58);
            return new HomeLayout(frame, new Box(frame.x(), frame.y(), 0, 0), frame.y() + 9,
                    columns(frame, buttons - keyHeight - 6, keyHeight), columns(frame, buttons, 22));
        }
        int keyHeight = Math.clamp(h / 4, 36, 52);
        int buttons = frame.bottom() - 34;
        int keys = buttons - 8 - keyHeight;
        int status = keys - 17;
        var scene = new Box(frame.x() + 1, frame.y() + 1, w - 2, status - frame.y() - 7);
        return new HomeLayout(frame, scene, status, columns(frame, keys, keyHeight), columns(frame, buttons, 26));
    }

    private static List<Box> columns(Box frame, int y, int height) {
        int left = frame.x() + 8, cell = (frame.w() - 28) / 3;
        return List.of(new Box(left, y, cell, height), new Box(left + cell + 6, y, cell, height),
                new Box(left + 2 * cell + 12, y, frame.w() - 28 - 2 * cell, height));
    }
}
