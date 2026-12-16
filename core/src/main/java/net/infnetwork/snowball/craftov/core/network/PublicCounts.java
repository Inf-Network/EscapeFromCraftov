package net.infnetwork.snowball.craftov.core.network;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;

/** Aggregate presence for lobby signs. No player identity, party or map is shared with another server. */
public record PublicCounts(long updated, int lobby, int queued, int playing, int practice, int raids) {
    private static final int LIMIT = 128;
    public static final String FILE = "craftov-counts.txt";
    public static final PublicCounts OFFLINE = new PublicCounts(0, 0, 0, 0, 0, 0);

    public PublicCounts {
        if (updated < 0 || lobby < 0 || queued < 0 || playing < 0 || practice < 0 || raids < 0
                || (long) lobby + queued + playing + practice > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid public counts");
        }
    }

    boolean live(long now) { return updated > 0 && updated <= now && now - updated < 5000; }

    public @Nullable String value(String key, long now) {
        boolean live = live(now);
        if (key.equalsIgnoreCase("available")) return Boolean.toString(live);
        int count = switch (key.toLowerCase(Locale.ROOT)) {
            case "online" -> lobby + queued + playing + practice;
            case "lobby" -> lobby;
            case "queued" -> queued;
            case "playing" -> playing;
            case "practice" -> practice;
            case "raids" -> raids;
            default -> -1;
        };
        return count < 0 ? null : Integer.toString(live ? count : 0);
    }

    public static PublicCounts load(Path directory) throws IOException {
        try (var input = Files.newInputStream(directory.resolve(FILE))) {
            byte[] bytes = input.readNBytes(LIMIT + 1);
            if (bytes.length > LIMIT) throw new IOException("Public counts too long");
            String[] fields = new String(bytes, StandardCharsets.US_ASCII).strip().split(" ");
            if (fields.length != 7 || !fields[0].equals("v1")) throw new IOException("Unknown public counts format");
            return new PublicCounts(Long.parseLong(fields[1]), Integer.parseInt(fields[2]), Integer.parseInt(fields[3]),
                    Integer.parseInt(fields[4]), Integer.parseInt(fields[5]), Integer.parseInt(fields[6]));
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid public counts", malformed);
        }
    }

    /** Never expose a truncated line to a reader that happens to poll while the writer is updating. */
    public void publish(Path directory) throws IOException {
        write(directory, FILE, "v1 " + updated + " " + lobby + " " + queued + " " + playing + " " + practice
                + " " + raids + "\n");
    }

    static void write(Path directory, String filename, CharSequence data) throws IOException {
        Path temp = Files.createTempFile(directory, "craftov-counts-", ".tmp");
        try {
            Files.writeString(temp, data, StandardCharsets.US_ASCII);
            // The shared directory can be setgid for a read-only Paper group. A temp file
            // would otherwise remain 0600 even after it is moved into place.
            if (Files.getFileAttributeView(temp, PosixFileAttributeView.class) != null) {
                Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-r-----"));
            }
            Files.move(temp, directory.resolve(filename), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
