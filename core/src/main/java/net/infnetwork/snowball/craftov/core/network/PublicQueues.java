package net.infnetwork.snowball.craftov.core.network;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** An optional breakdown of the same lobby snapshot. Older lobbies only read the original totals. */
public record PublicQueues(PublicCounts counts, Map<String, Integer> pools) {
    public static final String FILE = "craftov-queues.txt";
    public static final PublicQueues OFFLINE = new PublicQueues(PublicCounts.OFFLINE, Map.of());
    private static final Pattern KEY = Pattern.compile("[a-z0-9_-]{1,64}_(normal|confidential|secret)");
    private static final int LIMIT = 32768;

    public PublicQueues {
        pools = Map.copyOf(pools);
        if (pools.size() > 192) throw new IllegalArgumentException("Too many queue pools");
        long total = 0;
        for (var entry : pools.entrySet()) {
            if (!KEY.matcher(entry.getKey()).matches() || entry.getValue() < 0) {
                throw new IllegalArgumentException("Invalid queue pool");
            }
            total += entry.getValue();
        }
        if (total > counts.queued()) throw new IllegalArgumentException("Queue snapshot exceeds total");
    }

    public @Nullable String value(String key, long now) {
        if (!key.regionMatches(true, 0, "queued_", 0, 7)) return counts.value(key, now);
        String pool = key.substring(7).toLowerCase(Locale.ROOT);
        if (!KEY.matcher(pool).matches()) return null;
        return Integer.toString(counts.live(now) ? pools.getOrDefault(pool, 0) : 0);
    }

    public void publish(Path directory) throws IOException {
        counts.publish(directory);
        if (pools.isEmpty()) {
            // Revoke a previous opt-in only after the current totals are safely on disk.
            Path file = directory.resolve(FILE);
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(file);
            return;
        }
        var data = new StringBuilder("v1 ").append(counts.updated()).append('\n');
        pools.forEach((key, count) -> data.append(key).append(' ').append(count).append('\n'));
        PublicCounts.write(directory, FILE, data);
    }

    public static PublicQueues load(Path directory) throws IOException {
        PublicCounts counts = PublicCounts.load(directory);
        // A missing, delayed or corrupt detail file must never take the old placeholders offline.
        var totalsOnly = new PublicQueues(counts, Map.of());
        Path file = directory.resolve(FILE);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return totalsOnly;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(LIMIT + 1);
            if (bytes.length == 0 || bytes.length > LIMIT || bytes[bytes.length - 1] != '\n') return totalsOnly;
            String[] lines = new String(bytes, StandardCharsets.US_ASCII).split("\n", -1);
            if (!lines[0].equals("v1 " + counts.updated()) || lines.length > 194) return totalsOnly;
            var pools = new HashMap<String, Integer>();
            for (int i = 1; i < lines.length - 1; i++) {
                int split = lines[i].indexOf(' ');
                if (split <= 0) return totalsOnly;
                String key = lines[i].substring(0, split);
                int count = Integer.parseInt(lines[i].substring(split + 1));
                if (pools.put(key, count) != null) return totalsOnly;
            }
            return new PublicQueues(counts, pools);
        } catch (IOException | IllegalArgumentException | SecurityException badDetail) {
            return totalsOnly;
        }
    }
}
