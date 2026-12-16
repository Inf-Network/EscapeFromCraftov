package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.minestom.ContentTables;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The first two BetterHud rows stay available for position and extraction requirements. */
final class NoticeRows {
    private static final int WIDTH = 138;
    private static final String[] BANDS = {"feed_band_3", "feed_band_4", "feed_band_5"};
    private static final String[] FACES = {"1_28", "1_29", "1_30"};
    private static final long DURATION = ContentTables.CONFIG.get("hud") instanceof Map<?, ?> hud
            && hud.get("feed") instanceof Map<?, ?> feed && feed.get("seconds") instanceof Number n
            ? 20L * Math.max(1, n.intValue()) : 100L;
    record Line(String text, int color, long expires) {}
    private List<Line> lines = List.of();

    boolean add(String sender, String message, int color, long now) {
        // Never let clipping silently drop an item name or its count. Very long messages
        // stay in chat when even a shortened player label would not fit.
        int available = WIDTH - OverlayAtlas.smallWidth(" " + message);
        int limit = 6;
        String name = RaidHud.shorten(sender, limit);
        while (OverlayAtlas.smallWidth(name) > available) {
            if (--limit < 3) return false;
            name = RaidHud.shorten(sender, limit);
        }
        var next = new ArrayList<Line>(BANDS.length);
        next.add(new Line(name + " " + message, color, now + DURATION));
        for (var line : lines) {
            if (line.expires <= now || next.size() == BANDS.length) break;
            next.add(line);
        }
        lines = List.copyOf(next);
        return true;
    }

    // Keep a stable immutable snapshot for the boss bar cache until something changes.
    List<Line> snapshot(long now) {
        int count = lines.size();
        while (count > 0 && lines.get(count - 1).expires <= now) count--;
        if (count != lines.size()) lines = count == 0 ? List.of() : List.copyOf(lines.subList(0, count));
        return lines;
    }

    static void draw(OverlayAtlas layer, List<Line> lines) {
        for (int i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            layer.icon(-180, BANDS[i]);
            layer.text(FACES[i], -6, -WIDTH, line.color, line.text);
        }
    }
}
