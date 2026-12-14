package net.infnetwork.snowball.craftov.minestom.bounty;

import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.RaidRecovery;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class BountiesTest {
    private final Profile target = new Profile(UUID.randomUUID(), "target");
    private final Profile scorer = new Profile(UUID.randomUUID(), "scorer");
    private final Clock before = Clock.fixed(Instant.parse("2026-12-13T19:59:59Z"), ZoneId.of("Asia/Shanghai"));
    private final Bounties book = new Bounties(Map.of(target.uuid, 1300, scorer.uuid, 1000), before);

    @Test void onlyTheTargetsRankedEntryGearAndLocalBountyDayMatter() {
        target.bounty = 10000;
        assertEquals(30000, book.mark(target, true, false, 0).total());
        assertEquals(10000, book.mark(target, false, false, 200000).total());
        assertEquals(10000, book.mark(target, false, true, 59999).total());
        var first = book.mark(target, false, true, 60000);
        assertEquals(30000, first.total());
        target.houseBountyDay = first.day();
        assertEquals(10000, book.mark(target, false, true, 60000).total());
        var next = new Bounties(Map.of(target.uuid, 1300), Clock.offset(before, java.time.Duration.ofSeconds(1)));
        assertEquals(30000, next.mark(target, false, true, 60000).total());
        next.update(scorer.uuid, 1500);
        assertEquals(10000, next.mark(target, false, true, 60000).total());
    }

    @Test void reservationSurvivesAnotherPlacementAndVoidsExactlyOnce() {
        target.bounty = 10000;
        var offer = book.mark(target, false, true, 60000);
        RaidRecovery.begin(scorer, "r", "proving", "NORMAL", false, 0, 0);
        assertEquals(0, book.collect(scorer, "other", offer));
        assertEquals(30000, book.collect(scorer, "r", offer));
        assertEquals(0, book.collect(scorer, "r", offer));
        assertEquals(30000, scorer.money);
        target.bounty += 10000;
        assertEquals(10000, book.mark(target, false, true, 60000).total());
        assertEquals(1, book.debits("r", scorer.uuid).size());
        RaidRecovery.voidRaid(scorer, 5000);
        book.release("r", scorer.uuid);
        book.release("r", scorer.uuid);
        assertEquals(0, scorer.money);
        assertEquals(40000, book.mark(target, false, true, 60000).total());
    }

    @Test void trainingSelfAndOverflowCannotConsumeTheOffer() {
        var offer = book.mark(target, false, true, 60000);
        RaidRecovery.begin(target, "r", "proving", "NORMAL", false, 0, 0);
        RaidRecovery.begin(scorer, "r", "proving", "NORMAL", true, 0, 0);
        assertEquals(0, book.collect(target, "r", offer));
        assertEquals(0, book.collect(scorer, "r", offer));
        scorer.deployment.training = false;
        scorer.money = Long.MAX_VALUE;
        assertEquals(0, book.collect(scorer, "r", offer));
        assertTrue(book.debits("r", scorer.uuid).isEmpty());
        assertEquals(offer, book.mark(target, false, true, 60000));
    }
}
