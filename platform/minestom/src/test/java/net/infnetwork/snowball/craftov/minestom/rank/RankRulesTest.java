package net.infnetwork.snowball.craftov.minestom.rank;

import net.infnetwork.snowball.craftov.minestom.rank.RankRules.Result;
import net.infnetwork.snowball.craftov.minestom.rank.RankRules.Score;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import static net.infnetwork.snowball.craftov.minestom.rank.RankRules.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

final class RankRulesTest {
    private final RankRules rules = RankRules.INSTANCE;

    @Test void divisionsAndEntry() {
        assertEquals(3, rules.minLevel());
        assertEquals("青铜 3", RankRules.division(0));
        assertEquals("青铜 1", RankRules.division(1099));
        assertEquals("白银 3", RankRules.division(1100));
        assertEquals("白银 2", RankRules.division(1150));
        assertEquals("大师 1", RankRules.division(1849));
        assertEquals("传奇", RankRules.division(1850));
    }

    @Test void extractionScalesByGearProfitKillsAndDifficulty() {
        assertEquals(new Score("常规 · 排位", 0, 0), rules.score(1000,
                new Result(EXTRACTED, true, "NORMAL", 0, 0, 0, 0, 0)));
        assertEquals(new Score("常规", 0, 150), rules.score(1000,
                new Result(EXTRACTED, false, "NORMAL", 7500, 60000, 0, 0, 0)));
        assertEquals(new Score("机密 · 排位", 10, 356), rules.score(1100,
                new Result(EXTRACTED, true, "CONFIDENTIAL", 20000, 6000, 0, 1, 1)));
        assertEquals(new Score("绝密 · 排位", 92, 3696), rules.score(1200,
                new Result(EXTRACTED, true, "SECRET", 15000, 1_000_000, 0, 1, 11)));
    }

    @Test void lossIsUnscaledAndBronzeProtectionRoundsTowardsZero() {
        var loss = new Result(EXTRACTED, true, "SECRET", 15000, -600000, 0, 0, 0);
        assertEquals(-20, rules.score(1100, loss).delta());
        assertEquals(-10, rules.score(1099, loss).delta());
        var death = new Result(DEAD, true, "NORMAL", 50000, 0, 20000, 0, 0);
        assertEquals(-23, rules.score(1100, death).delta());
        assertEquals(-11, rules.score(1099, death).delta());
        assertEquals(-1, rules.score(1, death).delta());
        assertEquals(new Score("常规 · 排位", 0, 400), rules.score(1100,
                new Result(DEAD, true, "NORMAL", 0, 0, 0, 6, 0)));
        assertEquals(new Score("机密 · 排位", -47, 0), rules.score(1500,
                new Result(MISSING, true, "CONFIDENTIAL", 0, 0, 999999, 1, 3)));
    }

    @Test void levelRewardsSeasonRolloverAndMaxLevel() {
        var p = new Profile();
        p.seasonId = "old";
        p.seasonXp = 999;
        p.seasonClaimed.add(1);
        assertEquals(800, RankRules.nextLevel(1));
        long xp = 800 + RankRules.nextLevel(2) + 17;
        rules.apply(p, new Score("常规", 0, xp));
        assertEquals(3, p.level);
        assertEquals(17, p.xp);
        assertEquals(25000, p.money);
        assertEquals("S1", p.seasonId);
        assertEquals(xp, p.seasonXp);
        assertTrue(p.seasonClaimed.isEmpty());
        p.level = 60;
        p.seasonClaimed.add(1);
        rules.apply(p, new Score("常规", 0, 200000));
        assertEquals(60, p.level);
        assertEquals(200017, p.xp);
        assertEquals(25000, p.money);
        assertEquals(xp + 200000, p.seasonXp);
        assertTrue(p.seasonClaimed.contains(1));
    }
}
