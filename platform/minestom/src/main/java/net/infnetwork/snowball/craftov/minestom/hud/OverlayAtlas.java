package net.infnetwork.snowball.craftov.minestom.hud;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.ShadowColor;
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
    static final String SHA1;
    private record Glyph(Component glyph, int advance) {}

    static {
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

    private void move(int x) {
        if (x != pen) line.append(Component.text(Character.toString(0xd0000 + x - pen)).font(SPACE));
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

    private void text(String face, int x, int maxWidth, int color, String value, boolean center) {
        // The bitmap provider rounds each advance before applying the one-pixel gap.
        int divisor = face.startsWith("2_") ? 2 : 4;
        int width = 0;
        var text = new StringBuilder();
        for (int i = 0; i < value.length();) {
            int c = value.codePointAt(i);
            i += Character.charCount(c);
            if (c != ' ' && (c >= WIDTH.length || WIDTH[c] == 0)) c = '?';
            int step = c == ' ' ? 4 : (WIDTH[c] + divisor / 2) / divisor + 1;
            if (width + step > Math.abs(maxWidth)) break;
            width += step;
            text.appendCodePoint(c);
        }
        move(center ? x - width / 2 : maxWidth < 0 ? x - width : x);
        line.append(Component.text(text.toString(), TextColor.color(color)).font(Key.key("betterhud:hud_craftov_hud_text_" + face + "_1")));
        pen += width;
    }

    Component build() {
        move(0);
        return line.build();
    }
}
