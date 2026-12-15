package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.RaidExits.Access;
import net.infnetwork.snowball.craftov.minestom.RaidExits.Hold;
import net.infnetwork.snowball.craftov.minestom.RaidExits.State;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Lever;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;

import static net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type.*;
import static org.junit.jupiter.api.Assertions.*;

final class RaidExitsTest {
    private static final Lever LEVER = new Lever("s", "电闸", new BlockVec(2, 65, 1));
    private static final Access FREE = new Access(100, false);
    private static final Pos CENTER = new Pos(0, 65, 0);
    private static final Exit HOME = new Exit("home", "常驻", CENTER, 2, ALWAYS, 2, 0, 0, 0, "", 0, 1);
    private static final Pos OTHER = CENTER.add(10, 0, 0);
    private final Hold hold = new Hold();

    private RaidExits raid(Exit other) {
        return new RaidExits(new ExitLayout(List.of(HOME, other), Map.of(LEVER.block(), LEVER)), 0, new Random(17));
    }

    @Test
    void navigationUsesTheNearestEligibleExitEvenWhenTheLandingCoordinatesArePermanent() {
        var paid = new Exit("paid", "渡船", OTHER, 2, PAID, 4, 100, 0, 0, "", 0, 1);
        var limited = new Exit("limited", "索道", CENTER.add(12, 0, 0), 1, LIMITED, 4, 0, 0, 0, "", 1, 1);
        var layout = new ExitLayout(List.of(HOME, paid, limited), Map.of());
        var raid = new RaidExits(layout, 0, new Random(17));
        var feet = CENTER.add(7, 0, 0);
        var poor = new Access(99, false);
        assertSame(HOME, layout.primary());
        assertEquals("渡船", ExitView.target(raid.advance(hold, feet, 1, FREE), 60).name());
        assertEquals("索道", ExitView.target(raid.advance(hold, feet, 1, poor), 60).name());
        raid.gates.getLast().reserve();
        assertEquals("常驻", ExitView.target(raid.advance(hold, feet, 2, poor), 60).name());
        assertTrue(RaidAdmission.directions(true).contains("导航箭头指向最近可用点。"));
    }

    @Test
    void leavingResetsThePermanentHoldButNotTheSharedLeverDeparture() {
        var raid = raid(new Exit("s", "闸", OTHER, 2, SWITCH, 1, 0, 0, 0, "s", 0, 1));
        var outside = CENTER.add(5, 0, 0);
        assertTrue(raid.pull(LEVER, 10, 10));
        assertEquals(40, raid.advance(hold, CENTER, 10, FREE).step().ticksLeft());
        assertTrue(raid.advance(hold, outside, 30, FREE).left());
        assertEquals(40, raid.advance(hold, CENTER, 40, FREE).step().ticksLeft());
        assertEquals(160, raid.advance(hold, OTHER, 50, FREE).step().ticksLeft());
        assertTrue(raid.advance(hold, outside, 60, FREE).left());
        assertEquals(110, raid.advance(hold, OTHER, 100, FREE).step().ticksLeft());
        assertEquals(110, raid.advance(new Hold(), OTHER, 100, FREE).step().ticksLeft());
    }

    @Test
    void timeWindowsApplyToEveryTypeAndInterruptTheHold() {
        var raid = raid(new Exit("t", "限时", OTHER, 2, TIMED, 2, 0, 3, 6, "", 0, 1));
        var point = raid.gates.getLast();
        assertEquals(State.WAITING, raid.state(point, 59));
        assertEquals(HOME, raid.advance(new Hold(), OTHER, 59, FREE).nearest().gate().exit);
        assertSame(point, raid.advance(new Hold(), OTHER, 60, FREE).nearest().gate());
        assertNotNull(raid.advance(hold, OTHER, 59, FREE).step().blocked());
        assertTrue(raid.justOpened(point, 60));
        assertFalse(raid.justOpened(point, 61));
        assertEquals(40, raid.advance(hold, OTHER, 60, FREE).step().ticksLeft());
        assertNull(raid.advance(hold, CENTER.add(5, 0, 0), 75, FREE).step());
        assertTrue(raid.advance(hold, OTHER, 80, FREE).step().started());
        assertEquals(1, raid.advance(hold, OTHER, 119, FREE).step().ticksLeft());
        assertEquals(State.SHUT, raid.state(point, 120));
        assertFalse(raid.advance(hold, OTHER, 120, FREE).step().ready());
        assertFalse(hold.active());
    }

    @Test
    void resetOnChangingPointsDisconnectOrLossOfFunds() {
        var raid = raid(new Exit("p", "付费", OTHER, 2, PAID, 1, 100, 0, 0, "", 0, 1));
        raid.advance(hold, CENTER, 0, FREE);
        assertEquals(20, raid.advance(hold, OTHER, 35, FREE).step().ticksLeft());
        hold.reset();
        assertEquals(20, raid.advance(hold, OTHER, 55, FREE).step().ticksLeft());
        assertNotNull(raid.advance(hold, OTHER, 75, new Access(99, false)).step().blocked());
        assertEquals(20, raid.advance(hold, OTHER, 80, FREE).step().ticksLeft());
        assertTrue(raid.advance(hold, OTHER, 100, FREE).step().ready());
    }

    @Test
    void departureIsSharedWithinOneRaidEvenForLateArrivals() {
        var exit = new Exit("s", "闸", OTHER, 2, SWITCH, 999, 0, 0, 0, "s", 0, 1);
        var a = raid(exit);
        var b = raid(exit);
        assertTrue(a.pull(LEVER, 10, 60));
        assertFalse(a.pull(LEVER, 15, 60));
        assertEquals(1200, a.advance(hold, OTHER, 10, FREE).step().ticksLeft());
        assertTrue(a.advance(hold, OTHER, 1210, FREE).step().ready());
        assertTrue(a.advance(new Hold(), OTHER, 1210, FREE).step().ready());
        assertNull(a.advance(new Hold(), OTHER.add(0, 4, 0), 1210, FREE).step());
        assertNotNull(b.advance(new Hold(), OTHER, 1210, FREE).step().blocked());
        a.endTick(1210);
        assertNotNull(a.advance(hold, OTHER, 1215, FREE).step().blocked());
        assertTrue(a.pull(LEVER, 1216, 60));
    }

    @Test
    void reservationBlocksSecondPlayerAndFailedSaveReleasesIt() {
        var exit = new Exit("last", "限员", OTHER, 2, LIMITED, 1, 0, 2, 10, "", 1, 1);
        var a = raid(exit);
        var b = raid(exit);
        var point = a.gates.getLast();
        assertEquals(State.WAITING, a.state(point, 39));
        a.advance(hold, OTHER, 40, FREE).step();
        assertTrue(a.advance(hold, OTHER, 60, FREE).step().ready());
        point.reserve();
        assertThrows(IllegalStateException.class, point::reserve);
        assertEquals(State.SHUT, a.state(point, 60));
        assertNotNull(a.advance(new Hold(), OTHER, 60, FREE).step().blocked());
        assertEquals(State.OPEN, b.state(b.gates.getLast(), 60));
        point.release();
        assertEquals(State.OPEN, a.state(point, 61));
    }

    @Test
    void unboundAndUnavailablePointsNeverStartAndBackpackIsCheckedContinuously() {
        for (var exit : List.of(new Exit("x", "闸", OTHER, 2, SWITCH, 6, 0, 0, 0, "missing", 0, 1),
                new Exit("y", "随机", OTHER, 2, ALWAYS, 1, 0, 0, 0, "", 0, 0))) {
            var raid = raid(exit);
            assertEquals(State.SHUT, raid.state(raid.gates.getLast(), 20));
            assertNull(raid.advance(hold, OTHER, 0, FREE).step());
        }
        var raid = raid(new Exit("light", "禁包", OTHER, 2, NO_BACKPACK, 1, 0, 0, 0, "", 0, 1));
        raid.advance(hold, OTHER, 0, FREE);
        assertNotNull(raid.advance(hold, OTHER, 20, new Access(100, true)).step().blocked());
        assertEquals(20, raid.advance(hold, OTHER, 25, FREE).step().ticksLeft());
    }

    @Test
    void nearestUsesPersonalAccessButBlockedCirclesStillExplainWhy() {
        var raid = raid(new Exit("boat", "船", OTHER, 2, PAID, 6, 100, 0, 0, "", 2, 1));
        var outside = OTHER.add(-3, 0, 0);
        var poor = new Access(99, false);
        var denied = raid.advance(hold, outside, 0, poor);
        var allowed = raid.advance(hold, outside, 0, FREE);
        assertSame(denied.points().getLast().window(), allowed.points().getLast().window());
        assertEquals(HOME, denied.nearest().gate().exit);
        assertEquals("船", allowed.nearest().gate().exit.name());
        assertTrue(ExitView.target(allowed, 60).hint().contains("付费 ◈100"));
        assertTrue(ExitView.target(allowed, 60).hint().contains("余 2/2 人"));
        var blocked = ExitView.target(raid.advance(hold, OTHER, 5, poor), 60);
        assertTrue(blocked.blocked());
        assertTrue(blocked.hint().contains("余额不足"));
        assertFalse(hold.active());
        assertEquals(120, ExitView.target(raid.advance(hold, OTHER, 10, FREE), 60).holdLeft());
        assertTrue(ExitView.target(raid.advance(hold, outside, 15, FREE), 60).hint().contains("已离开"));
        assertFalse(hold.active());
    }

    @Test
    void switchUsesTheSharedDeadlineAndReservationChangesAreVisibleWithinATick() {
        var raid = raid(new Exit("s", "闸", OTHER, 2, SWITCH, 999, 0, 0, 0, "s", 1, 1));
        var point = raid.gates.getLast();
        var outside = OTHER.add(-3, 0, 0);
        assertEquals(HOME, raid.advance(hold, outside, 10, FREE).nearest().gate().exit);
        assertTrue(raid.pull(LEVER, 10, 60));
        var approaching = ExitView.target(raid.advance(hold, outside, 10, FREE), 60);
        assertEquals("闸", approaching.name());
        assertTrue(approaching.hint().contains("60秒后出发"));
        var holding = ExitView.target(raid.advance(hold, OTHER, 910, FREE), 60);
        assertEquals(300, holding.holdLeft());
        assertEquals(1200, holding.holdTicks());
        point.reserve();
        assertEquals("名额已满", ExitView.target(raid.advance(hold, OTHER, 910, FREE), 60).hint());
        point.release();
        assertEquals(300, raid.advance(hold, OTHER, 910, FREE).step().ticksLeft());
        raid.endTick(1210);
        assertEquals(State.WAITING, raid.state(point, 1210));
    }
}
