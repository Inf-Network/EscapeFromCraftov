package net.infnetwork.snowball.craftov.gui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import org.jspecify.annotations.Nullable;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * A drawn panel for a dialog body (tools/art/panel.py): the backdrop and tile glyphs of the font
 * craftov:panel laid out line by line, every tile's glyph and the spaces under it carrying the
 * tile's click and hover. The layout comes from the jar (ui/<id>.json, written with the art).
 */
final class PanelLayout {

    private static final Key FONT = Key.key("craftov", "panel");
    private static final Map<String, PanelLayout> CACHE = new HashMap<>();

    /** What a tile shows and does. */
    record Tile(String variant, @Nullable ClickEvent click, @Nullable Component hover) {
    }

    private final JsonObject layout;

    private PanelLayout(JsonObject layout) {
        this.layout = layout;
    }

    static @Nullable PanelLayout get(CraftovPlugin plugin, String id) {
        return CACHE.computeIfAbsent(id, k -> {
            try (InputStream in = plugin.getResource("ui/" + k + ".json")) {
                return in == null ? null : new PanelLayout(JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject());
            } catch (java.io.IOException ex) {
                return null;
            }
        });
    }

    int width() {
        return layout.get("width").getAsInt();
    }

    /** The whole panel; tiles missing from {@code tiles} show normal and do nothing. */
    Component render(Map<String, Tile> tiles) {
        TextComponent.Builder out = Component.text();
        out.append(glyph(layout.get("backdrop").getAsString()));
        JsonObject chars = layout.getAsJsonObject("tiles");
        for (JsonElement lineEl : layout.getAsJsonArray("lines")) {
            out.append(Component.newline());
            for (JsonElement segEl : (JsonArray) lineEl) {
                JsonObject seg = segEl.getAsJsonObject();
                if (seg.has("pad")) {
                    out.append(space(seg.get("pad").getAsInt()));
                    continue;
                }
                String id = seg.get("tile").getAsString();
                Tile tile = tiles.getOrDefault(id, new Tile("normal", null, null));
                Component part = seg.get("glyph").getAsBoolean()
                        ? glyph(chars.getAsJsonObject(id).get(tile.variant()).getAsString())
                        : space(seg.get("w").getAsInt());
                if (tile.click() != null) {
                    part = part.clickEvent(tile.click());
                }
                if (tile.hover() != null) {
                    part = part.hoverEvent(HoverEvent.showText(tile.hover()));
                }
                out.append(part);
            }
        }
        return out.build();
    }

    private Component glyph(String c) {
        return Component.text(c).font(FONT).color(NamedTextColor.WHITE).shadowColor(ShadowColor.none());
    }

    /** Spaces adding up to {@code width} GUI px, from the font's power-of-two space characters. */
    private Component space(int width) {
        JsonObject spaces = layout.getAsJsonObject("spaces");
        StringBuilder s = new StringBuilder();
        for (int bit = 9; bit >= 0; bit--) {
            if ((width & (1 << bit)) != 0) {
                s.append(spaces.get(String.valueOf(1 << bit)).getAsString());
            }
        }
        return Component.text(s.toString()).font(FONT);
    }
}
