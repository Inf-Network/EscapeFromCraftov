package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Consumer;

/** A pending hold can be replayed without granting anything from the interrupted claim. */
record MailReview(UUID owner, String id, String uid) implements Consumer<Profile> {
    static final String FILE = "mail-review.pending";

    @Override public void accept(Profile profile) {
        for (var mail : profile.mail) {
            if (!mail.claimed && id.equals(mail.id)) {
                mail.escrowReviewUid = uid;
                return;
            }
        }
    }

    private static Path path(ProfileFiles files) throws IOException {
        ProfileFiles.requireLocal(files.data());
        var path = files.data().resolve(FILE);
        ProfileFiles.requireLocal(path);
        return path;
    }

    static @Nullable MailReview read(ProfileFiles files) throws IOException {
        Path path = path(files);
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        String text = Files.readString(path);
        if (text.length() <= 65 || text.charAt(64) != '\n' || !MarketJournal.hash(text.substring(65)).equals(text.substring(0, 64))) {
            throw new IOException("Invalid mail review checksum");
        }
        String[] fields = text.substring(65).split("\n", 3);
        if (fields.length != 3 || fields[2].isBlank()) throw new IOException("Invalid mail review");
        try {
            return new MailReview(UUID.fromString(fields[0]), fields[2], UUID.fromString(fields[1]).toString());
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid mail review identity", e);
        }
    }

    void prepare(ProfileFiles files) throws IOException {
        Path path = path(files);
        if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Outstanding mail review");
        String body = owner + "\n" + uid + "\n" + id;
        ProfileFiles.replace(path, MarketJournal.hash(body) + "\n" + body);
        MarketJournal.sync(files.data());
    }

    private boolean contains(Iterable<ItemRecord> items) {
        for (var item : items) {
            if (item != null && (uid.equals(item.uid) || item.hasContents() && contains(item.contents))) return true;
        }
        return false;
    }

    /** Only the original unread letter can be amended. Money, inventory and the market stay untouched. */
    void recover(ProfileFiles files) throws IOException {
        var profile = files.read(owner);
        if (profile == null) throw new IOException("Missing mail review owner");
        var matches = profile.mail.stream().filter(m -> id.equals(m.id)).toList();
        if (matches.size() != 1) throw new IOException("Missing or duplicated mail review target");
        var letter = matches.getFirst();
        if (letter.claimed || letter.items == null || !contains(letter.items)
                || letter.escrowReviewUid != null && !uid.equals(letter.escrowReviewUid)) {
            throw new IOException("Mail review target changed");
        }
        if (letter.escrowReviewUid == null) {
            accept(profile);
            files.write(owner, ProfileJson.write(profile));
        }
        finish(files);
    }

    void finish(ProfileFiles files) throws IOException {
        MarketJournal.sync(files.data().resolve("players"));
        var prior = read(files);
        if (prior != null && !equals(prior)) throw new IOException("Mail review changed during commit");
        Files.deleteIfExists(path(files));
        MarketJournal.sync(files.data());
    }
}
