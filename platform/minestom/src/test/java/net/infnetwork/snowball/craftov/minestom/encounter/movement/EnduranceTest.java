package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.attribute.Attribute;
import net.minestom.server.entity.attribute.AttributeModifier;
import net.minestom.server.entity.attribute.AttributeOperation;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.SetExperiencePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class EnduranceTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final MovementRules RULES = MovementRules.INSTANCE;

    @BeforeAll static void registries() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final class Connection extends PlayerConnection {
        private final List<SetExperiencePacket> bars = new ArrayList<>();
        private int packets;
        @Override public void sendPacket(SendablePacket packet) {
            packets++;
            if (packet instanceof SetExperiencePacket bar) bars.add(bar);
        }
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }

    private static final class Runner extends Player {
        private double y = 65;
        private int messages, sounds;
        Runner(UUID id, Connection connection) {
            super(connection, new GameProfile(id, "Runner"));
            // This fixture skips Player's first spawn, where Minestom initializes food to 20.
            setFood(20);
        }
        @Override public Pos getPosition() { return new Pos(0, y, 0); }
        @Override public void sendMessage(Component message) { messages++; }
        @Override public void playSound(Sound sound) { sounds++; }
    }

    private static final class Raid implements RaidAccess {
        private final List<Player> players = new ArrayList<>();
        private Cargo cargo = new Cargo(CATALOG, new Profile(), true);
        private int reads;
        private boolean downed;
        private boolean boost;
        private boolean hud;
        @Override public boolean drawsHud(Player p) { return hud; }
        @Override public boolean boosted(UUID id) { return boost; }
        @Override public List<Player> players() { return players; }
        @Override public boolean active(Player player) { return players.contains(player); }
        @Override public Cargo inventory(UUID id) { reads++; return cargo; }
        @Override public boolean downed(UUID id) { return downed; }
        @Override public LootCatalog catalog() { return CATALOG; }
        @Override public Instance world() { throw new AssertionError(); }
        @Override public String map() { return "proving"; }
        @Override public String tier() { return "NORMAL"; }
        @Override public boolean allies(UUID a, UUID b) { return false; }
        @Override public void sync(Player p) { fail(); }
        @Override public void hit(Player p, UUID source, double points, String cause) { fail(); }
        @Override public void cast(Player p, double points, double range) { fail(); }
        @Override public void defeated(Player p, Entity npc) { fail(); }
        @Override public void eliminated(UUID id, UUID source, String cause) { fail(); }
    }

    private final Raid raid = new Raid();
    private final Endurance endurance = new Endurance(raid);
    private final Connection connection = new Connection();
    private final UUID id = UUID.randomUUID();
    private final Runner player = new Runner(id, connection);

    EnduranceTest() { raid.players.add(player); }
    @AfterEach void close() { endurance.close(); }

    @Test void temporaryBoostRefillsExhaustionAndThenWearsOff() {
        int duration = (int) Math.ceil(100 / RULES.sprintDrain) + 1;
        player.setSprinting(true);
        endurance.tick(1);
        endurance.tick(duration + 1);
        assertEquals(6, player.getFood());
        raid.boost = true;
        endurance.tick(duration + 2);
        assertEquals(20, player.getFood());
        player.setSprinting(true);
        endurance.tick(2L * duration + 2);
        assertEquals(20, player.getFood());
        raid.boost = false;
        endurance.tick(3L * duration + 2);
        assertEquals(6, player.getFood());
    }

    @Test void idleDoesNotStreamPacketsOrScanCargoEveryTick() {
        int packets = connection.packets;
        for (int i = 7; i < 207; i++) endurance.tick(i);
        assertEquals(10, raid.reads);
        assertEquals(packets, connection.packets);
        assertEquals(0, player.messages);
    }

    @Test void sprintExhaustionAndRecoveryUseGameTicksAndRestoreLiveExperience() {
        player.setFood(17);
        player.setExp(0.4f);
        player.setLevel(8);
        player.setSprinting(true);
        connection.bars.clear();
        for (int i = 1; i <= 499; i++) {
            endurance.tick(i);
            endurance.tick(i);
        }
        assertTrue(player.isSprinting());
        assertEquals(17, player.getFood());
        endurance.tick(500);
        assertFalse(player.isSprinting());
        assertEquals(6, player.getFood());
        assertEquals(1, player.sounds);
        assertEquals(0, connection.bars.getLast().percentage());
        assertTrue(connection.bars.size() <= 101);
        assertEquals(0.4f, player.getExp());
        assertEquals(8, player.getLevel());
        player.setSprinting(true);
        endurance.tick(501);
        assertFalse(player.isSprinting());
        endurance.tick(551);
        assertEquals(6, player.getFood());
        endurance.tick(552);
        assertEquals(17, player.getFood());
        assertEquals(1, player.sounds);
        player.setExp(0.7f);
        player.setLevel(9);
        endurance.tick(600);
        endurance.tick(677);
        assertEquals(new SetExperiencePacket(0.7f, 9, 0), connection.bars.getLast());
    }

    @Test void jumpRequiresTakeoffAndConsumesOncePerHop() {
        player.refreshOnGround(true);
        endurance.tick(1);
        player.inputs().refresh(false, false, false, false, true, false, false);
        endurance.tick(2);
        assertTrue(connection.bars.isEmpty());
        player.refreshOnGround(false);
        player.y += .42;
        endurance.tick(3);
        player.y += .33;
        endurance.tick(8);
        assertEquals(.97f, connection.bars.getLast().percentage());
        player.refreshOnGround(true);
        endurance.tick(9);
        player.refreshOnGround(false);
        player.y += .42;
        endurance.tick(13);
        assertEquals(.93f, connection.bars.getLast().percentage());
        player.setSneaking(true);
        endurance.tick(23);
        assertEquals(.93f, connection.bars.getLast().percentage());
        endurance.tick(28);
        assertEquals(.97f, connection.bars.getLast().percentage());
    }

    @Test void equipmentStackAndNestedMassCountOnceAndSecureItemsDoNotCount() {
        var p = new Profile();
        p.loadout.put(Cargo.HEAD, new ItemRecord("helmet_2", 1));
        p.loadout.put(Cargo.ARMOR, new ItemRecord("armor_2", 1));
        p.loadout.put(Cargo.PACK, new ItemRecord("pack_1", 1));
        p.loadout.put(18, new ItemRecord("screws", 4));
        var rig = new ItemRecord("rig_1", 1);
        rig.contents = List.of(new ItemRecord("gold_bar", 2));
        p.loadout.put(19, rig);
        p.secure.add(new ItemRecord("lion_statue", 1));
        var cargo = new Cargo(CATALOG, p, true);
        double expected = 0.3 + 1.5 + 5 + 1.2 + 4 * 0.6 + 0.8 + 2;
        assertEquals(expected, RULES.kilograms(cargo), 1e-9);
        assertTrue(cargo.move(19, Cargo.RIG));
        assertEquals(expected, RULES.kilograms(cargo), 1e-9);
    }

    @Test void loadUsesBothSlopesAndCapsAtHalfSpeed() {
        assertEquals(0, RULES.speedPenalty(32));
        assertEquals(.144, RULES.speedPenalty(50), 1e-9);
        assertEquals(.194, RULES.speedPenalty(52), 1e-9);
        assertEquals(.5, RULES.speedPenalty(100));
        assertEquals(1.5, RULES.drainFactor(47));
    }

    private void carryStatues(int count) {
        for (int i = 0; i < count; i++) assertTrue(raid.cargo.accept(new ItemRecord("lion_statue", 1), -1));
    }

    @Test void slideChecksFreshCargoBetweenPeriodicWeighIns() {
        endurance.tick(1);
        assertEquals(1, raid.reads);
        carryStatues(5);
        assertFalse(endurance.canSlide(id));
        assertTrue(endurance.overloaded(id));
        endurance.tick(2);
        assertEquals(6, player.getFood());
        assertEquals(1, player.messages);
        assertTrue(raid.cargo.consume(3, raid.cargo.at(3), 1));
        assertTrue(endurance.canSlide(id));
        assertFalse(endurance.overloaded(id));
        endurance.slide(id, 3, 10);
        endurance.tick(3);
        assertEquals(20, player.getFood());
        assertEquals(88, endurance.percent(id));
        assertEquals(3, raid.reads);
    }

    @Test void slideDrainsOnlyOncePerStepAndHonorsRestAndBoost() {
        endurance.tick(1);
        assertTrue(endurance.canSlide(id));
        player.setSprinting(true);
        for (int tick = 2; tick <= 18; tick++) {
            endurance.slide(id, tick, RULES.sprintDrain * RULES.slide.drain);
            endurance.slide(id, tick, RULES.sprintDrain * RULES.slide.drain);
            endurance.tick(tick);
        }
        assertEquals(94, endurance.percent(id));
        player.setSprinting(false);
        endurance.tick(28);
        assertEquals(94, endurance.percent(id));
        endurance.tick(30);
        assertEquals(95, endurance.percent(id));
        raid.boost = true;
        endurance.slide(id, 31, 1);
        endurance.tick(31);
        assertEquals(100, endurance.percent(id));
    }

    @Test void slideMinimumUsesExactStaminaAndTheSameLoadFactor() {
        carryStatues(4);
        endurance.tick(1);
        endurance.slide(id, 2, 10);
        endurance.tick(2);
        assertEquals(88, endurance.percent(id));
        endurance.slide(id, 3, 57);
        endurance.tick(3);
        assertEquals(15, endurance.percent(id));
        assertFalse(endurance.canSlide(id));
    }

    @Test void modifierCoexistsWithSprintAndOtherSpeedEffects() {
        var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        speed.setBaseValue(.15);
        var other = new AttributeModifier("craftov:other", -.1, AttributeOperation.ADD_MULTIPLIED_TOTAL);
        speed.addModifier(other);
        carryStatues(4);
        player.setSprinting(true);
        double original = speed.getValue();
        endurance.tick(1);
        assertEquals(original * (1 - RULES.speedPenalty(40.3)), speed.getValue(), 1e-9);
        endurance.tick(395);
        assertFalse(player.isSprinting());
        assertEquals(6, player.getFood());
        speed.setBaseValue(.12);
        endurance.remove(id);
        assertEquals(.12 * .9, speed.getValue(), 1e-9);
        assertTrue(speed.modifiers().contains(other));
        assertEquals(20, player.getFood());
        assertEquals(player.getExp(), connection.bars.getLast().percentage());
    }

    @Test void overloadBlocksUntilCargoLightensAndDoesNotRepeatWarnings() {
        carryStatues(5);
        player.setFood(15);
        player.setSprinting(true);
        endurance.tick(1);
        assertFalse(player.isSprinting());
        assertEquals(6, player.getFood());
        assertEquals(1, player.messages);
        endurance.tick(21);
        assertEquals(1, player.messages);
        assertTrue(raid.cargo.consume(3, raid.cargo.at(3), 1));
        endurance.tick(41);
        assertEquals(15, player.getFood());
        assertEquals(2, player.messages);
        assertEquals(1, player.sounds);
    }

    @Test void overloadNeverRaisesAnExistingFoodRestriction() {
        carryStatues(5);
        player.setFood(4);
        endurance.tick(1);
        assertEquals(4, player.getFood());
        endurance.remove(id);
        assertEquals(4, player.getFood());
    }

    @Test void disconnectedExhaustionFreezesUntilActiveTicksResumeAndClearsOnSettlement() {
        player.setFood(17);
        player.setExp(.4f);
        player.setSprinting(true);
        endurance.tick(1);
        endurance.tick(500);
        assertTrue(endurance.exhausted(id));
        assertEquals(6, player.getFood());
        endurance.disconnect(id);
        endurance.disconnect(id);
        raid.players.clear();
        endurance.tick(1200);
        assertEquals(17, player.getFood());
        assertEquals(.4f, connection.bars.getLast().percentage());
        assertEquals(0, endurance.percent(id));
        assertTrue(endurance.exhausted(id));
        var nextConnection = new Connection();
        var next = new Runner(id, nextConnection);
        next.setFood(16);
        next.setSprinting(true);
        raid.players.add(next);
        raid.hud = true;
        endurance.tick(1400);
        assertFalse(next.isSprinting());
        assertEquals(6, next.getFood());
        assertTrue(nextConnection.bars.isEmpty());
        assertTrue(endurance.exhausted(id));
        assertEquals(0, endurance.percent(id));
        raid.hud = false;
        endurance.tick(1410);
        assertEquals(0, nextConnection.bars.getLast().percentage());
        endurance.tick(1451);
        assertTrue(endurance.exhausted(id));
        endurance.tick(1452);
        assertFalse(endurance.exhausted(id));
        assertEquals(16, next.getFood());
        endurance.disconnect(id);
        endurance.remove(id);
        assertEquals(100, endurance.percent(id));
        endurance.tick(1500);
        assertEquals(100, endurance.percent(id));
    }

    @Test void lostViewerAndDirectPlayerReplacementPreservePartialStaminaAndRegenDelay() {
        player.setSprinting(true);
        endurance.tick(1);
        endurance.tick(100);
        assertEquals(80, endurance.percent(id));
        player.setSprinting(false);
        endurance.tick(106);
        raid.players.clear();
        endurance.tick(107);
        var next = new Runner(id, new Connection());
        raid.players.add(next);
        endurance.tick(400);
        assertEquals(80, endurance.percent(id));
        endurance.tick(404);
        assertEquals(80, endurance.percent(id));
        endurance.tick(405);
        assertEquals(81, endurance.percent(id));
        var third = new Runner(id, new Connection());
        raid.players.set(0, third);
        endurance.tick(800);
        assertEquals(81, endurance.percent(id));
        endurance.tick(801);
        assertEquals(82, endurance.percent(id));
    }

    @Test void transferAndCloseRestoreOnlyOwnedChanges() {
        var speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        double original = speed.getValue();
        carryStatues(5);
        endurance.tick(1);
        player.setFood(4);
        Runner next = new Runner(id, new Connection());
        raid.players.set(0, next);
        endurance.tick(2);
        assertEquals(4, player.getFood());
        assertEquals(original, speed.getValue());
        assertEquals(6, next.getFood());
        endurance.close();
        endurance.close();
        endurance.tick(3);
        assertEquals(20, next.getFood());
        assertEquals(original, next.getAttributeValue(Attribute.MOVEMENT_SPEED));
    }

    @Test void downedHidesTheMeterAndLeavingRestoresLatestXp() {
        player.setExp(.3f);
        player.setSprinting(true);
        endurance.tick(1);
        raid.downed = true;
        endurance.tick(2);
        assertEquals(.3f, connection.bars.getLast().percentage());
        raid.downed = false;
        endurance.tick(3);
        player.setExp(.45f);
        raid.players.clear();
        endurance.tick(4);
        assertEquals(.45f, connection.bars.getLast().percentage());
    }
}
