package net.infnetwork.snowball.craftov.storage;

import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** Writer-only bounty changes. A collector's result and every affected mark share one redo record. */
final class BountyWrites {
    private final ProfileFiles files;
    private final MarketJournal journal;
    private final Map<UUID, WeakReference<Profile>> loaded;
    private final Map<UUID, IOException> failed;
    private record Stamp(long placed, long day) {
        Stamp(Profile p) { this(p.bounty, p.houseBountyDay); }
        void apply(Profile p) { p.bounty = placed; p.houseBountyDay = day; }
    }
    // A target may already have queued a lobby, deployment or settlement snapshot. Only
    // these two fields belong to this writer, never a new loadout, rank or account balance.
    private final Map<Profile, Stamp> stamps = new WeakHashMap<>();

    BountyWrites(ProfileFiles files, MarketJournal journal, Map<UUID, WeakReference<Profile>> loaded,
                 Map<UUID, IOException> failed) {
        this.files = files;
        this.journal = journal;
        this.loaded = loaded;
        this.failed = failed;
    }

    boolean modified(Profile p) { return stamps.containsKey(p); }
    void protect(Profile session, Profile snapshot) {
        var stamp = stamps.get(session);
        if (stamp != null) stamp.apply(snapshot);
    }

    Map<UUID, Integer> initialize(long compensation) throws IOException {
        var ranks = new HashMap<UUID, Integer>();
        try (var paths = Files.newDirectoryStream(files.data().resolve("players"), "*.json")) {
            for (var path : paths) {
                String name = path.getFileName().toString();
                try {
                    UUID id = UUID.fromString(name.substring(0, name.length() - 5));
                    if (!name.equals(id + ".json")) continue;
                    var p = files.read(id);
                    if (p == null) continue;
                    if (p.deployment != null && !p.deployment.bounties.isEmpty()) reverseLegacy(p, compensation);
                    ranks.put(id, p.rankPoints);
                } catch (IOException | IllegalArgumentException | IllegalStateException | ArithmeticException invalid) {
                    journal.check();
                    // A broken profile is not a candidate. Login still rejects it without rewriting it.
                    System.getLogger(BountyWrites.class.getName()).log(System.Logger.Level.WARNING,
                            "Skipping invalid leaderboard record " + name, invalid);
                }
            }
        }
        return Map.copyOf(ranks);
    }

    /** Old Paper saves already removed the mark. Reverse only complete, unambiguous claims
     * before attaching any participant. A missing peer leaves the original debt intact. */
    private void reverseLegacy(Profile owner, long compensation) throws IOException {
        if (!loaded.isEmpty() || owner.deployment.training) throw new IOException("Unsafe legacy bounty recovery");
        // Net earnings include other rewards and reroll costs. Only return placed money
        // covered by the amount voidRaid can actually take back, before any fee refunds.
        long remaining = owner.deployment.earned;
        if (remaining <= 0 || remaining > owner.money) throw new IOException("Unfunded legacy earnings on " + owner.uuid);
        var participants = new HashSet<UUID>();
        participants.add(owner.uuid);
        for (var claim : owner.deployment.bounties) {
            if (claim == null || claim.victim == null || !participants.add(claim.victim) || claim.placed < 0
                    || !claim.house && claim.placed == 0 || claim.house && (claim.day < 0 || claim.dayBefore >= claim.day)) {
                throw new IOException("Invalid legacy bounty on " + owner.uuid);
            }
            // Check before subtracting so even an overflowing aggregate fails closed.
            if (claim.placed > remaining) throw new IOException("Legacy bounties exceed earnings on " + owner.uuid);
            remaining -= claim.placed;
        }
        var before = new LinkedHashMap<UUID, String>();
        var after = new LinkedHashMap<UUID, Profile>();
        before.put(owner.uuid, read(owner.uuid));
        for (var claim : owner.deployment.bounties) {
            String original = read(claim.victim);
            var target = ProfileJson.read(claim.victim, original);
            if (target.bounty < 0) throw new IOException("Invalid mark on " + target.uuid);
            target.bounty = Math.addExact(target.bounty, claim.placed);
            if (claim.house && target.houseBountyDay == claim.day) target.houseBountyDay = claim.dayBefore;
            before.put(target.uuid, original);
            after.put(target.uuid, target);
        }
        owner.deployment.bounties.clear();
        RaidRecovery.voidRaid(owner, compensation);
        after.put(owner.uuid, owner);
        journal.settle(before, after);
    }

    private String read(UUID id) throws IOException {
        if (failed.containsKey(id)) throw new IOException("Unsaved bounty participant: " + id);
        return Files.readString(files.file(id));
    }

    @Nullable String place(Profile payer, Profile target, long step, Object monitor) throws IOException {
        UUID from = payer.uuid, to = target.uuid;
        if (from.equals(to)) return "不能悬赏自己。";
        if (step <= 0) return "悬赏金额无效。";
        var first = loaded.get(from);
        var second = loaded.get(to);
        if (first == null || second == null || !first.refersTo(payer) || !second.refersTo(target)) return "玩家已离线，请刷新。";
        String left = read(from), right = read(to);
        Profile debit = ProfileJson.read(from, left), mark = ProfileJson.read(to, right);
        if (debit.activeRaid != null || debit.deployment != null) return "请先回到大厅。";
        if (debit.money < step) return "块币不足。";
        if (mark.bounty < 0 || mark.bounty > Long.MAX_VALUE - step) return "悬赏金额超出范围。";
        debit.money -= step;
        mark.bounty += step;
        journal.settle(Map.of(from, left, to, right), Map.of(from, debit, to, mark));
        synchronized (monitor) {
            // Lobby edits are frozen until completion. The target can still earn raid progress.
            payer.money = debit.money;
            loaded.put(from, new WeakReference<>(payer));
            publish(to, mark);
        }
        return null;
    }

    void stage(UUID collector, Map<UUID, BountyDebit> debits, Map<UUID, String> before,
               Map<UUID, Profile> after) throws IOException {
        for (var entry : debits.entrySet()) {
            UUID id = entry.getKey();
            if (id.equals(collector)) throw new IOException("Self bounty");
            Profile target = after.get(id);
            if (target == null) {
                String original = read(id);
                before.put(id, original);
                target = ProfileJson.read(id, original);
                after.put(id, target);
            }
            var debit = entry.getValue();
            if (target.bounty < debit.placed() || debit.houseDay() >= 0 && target.houseBountyDay == debit.houseDay()) {
                throw new IOException("Stale bounty on " + id);
            }
            target.bounty -= debit.placed();
            if (debit.houseDay() >= 0) target.houseBountyDay = Math.max(target.houseBountyDay, debit.houseDay());
        }
    }

    void publish(UUID id, Profile committed) {
        var owner = loaded.get(id);
        Profile live = owner == null ? null : owner.get();
        if (live == null) return;
        var stamp = new Stamp(committed);
        stamps.put(live, stamp);
        stamp.apply(live);
    }
}
