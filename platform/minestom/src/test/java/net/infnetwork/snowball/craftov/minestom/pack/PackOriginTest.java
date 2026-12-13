package net.infnetwork.snowball.craftov.minestom.pack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

final class PackOriginTest {
    @Test void requiresBothNewPanelBackdrops(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("pack.zip");
        for (boolean complete : new boolean[]{false, true}) {
            try (var out = new ZipOutputStream(Files.newOutputStream(file))) {
                out.putNextEntry(new ZipEntry("assets/craftov/font/panel.json"));
                out.putNextEntry(new ZipEntry("assets/craftov/textures/font/panel/season_0.png"));
                if (complete) out.putNextEntry(new ZipEntry("assets/craftov/textures/font/panel/collection_0.png"));
            }
            assertEquals(complete, PackOrigin.hasRewardPanels(file));
        }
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
