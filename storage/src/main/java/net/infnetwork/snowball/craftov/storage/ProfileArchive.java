package net.infnetwork.snowball.craftov.storage;

import org.jspecify.annotations.Nullable;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** The verifier and the drill use exactly the same entry, checksum and domain checks. */
final class ProfileArchive {
    private static final String MANIFEST = "SHA256SUMS";
    private static final String FORMAT = "craftov-minestom-v1\n";
    private static final int MAX_DOCUMENT = 128 * 1024 * 1024;

    record Summary(int players, long revision, int listings) {
        // MarketBook.decode requires a positive revision even after the last order is removed.
        boolean hasMarket() { return revision > 0; }
    }

    private ProfileArchive() {}

    static void write(ProfileSnapshot snapshot, Path temp) throws IOException {
        var manifest = new StringBuilder(FORMAT);
        try (var file = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
             var out = new ZipOutputStream(new BufferedOutputStream(Channels.newOutputStream(file)))) {
            for (var entry : snapshot.entries().entrySet()) {
                String name = entry.getKey();
                out.putNextEntry(new ZipEntry(name));
                var hash = sha256();
                try (var in = Files.newInputStream(entry.getValue(), LinkOption.NOFOLLOW_LINKS)) {
                    new java.security.DigestInputStream(in, hash).transferTo(out);
                }
                out.closeEntry();
                record(manifest, name, hash.digest());
            }
            out.putNextEntry(new ZipEntry(MANIFEST));
            out.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.finish();
            out.flush();
            file.force(true);
        }
    }

    /** An absent destination verifies in place without extracting files or running any recovery. */
    static Summary check(Path archive, @Nullable Path data) throws IOException {
        if (!Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid archive path");
        var manifest = new StringBuilder(FORMAT);
        var players = new HashSet<UUID>();
        MarketBook market = new MarketBook();
        boolean complete = false;
        try (var zip = new ZipFile(archive.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (complete) throw new IOException("Unexpected entry after manifest");
                if (name.equals(MANIFEST)) {
                    complete = Arrays.equals(read(zip, entry), manifest.toString().getBytes(StandardCharsets.UTF_8));
                    if (!complete) throw new IOException("Backup manifest mismatch");
                    continue;
                }
                byte[] bytes;
                if (name.equals("market.json") && market.revision == 0) {
                    bytes = read(zip, entry);
                    market = MarketBook.decode(decode(bytes));
                } else if (name.startsWith("players/") && ProfileSnapshot.player(name.substring(8))) {
                    UUID id = UUID.fromString(name.substring(8, 44));
                    if (!players.add(id)) throw new IOException("Duplicate player in backup");
                    bytes = read(zip, entry);
                    ProfileJson.read(id, decode(bytes));
                } else throw new IOException("Unexpected backup entry: " + name);
                record(manifest, name, sha256().digest(bytes));
                // Write the original bytes, including unknown fields, only into a new private stage.
                if (data != null) Files.write(data.resolve(name), bytes, StandardOpenOption.CREATE_NEW);
            }
        }
        if (!complete) throw new IOException("Missing backup manifest");
        for (var listing : market.listings.values()) {
            if (!players.contains(listing.seller)) throw new IOException("Listing has no seller profile: " + listing.id);
        }
        return new Summary(players.size(), market.revision, market.listings.size());
    }

    /** Compare the two inventories independently without decompressing historical data. */
    static void checkHistory(Path archive, Summary current) throws IOException {
        try (var zip = new ZipFile(archive.toFile())) {
            if (current.players() == 0 && zip.stream().anyMatch(entry -> entry.getName().startsWith("players/"))) {
                throw new IOException("Refusing empty snapshot, check the data directory against " + archive);
            }
            if (!current.hasMarket() && zip.getEntry("market.json") != null) {
                throw new IOException("Refusing snapshot without market.json, check the data directory against " + archive);
            }
        }
    }

    static void checkSize(String name, long size) throws IOException {
        if (size < 0 || size > MAX_DOCUMENT) throw new IOException("Unexpected document size for " + name + ": " + size);
    }

    private static byte[] read(ZipFile file, ZipEntry entry) throws IOException {
        long size = entry.getSize();
        checkSize(entry.getName(), size);
        try (var in = file.getInputStream(entry)) {
            byte[] bytes = in.readNBytes((int) size + 1);
            var crc = new CRC32();
            crc.update(bytes);
            if (bytes.length != size || crc.getValue() != entry.getCrc()) throw new IOException("Corrupt backup entry");
            return bytes;
        }
    }

    private static String decode(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static void record(StringBuilder manifest, String name, byte[] digest) {
        manifest.append(HexFormat.of().formatHex(digest)).append("  ").append(name).append('\n');
    }
}
