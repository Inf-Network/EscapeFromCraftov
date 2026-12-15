package net.infnetwork.snowball.craftov.storage;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.core.luck.LuckRules;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
final class ProfileStoreTest {
    @TempDir Path root;
    private final UUID id = UUID.randomUUID();

    private Path path() {
        return root.resolve("minestom-data/players/" + id + ".json");
    }

    private ProfileStore open() throws IOException {
        return ProfileStore.open(root, 1234);
    }

    @Test
    void interruptedCloseUsesTheOriginalDeadlineAndKeepsTheReceiptAfterDelivery() throws Exception {
        try (var store = open()) {
            var p = store.load(id, "Owner").join();
            var result = new Profile.InsuranceResult();
            result.raid = "closed";
            result.eligible = 3;
            result.rolled = 2;
            p.insuranceResults.add(result);
            var claim = new Profile.Claim(new ItemRecord("pack_1", 1), 45678);
            claim.waitingFor = "closed";
            p.claims.add(claim);
            store.save(p).join();
        }
        try (var store = open()) {
            var p = store.load(id, "Owner").join();
            assertEquals(1, p.insuranceResults.getFirst().returned);
            assertNull(p.claims.getFirst().waitingFor);
            assertEquals(45678, p.claims.getFirst().readyAt);
            p.mailbox.add(p.claims.removeFirst().item);
            store.save(p).join();
            store.closeClaims(id, "closed", 99999).join();
            p.money += 90000; // Uncommitted lobby state must stay out of the acknowledgement.
            store.acknowledgeInsurance(id, "closed", this).join();
            store.acknowledgeInsurance(id, "closed", this).join();
            var saved = ProfileJson.read(id, Files.readString(path()));
            assertEquals(0, saved.money);
            assertTrue(saved.insuranceResults.getFirst().announced);
            assertEquals(1, saved.insuranceResults.getFirst().returned);
            assertEquals(1, saved.mailbox.size());
            assertTrue(saved.claims.isEmpty());
        }
    }

    @Test
    void restartClosesEveryPendingReceiptOnceAfterEarlierFinalResults() throws Exception {
        try (var store = open()) {
            var p = store.load(id, "Owner").join();
            for (String raid : List.of("A", "B", "C")) {
                var result = new Profile.InsuranceResult();
                result.raid = raid;
                result.eligible = 1;
                p.insuranceResults.add(result);
            }
            p.closeInsurance("B", 123L);
            store.save(p).join();
        }
        for (int i = 0; i < 2; i++) {
            try (var store = open()) {
                var p = store.load(id, "Owner").join();
                assertEquals(List.of("B", "A", "C"), p.insuranceResults.stream().map(r -> r.raid).toList());
                assertTrue(p.insuranceResults.stream().allMatch(r -> r.returned == 0 && !r.announced));
            }
        }
    }

    @Test
    void restartBeforeRetryKeepsReservedOrderAndOriginalFallbackDeadline() throws Exception {
        try (var store = open()) {
            var p = store.load(id, "Owner").join();
            // Older files have no reservation field. B lost first, but A closed first.
            for (String raid : List.of("B", "A", "old")) {
                var result = new Profile.InsuranceResult();
                result.raid = raid;
                result.eligible = 1;
                result.rolled = 1;
                p.insuranceResults.add(result);
            }
            p.insuranceResults.getLast().returned = 1;
            var claim = new Profile.Claim(new ItemRecord("pack_1", 1), 12345);
            claim.waitingFor = "A";
            p.claims.add(claim);
            store.save(p).join();
            assertFalse(Files.readString(path()).contains("positionReserved"));
            store.closeClaims(id, "B", 99999, new LuckRules(Map.of()), this, List.of("A")).join();
            var pending = ProfileJson.read(id, Files.readString(path()));
            assertEquals(List.of("old", "A", "B"), pending.insuranceResults.stream().map(r -> r.raid).toList());
            assertEquals(-1, pending.insuranceResults.get(1).returned);
            assertEquals("A", pending.claims.getFirst().waitingFor);
            assertEquals(12345, pending.claims.getFirst().readyAt);
            assertTrue(pending.mailbox.isEmpty());
        }
        try (var store = open()) {
            var p = store.load(id, "Owner").join();
            assertEquals(List.of("old", "A", "B"), p.insuranceResults.stream().map(r -> r.raid).toList());
            assertEquals(1, p.insuranceResults.get(1).returned);
            assertEquals(0, p.insuranceResults.getLast().returned);
            assertNull(p.claims.getFirst().waitingFor);
            assertEquals(12345, p.claims.getFirst().readyAt);
            assertFalse(Files.readString(path()).contains("positionReserved"));
        }
    }

    @Test
    void closingAnOldClaimNeverWritesUncommittedActivity() throws Exception {
        try (var store = open()) {
            var profile = store.load(id, "Test").join();
            var claim = new Profile.Claim(new ItemRecord("pack_1", 1), 1);
            claim.waitingFor = "old";
            profile.claims.add(claim);
            profile.money = 80000;
            RaidRecovery.begin(profile, "current", "rustport", "NORMAL", false, 1000, 0);
            store.save(profile).join();
            // Simulate the mutable object between applying a new result and committing its file.
            profile.leaveRaid();
            profile.money += 90000;
            store.closeClaims(id, "old", 45678).join();
            var stored = ProfileJson.read(id, Files.readString(path()));
            assertEquals(79000, stored.money);
            assertEquals("current", stored.activeRaid);
            assertNull(stored.claims.getFirst().waitingFor);
            assertEquals(45678, stored.claims.getFirst().readyAt);
        }
    }

    @Test
    void queuedReconnectSaveReplaysDeadlineWithNoLuckRecord() throws Exception {
        try (var store = open()) {
            var profile = store.load(id, "Test").join();
            var old = new Profile.Claim(new ItemRecord("pack_1", 1), 1);
            old.waitingFor = "old";
            var other = new Profile.Claim(new ItemRecord("pack_1", 1), 2);
            other.waitingFor = "other";
            profile.claims.addAll(List.of(old, other));
            store.save(profile).join();
            var joining = store.load(id, "Test").join();
            var monitor = new Object();
            CompletableFuture<Void> close, save;
            synchronized (monitor) {
                close = store.closeClaims(id, "old", 45678, new LuckRules(Map.of()), monitor);
                // Capture an immutable save before the writer can merge the closing revision.
                joining.money = 12345;
                save = store.save(joining);
            }
            close.join();
            save.join();
            store.closeClaims(id, "old", 99999).join();
            for (var p : List.of(joining, ProfileJson.read(id, Files.readString(path())))) {
                assertNull(p.claims.getFirst().waitingFor);
                assertEquals(45678, p.claims.getFirst().readyAt);
                assertEquals("other", p.claims.getLast().waitingFor);
                assertEquals(2, p.claims.getLast().readyAt);
                assertEquals(12345, p.money);
            }
        }
    }

    @Test
    void initialGrantOnlyRunsForMissingFiles() throws Exception {
        try (ProfileStore store = open()) {
            Files.writeString(path(), """
                    {"uuid":"%s", "money":45001, "loadout":{"0":{"id":"pack","custom":42}}}
                    """.formatted(id));
            Profile legacy = store.load(id, "Legacy", p -> fail("Existing profile")).join();
            assertEquals(45001, legacy.money);
            assertEquals("pack", legacy.loadout.get(0).id);
            UUID fresh = UUID.randomUUID();
            store.load(fresh, "New", p -> p.money = 150000).join();
            assertEquals(150000, store.load(fresh, "New", p -> fail("Second grant")).join().money);
        }
    }

    @Test
    void reconnectSeesLiveRaidButNextRunPersistsRecoveryBeforeLogin() throws Exception {
        try (ProfileStore store = open()) {
            Files.writeString(path(), """
                    {"uuid":"%s", "money":10000, "future":true,
                     "loadout":{"3":{"id":"bag","contents":[{"id":"rare","color":"blue"}]}},
                     "secure":[{"id":"key", "futureField":[4,5]}]}
                    """.formatted(id));
            Profile first = store.load(id, "玩家").join();
            RaidRecovery.begin(first, "r1:123", "地图", "普通", false, 150, 20);
            store.save(first).join();
            first.loadout.clear();
            first.secure.clear();
            first.money -= 50;
            first.earnedInRaid(-50);
            store.save(first);
            Profile live = store.load(id, "玩家").join();
            assertEquals("r1:123", live.activeRaid);
            assertEquals(9780, live.money);
            assertTrue(live.mail.isEmpty());
            // Leave the durable deployment in place, as a process crash would.
        }
        String mailId;
        try (ProfileStore restarted = open()) {
            Profile p = restarted.load(id, "玩家").join();
            assertNull(p.activeRaid);
            assertNull(p.deployment);
            assertEquals(10000, p.money);
            assertEquals(1, p.mail.size());
            assertEquals(1234, p.mail.getFirst().money);
            assertEquals("rare", p.loadout.get(3).contents.getFirst().id);
            assertEquals("key", p.secure.getFirst().id);
            mailId = p.mail.getFirst().id;
            JsonObject disk = JsonParser.parseString(Files.readString(path())).getAsJsonObject();
            assertFalse(disk.has("activeRaid"));
            assertFalse(disk.has("deployment"));
            assertTrue(disk.get("future").getAsBoolean());
            assertEquals("blue", disk.getAsJsonObject("loadout").getAsJsonObject("3").getAsJsonArray("contents")
                    .get(0).getAsJsonObject().get("color").getAsString());
            assertEquals("[4,5]", disk.getAsJsonArray("secure").get(0).getAsJsonObject().get("futureField").toString());
        }
        try (ProfileStore again = open()) {
            Profile p = again.load(id, "改名").join();
            assertEquals("改名", p.name);
            assertEquals(10000, p.money);
            assertEquals(1, p.mail.size());
            assertEquals(mailId, p.mail.getFirst().id);
        }
    }

    @Test
    void settledAndTrainingRaidsCannotReceiveCompensation() throws Exception {
        UUID trainee = UUID.randomUUID();
        try (ProfileStore store = open()) {
            Profile settled = store.load(id, "same").join();
            settled.money = 200;
            RaidRecovery.begin(settled, "r", "m", "t", false, 50, 5);
            store.save(settled);
            settled.leaveRaid();
            store.save(settled);
            Profile training = store.load(trainee, "same").join();
            training.loadout.put(0, new ItemRecord("bag", 1));
            RaidRecovery.begin(training, "r", "m", "t", true, 50, 5);
            training.loadout.clear();
            store.save(training);
        }
        try (ProfileStore store = open()) {
            Profile settled = store.load(id, "same").join();
            assertEquals(145, settled.money);
            assertTrue(settled.mail.isEmpty());
            Profile training = store.load(trainee, "same").join();
            assertEquals(0, training.money);
            assertTrue(training.mail.isEmpty());
            assertNull(training.activeRaid);
            assertEquals("bag", training.loadout.get(0).id);
        }
    }

    @Test
    void snapshotsAreOrderedEvenAcrossLogoutAndClose() throws Exception {
        ProfileStore store = open();
        CompletableFuture<Void> last;
        try (store) {
            Profile p = store.load(id, "Ada").join();
            p.stash.add(new ItemRecord("a", 1));
            for (int i = 1; i <= 20; i++) {
                p.stash.getFirst().amount = i;
                store.save(p);
            }
            p.stash.clear();
            store.flush().join();
            Profile newer = store.load(id, "Ada").join();
            assertEquals(20, newer.stash.getFirst().amount);
            assertThrows(CompletionException.class, () -> store.save(p).join());
            newer.money = 32;
            last = store.save(newer);
            newer.money = 88;
        }
        assertTrue(last.isDone());
        last.join();
        assertThrows(CompletionException.class, () -> store.load(id, "Ada").join());
        try (ProfileStore store2 = open()) {
            assertEquals(32, store2.load(id, "Ada").join().money);
        }
        try (var files = Files.list(path().getParent())) {
            assertEquals(List.of(path()), files.toList());
        }
    }

    @Test
    void malformedFilesAndUnresolvedJournalsCannotBeOverwritten() throws Exception {
        try (ProfileStore store = open()) {
            for (String data : List.of("{", "null", "{}", "{\"uuid\":\"" + UUID.randomUUID() + "\"}",
                    "{\"uuid\":\"" + id + "\",\"activeRaid\":\"x\",\"deployment\":{\"raid\":\"y\"}}")) {
                Files.writeString(path(), data);
                assertThrows(CompletionException.class, () -> store.load(id, "player").join());
                assertThrows(CompletionException.class, () -> store.save(new Profile(id, "player")).join());
                assertEquals(data, Files.readString(path()));
            }
            Files.delete(path());
            Files.writeString(Path.of(path() + ".unsaved"), "pending");
            assertThrows(CompletionException.class, () -> store.load(id, "player").join());
            assertFalse(Files.exists(path()));
        }
    }

    @Test
    void failedWritesSurfaceUntilRetriedAndKeepThePreviousSave() throws Exception {
        try (ProfileStore store = open()) {
            Profile p = store.load(id, "player").join();
            store.save(p).join();
            String before = Files.readString(path());
            Path journal = Files.createFile(Path.of(path() + ".unsaved"));
            p.money = 44;
            assertThrows(CompletionException.class, () -> store.save(p).join());
            assertThrows(CompletionException.class, () -> store.flush().join());
            assertThrows(CompletionException.class, () -> store.load(id, "player").join());
            assertEquals(before, Files.readString(path()));
            Files.delete(journal);
            store.save(p).join();
            store.flush().join();
            assertEquals(44, store.load(id, "player").join().money);
        }
    }

    @Test
    void failedRenameCleansTempAndCloseReportsPendingWrites() throws Exception {
        ProfileStore store = open();
        try {
            Profile p = store.load(id, "player").join();
            Files.createDirectory(path());
            assertThrows(CompletionException.class, () -> store.save(p).join());
            try (var files = Files.list(path().getParent())) {
                assertEquals(List.of(path()), files.toList());
            }
        } finally {
            assertThrows(IOException.class, store::close);
        }
    }

    @Test
    void noSharedWritersOrLinkedPlayerDirectories() throws Exception {
        Path other = Files.createDirectory(root.resolve("other"));
        try (ProfileStore store = open()) {
            assertThrows(IOException.class, this::open);
            Files.createSymbolicLink(path(), other.resolve("foreign.json"));
            assertThrows(CompletionException.class, () -> store.load(id, "player").join());
            Files.delete(path());
        }
        Files.delete(path().getParent());
        Files.createSymbolicLink(path().getParent(), other);
        assertThrows(IOException.class, this::open);
        try (var files = Files.list(other)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void unsafeRecoveryLeavesOriginalBytesAndDoesNotConsumeFirstLoad() throws Exception {
        try (ProfileStore store = open()) {
            for (String fields : List.of("\"entryFee\":5.2", "\"premium\":18446744073709551617",
                    "\"loadout\":{\"7\":{\"id\":\"a\"},\"7\":{\"id\":\"b\"}}",
                    "\"training\":true,\"entryFee\":1", "\"training\":true,\"premium\":1",
                    "\"earned\":100,\"bounties\":[{\"victim\":\"" + UUID.randomUUID() + "\",\"placed\":100}]")) {
                String raw = """
                        {"uuid":"%s", "money":600, "activeRaid":"r", "future":null,
                         "deployment":{"raid":"r", %s}}
                        """.formatted(id, fields);
                Files.writeString(path(), raw);
                assertThrows(CompletionException.class, () -> store.load(id, "player").join(), fields);
                assertArrayEquals(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8), Files.readAllBytes(path()));
            }
            Files.writeString(path(), """
                    {"uuid":"%s", "money":600, "activeRaid":"r", "claims":[null,{}],
                     "deployment":{"raid":"r","entryFee":40,"bounties":[]}}
                    """.formatted(id));
            Profile repaired = store.load(id, "player").join();
            assertEquals(640, repaired.money);
            assertEquals(1, repaired.mail.size());
            assertNull(repaired.deployment);
            assertTrue(repaired.claims.isEmpty());
        }
    }
}
