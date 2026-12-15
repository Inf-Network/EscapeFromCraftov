package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.profile.Profile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeSet;
import java.util.UUID;

/** Public leaderboard fields only. Login and completed settlements supersede the initial disk snapshot. */
public final class RankIndex implements AutoCloseable {
    public record Row(UUID id, String name, int points, long extracted, int level) {
        public Row(UUID id, String name, int points, long extracted) { this(id, name, points, extracted, 1); }
        private Row(Profile p) {
            // A rejoining seller can have uncommitted daily rewards that a void will undo.
            this(p.uuid, p.name, p.rankPoints, p.stat("extracted_value"),
                    p.deployment == null ? p.level : p.deployment.level);
        }
    }
    public record Board(List<Row> points, List<Row> extracted, boolean loading, boolean incomplete) {}

    private final Map<UUID, Row> players = new HashMap<>();
    private final TreeSet<Row> points = new TreeSet<>(Comparator.comparingInt(Row::points).reversed().thenComparing(Row::id));
    private final TreeSet<Row> extracted = new TreeSet<>(Comparator.comparingLong(Row::extracted).reversed().thenComparing(Row::id));
    private final Thread reader;
    private volatile boolean loading = true;
    private volatile boolean incomplete;

    public RankIndex(Path serverRoot) {
        reader = Thread.ofVirtual().name("craftov-rank-index").unstarted(() -> read(serverRoot));
    }

    /** Called once after the server has opened its store and replayed any pending journals. */
    public void start() { reader.start(); }

    private void read(Path root) {
        Path data = root.resolve("minestom-data");
        Path directory = data.resolve("players");
        try {
            ProfileFiles.requireLocal(root);
            ProfileFiles.requireLocal(data);
            ProfileFiles.requireLocal(directory);
            try (var files = Files.newDirectoryStream(directory, "*.json")) {
                for (Path path : files) {
                    if (Thread.currentThread().isInterrupted()) return;
                    String file = path.getFileName().toString();
                    if (file.length() != 41) continue;
                    try {
                        UUID id = UUID.fromString(file.substring(0, 36));
                        if (!file.equals(id + ".json")) continue;
                        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                                || !Files.notExists(directory.resolve(file + ".unsaved"), LinkOption.NOFOLLOW_LINKS)) {
                            incomplete = true;
                            continue;
                        }
                        // Never load a session or trigger recovery just to display an offline score.
                        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                            String json = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                            put(new Row(ProfileJson.read(id, json)), true);
                        }
                    } catch (IOException | RuntimeException invalid) {
                        incomplete = true;
                    }
                }
            }
        } catch (IOException | RuntimeException failure) {
            incomplete = true;
            System.getLogger(RankIndex.class.getName()).log(System.Logger.Level.WARNING, "Cannot read offline standings", failure);
        } finally {
            loading = false;
        }
    }

    /** Take an immutable copy on the game thread. The reader never touches a live account. */
    public void update(Profile profile) { put(new Row(profile), false); }

    private synchronized void put(Row next, boolean fromDisk) {
        Row previous = players.get(next.id);
        if (previous != null) {
            if (fromDisk || previous.equals(next)) return;
            points.remove(previous);
            extracted.remove(previous);
        }
        players.put(next.id, next);
        points.add(next);
        extracted.add(next);
    }

    /** Reuse the existing offline scan. A missing or unreadable profile has no level estimate. */
    public synchronized OptionalInt level(UUID id) {
        Row row = players.get(id);
        return row == null ? OptionalInt.empty() : OptionalInt.of(row.level());
    }

    public synchronized Board board() {
        return new Board(points.stream().limit(8).toList(), extracted.stream().limit(8).toList(), loading, incomplete);
    }

    @Override public void close() { reader.interrupt(); }
}
