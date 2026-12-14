package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.core.match.MatchQueue.Pool;
import net.infnetwork.snowball.craftov.minestom.bounty.Bounties;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class BountySettlementTest {
    private static final Pool POOL = new Pool("proving", "NORMAL");
    private static final LootCatalog CATALOG = new LootCatalog();
    @TempDir Path root;
    private Accounts accounts;
    private final UUID player = UUID.randomUUID(), target = UUID.randomUUID(), payer = UUID.randomUUID();
    private Profile collector, victim, sponsor;

    private Profile load(UUID id, String name) {
        Profile p = accounts.load(id, name).join();
        accounts.attach(p);
        return p;
    }

    @BeforeEach void open() throws IOException {
        accounts = new Accounts(root, 5000, CATALOG);
        collector = load(player, "collector");
        victim = load(target, "target");
        sponsor = load(payer, "payer");
        victim.rankPoints = 5000;
        accounts.attach(victim);
        accounts.save(target, accounts.cargo(target, false)).join();
    }

    @AfterEach void close() { accounts.shutdown(); }

    private Bounties.Mark defeat() {
        accounts.begin(player, "r", POOL).join();
        accounts.begin(target, "r", POOL).join();
        accounts.score(target, "ai_kills");
        assertNull(accounts.placeBounty(payer, target).join());
        assertEquals(1, victim.stat("ai_kills"));
        assertEquals(140000, sponsor.money);
        var mark = accounts.mark(target, false, true, 60000);
        accounts.settle(target, "r", null, false, false, accounts.cargo(target, true)).join();
        assertEquals(30000, accounts.collect(player, "r", mark));
        assertEquals(0, accounts.collect(player, "r", mark));
        assertEquals(180000, accounts.access(player, accounts.cargo(player, true), false).balance());
        assertEquals(0, accounts.mark(target, false, true, 60000).total());
        return mark;
    }

    @Test void aSecondPlacementAndANewTargetDeploymentSurviveTheFirstResult() throws IOException {
        var mark = defeat();
        assertNull(accounts.placeBounty(payer, target).join());
        assertEquals(10000, accounts.mark(target, false, true, 60000).total());
        accounts.begin(target, "next", POOL).join();
        accounts.settle(player, "r", null, false, false, accounts.cargo(player, true)).join();
        assertEquals(mark.day(), victim.houseBountyDay);
        assertEquals(10000, victim.bounty);
        assertEquals("next", victim.activeRaid);
        assertEquals(180000, collector.money);
        close();
        open();
        assertEquals(10000, victim.bounty);
        assertEquals(10000, accounts.mark(target, false, true, 60000).total());
        assertEquals(180000, collector.money);
        assertEquals(130000, sponsor.money);
        assertNull(victim.activeRaid);
    }

    @Test void shutdownUndoesTheCollectorsProvisionalBalanceAndReleasesTheMark() throws IOException {
        defeat();
        close();
        open();
        assertEquals(150000, collector.money);
        assertEquals(1, collector.mail.size());
        assertEquals(-1, victim.houseBountyDay);
        assertEquals(30000, accounts.mark(target, false, true, 60000).total());
        assertEquals(140000, sponsor.money);
        assertEquals(1, victim.stat("deaths"));
    }

    @Test void explicitVoidRestoresEligibilityWithoutTouchingTheOtherAccount() {
        defeat();
        accounts.settle(player, "r", null, false, true, accounts.cargo(player, true)).join();
        assertEquals(150000, collector.money);
        assertEquals(10000, victim.bounty);
        assertEquals(30000, accounts.mark(target, false, true, 60000).total());
        assertEquals(-1, victim.houseBountyDay);
    }
}
