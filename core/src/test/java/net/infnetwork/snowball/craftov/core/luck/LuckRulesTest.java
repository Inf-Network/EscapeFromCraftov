package net.infnetwork.snowball.craftov.core.luck;

import net.infnetwork.snowball.craftov.profile.Profile.Luck;
import net.infnetwork.snowball.craftov.profile.Profile.PendingLuck;
import net.infnetwork.snowball.craftov.profile.Profile.LuckRaid;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class LuckRulesTest {
    private static final long NOW = 1_800_000_000_000L;
    private final LuckRules rules = new LuckRules(Map.of());
    private final Luck luck = new Luck();

    private LuckRaid line(String key, String tier, long net) {
        var line = new LuckRaid();
        line.time = NOW;
        line.raid = key;
        line.tier = tier;
        line.net = net;
        return line;
    }

    @Test void partialRevocationWaitsForTheFinalLossAndDoesNotSpendAnUnrelatedWindow() {
        var first = line("first", "NORMAL", -100000);
        first.pending = new PendingLuck();
        first.pending.beforeInsurance = -360000;
        first.pending.returns.putAll(Map.of("a", 180000L, "b", 80000L));
        luck.raids.add(first);
        rules.recovered(luck, first, Set.of("a"), Set.of(), NOW);
        assertEquals(-280000, first.net);
        assertEquals(0, rules.lossScore(luck, NOW));
        assertEquals(0, luck.boostRaids);
        rules.finish(luck, line("second", "NORMAL", -220000), 0, 0, 0, false, List.of(), Set.of());
        assertEquals(3, luck.boostRaids);
        assertFalse(first.compensated);
        luck.boostRaids = 0;
        assertTrue(rules.close(luck, first, NOW));
        assertEquals(3, luck.boostRaids);
        assertTrue(first.compensated);
        luck.boostRaids = 0;
        assertFalse(rules.close(luck, first, NOW));
        assertEquals(0, rules.lossScore(luck, NOW));
        assertEquals(0, luck.boostRaids);
    }

    @Test void deferredWageUsesRevisedLossExactlyOnceAtClose() {
        var raid = line("r", "NORMAL", -35200);
        raid.pending = new PendingLuck();
        raid.pending.beforeInsurance = -255200;
        raid.pending.returns.put("gear", 220000L);
        rules.finish(luck, raid, 0, 240, 3, false, List.of(), Set.of());
        assertEquals(0, luck.quota);
        assertTrue(raid.pending.wageDue);
        rules.recovered(luck, raid, Set.of("gear"), Set.of(), NOW);
        assertEquals(-255200, raid.net);
        assertEquals(0, luck.quota);
        assertTrue(rules.close(luck, raid, NOW));
        long pay = rules.income("NORMAL", 0, 240, 3, rules.multiplier(luck));
        assertEquals(pay, luck.quota);
        assertFalse(rules.close(luck, raid, NOW));
        assertEquals(pay, luck.quota);
        raid.net = -35200;
        assertNotEquals(pay, rules.income("NORMAL", 0, 240, 3, rules.multiplier(luck)));
    }

    @Test void hardAndSoftBoundaries() {
        assertEquals(0, rules.pityChance("GOLD", 15));
        assertEquals(1.0 / 15, rules.pityChance("GOLD", 16));
        assertEquals(1, rules.pityChance("GOLD", 30));
        assertEquals(.5, rules.pityChance("RED", 180));
        assertEquals(1, rules.pityChance("RED", 240));
        assertEquals(0, rules.jackpotChance(699));
        assertEquals(.02 / 300, rules.jackpotChance(700));
        assertEquals(.02, rules.jackpotChance(999));
        assertEquals(1, rules.jackpotChance(1000));
    }

    @Test void onlyQualifiedRoundsEarnAndCountOnce() {
        var keys = List.of("a", "b");
        rules.finish(luck, line("short", "NORMAL", 0), 0, 239, 100, false, keys, Set.of());
        rules.finish(luck, line("idle", "NORMAL", 0), 0, 240, 2, false, keys, Set.of());
        assertEquals(0, luck.quota);
        assertTrue(luck.jackpots.isEmpty());
        var success = line("long", "SECRET", 0);
        success.coop = 1;
        rules.finish(luck, success, 2, 240, 3, false, keys, Set.of("a"));
        assertEquals(Map.of("b", 1), luck.jackpots);
        assertEquals(1.4, rules.multiplier(luck), 1e-8);
        assertEquals(26880, luck.quota);
        assertThrows(IllegalStateException.class, () -> rules.finish(luck, success, 2, 240, 3, false, keys, Set.of()));
        assertEquals(3, luck.raids.size());
        assertEquals(26880, luck.quota);
    }

    @Test void lossWindowNetsProfitsAcrossTiersAndNeverCountsThemTwice() {
        var expired = line("expired", "NORMAL", -800000);
        expired.time -= 86_400_000;
        luck.raids.add(expired);
        rules.finish(luck, line("a", "SECRET", -900000), 2, 5, 0, false, List.of(), Set.of());
        rules.finish(luck, line("b", "NORMAL", 40000), 0, 5, 0, false, List.of(), Set.of());
        assertEquals(.4, rules.lossScore(luck, NOW), 1e-10);
        rules.finish(luck, line("c", "CONFIDENTIAL", -380000), 1, 5, 0, false, List.of(), Set.of());
        assertEquals(3, luck.boostRaids);
        assertEquals(0, rules.lossScore(luck, NOW));
        assertFalse(expired.compensated);
        for (int i = 0; i < 3; i++) rules.finish(luck, line("boost" + i, "NORMAL", 0), 0, 10, 0, true, List.of(), Set.of());
        assertEquals(0, luck.boostRaids);
        assertEquals(0, luck.quota);
    }

    @Test void onlyTheQuotaDecaysAndAccrualNeverCutsAnExistingBalance() {
        luck.quota = 2_000_000;
        luck.playedAt = NOW - 4 * 86_400_000L;
        rules.credit(luck, 4000);
        assertEquals(2_000_000, luck.quota);
        rules.decay(luck, NOW);
        rules.decay(luck, NOW);
        assertEquals(1_800_000, luck.quota);
        luck.quota = 1_499_999;
        rules.credit(luck, Long.MAX_VALUE);
        assertEquals(1_500_000, luck.quota);
        assertEquals(121500, rules.income("CONFIDENTIAL", 1, 86400, 10000, 1));
    }

    @Test void behaviourUsesRecentQualifiedLinesOnly() {
        var custom = new LuckRules(Map.of("behaviour", Map.of("raids", 1, "min", .05)));
        var gain = line("1", "NORMAL", 150000);
        gain.qualified = true;
        gain.kills = 3;
        gain.red = true;
        luck.raids.add(line("2", "NORMAL", -1000000));
        luck.raids.add(gain);
        var older = line("3", "NORMAL", -1000000);
        older.qualified = true;
        luck.raids.add(older);
        assertEquals(.15, custom.multiplier(luck), 1e-8);
    }
}
