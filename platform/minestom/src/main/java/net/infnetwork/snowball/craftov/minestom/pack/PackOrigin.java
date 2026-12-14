package net.infnetwork.snowball.craftov.minestom.pack;

import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.Executors;
import java.util.zip.ZipFile;

/** One verified, immutable ZIP for the local Velocity PackBridge. No directory is exposed. */
public final class PackOrigin implements AutoCloseable {
    private final HttpServer server;
    private final String url;
    private final String hash;
    private final boolean rewardPanels;

    public PackOrigin(Path file, int port) throws IOException {
        try (var stream = Files.newInputStream(file)) {
            hash = digest(stream, "SHA-1");
        }
        rewardPanels = hasRewardPanels(file);
        String path = "/craftov-" + hash + ".zip";
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 8);
        url = "http://127.0.0.1:" + server.getAddress().getPort() + path;
        server.createContext("/", exchange -> {
            try (exchange) {
                if (!path.equals(exchange.getRequestURI().getPath())) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                boolean head = exchange.getRequestMethod().equals("HEAD");
                if (!head && !exchange.getRequestMethod().equals("GET")) {
                    exchange.sendResponseHeaders(405, -1);
                    return;
                }
                long size = Files.size(file);
                exchange.getResponseHeaders().set("Content-Type", "application/zip");
                exchange.getResponseHeaders().set("Content-Length", Long.toString(size));
                exchange.sendResponseHeaders(200, head ? -1 : size);
                if (!head) Files.copy(file, exchange.getResponseBody());
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    // The server owns this manifest. A ZIP can load successfully with stale glyph positions,
    // missing strips or an older image under the same name.
    static boolean hasRewardPanels(Path file) {
        try (var manifest = PackOrigin.class.getResourceAsStream("/content/ui/reward-panels.json");
             var zip = new ZipFile(file.toFile())) {
            if (manifest == null) return false;
            var json = JsonParser.parseReader(new InputStreamReader(manifest, StandardCharsets.UTF_8));
            if (!json.isJsonObject()) return false;
            var expected = json.getAsJsonObject();
            if (!expected.has("assets/craftov/font/panel.json") || expected.size() < 2) return false;
            // Reject duplicate paths and overlay replacements rather than guessing which copy wins.
            long copies = zip.stream().filter(entry -> {
                String path = entry.getName();
                int start = path.lastIndexOf("assets/craftov/");
                return start >= 0 && expected.has(path.substring(start));
            }).count();
            if (copies != expected.size()) return false;
            for (var asset : expected.entrySet()) {
                var entry = zip.getEntry(asset.getKey());
                if (entry == null || !asset.getValue().isJsonPrimitive()) return false;
                try (var stream = zip.getInputStream(entry)) {
                    if (!digest(stream, "SHA-256").equals(asset.getValue().getAsString())) return false;
                }
            }
            return true;
        } catch (IOException | JsonParseException | IllegalArgumentException invalid) {
            return false;
        }
    }

    public PackService service() { return new PackService(url, hash, "false", rewardPanels); }
    String url() { return url; }

    private static String digest(InputStream stream, String algorithm) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            byte[] buffer = new byte[8192];
            int n;
            while ((n = stream.read(buffer)) != -1) digest.update(buffer, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override public void close() { server.stop(0); }
}
