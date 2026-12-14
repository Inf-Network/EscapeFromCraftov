package net.infnetwork.snowball.craftov.client;

import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Local presentation only. Edits stay in the screen's immutable draft until the file is replaced. */
record HudSettings(boolean compact, int opacity, boolean coordinates) {
    private static final List<Integer> LEVELS = List.of(45, 65, 84, 100);
    static final HudSettings DEFAULT = new HudSettings(false, 84, true);

    HudSettings {
        if (!LEVELS.contains(opacity)) throw new IllegalArgumentException("Invalid HUD opacity");
    }

    HudSettings toggleDensity() { return new HudSettings(!compact, opacity, coordinates); }
    HudSettings nextOpacity() {
        int next = (LEVELS.indexOf(opacity) + 1) % LEVELS.size();
        return new HudSettings(compact, LEVELS.get(next), coordinates);
    }
    HudSettings toggleCoordinates() { return new HudSettings(compact, opacity, !coordinates); }

    int panel() {
        // The original fill is exactly 0xD7111921. Its alpha rounds to 84% in the editor.
        int alpha = opacity == 84 ? 0xD7 : Math.round(255 * opacity / 100f);
        return alpha << 24 | 0x111921;
    }

    static HudSettings load(Path file) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > 4096) return DEFAULT;
            try (var json = new JsonReader(Files.newBufferedReader(file))) {
                json.setStrictness(Strictness.STRICT);
                boolean compact = DEFAULT.compact, coordinates = DEFAULT.coordinates;
                int opacity = DEFAULT.opacity;
                var keys = new HashSet<String>();
                json.beginObject();
                while (json.hasNext()) {
                    String key = json.nextName();
                    if (!keys.add(key)) return DEFAULT;
                    switch (key) {
                        case "density" -> {
                            if (json.peek() != JsonToken.STRING) return DEFAULT;
                            String value = json.nextString();
                            if (!value.equals("compact") && !value.equals("standard")) return DEFAULT;
                            compact = value.equals("compact");
                        }
                        case "opacity" -> {
                            if (json.peek() != JsonToken.NUMBER) return DEFAULT;
                            opacity = Integer.parseInt(json.nextString());
                        }
                        case "coordinates" -> coordinates = json.nextBoolean();
                        default -> json.skipValue();
                    }
                }
                json.endObject();
                if (json.peek() != JsonToken.END_DOCUMENT) return DEFAULT;
                return new HudSettings(compact, opacity, coordinates);
            }
        } catch (IOException | IllegalStateException | IllegalArgumentException | SecurityException invalid) {
            return DEFAULT;
        }
    }

    void save(Path file) throws IOException {
        var json = new JsonObject();
        json.addProperty("density", compact ? "compact" : "standard");
        json.addProperty("opacity", opacity);
        json.addProperty("coordinates", coordinates);
        Path directory = file.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, ".inf-hud-", ".tmp");
        try {
            Files.writeString(temporary, json + "\n");
            try {
                Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
