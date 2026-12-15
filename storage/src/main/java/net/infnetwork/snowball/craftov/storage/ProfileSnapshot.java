package net.infnetwork.snowball.craftov.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** A single committed generation of the whole player directory and the matching market. */
final class ProfileSnapshot implements AutoCloseable {
    private static final String UUID_PATTERN = "[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}";
    private static final Pattern PLAYER = Pattern.compile(UUID_PATTERN + "\\.json");
    private static final Pattern STAGING = Pattern.compile("\\.snapshot-" + UUID_PATTERN);
    private final Path directory;
    private final Map<String, Path> entries = new LinkedHashMap<>();

    private ProfileSnapshot(Path directory) { this.directory = directory; }

    Map<String, Path> entries() { return entries; }

    static boolean player(String name) { return PLAYER.matcher(name).matches(); }

    static Path folder(Path data) throws IOException {
        Path folder = data.resolve("backups");
        ProfileFiles.requireLocal(data);
        ProfileFiles.requireLocal(folder);
        if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(folder);
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid backup folder");
        return folder;
    }

    /** Called on the profile FIFO, or under its directory lock after the writer has drained. */
    static ProfileSnapshot capture(Path data) throws IOException {
        ProfileFiles.requireLocal(data);
        Path players = data.resolve("players");
        ProfileFiles.requireLocal(players);
        if (!Files.notExists(data.resolve(MailReview.FILE), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Pending mail review");
        }
        if (!Files.notExists(data.resolve("market.pending"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Cannot snapshot a pending transaction");
        }
        Path dir = Files.createDirectory(folder(data).resolve(".snapshot-" + UUID.randomUUID()));
        var snapshot = new ProfileSnapshot(dir);
        try (var paths = Files.newDirectoryStream(players)) {
            for (Path path : paths) {
                String name = path.getFileName().toString();
                if (name.endsWith(".tmp") || name.equals(".DS_Store")) continue;
                if (!player(name)) throw new IOException("Unexpected or pending player file: " + name);
                snapshot.pin("players/" + name, path);
            }
            Path market = data.resolve("market.json");
            if (!Files.notExists(market, LinkOption.NOFOLLOW_LINKS)) snapshot.pin("market.json", market);
            return snapshot;
        } catch (IOException | RuntimeException | Error error) {
            try { snapshot.close(); } catch (IOException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
    }

    private void pin(String name, Path original) throws IOException {
        var attributes = Files.readAttributes(original, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) throw new IOException("Invalid snapshot source: " + name);
        ProfileArchive.checkSize(name, attributes.size());
        Path version = directory.resolve(original.getFileName());
        // ProfileFiles.replace always swaps the inode, including every step of a journal install.
        // Once pinned, later commits cannot change the bytes read by the compressor.
        try {
            Files.createLink(version, original);
        } catch (UnsupportedOperationException | IOException unsupported) {
            Files.copy(original, version, LinkOption.NOFOLLOW_LINKS);
        }
        entries.put(name, version);
    }

    /** Only the lock holder's serial backup worker may reclaim interrupted snapshots. */
    static void discardStale(Path folder) throws IOException {
        try (var paths = Files.newDirectoryStream(folder, ".snapshot-*")) {
            for (Path path : paths) {
                if (STAGING.matcher(path.getFileName().toString()).matches()) new ProfileSnapshot(path).close();
            }
        }
    }

    @Override public void close() throws IOException {
        ProfileFiles.requireLocal(directory);
        try (var paths = Files.newDirectoryStream(directory)) {
            for (Path path : paths) {
                String name = path.getFileName().toString();
                if (player(name) || name.equals("market.json")) Files.delete(path);
            }
        }
        Files.delete(directory);
    }
}
