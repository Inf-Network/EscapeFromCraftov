package net.infnetwork.snowball.craftov.minestom.encounter.vitals;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.encounter.vitals.InjuryRecap.Result.*;
import static org.junit.jupiter.api.Assertions.*;

/** Observe the original game state machine, including removal before the settlement callback. */
final class InjuryRecapTest implements RaidAccess {
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final LootCatalog CATALOG = new LootCatalog();
    private final Instance world = MinecraftServer.getInstanceManager().createInstanceContainer();
    private final List<Player> online = new ArrayList<>();
    private final UUID id = UUID.randomUUID(), opponent = UUID.randomUUID();
    private final Cargo cargo = new Cargo(CATALOG, new Profile(), true);
    private final Player player = join(id);
    private boolean bleed;
    private long returnedAt = Long.MAX_VALUE;
    private final Vitals vitals = new Vitals(this, new Random() {
        @Override public double nextDouble() { return bleed ? 0 : .99; }
    });
    private UUID credit;
    private String cause;
    private int eliminations;

    private Player join(UUID who) {
        var actor = new Player(new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) {}
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        }, new GameProfile(who, "Observer")) {
            @Override public Instance getInstance() { return world; }
            @Override public Pos getPosition() { return new Pos(0, 65, 0); }
            @Override public boolean hasLineOfSight(Entity target) { return true; }
        };
        actor.getPlayerConnection().setPlayer(actor);
        online.add(actor);
        return actor;
    }

    @Override public Instance world() { return world; }
    @Override public String map() { return "proving"; }
    @Override public String tier() { return "NORMAL"; }
    @Override public LootCatalog catalog() { return CATALOG; }
    @Override public Collection<Player> players() { return online; }
    @Override public boolean active(Player player) { return online.contains(player); }
    @Override public boolean rejoinProtectedAt(UUID who, long tick) {
        return id.equals(who) && tick >= returnedAt && tick - returnedAt < 40;
    }
    @Override public boolean allies(UUID a, UUID b) { return !opponent.equals(a) && !opponent.equals(b); }
    @Override public Cargo inventory(UUID id) { return cargo; }
    @Override public void sync(Player player) {}
    @Override public boolean downed(UUID id) { return vitals.downed(id); }
    @Override public void hit(Player victim, UUID source, double points, String reason) { fail(); }
    @Override public void cast(Player user, double points, double range) { fail(); }
    @Override public void defeated(Player user, Entity npc) { fail(); }
    @Override public void eliminated(UUID who, UUID source, String reason) {
        assertEquals(id, who);
        assertEquals(ELIMINATED, vitals.recap(id).entries().getLast().result());
        credit = source;
        cause = reason;
        eliminations++;
    }

    @AfterEach void close() {
        vitals.close();
        MinecraftServer.getInstanceManager().unregisterInstance(world);
    }

    @Test void snapshotsArePrivateStableBoundedAndSurviveRemovalUntilWorldClose() {
        vitals.tick(20);
        vitals.hit(player, id, 10, "同队");
        vitals.hit(player, null, Double.NaN, "无效");
        vitals.hit(player, null, -2, "无效");
        assertTrue(vitals.pulse(player));
        assertEquals(InjuryRecap.EMPTY, vitals.recap(id));
        vitals.hit(player, null, 20.25, "守卫");
        var first = vitals.recap(id);
        assertEquals(List.of(new InjuryRecap.Entry(20, "守卫", 100, 79.75, HURT, false)), first.entries());
        assertThrows(UnsupportedOperationException.class, () -> first.entries().clear());
        assertTrue(vitals.pulse(player));
        assertEquals(100, vitals.health(id));
        assertEquals(RECOVERED, vitals.recap(id).entries().getLast().result());
        for (int i = 0; i < 20; i++) vitals.hit(player, null, 1, "事件" + i);
        assertEquals(80, vitals.health(id));
        vitals.hit(player, opponent, 120, "交战");
        vitals.hit(player, null, 1, "已结束");
        vitals.remove(id);
        var result = vitals.recap(id);
        assertEquals(23, result.total());
        assertEquals(12, result.entries().size());
        assertEquals("事件9", result.entries().getFirst().source());
        assertEquals(new InjuryRecap.Entry(20, "交战", 80, null, ELIMINATED, false), result.entries().getLast());
        assertEquals(1, eliminations);
        assertEquals(opponent, credit);
        assertEquals(1, first.entries().size());
        assertEquals(InjuryRecap.EMPTY, vitals.recap(opponent));
        vitals.close();
        assertEquals(InjuryRecap.EMPTY, vitals.recap(id));
        assertEquals(23, result.total());
    }

    private void returnWithBleed(int loss, long arrival) {
        bleed = true;
        vitals.tick(100); // Original deadlines are 130, 160, 190, regardless of arrival.
        vitals.hit(player, opponent, loss, "交战");
        vitals.disconnect(id);
        online.clear();
        join(id);
        returnedAt = arrival;
        vitals.tick(arrival);
    }

    @Test void protectedPeriodsThroughTick39LeaveTheInjuryButNoDebtOrRecap() {
        returnWithBleed(30, 121);
        var injury = vitals.condition(id);
        assertTrue(injury.injuries().getFirst().heavyBleed());
        var original = vitals.recap(id);
        vitals.tick(130);
        vitals.tick(160); // Return + 39, the second protected period.
        assertEquals(injury, vitals.condition(id));
        vitals.tick(161);
        vitals.tick(189);
        assertEquals(injury, vitals.condition(id));
        assertEquals(original, vitals.recap(id));
        vitals.tick(190);
        assertEquals(2, vitals.recap(id).total());
        assertEquals(new InjuryRecap.Entry(190, "失血", 70, 67.4, HURT, false), vitals.recap(id).entries().getLast());
    }

    @Test void delayedUpdateAcrossExpiryOnlyAppliesUnprotectedPeriods() {
        returnWithBleed(30, 120);
        vitals.tick(160); // Batch the protected period at 130 and the first due loss at 160.
        assertEquals(2, vitals.recap(id).total());
        assertEquals(new InjuryRecap.Entry(160, "失血", 70, 67.4, HURT, false), vitals.recap(id).entries().getLast());
    }

    @Test void lethalPeriodAtTick40KeepsOriginalCreditAndOneFinalEntry() {
        returnWithBleed(99, 120);
        vitals.tick(130);
        vitals.tick(159);
        assertEquals(1, vitals.health(id));
        assertEquals(0, eliminations);
        assertEquals(1, vitals.recap(id).total());
        vitals.tick(160); // Return + 40, exactly on the original deadline.
        vitals.tick(190);
        assertEquals(1, eliminations);
        assertEquals(opponent, credit);
        assertEquals("失血", cause);
        assertEquals(2, vitals.recap(id).total());
        assertEquals(new InjuryRecap.Entry(160, "失血", 1, null, ELIMINATED, false), vitals.recap(id).entries().getLast());
    }

    @Test void disconnectDuringGraceResumesTheOriginalOfflineSchedule() {
        returnWithBleed(30, 121);
        vitals.tick(130);
        vitals.disconnect(id);
        online.clear();
        // Even a lingering protection flag cannot shield the detached seat.
        vitals.tick(159);
        assertEquals(70, vitals.health(id));
        assertEquals(1, vitals.recap(id).total());
        vitals.tick(160);
        assertEquals(2, vitals.recap(id).total());
        assertEquals(new InjuryRecap.Entry(160, "失血", 70, 67.4, HURT, true), vitals.recap(id).entries().getLast());
    }

    @Test void offlinePeriodicLossStaysWithTheSeatAndRebindingAddsNothing() {
        bleed = true;
        vitals.tick(100);
        vitals.hit(player, opponent, 30, "交战");
        vitals.disconnect(id);
        online.clear();
        vitals.tick(130);
        var offline = vitals.recap(id);
        assertEquals(2, offline.total());
        var entry = offline.entries().getLast();
        assertTrue(entry.offline());
        assertEquals("失血", entry.source());
        assertEquals(130, entry.tick());
        assertEquals(67.4, entry.after(), .001);
        Player back = join(id);
        vitals.tick(131);
        assertEquals(offline, vitals.recap(id));
        vitals.hit(back, null, 5, "区域事件");
        assertFalse(vitals.recap(id).entries().getLast().offline());
        vitals.disconnect(id);
        online.clear();
        vitals.tick(1300);
        assertEquals(1, eliminations);
        assertEquals(opponent, credit);
        assertEquals("失血", cause);
        assertTrue(vitals.recap(id).entries().getLast().offline());
    }

    @Test void downedAndRescuedEventsDoNotChangeCreditOrInventHealthLoss() {
        Player mate = join(UUID.randomUUID());
        vitals.tick(10);
        vitals.hit(player, opponent, 200, "交战");
        vitals.hit(player, null, 5, "区域事件");
        assertEquals(1, vitals.health(id));
        assertTrue(vitals.assist(mate, player));
        vitals.tick(110);
        assertEquals(35, vitals.health(id));
        vitals.hit(player, opponent, 35, "交战");
        vitals.hit(player, null, 100, "区域事件");
        var events = vitals.recap(id).entries();
        assertEquals(List.of(DOWNED, DOWN_HIT, REVIVED, DOWNED, ELIMINATED),
                events.stream().map(InjuryRecap.Entry::result).toList());
        assertEquals("队友救援", events.get(2).source());
        assertEquals(1, events.get(1).after());
        assertEquals("区域事件", events.getLast().source());
        assertEquals(opponent, credit);
        assertEquals("交战", cause);
        assertEquals(InjuryRecap.EMPTY, vitals.recap(mate.getUuid()));
    }

    @Test void recoveriesAppearOnlyAfterCommitAndOnlyOnce() {
        assertTrue(cargo.accept(new ItemRecord("revive_kit", 1), -1));
        vitals.tick(10);
        vitals.hit(player, opponent, 100, "交战");
        assertTrue(vitals.selfRevive(player));
        vitals.tick(89);
        assertEquals(1, vitals.recap(id).total());
        vitals.tick(90);
        assertEquals(new InjuryRecap.Entry(90, "自救", 1, 35.0, REVIVED, false), vitals.recap(id).entries().getLast());
        assertTrue(cargo.accept(new ItemRecord("medkit_s", 1), -1));
        player.refreshHeldSlot((byte) 3);
        cargo.at(3).dura = 7.0;
        assertTrue(vitals.use(player));
        vitals.tick(150);
        vitals.tick(150);
        assertEquals(3, vitals.recap(id).total());
        assertEquals(new InjuryRecap.Entry(150, "物品恢复", 35, 42.0, RECOVERED, false), vitals.recap(id).entries().getLast());
        assertNull(cargo.at(3));
    }

    @Test void downedTimeoutHasItsOwnReasonWithoutAnotherHit() {
        join(UUID.randomUUID());
        vitals.tick(10);
        vitals.hit(player, opponent, 110, "交战");
        vitals.tick(1210);
        assertEquals(1, eliminations);
        assertEquals(opponent, credit);
        assertEquals(2, vitals.recap(id).total());
        assertEquals("倒地超时", vitals.recap(id).entries().getLast().source());
    }
}
