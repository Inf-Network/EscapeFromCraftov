package net.infnetwork.snowball.craftov.storage;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Locale;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** Serial archive worker. Only the short version-pinning barrier runs on the profile writer. */
final class ProfileBackups {
    private static final System.Logger LOG = System.getLogger(ProfileBackups.class.getName());
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss-SSS", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT).withZone(ZoneOffset.UTC);
    private static final Pattern ARCHIVE = Pattern.compile("craftov-([0-9]{8}-[0-9]{6}-[0-9]{3})-(auto|shutdown)[.]zip");
    private static final Pattern PARTIAL = Pattern.compile("\\.writing-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\.tmp");
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("craftov-profile-backup").factory());
    private final ProfileStore store;
    private final Path data;
    private final BackupPolicy policy;
    private final Clock clock;

    ProfileBackups(ProfileStore store, Path data, BackupPolicy policy, Clock clock) {
        this.store = store;
        this.data = data;
        this.policy = policy;
        this.clock = clock;
    }

    void start() {
        if (policy.keepDaily() > 0) timer.scheduleWithFixedDelay(() -> {
            try { daily(); }
            catch (IOException | RuntimeException error) {
                if (!timer.isShutdown()) LOG.log(System.Logger.Level.WARNING, "Scheduled profile backup failed", error);
            }
        }, policy.firstDelayMinutes(), 10, TimeUnit.MINUTES);
    }

    void stop() { timer.shutdown(); }
    void await() { timer.close(); }

    void daily() throws IOException { save(true, policy.keepDaily()); }
    void shutdown() throws IOException { save(false, policy.keepShutdown()); }

    private static @Nullable Instant archiveTime(String name) {
        var match = ARCHIVE.matcher(name);
        if (!match.matches()) return null;
        try {
            return LocalDateTime.parse(match.group(1), STAMP).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    /** Under the store lock, before journal replay or the first order could create a new book. */
    static void checkMissingMarket(Path data) throws IOException {
        Path folder = data.resolve("backups");
        if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) return;
        ProfileFiles.requireLocal(folder);
        try (var paths = Files.newDirectoryStream(folder)) {
            for (Path path : paths) {
                if (archiveTime(path.getFileName().toString()) == null) continue;
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid backup: " + path);
                try (var zip = new ZipFile(path.toFile())) {
                    if (zip.getEntry("market.json") != null) {
                        throw new IOException("Missing market.json at startup. Restore matching data before restarting. "
                                + "Market history found in " + path);
                    }
                }
            }
        }
    }

    private void save(boolean daily, int keep) throws IOException {
        if (keep == 0) return;
        String suffix = daily ? "-auto.zip" : "-shutdown.zip";
        Path folder = ProfileSnapshot.folder(data);
        ProfileSnapshot.discardStale(folder);
        var archives = new ArrayList<Path>();
        var history = new TreeMap<Instant, Path>();
        try (var paths = Files.newDirectoryStream(folder)) {
            for (Path path : paths) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
                String name = path.getFileName().toString();
                if (PARTIAL.matcher(name).matches()) Files.delete(path);
                var time = archiveTime(name);
                if (time == null) continue;
                archives.add(path);
                if (name.endsWith(suffix)) history.put(time, path);
            }
        }
        // A clock correction must neither defer the next daily copy nor date new files in the future.
        Instant now = Instant.ofEpochMilli(clock.millis());
        Instant latest = history.floorKey(now);
        if (daily && latest != null && now.isBefore(latest.plus(Duration.ofHours(policy.intervalHours())))) return;
        Instant stamp = now;
        while (history.containsKey(stamp)) stamp = stamp.plusMillis(1);
        Path target = folder.resolve("craftov-" + STAMP.format(stamp) + suffix);
        if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Backup exists: " + target);
        Path temp = folder.resolve(".writing-" + UUID.randomUUID() + ".tmp");
        try {
            // At shutdown the writer and timer are both drained and the directory lock is still held.
            try (var snapshot = daily ? store.snapshot().join() : ProfileSnapshot.capture(data)) {
                ProfileArchive.write(snapshot, temp);
            }
            var summary = ProfileArchive.check(temp, null);
            // A newer incomplete archive must not mask evidence from either series.
            if (summary.players() == 0 || !summary.hasMarket()) {
                for (Path archive : archives) ProfileArchive.checkHistory(archive, summary);
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            try (var dir = FileChannel.open(folder)) { dir.force(true); }
            LOG.log(System.Logger.Level.INFO, "Saved " + target.getFileName() + " " + summary);
        } finally {
            Files.deleteIfExists(temp);
        }
        // Prune only after verification and publication of a replacement.
        while (history.size() >= keep) {
            // Future timestamps cannot permanently reserve retention slots after a rollback.
            var expired = history.lastKey().isAfter(stamp) ? history.pollLastEntry() : history.pollFirstEntry();
            Files.delete(expired.getValue());
        }
    }
}
