package net.infnetwork.snowball.craftov.minestom.hud;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** A zero-width boss title. The exported shader anchors each bitmap to its own screen edge. */
final class OverlayAtlas {
    private static final Key SPACE = Key.key("betterhud:space");
    private static final Key ICON = Key.key("betterhud:hud_craftov_hud_image");
    private static final Key CENTER = Key.key("betterhud:hud_craftov_crosshair_image");
    private static final Map<String, Glyph> ICONS = new HashMap<>();
    private static final int[] WIDTH = new int[65536];
    // Fixed art only. Never retain labels, player names or complete titles between frames.
    private static final int LIMIT = 256;
    private static final Component[] SPACES = new Component[2 * LIMIT + 1];
    private static final int[] PALETTE = {0xE9E5DA, 0xA4AAB3, 0xF2B544, 0x7FD1AE, 0x8AB4F8,
            0xFFFFFF, 0xE5484D, 0xFF6565, 0x7FC8D1, 0xF2C94C};
    private static final Map<String, Style[]> STYLES = new HashMap<>();
    static final String SHA1;
    private record Glyph(Component glyph, int advance) {}

    static {
        for (int shift = -LIMIT; shift <= LIMIT; shift++) {
            if (shift != 0) SPACES[shift + LIMIT] = spacing(shift);
        }
        for (String face : new String[]{"1_2", "4_5", "1_7", "2_8", "4_10", "5_11", "6_12", "1_14", "2_15",
                "5_18", "6_19", "1_20", "1_21", "1_22", "1_25", "1_26", "1_27", "1_28", "1_29", "1_30",
                "1_55", "1_56", "2_57", "1_58", "1_67"}) {
            var styles = new Style[PALETTE.length];
            Key font = font(face);
            for (int i = 0; i < styles.length; i++) styles[i] = style(font, PALETTE[i]);
            STYLES.put(face, styles);
        }
        try (var stream = OverlayAtlas.class.getResourceAsStream("/hud/atlas.json")) {
            var data = JsonParser.parseReader(new InputStreamReader(Objects.requireNonNull(stream), StandardCharsets.UTF_8)).getAsJsonObject();
            SHA1 = data.get("sha1").getAsString();
            read(data.getAsJsonObject("images"), ICON);
            read(data.getAsJsonObject("center"), CENTER);
            data.getAsJsonObject("widths").entrySet().forEach(row -> {
                int width = Integer.parseInt(row.getKey());
                row.getValue().getAsString().codePoints().filter(c -> c < WIDTH.length).forEach(c -> WIDTH[c] = width);
            });
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private static void read(JsonObject source, Key font) {
        for (var entry : source.entrySet()) {
            var values = entry.getValue().getAsJsonArray();
            var glyph = Component.text(Character.toString(values.get(0).getAsInt())).font(font);
            ICONS.put(entry.getKey(), new Glyph(glyph, values.get(1).getAsInt()));
        }
    }

    private final TextComponent.Builder line = Component.text().shadowColor(ShadowColor.none());
    private int pen;

    private static Component spacing(int shift) {
        return Component.text(Character.toString(0xd0000 + shift)).font(SPACE);
    }

    private static Key font(String face) {
        return Key.key("betterhud:hud_craftov_hud_text_" + face + "_1");
    }

    private static Style style(Key font, int color) {
        return Style.style().font(font).color(TextColor.color(color)).build();
    }

    private static Style style(String face, int color) {
        Style[] styles = STYLES.get(face);
        if (styles != null) {
            for (int i = 0; i < PALETTE.length; i++) if (color == PALETTE[i]) return styles[i];
        }
        // Rare badge gradients and new layouts keep their exact values.
        return style(font(face), color);
    }

    private void move(int x) {
        int shift = x - pen;
        if (shift != 0) line.append(shift >= -LIMIT && shift <= LIMIT ? SPACES[shift + LIMIT] : spacing(shift));
        pen = x;
    }

    void glyph(int x, Component glyph, int advance) {
        move(x);
        line.append(glyph);
        pen += advance;
    }

    void icon(int x, String name) {
        var icon = Objects.requireNonNull(ICONS.get(name), name);
        move(x);
        line.append(icon.glyph());
        pen += icon.advance();
    }

    void bar(int x, String name, int percent) {
        if (percent > 0) icon(x, name + "_left_32_" + Math.clamp(Math.round(percent * .32f), 1, 32));
    }

    void text(String face, int x, int maxWidth, int color, String value) {
        text(face, x, maxWidth, color, value, false);
    }

    // Adjacent spans share the same pixel budget even when the pack changes glyph widths.
    void continueText(String face, int right, int color, String value) {
        if (right > pen) text(face, pen, right - pen, color, value);
    }

    void center(String face, int width, int color, String value) {
        text(face, 0, width, color, value, true);
    }

    void prompt(String value) {
        if (value.isEmpty()) return;
        icon(-100, "prompt_band");
        center("1_55", 190, 0xF2C94C, value);
    }

    private static int advance(int c, int divisor) {
        return c == ' ' ? 4 : (WIDTH[c] + divisor / 2) / divisor + 1;
    }

    static int smallWidth(String text) {
        int width = 0;
        for (int offset = 0; offset < text.length();) {
            int c = text.codePointAt(offset);
            offset += Character.charCount(c);
            if (c != ' ' && (c >= WIDTH.length || WIDTH[c] == 0)) c = '?';
            width += advance(c, 4);
        }
        return width;
    }

    private void text(String face, int x, int maxWidth, int color, String value, boolean center) {
        // The bitmap provider rounds each advance before applying the one-pixel gap.
        int divisor = face.startsWith("2_") ? 2 : 4;
        int width = 0, end = 0, limit = Math.abs(maxWidth);
        // Most labels fit without substitution. Pass those through without copying the string.
        StringBuilder substituted = null;
        while (end < value.length()) {
            int original = value.codePointAt(end);
            int c = original != ' ' && (original >= WIDTH.length || WIDTH[original] == 0) ? '?' : original;
            int step = advance(c, divisor);
            if (width + step > limit) break;
            if (original != c && substituted == null) substituted = new StringBuilder().append(value, 0, end);
            if (substituted != null) substituted.appendCodePoint(c);
            width += step;
            end += Character.charCount(original);
        }
        move(center ? x - width / 2 : maxWidth < 0 ? x - width : x);
        String label = substituted == null ? value.substring(0, end) : substituted.toString();
        line.append(Component.text(label, style(face, color)));
        pen += width;
    }

    Component build() {
        move(0);
        return line.build();
    }
}
