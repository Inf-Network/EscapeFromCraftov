package net.infnetwork.snowball.craftov.minestom.pack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

final class PackOriginTest {
    private static final String FONT = "assets/craftov/font/panel.json";
    private static final String PANEL = "assets/craftov/textures/font/panel/";

    private static Map<String, byte[]> panels() throws IOException {
        Path root = Path.of("../../src/main/resources/pack/craftov/resourcepack");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put(FONT, Files.readAllBytes(root.resolve(FONT)));
        try (var paths = Files.list(root.resolve(PANEL))) {
            for (Path path : paths.toList()) {
                String name = path.getFileName().toString();
                if (name.matches("(tasks|season|collection|compact)_.*\\.png")) {
                    entries.put(PANEL + name, Files.readAllBytes(path));
                }
            }
        }
        return entries;
    }

    private static boolean compatible(Path file, Map<String, byte[]> entries) throws IOException {
        try (var out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
            }
        }
        return PackOrigin.hasRewardPanels(file);
    }

    @Test void everyRewardBitmapIsRequiredEvenWhenBothBackdropsExist(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("pack.zip");
        var entries = panels();
        assertTrue(compatible(file, entries));
        for (String path : entries.keySet()) {
            var incomplete = new LinkedHashMap<>(entries);
            incomplete.remove(path);
            assertFalse(compatible(file, incomplete), path);
        }
    }

    @Test void staleGlyphsAndSubstitutedBitmapsFailClosed(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("pack.zip");
        var entries = panels();
        byte[] font = entries.get(FONT);
        String swapped = new String(font, StandardCharsets.UTF_8)
                .replace("season_tier_next_1.png", "season_tier_normal_1.png");
        entries.put(FONT, swapped.getBytes(StandardCharsets.UTF_8));
        assertFalse(compatible(file, entries));
        entries.put(FONT, font);
        entries.put("overlay/" + FONT, font);
        assertFalse(compatible(file, entries));
        entries.remove("overlay/" + FONT);
        entries.put(PANEL + "collection_item_found_pocket_watch.png", entries.get(PANEL + "collection_item_pocket_watch.png"));
        assertFalse(compatible(file, entries));
        assertFalse(PackOrigin.hasRewardPanels(Files.writeString(file, "broken zip")));
    }

    @Test void onlyServesTheSelectedFile(@TempDir Path temp) throws Exception {
        Path zip = Files.writeString(temp.resolve("export.zip"), "fixture");
        try (PackOrigin origin = new PackOrigin(zip, 0); HttpClient client = HttpClient.newHttpClient()) {
            var url = URI.create(origin.url());
            var request = HttpRequest.newBuilder(url);
            assertEquals("127.0.0.1", url.getHost());
            assertEquals("fixture", client.send(request.build(), HttpResponse.BodyHandlers.ofString()).body());
            var head = client.send(request.HEAD().build(), HttpResponse.BodyHandlers.discarding());
            assertEquals(7, head.headers().firstValueAsLong("Content-Length").orElseThrow());
            assertEquals(404, client.send(request.uri(url.resolve("/export.zip")).build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }
}
