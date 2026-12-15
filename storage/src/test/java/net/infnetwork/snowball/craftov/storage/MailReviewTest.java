package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Recovery replays an ownership hold only; attachments and currency must never be replayed. */
final class MailReviewTest {
    @TempDir Path root;
    private final UUID player = UUID.randomUUID();
    private final String uid = UUID.randomUUID().toString();
    private final MailReview review = new MailReview(player, "legacy", uid);

    private Profile owner() {
        var p = new Profile(player, "Recipient");
        p.money = 5000;
        var mail = new Profile.Mail();
        mail.id = review.id();
        mail.money = 100;
        var pack = new ItemRecord("pack_1", 1);
        var nested = new ItemRecord("screws", 1);
        nested.uid = uid;
        pack.contents = List.of(nested);
        mail.items.add(pack);
        p.mail.add(mail);
        return p;
    }

    @Test void startupReplaysAConflictBeforeServingOrTakingABackup() throws Exception {
        try (var files = new ProfileFiles(root)) {
            files.write(player, ProfileJson.write(owner()));
            review.prepare(files);
            assertEquals(review, MailReview.read(files));
            assertThrows(IOException.class, () -> ProfileSnapshot.capture(files.data()));
        }
        try (var store = ProfileStore.open(root, 0)) {
            var p = store.load(player, "Recipient").join();
            assertEquals(uid, p.mail.getFirst().escrowReviewUid);
            assertFalse(p.mail.getFirst().claimed);
            assertEquals(5000, p.money);
            assertTrue(p.stash.isEmpty());
            assertFalse(Files.exists(root.resolve("minestom-data").resolve(MailReview.FILE)));
            try (var snapshot = store.snapshot().join()) { assertNotNull(snapshot); }
        }
    }

    @Test void interruptedCleanupIsIdempotent() throws Exception {
        try (var files = new ProfileFiles(root)) {
            var p = owner();
            review.accept(p);
            files.write(player, ProfileJson.write(p));
            var before = Files.readAllBytes(files.file(player));
            review.prepare(files);
            review.recover(files);
            assertArrayEquals(before, Files.readAllBytes(files.file(player)));
            assertNull(MailReview.read(files));
        }
    }

    @Test void corruptJournalOrDifferentAttachmentMustNotRewriteThePlayer() throws Exception {
        Path marker, profile;
        byte[] before;
        try (var files = new ProfileFiles(root)) {
            var p = owner();
            p.mail.getFirst().items.getFirst().contents.getFirst().uid = UUID.randomUUID().toString();
            files.write(player, ProfileJson.write(p));
            profile = files.file(player);
            before = Files.readAllBytes(profile);
            review.prepare(files);
            marker = files.data().resolve(MailReview.FILE);
        }
        assertThrows(IOException.class, () -> ProfileStore.open(root, 0));
        assertArrayEquals(before, Files.readAllBytes(profile));
        assertTrue(Files.exists(marker));
        Files.writeString(marker, "truncated");
        assertThrows(IOException.class, () -> ProfileStore.open(root, 0));
        assertArrayEquals(before, Files.readAllBytes(profile));
        assertEquals("truncated", Files.readString(marker));
    }
}
