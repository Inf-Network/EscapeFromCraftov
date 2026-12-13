package net.infnetwork.snowball.craftov.minestom.rank;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.profile.Profile;

import java.util.ArrayList;

/** One player's final result. No account writes or client notifications happen here. */
public record RaidProgress(String map, String outcome, boolean ranked, boolean missing, int seconds) {
    public static final int HISTORY = 20;

    public void settle(Profile p, Profile.Deployment deployment, Cargo.Haul haul, boolean extracted) {
        int kills = count(deployment, "kills");
        int guards = count(deployment, "ai_kills");
        var kind = extracted ? RankRules.Outcome.EXTRACTED : missing ? RankRules.Outcome.MISSING : RankRules.Outcome.DEAD;
        var result = new RankRules.Result(kind, ranked, deployment.tier, haul.gear(), haul.profit(), haul.lost(), kills, guards);
        var score = RankRules.INSTANCE.score(p.rankPoints, result);
        long balance = p.money;
        RankRules.INSTANCE.apply(p, score);
        // Credits already reached stats through statInRaid. A missing player still has a report,
        // but as on Paper these kills do not enter their lifetime totals.
        if (missing) {
            undo(p, "kills", kills);
            undo(p, "ai_kills", guards);
        }
        var report = new Profile.RaidReport();
        report.time = System.currentTimeMillis();
        report.map = map;
        report.tier = score.tier();
        report.outcome = outcome;
        report.seconds = seconds;
        report.kills = kills;
        report.aiKills = guards;
        report.extractedValue = Math.max(0, haul.profit());
        if (extracted) {
            report.profit = haul.profit();
            // PaperDefaults infers these two guide steps from an extraction report on load.
            // Record them with the result so the first restart does not change the profile.
            p.tutorialMask |= (1 << 3) | (1 << 4);
        }
        if (p.money > balance) report.levelReward = p.money - balance;
        report.lostValue = haul.lost();
        report.xp = score.xp();
        report.rankDelta = score.delta();
        var recent = new ArrayList<Profile.RaidReport>(HISTORY);
        recent.add(report);
        for (var old : p.reports) {
            if (recent.size() == HISTORY) break;
            if (old != null) recent.add(old);
        }
        p.reports = recent;
    }

    private static int count(Profile.Deployment deployment, String key) {
        return Math.toIntExact(deployment.stats.getOrDefault(key, 0L));
    }

    private static void undo(Profile p, String key, int amount) {
        if (amount > 0) p.stats.computeIfPresent(key, (k, v) -> v == amount ? null : v - amount);
    }
}
