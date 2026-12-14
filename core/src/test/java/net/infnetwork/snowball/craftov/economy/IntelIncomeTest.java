package net.infnetwork.snowball.craftov.economy;

import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

final class IntelIncomeTest {
    private static final long START = 1_800_000_000_000L;
    private static final List<Long> DEFAULTS = List.of();

    private static Profile built() {
        Profile p = new Profile();
        IntelIncome.upgrade(p, DEFAULTS, START);
        p.hideout.put("intel", 1);
        return p;
    }

    @Test void exactHalfRoundsUpAndEarlierPreviewsNeverConsumeTime() {
        var p = built();
        assertEquals(0, IntelIncome.claim(p, DEFAULTS, START + 1799));
        assertEquals(1, IntelIncome.pending(p, DEFAULTS, START + 1800));
        assertEquals(START, p.intelSince);
        assertEquals(1, IntelIncome.claim(p, DEFAULTS, START + 1800));
        assertEquals(-1_800_000, p.intelRemainder);
        assertEquals(0, IntelIncome.claim(p, DEFAULTS, START + 3600));
        assertEquals(1, IntelIncome.claim(p, DEFAULTS, START + 5400));
        assertEquals(2, p.money);
    }

    @Test void irregularClaimsMatchTheRoundedTotalAtEveryStep() {
        var random = new Random(308);
        for (long rate : new long[]{1, 997, 1000, 2000, 4000, 12345, 7_200_123}) {
            var p = built();
            var rates = List.of(0L, rate);
            long elapsed = 0;
            for (int i = 0; i < 1000; i++) {
                elapsed += random.nextInt(10_000);
                long expected = (elapsed * rate + 1_800_000) / 3_600_000;
                assertEquals(expected - p.money, IntelIncome.pending(p, rates, START + elapsed));
                IntelIncome.claim(p, rates, START + elapsed);
                assertEquals(expected, p.money);
                assertEquals((p.intelSince - START) * rate - expected * 3_600_000, p.intelRemainder);
            }
        }
    }

    @Test void clockRollbackAndDailyCapKeepThePreviousFraction() {
        var p = built();
        assertEquals(1, IntelIncome.claim(p, DEFAULTS, START + 4000));
        assertEquals(400_000, p.intelRemainder);
        assertEquals(0, IntelIncome.upgrade(p, DEFAULTS, START));
        assertEquals(START + 4000, p.intelSince);
        p.hideout.put("intel", 2);
        long later = START + 100_000_000;
        assertEquals(48_000, IntelIncome.claim(p, DEFAULTS, later));
        assertEquals(400_000, p.intelRemainder);
        assertEquals(0, IntelIncome.pending(p, DEFAULTS, later + 699));
        assertEquals(1, IntelIncome.pending(p, DEFAULTS, later + 700));
    }

    @Test void overflowingBalanceDoesNotMoveEitherPartOfTheClock() {
        var p = built();
        p.money = Long.MAX_VALUE;
        assertThrows(ArithmeticException.class, () -> IntelIncome.claim(p, DEFAULTS, START + 2000));
        assertEquals(Long.MAX_VALUE, p.money);
        assertEquals(START, p.intelSince);
        assertEquals(0, p.intelRemainder);
    }
}
