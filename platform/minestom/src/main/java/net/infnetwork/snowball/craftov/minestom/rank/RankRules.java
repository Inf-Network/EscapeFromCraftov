package net.infnetwork.snowball.craftov.minestom.rank;

import net.infnetwork.snowball.craftov.minestom.rewards.SeasonPass;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;

/** Account XP and ranked points for one raider, using the Paper rules and the bundled tuning. */
public final class RankRules {
    public static final int MAX_LEVEL = 60;
    private static final int[] THRESHOLDS = {0, 1100, 1250, 1400, 1550, 1700, 1850};
    private static final String[] NAMES = {"青铜", "白银", "黄金", "铂金", "钻石", "大师", "传奇"};
    public static final RankRules INSTANCE = new RankRules();

    private record Tier(String name, int shift, double multiplier) {}
    private final Map<String, Tier> tiers = new HashMap<>();
    private final int minLevel;
    private final double extractXp;
    private final long minGear;

    private RankRules() {
        try (var input = RankRules.class.getResourceAsStream("/content/config.yml")) {
            if (input == null) throw new IllegalStateException("Missing /content/config.yml");
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            Map<?, ?> data = new Yaml(new SafeConstructor(options)).load(input);
            Map<?, ?> rank = (Map<?, ?>) data.get("rank");
            minLevel = ((Number) rank.get("min-level")).intValue();
            extractXp = ((Number) rank.get("extract-xp")).doubleValue();
            minGear = ((Number) rank.get("extract-xp-min-gear")).longValue();
            ((Map<?, ?>) data.get("tiers")).forEach((id, raw) -> {
                var tier = (Map<?, ?>) raw;
                tiers.put(id.toString(), new Tier(tier.get("name").toString(), ((Number) tier.get("loot-shift")).intValue(),
                        ((Number) tier.get("xp")).doubleValue()));
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public int minLevel() { return minLevel; }

    public static String division(int points) {
        int index = 0;
        while (index + 1 < THRESHOLDS.length && points >= THRESHOLDS[index + 1]) index++;
        if (index == THRESHOLDS.length - 1) return NAMES[index];
        int span = THRESHOLDS[index + 1] - THRESHOLDS[index];
        return NAMES[index] + " " + (3 - (Math.max(0, points) - THRESHOLDS[index]) * 3 / span);
    }

    public static long nextLevel(int level) {
        return Math.round(800 * Math.pow(level, 1.25));
    }

    public enum Outcome { EXTRACTED, DEAD, MISSING }

    /** Only confirmed credits from this deployment count. Profit may be negative. */
    public record Result(Outcome outcome, boolean ranked, String tier, long gear, long profit, long lost,
                         int kills, int aiKills) {}

    public record Score(String tier, int delta, long xp) {}

    public Score score(int points, Result result) {
        Tier tier = tiers.get(result.tier());
        if (tier == null) throw new IllegalArgumentException("Unknown tier " + result.tier());
        long profit = result.profit();
        int delta;
        double base;
        if (result.outcome() == Outcome.EXTRACTED) {
            double fraction = minGear <= 0 ? 1 : Math.min(1, result.gear() / (double) minGear);
            base = extractXp * fraction + Math.max(0, profit) / 800.0;
            int gain = (int) Math.min(45, Math.max(0, profit) / 6000) + result.kills() * 6 + Math.min(10, result.aiKills());
            // Scale gains only. Extracting at a loss costs at most 20 before bronze protection.
            delta = (int) Math.round(gain * (1 + 0.25 * tier.shift())) + (int) Math.max(-20, Math.min(0, profit / 6000));
        } else {
            base = 40;
            delta = Math.min(0, result.kills() * 5 - 22 - (int) Math.min(30, result.lost() / 20000));
        }
        if (delta < 0 && points < THRESHOLDS[1]) delta /= 2;
        long xp = result.outcome() == Outcome.MISSING ? 0
                : Math.round((base + result.kills() * 60.0 + result.aiKills() * 20.0) * tier.multiplier());
        return new Score(tier.name() + (result.ranked() ? " · 排位" : ""),
                result.ranked() ? Math.max(-points, delta) : 0, xp);
    }

    /** Called only during settlement. All rewards belong in the very same profile write. */
    public void apply(Profile profile, Score score) {
        profile.rankPoints = Math.addExact(profile.rankPoints, score.delta());
        grantXp(profile, score.xp());
    }

    /** Contracts may level a player before settlement. Include that reward in the void ledger. */
    public void grantXp(Profile profile, long xp) {
        if (xp <= 0) return;
        SeasonPass.sync(profile);
        profile.seasonXp = Math.addExact(profile.seasonXp, xp);
        profile.xp = Math.addExact(profile.xp, xp);
        while (profile.level < MAX_LEVEL && profile.xp >= nextLevel(profile.level)) {
            profile.xp -= nextLevel(profile.level);
            profile.level++;
            long reward = 5000L * profile.level;
            profile.money = Math.addExact(profile.money, reward);
            profile.earnedInRaid(reward);
        }
    }
}
