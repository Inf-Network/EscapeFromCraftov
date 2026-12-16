package net.infnetwork.snowball.craftov.minestom.pack;

import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Match the bundled atlas without changing process-wide pack settings or starting an HTTP server. */
public final class TestPacks {
    private TestPacks() {}

    public static PackService atlas() throws IOException {
        try (var in = new InputStreamReader(Objects.requireNonNull(TestPacks.class.getResourceAsStream("/hud/atlas.json")),
                StandardCharsets.UTF_8)) {
            String sha1 = JsonParser.parseReader(in).getAsJsonObject().get("sha1").getAsString();
            return new PackService("https://example.org/craftov.zip", sha1, "false");
        }
    }
}
