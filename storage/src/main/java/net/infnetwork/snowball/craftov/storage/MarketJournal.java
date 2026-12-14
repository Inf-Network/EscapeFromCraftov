package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.profile.ProfileRecord;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntConsumer;

/**
 * One writer, one redo record. Publication of the record commits the exact post-images.
 * Recovery never repeats a debit, payout or item move. A conflicting file stops recovery.
 */
final class MarketJournal {
    private final ProfileFiles files;
    private final Path market;
    private final Path pending;
    private final IntConsumer checkpoint;
    private boolean interrupted;
    private boolean marketEstablished;

    private static final class Batch extends ProfileRecord {
        public boolean profilesOnly;
        public String previous;
        public String book;
        public Map<UUID, String> before = new LinkedHashMap<>();
        public Map<UUID, String> after = new LinkedHashMap<>();
    }

    MarketJournal(ProfileFiles files, IntConsumer checkpoint) throws IOException {
        this.files = files;
        this.checkpoint = checkpoint;
        market = files.data().resolve("market.json");
        pending = files.data().resolve("market.pending");
        ProfileFiles.requireLocal(market);
        marketEstablished = !Files.notExists(market);
        if (!marketEstablished) ProfileBackups.checkMissingMarket(files.data());
        ProfileFiles.requireLocal(pending);
        if (!Files.notExists(pending)) {
            String record = Files.readString(pending);
            if (record.length() <= 65 || record.charAt(64) != '\n' || !hash(record.substring(65)).equals(record.substring(0, 64))) {
                throw new IOException("Invalid pending market checksum");
            }
            Batch batch = ProfileJson.document(record.substring(65), Batch.class);
            validateImages(batch);
            installValidated(batch);
        }
    }

    void check() throws IOException {
        if (interrupted) throw new IOException("Pending market commit requires restart");
    }

    String current() throws IOException {
        ProfileFiles.requireLocal(files.data());
        ProfileFiles.requireLocal(market);
        if (Files.notExists(market)) {
            if (marketEstablished) throw new IOException("Missing market.json during operation. Restore before trading.");
            return "";
        }
        marketEstablished = true;
        String data = Files.readString(market);
        if (data.isBlank()) throw new IOException("Empty market file");
        return data;
    }

    MarketBook read() throws IOException {
        String data = current();
        return data.isEmpty() ? new MarketBook() : MarketBook.decode(data);
    }

    void commit(String original, MarketBook book, Map<UUID, String> before, Map<UUID, Profile> parties) throws IOException {
        Batch batch = new Batch();
        batch.previous = hash(original);
        batch.book = ProfileJson.write(book);
        publish(batch, before, parties);
    }

    /** The same writer and recovery barrier cover extractions with several insurance owners. */
    void settle(Map<UUID, String> before, Map<UUID, Profile> parties) throws IOException {
        Batch batch = new Batch();
        batch.profilesOnly = true;
        publish(batch, before, parties);
    }

    private void publish(Batch batch, Map<UUID, String> before, Map<UUID, Profile> parties) throws IOException {
        before.forEach((id, json) -> batch.before.put(id, hash(json)));
        parties.forEach((id, profile) -> batch.after.put(id, ProfileJson.write(profile)));
        validateImages(batch);
        checkDisk(batch);
        String body = ProfileJson.write(batch);
        ProfileFiles.requireLocal(pending);
        if (!Files.notExists(pending)) throw new IOException("Pending market journal already exists");
        ProfileFiles.replace(pending, hash(body) + "\n" + body);
        // No later profile write may overtake a partially installed commit, even on shutdown.
        interrupted = true;
        sync(files.data());
        checkpoint.accept(0);
        installValidated(batch);
        interrupted = false;
    }

    // The batch is private and holds detached strings. Publication never changes the images,
    // but a batch read from a journal must earn the same validation again on recovery.
    private static void validateImages(Batch batch) throws IOException {
        if (batch.after.isEmpty() || !batch.before.keySet().equals(batch.after.keySet())) {
            throw new IOException("Invalid profile batch");
        }
        if (batch.profilesOnly) {
            if (batch.book != null || batch.previous != null) throw new IOException("Unexpected market data");
        } else {
            if (batch.book == null || batch.after.size() > 2) throw new IOException("Invalid market batch");
            MarketBook.decode(batch.book);
        }
        for (var entry : batch.after.entrySet()) ProfileJson.read(entry.getKey(), entry.getValue());
    }

    // The files can change during publication. Recheck every owner before the first replacement.
    private void checkDisk(Batch batch) throws IOException {
        if (!batch.profilesOnly) {
            String existing = current();
            if (!existing.equals(batch.book) && !hash(existing).equals(batch.previous)) throw new IOException("Market conflict");
        }
        for (var entry : batch.after.entrySet()) {
            UUID id = entry.getKey();
            String actual = Files.readString(files.file(id));
            if (!actual.equals(entry.getValue()) && !hash(actual).equals(batch.before.get(id))) {
                throw new IOException("Market profile conflict: " + id);
            }
        }
    }

    private void installValidated(Batch batch) throws IOException {
        checkDisk(batch);
        int step = 0;
        for (var entry : batch.after.entrySet()) {
            files.write(entry.getKey(), entry.getValue());
            checkpoint.accept(++step);
        }
        sync(files.data().resolve("players"));
        if (!batch.profilesOnly) {
            ProfileFiles.replace(market, batch.book);
            marketEstablished = true;
            sync(files.data());
            checkpoint.accept(++step);
        }
        Files.delete(pending);
        sync(files.data());
    }

    private static void sync(Path directory) throws IOException {
        try (var channel = FileChannel.open(directory)) { channel.force(true); }
    }

    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
    }
}
