package net.infnetwork.snowball.craftov.minestom.pack;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.Executors;

/** One verified, immutable ZIP for the local Velocity PackBridge. No directory is exposed. */
public final class PackOrigin implements AutoCloseable {
    private final HttpServer server;
    private final String url;
    private final String hash;

    public PackOrigin(Path file, int port) throws IOException {
        hash = sha1(file);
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

    public PackService service() { return new PackService(url, hash, "false"); }
    String url() { return url; }

    private static String sha1(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            try (var stream = Files.newInputStream(path)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = stream.read(buffer)) != -1) digest.update(buffer, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override public void close() { server.stop(0); }
}
