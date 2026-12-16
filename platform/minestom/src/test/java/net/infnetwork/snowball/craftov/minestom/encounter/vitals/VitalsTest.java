package net.infnetwork.snowball.craftov.minestom.encounter.vitals;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.Actions;
import net.infnetwork.snowball.craftov.minestom.encounter.ai.GuardLayout;
import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.operator.Cooldowns;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.minestom.operator.Skills;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityPose;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.attribute.Attribute;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.WorldBorderWarningReachPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.encounter.vitals.VitalRules.Wound.*;
import static net.infnetwork.snowball.craftov.minestom.encounter.vitals.Wounds.Part.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real Cargo cells and Minestom player attributes, without starting a server. */
final class VitalsTest implements RaidAccess {
    private static final LootCatalog CATALOG = new LootCatalog();
    private static final UUID SOURCE = UUID.randomUUID();
    private static final VitalRules RULES = VitalRules.DEFAULT;

    @BeforeAll static void registries() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private static final class Connection extends PlayerConnection {
        @Override public void sendPacket(SendablePacket packet) {}
        @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
    }

    private static final class Actor extends Player implements VitalsFeedback.Viewer {
        final List<Sound> beats = new ArrayList<>();
        final List<Integer> warnings = new ArrayList<>();
        String texture;
        @Override public void vitalsOverlay(String texture) { this.texture = texture; }
        @Override public void playSound(Sound sound) { beats.add(sound); }
        @Override public void sendPacket(SendablePacket packet) {
            if (packet instanceof WorldBorderWarningReachPacket warning) warnings.add(warning.warningBlocks());
            super.sendPacket(packet);
        }
        final List<String> strips = new ArrayList<>();
        @Override public void sendActionBar(Component message) {
            strips.add(PlainTextComponentSerializer.plainText().serialize(message));
        }
        final List<String> messages = new ArrayList<>();
        @Override public void sendMessage(Component message) {
            messages.add(PlainTextComponentSerializer.plainText().serialize(message));
        }
        boolean visible = true;
        Pos feet = new Pos(0, 65, 0);
        Actor(UUID id, Instance world) {
            super(new Connection(), new GameProfile(id, "Runner"));
            instance = world;
            getPlayerConnection().setPlayer(this);
            refreshHeldSlot((byte) 3);
        }
        void transferredTo(Instance destination) { instance = destination; }
        @Override public Pos getPosition() { return feet; }
        @Override public boolean hasLineOfSight(Entity target) { return visible; }
    }

    private final Instance world = MinecraftServer.getInstanceManager().createInstanceContainer();
    private final Map<UUID, Player> online = new HashMap<>();
    private final Map<UUID, Cargo> cargo = new HashMap<>();
    private final Set<UUID> team = new HashSet<>();
    private final List<UUID> lost = new ArrayList<>();
    private final Map<UUID, Operator> operators = new HashMap<>();
    @Override public Operator operator(UUID id) { return operators.get(id); }
    @Override public String name(Player player) { return player == runner ? "雨天" : "雪夜"; }
    private UUID credit;
    private boolean packed = true;
    @Override public boolean vitalsPack(Player player) { return packed; }
    private int syncs;
    private final Vitals vitals = new Vitals(this, new Random() {
        @Override public double nextDouble() { return .99; }
    });
    private final UUID id = UUID.randomUUID();
    private final Actor runner = join(id);

    private Actor join(UUID who) {
        var actor = new Actor(who, world);
        online.put(who, actor);
        cargo.computeIfAbsent(who, ignored -> new Cargo(CATALOG, new Profile(), true));
        team.add(who);
        return actor;
    }

    private void detach(UUID who) {
        vitals.disconnect(who);
        online.remove(who);
    }

    private ItemRecord give(String item, int count) {
        assertTrue(cargo.get(id).accept(new ItemRecord(item, count), -1));
        return cargo.get(id).at(3);
    }

    @AfterEach void close() {
        vitals.close();
        MinecraftServer.getInstanceManager().unregisterInstance(world);
    }

    @Override public Instance world() { return world; }
    @Override public String map() { return "proving"; }
    @Override public String tier() { return "NORMAL"; }
    @Override public LootCatalog catalog() { return CATALOG; }
    @Override public Collection<Player> players() { return online.values(); }
    @Override public boolean active(Player player) { return online.get(player.getUuid()) == player; }
    @Override public boolean allies(UUID a, UUID b) { return team.contains(a) && team.contains(b); }
    @Override public Cargo inventory(UUID id) { return cargo.get(id); }
    @Override public boolean downed(UUID id) { return vitals.downed(id); }
    @Override public void hit(Player victim, UUID source, double points, String cause) { vitals.hit(victim, source, points, cause); }
    @Override public void sync(Player p) { assertTrue(active(p)); syncs++; }
    @Override public void eliminated(UUID id, UUID source, String cause) { lost.add(id); credit = source; }
    @Override public void cast(Player p, double points, double range) { fail(); }
    @Override public void defeated(Player p, Entity npc) { fail(); }

    private long inputTick;
    @Override public long feedbackTick(long simulationTick) { return Math.max(inputTick, simulationTick); }

    @Test void inputBeforeVitalsTickStillShowsAllSixFrames() {
        vitals.tick(10);
        inputTick = 11;
        assertTrue(vitals.hit(runner, SOURCE, 5, "交战"));
        for (int tick = 11; tick <= 16; tick++) {
            vitals.tick(tick);
            assertEquals("craftov:misc/hit", runner.texture);
        }
        vitals.tick(17);
        assertNull(runner.texture);
    }

    @Test void onlyConfirmedDirectLossFlashesAndASecondHitRestartsTheSixTicks() {
        var ally = join(UUID.randomUUID());
        vitals.tick(3);
        assertFalse(vitals.hit(runner, ally.getUuid(), 85, "同队"));
        assertFalse(vitals.hit(runner, null, Double.NaN, "无效"));
        assertNull(runner.texture);
        assertTrue(runner.beats.isEmpty());
        assertTrue(vitals.hit(runner, null, 60, "坠落"));
        assertEquals("craftov:misc/hit", runner.texture);
        vitals.tick(8);
        assertTrue(vitals.hit(runner, SOURCE, 5, "交战"));
        vitals.tick(13);
        assertEquals("craftov:misc/hit", runner.texture);
        vitals.tick(14);
        assertNull(runner.texture);
        assertTrue(runner.beats.isEmpty());
        assertTrue(vitals.hit(runner, SOURCE, .01, "交战"));
        vitals.tick(20);
        assertEquals(35, vitals.health(id)); // The display rounds up, the rim uses the actual health.
        assertEquals("craftov:misc/blood_1", runner.texture);
        assertEquals(1, runner.beats.size());
        assertNull(ally.texture);
        assertTrue(ally.beats.isEmpty());
        assertTrue(ally.warnings.isEmpty());
    }

    @Test void actualThresholdsControlTheRimAndBeatWithoutCatchupOrDoubleBeats() {
        var feedback = new VitalsFeedback();
        feedback.update(this, runner, 0, 35, false, false);
        assertNull(runner.texture);
        feedback.update(this, runner, 1, 24, false, false);
        assertEquals("craftov:misc/blood_1", runner.texture);
        feedback.update(this, runner, 1, 23.99, false, false);
        assertEquals("craftov:misc/blood_2", runner.texture);
        feedback.update(this, runner, 20, 18, false, false);
        assertEquals(1, runner.beats.size());
        var beat = runner.beats.getFirst();
        assertEquals("craftov:status.heartbeat", beat.name().asString());
        assertEquals(Sound.Source.PLAYER, beat.source());
        assertEquals(.9f, beat.volume());
        assertEquals(1f, beat.pitch());
        feedback.update(this, runner, 21, 18, false, false);
        feedback.update(this, runner, 30, 12, false, false);
        assertEquals("craftov:misc/blood_2", runner.texture);
        assertEquals(2, runner.beats.size());
        feedback.update(this, runner, 31, 11.99, false, false);
        assertEquals("craftov:misc/blood_3", runner.texture);
        assertEquals(3, runner.beats.size());
        feedback.update(this, runner, 300, 11, false, false);
        assertEquals(4, runner.beats.size());
        feedback.update(this, runner, 301, 35, false, false);
        assertNull(runner.texture);
        assertTrue(runner.warnings.isEmpty());
    }

    @Test void changingPackRestoresOnlyTheDefaultWarningAndKeepsThePulseClock() {
        var original = world.getWorldBorder();
        packed = false;
        vitals.tick(1);
        hit(runner, null, 79, "坠落");
        assertNull(runner.texture);
        assertEquals("minecraft:entity.warden.heartbeat", runner.beats.getFirst().name().asString());
        vitals.tick(6);
        assertEquals(1, runner.warnings.size());
        vitals.tick(7);
        assertTrue(runner.warnings.getFirst() > runner.warnings.getLast());
        assertTrue(runner.warnings.getLast() > original.diameter() / 2);
        packed = true;
        vitals.tick(8);
        assertEquals(original.warningDistance(), runner.warnings.getLast());
        assertEquals("craftov:misc/blood_2", runner.texture);
        vitals.tick(21);
        assertEquals(2, runner.beats.size());
        assertEquals("craftov:status.heartbeat", runner.beats.getLast().name().asString());
        packed = false;
        vitals.tick(22);
        assertNull(runner.texture);
        assertTrue(vitals.pulse(runner));
        assertEquals(original.warningDistance(), runner.warnings.getLast());
        assertEquals(5, runner.warnings.size());
        assertSame(original, world.getWorldBorder());
        world.setWorldBorder(original.withDiameter(500));
        hit(runner, SOURCE, 26, "交战");
        vitals.tick(40);
        assertEquals(5, runner.warnings.size(), "custom border retains its warning distance");
    }

    @Test void sameDimensionTransferBeforeDetachRestoresTheDestinationWarning() {
        packed = false;
        var home = MinecraftServer.getInstanceManager().createInstanceContainer();
        try {
            home.setWorldBorder(home.getWorldBorder().withWarningDistance(9));
            hit(runner, null, 80, "坠落");
            assertTrue(runner.warnings.getFirst() > world.getWorldBorder().diameter() / 2);
            runner.transferredTo(home);
            vitals.tick(1);
            assertEquals(9, runner.warnings.getLast());
            vitals.tick(41);
            assertEquals(2, runner.warnings.size());
            assertEquals(1, runner.beats.size());
        } finally {
            MinecraftServer.getInstanceManager().unregisterInstance(home);
        }
    }

    @Test void disconnectDropsTheFlashButRejoinReadsCurrentHealthAndClosureStopsAllEffects() {
        hit(runner, SOURCE, 70, "交战");
        assertEquals("craftov:misc/hit", runner.texture);
        detach(id);
        assertNull(runner.texture);
        assertTrue(vitals.detachedHit(id, SOURCE, 20));
        var next = join(id);
        vitals.tick(2);
        assertEquals("craftov:misc/blood_3", next.texture);
        assertFalse(vitals.hit(runner, null, 5, "旧连接"));
        assertEquals(1, runner.beats.size());
        assertEquals(1, next.beats.size());
        packed = false;
        vitals.tick(3);
        vitals.close();
        vitals.tick(100);
        assertNull(next.texture);
        assertEquals(world.getWorldBorder().warningDistance(), next.warnings.getLast());
        assertEquals(1, next.beats.size());
    }

    @Test void downedUsesOneQuietBeatAndYieldsToRescueAndElimination() {
        var helper = join(UUID.randomUUID());
        vitals.tick(1);
        hit(runner, SOURCE, 110, "交战");
        assertTrue(vitals.downed(id));
        assertEquals("craftov:misc/blood_3", runner.texture);
        assertEquals(.6f, runner.beats.getFirst().volume());
        vitals.tick(11);
        assertEquals(1, runner.beats.size());
        assertTrue(vitals.assist(helper, runner));
        vitals.tick(21);
        assertEquals(1, runner.beats.size());
        hit(runner, SOURCE, 200, "交战");
        vitals.tick(42);
        assertNull(runner.texture);
        assertEquals(1, runner.beats.size());
        assertEquals(List.of(id), lost);
    }

    @Test void soloAndFriendlyRulesAndSingleElimination() {
        assertEquals("生命 100/100 · 正常", vitals.status(runner));
        hit(runner, id, 110, "同队");
        hit(runner, null, Double.NaN, "无效");
        hit(runner, null, -1, "无效");
        hit(runner, SOURCE, 27, "交战");
        assertEquals("生命 73/100 · 正常", vitals.status(runner));
        hit(runner, SOURCE, 73, "交战");
        hit(runner, SOURCE, 100, "交战");
        vitals.tick(1300);
        assertEquals(List.of(id), lost);
        assertEquals(SOURCE, credit);
        assertFalse(downed(id));
    }

    @Test void conditionReadsRealWoundsAndTimedEffectsWithoutChangingThem() {
        var healthy = vitals.condition(id);
        assertEquals(100, healthy.health());
        assertTrue(healthy.injuries().isEmpty());
        hit(runner, null, 50, "坠落");
        give("painkiller", 1);
        assertTrue(vitals.use(runner));
        vitals.tick(30);
        var snapshot = vitals.condition(id);
        assertEquals(50, snapshot.health());
        assertEquals(List.of(new Vitals.Injury("左腿", false, false, true),
                new Vitals.Injury("右腿", false, false, true)), snapshot.injuries());
        assertThrows(UnsupportedOperationException.class, snapshot.injuries()::clear);
        assertEquals(120, snapshot.painkillerSeconds());
        assertEquals(snapshot, vitals.condition(id));
        assertEquals("生命 50/100 · 正常", vitals.status(runner));
        assertTrue(healthy.injuries().isEmpty());
        vitals.tick(2429);
        assertEquals(1, vitals.condition(id).painkillerSeconds());
        vitals.tick(2430);
        assertEquals(0, vitals.condition(id).painkillerSeconds());
        assertEquals(snapshot.injuries(), vitals.condition(id).injuries());
        assertEquals(1, syncs);
    }

    @Test void conditionKeepsTheEarlierSnapshotWhenAnEffectChanges() {
        var sample = new Vitals(this, new Random() {
            int rolls;
            @Override public double nextDouble() { return rolls++ < 2 ? .15 : 0; }
        });
        try {
            sample.hit(runner, SOURCE, 30, "交战");
            var light = sample.condition(id);
            sample.hit(runner, SOURCE, 30, "交战");
            assertEquals(List.of(new Vitals.Injury("胸部", true, false, false)), light.injuries());
            assertEquals(List.of(new Vitals.Injury("胸部", false, true, false)), sample.condition(id).injuries());
            assertEquals(70, light.health());
            assertEquals(40, sample.condition(id).health());
        } finally {
            sample.close();
        }
    }

    @Test void progressReadsTheExistingUseClockWithoutHealingOrConsuming() {
        assertNull(vitals.progress(UUID.randomUUID()));
        var item = give("medkit_s", 1);
        vitals.tick(40);
        assertTrue(vitals.use(runner));
        assertNull(vitals.progress(id));
        hit(runner, null, 79, "事件");
        assertTrue(vitals.use(runner));
        String label = "使用" + CATALOG.name(item.id);
        var start = vitals.progress(id);
        assertEquals(new Vitals.Progress(label, 60, 60, false), start);
        vitals.tick(99);
        assertEquals(new Vitals.Progress(label, 1, 60, false), vitals.progress(id));
        assertEquals(60, start.remaining());
        assertEquals(21, vitals.health(id));
        assertEquals(0, syncs);
        vitals.switched(runner);
        assertNull(vitals.progress(id));
        assertSame(item, inventory(id).at(3));
        assertTrue(vitals.use(runner));
        vitals.tick(159);
        assertNull(vitals.progress(id));
        assertEquals(81, vitals.health(id));
        assertEquals(1, syncs);
    }

    @Test void downHelpFollowsTheLiveSquadAndCarriedKitWithoutSpendingIt() {
        var helper = join(UUID.randomUUID());
        var outsider = join(UUID.randomUUID());
        team.remove(outsider.getUuid());
        var kit = give("revive_kit", 1);
        assertTrue(inventory(id).accept(new ItemRecord("rig_1", 1), -1));
        assertTrue(inventory(id).move(3, 9));
        vitals.tick(10);
        hit(runner, SOURCE, 100, "交战");
        assertEquals("倒地 · 求援或自救 /cv revive", vitals.progress(id).label());
        assertTrue(runner.messages.isEmpty());
        assertTrue(vitals.assist(helper, runner));
        vitals.tick(20);
        assertEquals("被救援", vitals.progress(id).label());
        assertFalse(vitals.selfRevive(runner));
        detach(helper.getUuid());
        vitals.tick(25);
        assertEquals(new Vitals.Progress("倒地 · 自救 /cv revive", 1195, 1200, true), vitals.progress(id));
        assertNull(vitals.progress(outsider.getUuid()));
        assertTrue(outsider.messages.isEmpty());
        var back = join(helper.getUuid());
        vitals.tick(30);
        assertEquals("倒地 · 求援或自救 /cv revive", vitals.progress(id).label());
        assertTrue(inventory(back.getUuid()).accept(new ItemRecord("revive_kit", 1), -1));
        hit(back, SOURCE, 100, "交战");
        assertEquals("倒地 · 自救 /cv revive", vitals.progress(id).label());
        assertFalse(runner.messages.getLast().contains("右键救援"));
        assertTrue(runner.strips.isEmpty());
        assertSame(kit, inventory(id).at(9));
        assertEquals(0, syncs);
    }

    @Test void noKitAndNoHelperNeverAdvertiseAnUnavailableOption() {
        var helper = join(UUID.randomUUID());
        give("revive_kit", 1);
        assertTrue(inventory(id).protect(3));
        hit(runner, SOURCE, 100, "交战");
        assertEquals("倒地 · 等待队友救援", vitals.progress(id).label());
        assertTrue(runner.messages.isEmpty());
        detach(helper.getUuid());
        assertEquals("倒地 · 暂无救援", vitals.progress(id).label());
        vitals.tick(1);
        assertNull(vitals.progress(id));
        assertEquals(List.of(id), lost);
        assertEquals("revive_kit", inventory(id).secure().getFirst().id);
    }

    @Test void textAndGraphicAdviceStopOfferingTheCommandAtTheExactDeadline() {
        packed = false;
        var kit = give("revive_kit", 1);
        hit(runner, SOURCE, 100, "交战");
        vitals.tick(1119);
        assertEquals("倒地 · 自救 /cv revive", vitals.progress(id).label());
        assertTrue(runner.strips.getLast().contains("自救 /cv revive"));
        vitals.tick(1120);
        assertEquals("倒地 · 自救时间不足", vitals.progress(id).label());
        vitals.tick(1125);
        assertTrue(runner.strips.getLast().contains("自救时间不足"));
        assertFalse(runner.strips.getLast().contains("/cv revive"));
        var helper = join(UUID.randomUUID());
        vitals.tick(1130);
        assertEquals("倒地 · 自救时间不足，请呼救", vitals.progress(id).label());
        assertTrue(runner.strips.getLast().contains("自救时间不足，请呼救"));
        assertTrue(vitals.assist(helper, runner));
        vitals.tick(1135);
        assertEquals("被救援", vitals.progress(id).label());
        assertTrue(runner.strips.getLast().contains("队友正在救援你"));
        assertSame(kit, inventory(id).at(3));
        vitals.tick(1230);
        assertNull(vitals.progress(id));
        assertEquals("", runner.strips.getLast());
        assertEquals(List.of("正在救援 · 5 秒", ""), helper.strips);
        assertTrue(lost.isEmpty());
    }

    @Test void tiedDeadlinesExpireBeforeSelfRecoveryCanConsumeTheKit() {
        var kit = give("revive_kit", 1);
        vitals.tick(10);
        hit(runner, SOURCE, 100, "交战");
        vitals.tick(1130);
        assertTrue(vitals.selfRevive(runner));
        vitals.tick(1209);
        assertEquals(new Vitals.Progress("自救时间不足", 1, 1200, true), vitals.progress(id));
        vitals.tick(1210);
        assertNull(vitals.progress(id));
        assertEquals(List.of(id), lost);
        assertSame(kit, inventory(id).at(3));
    }

    @Test void selfReviveShowsTheEarlierDeadlineEvenOnATie() {
        var kit = give("revive_kit", 1);
        vitals.tick(10);
        hit(runner, SOURCE, 100, "交战");
        vitals.tick(1130);
        assertTrue(vitals.use(runner));
        assertEquals(new Vitals.Progress("自救时间不足", 80, 1200, true), vitals.progress(id));
        vitals.switched(runner);
        vitals.tick(1190);
        assertTrue(vitals.selfRevive(runner));
        assertEquals(new Vitals.Progress("自救时间不足", 20, 1200, true), vitals.progress(id));
        vitals.tick(1210);
        assertNull(vitals.progress(id));
        assertSame(kit, inventory(id).at(3));
        assertEquals(List.of(id), lost);
    }

    @Test void selfReviveHidesTheLiveDownClockUntilCancellationOrCompletion() {
        var kit = give("revive_kit", 1);
        vitals.tick(10);
        hit(runner, SOURCE, 100, "交战");
        assertEquals(new Vitals.Progress("倒地 · 自救 /cv revive", 1200, 1200, true), vitals.progress(id));
        assertTrue(vitals.use(runner));
        vitals.tick(49);
        assertEquals(new Vitals.Progress("自救", 41, 80, false), vitals.progress(id));
        vitals.switched(runner);
        assertEquals(new Vitals.Progress("倒地 · 自救 /cv revive", 1161, 1200, true), vitals.progress(id));
        assertSame(kit, inventory(id).at(3));
        assertTrue(vitals.selfRevive(runner));
        vitals.tick(128);
        assertEquals(new Vitals.Progress("自救", 1, 80, false), vitals.progress(id));
        vitals.tick(129);
        assertNull(vitals.progress(id));
        assertEquals(35, vitals.health(id));
        assertEquals(1, syncs);
        assertEquals(List.of("自救成功 · 生命 35/100"), runner.strips);
        assertTrue(runner.messages.stream().noneMatch(line -> line.contains("已使用") || line.contains("已被救起")));
    }

    @Test void recoveryUsesTheCurrentPackStateForEachLife() {
        packed = false;
        give("revive_kit", 1);
        vitals.tick(10);
        hit(runner, SOURCE, 100, "交战");
        assertTrue(runner.messages.getLast().contains("自救 /cv revive"));
        assertTrue(vitals.selfRevive(runner));
        vitals.tick(90);
        assertEquals(35, vitals.health(id));
        assertEquals(1, runner.messages.stream().filter(line -> line.startsWith("已使用自救注射器")).count());
        assertTrue(runner.messages.stream().noneMatch(line -> line.contains("已被救起")));
        give("revive_kit", 1);
        hit(runner, SOURCE, 35, "交战");
        assertTrue(vitals.selfRevive(runner));
        packed = true;
        vitals.tick(170);
        assertEquals("自救成功 · 生命 20/100", runner.strips.getLast());
        vitals.remove(id);
        assertEquals("", runner.strips.getLast());
        assertEquals(1, runner.messages.stream().filter(line -> line.startsWith("已使用自救注射器")).count());
    }

    @Test void expiredRecoveryDoesNotClearALaterMessage() {
        give("revive_kit", 1);
        vitals.tick(10);
        hit(runner, SOURCE, 100, "交战");
        assertTrue(vitals.selfRevive(runner));
        vitals.tick(90);
        vitals.tick(150);
        runner.sendActionBar(Component.text("新消息"));
        vitals.remove(id);
        assertEquals("新消息", runner.strips.getLast());
    }

    @Test void bothRescueViewsKeepTheOriginalMedicDurationAndReleaseTogether() {
        var helper = join(UUID.randomUUID());
        UUID who = helper.getUuid();
        operators.put(who, Operator.MEDIC);
        vitals.tick(50);
        hit(runner, SOURCE, 100, "交战");
        vitals.tick(70);
        assertTrue(vitals.assist(helper, runner));
        assertEquals(new Vitals.Progress("被救援", 67, 67, false), vitals.progress(id));
        assertEquals(new Vitals.Progress("救援队友", 67, 67, false), vitals.progress(who));
        operators.remove(who);
        vitals.tick(136);
        assertEquals(new Vitals.Progress("被救援", 1, 67, false), vitals.progress(id));
        assertEquals(new Vitals.Progress("救援队友", 1, 67, false), vitals.progress(who));
        assertTrue(vitals.blocksSlide(who));
        vitals.tick(137);
        assertNull(vitals.progress(id));
        assertNull(vitals.progress(who));
        assertFalse(vitals.blocksSlide(who));
        assertEquals(List.of("队友已救起你 · 生命 35/100"), runner.strips);
        assertTrue(runner.messages.stream().noneMatch(line -> line.contains("已被救起")));
        hit(runner, SOURCE, 35, "交战");
        assertEquals(List.of("队友已救起你 · 生命 35/100", ""), runner.strips);
        assertEquals(new Vitals.Progress("倒地 · 等待队友救援", 600, 600, true), vitals.progress(id));
        hit(runner, SOURCE, .125, "交战");
        assertEquals(new Vitals.Progress("倒地 · 等待队友救援", 599, 600, true), vitals.progress(id));
        assertTrue(vitals.assist(helper, runner));
        vitals.tick(150);
        assertEquals(new Vitals.Progress("救援队友", 87, 100, false), vitals.progress(who));
        hit(helper, SOURCE, 1, "交战");
        assertNull(vitals.progress(who));
        assertEquals(new Vitals.Progress("倒地 · 等待队友救援", 599, 600, true), vitals.progress(id));
    }

    @Test void textRescueClearsOnCancellationAndCannotEraseTheReplacement() {
        packed = false;
        var first = join(UUID.randomUUID());
        var second = join(UUID.randomUUID());
        hit(first, SOURCE, 100, "交战");
        hit(second, SOURCE, 100, "交战");
        assertTrue(vitals.assist(runner, first));
        vitals.tick(21);
        assertEquals("正在救援 · 4 秒", runner.strips.getLast());
        assertTrue(vitals.assist(runner, second));
        vitals.tick(22);
        assertEquals("正在救援 · 5 秒", runner.strips.getLast());
        int sent = runner.strips.size();
        detach(first.getUuid());
        assertEquals(sent, runner.strips.size());
        runner.feet = runner.feet.add(.6, 0, 0);
        vitals.tick(23);
        assertEquals("", runner.strips.getLast());
        assertEquals(sent + 1, runner.strips.size());
        assertTrue(second.strips.getLast().contains("等待队友救援"));
        assertTrue(vitals.assist(runner, second));
        vitals.tick(24);
        assertEquals("正在救援 · 5 秒", runner.strips.getLast());
        detach(second.getUuid());
        assertEquals("", runner.strips.getLast());
    }

    @Test void noRescueStripMeansNoBlankingOtherActions() {
        var patient = join(UUID.randomUUID());
        hit(patient, SOURCE, 100, "交战");
        assertTrue(vitals.assist(runner, patient));
        vitals.tick(3);
        hit(runner, SOURCE, 1, "交战");
        assertTrue(runner.strips.isEmpty());
        packed = false;
        runner.sendActionBar(Component.text("其他提示"));
        assertTrue(vitals.assist(runner, patient));
        detach(patient.getUuid());
        assertEquals(List.of("其他提示"), runner.strips);
    }

    @Test void retargetingMovementAndEitherDisconnectClearOnlyTheAffectedRescue() {
        var first = join(UUID.randomUUID());
        var second = join(UUID.randomUUID());
        hit(first, SOURCE, 100, "交战");
        hit(second, SOURCE, 100, "交战");
        assertTrue(vitals.assist(runner, first));
        vitals.tick(20);
        assertTrue(vitals.assist(runner, second));
        assertEquals(new Vitals.Progress("倒地 · 等待队友救援", 1200, 1200, true), vitals.progress(first.getUuid()));
        assertEquals(new Vitals.Progress("被救援", 100, 100, false), vitals.progress(second.getUuid()));
        assertEquals(new Vitals.Progress("救援队友", 100, 100, false), vitals.progress(id));
        runner.feet = runner.feet.add(.6, 0, 0);
        vitals.tick(21);
        assertNull(vitals.progress(id));
        assertEquals(new Vitals.Progress("倒地 · 等待队友救援", 1179, 1200, true), vitals.progress(second.getUuid()));
        assertTrue(vitals.assist(runner, second));
        detach(second.getUuid());
        assertNull(vitals.progress(second.getUuid()));
        assertNull(vitals.progress(id));
        assertTrue(vitals.assist(runner, first));
        detach(id);
        assertNull(vitals.progress(id));
        assertEquals(new Vitals.Progress("倒地 · 暂无救援", 1199, 1200, true), vitals.progress(first.getUuid()));
        join(id);
        var rejoined = join(second.getUuid());
        vitals.tick(40);
        assertNull(vitals.progress(id));
        assertEquals(new Vitals.Progress("倒地 · 等待队友救援", 1160, 1200, true), vitals.progress(rejoined.getUuid()));
        vitals.remove(rejoined.getUuid());
        assertNull(vitals.progress(rejoined.getUuid()));
        vitals.close();
        assertNull(vitals.progress(first.getUuid()));
    }

    @Test void conditionFollowsTheActualDownAndRescueTimers() {
        Actor helper = join(UUID.randomUUID());
        hit(runner, SOURCE, 100, "交战");
        var first = vitals.condition(id);
        assertEquals(1, first.health());
        assertEquals(1, first.downs());
        assertEquals(60, first.downSeconds());
        vitals.tick(21);
        assertEquals(59, vitals.condition(id).downSeconds());
        assertTrue(vitals.assist(helper, runner));
        vitals.tick(120);
        assertEquals(1, vitals.condition(id).rescueSeconds());
        assertEquals(59, vitals.condition(id).downSeconds());
        vitals.tick(121);
        assertEquals(0, vitals.condition(id).rescueSeconds());
        assertEquals(0, vitals.condition(id).downSeconds());
        assertEquals(35, vitals.condition(id).health());
        assertEquals(60, first.downSeconds());
        hit(runner, SOURCE, 100, "交战");
        assertEquals(2, vitals.condition(id).downs());
        assertEquals(30, vitals.condition(id).downSeconds());
    }

    @Test void twoRescuesThenLethalAndNoDuplicateCredit() {
        Actor helper = join(UUID.randomUUID());
        helper.feet = helper.feet.add(2, 0, 0);
        vitals.tick(10);
        for (int i = 0; i < 2; i++) {
            long start = 10 + 120L * i;
            vitals.tick(start);
            hit(runner, SOURCE, 100, "交战");
            assertEquals("生命 1/100 · 倒地", vitals.status(runner));
            assertEquals(EntityPose.SWIMMING, runner.getPose());
            assertTrue(vitals.assist(helper, runner));
            vitals.tick(start + 99);
            assertTrue(vitals.assist(helper, runner));
            assertTrue(downed(id));
            vitals.tick(start + 100);
            assertEquals("生命 " + (i == 0 ? 35 : 20) + "/100 · 正常", vitals.status(runner));
            assertEquals(EntityPose.SNEAKING, runner.getPose());
            vitals.tick(start + 112);
            assertEquals(EntityPose.STANDING, runner.getPose());
        }
        hit(runner, SOURCE, 20, "交战");
        assertEquals(List.of(id), lost);
    }

    @Test void timeoutAndFurtherDamageWhileDownKeepCredit() {
        join(UUID.randomUUID());
        vitals.tick(20);
        hit(runner, SOURCE, 100, "交战");
        hit(runner, null, 10, "坠落");
        vitals.tick(1099);
        assertTrue(downed(id));
        vitals.tick(1100);
        assertEquals(List.of(id), lost);
        assertEquals(SOURCE, credit);
    }

    @Test void rescuePromptIsReadOnlyAndRequiresAnAvailableReachableSquadmate() {
        Actor helper = join(UUID.randomUUID());
        assertFalse(vitals.canAssist(helper, runner));
        hit(runner, SOURCE, 100, "交战");
        helper.feet = runner.feet.add(0, 1, 0);
        assertFalse(vitals.canAssist(helper, runner));
        helper.feet = runner.feet.add(2.21, 0, 0);
        assertFalse(vitals.canAssist(helper, runner));
        helper.feet = runner.feet.add(1, 0, 0);
        helper.visible = false;
        assertFalse(vitals.canAssist(helper, runner));
        helper.visible = true;
        assertTrue(vitals.canAssist(helper, runner));
        vitals.tick(100);
        assertTrue(vitals.canAssist(helper, runner));
        assertTrue(vitals.assist(helper, runner));
        assertFalse(vitals.canAssist(helper, runner));
        assertFalse(vitals.canAssist(runner, helper));
    }

    @Test void rescueChecksHeightDistanceVisibilityMovementAndDamage() {
        Actor helper = join(UUID.randomUUID());
        hit(runner, SOURCE, 100, "交战");
        helper.feet = runner.feet.add(0, 1, 0);
        vitals.assist(helper, runner);
        vitals.tick(100);
        helper.feet = runner.feet.add(2.21, 0, 0);
        vitals.assist(helper, runner);
        vitals.tick(200);
        helper.feet = runner.feet.add(1, 0, 0);
        helper.visible = false;
        vitals.assist(helper, runner);
        vitals.tick(300);
        helper.visible = true;
        vitals.assist(helper, runner);
        helper.feet = helper.feet.add(.51, 0, 0);
        vitals.tick(400);
        vitals.assist(helper, runner);
        hit(helper, SOURCE, 1, "交战");
        vitals.tick(500);
        assertTrue(downed(id));
        assertTrue(vitals.assist(helper, runner));
        vitals.tick(600);
        assertFalse(downed(id));
        assertTrue(lost.isEmpty());
    }

    @Test void offlineEventKeepsItsSourceAndDoesNotCreditAnEarlierOpponent() {
        join(UUID.randomUUID());
        vitals.tick(5);
        detach(id);
        vitals.detachedHit(id, SOURCE, 20);
        vitals.detachedHit(id, null, 80);
        vitals.detachedHit(id, null, 80);
        assertEquals(List.of(id), lost);
        assertNull(credit);
        assertFalse(downed(id));
        var history = vitals.recap(id);
        assertEquals(2, history.total());
        var last = history.entries().getLast();
        assertTrue(last.offline());
        assertEquals("区域事件", last.source());
        assertEquals(InjuryRecap.Result.ELIMINATED, last.result());
    }

    @Test void onlyAcceptedCurrentConnectionHitsCanBeConfirmed() {
        var mate = join(UUID.randomUUID());
        vitals.tick(5);
        assertFalse(vitals.hit(runner, mate.getUuid(), 5, "交战"));
        assertFalse(vitals.hit(runner, SOURCE, 0, "交战"));
        assertFalse(vitals.hit(runner, SOURCE, Double.NaN, "交战"));
        assertTrue(vitals.hit(runner, SOURCE, 5, "交战"));
        detach(id);
        var replacement = join(id);
        vitals.tick(6);
        assertFalse(vitals.hit(runner, SOURCE, 5, "交战"));
        assertTrue(vitals.hit(replacement, SOURCE, 5, "交战"));
        assertEquals(90, vitals.health(id));
    }

    @Test void detachedDamageBelongsToTheSeatAndStopsAtRejoinOrSettlement() {
        var helper = join(UUID.randomUUID());
        vitals.tick(5);
        assertFalse(vitals.detachedHit(id, SOURCE, 5));
        assertEquals(100, vitals.health(id));
        detach(id);
        assertFalse(vitals.detachedHit(id, helper.getUuid(), 40));
        assertFalse(vitals.detachedHit(id, id, 100));
        assertFalse(vitals.detachedHit(id, SOURCE, Double.NaN));
        assertEquals(100, vitals.health(id));
        assertTrue(vitals.detachedHit(id, SOURCE, 21));
        assertEquals(79, vitals.health(id));
        join(id);
        vitals.tick(6);
        assertFalse(vitals.detachedHit(id, SOURCE, 100));
        assertEquals(79, vitals.health(id));
        detach(id);
        assertTrue(vitals.detachedHit(id, SOURCE, 79));
        assertFalse(vitals.detachedHit(id, SOURCE, 100));
        vitals.tick(50);
        assertEquals(List.of(id), lost);
        assertEquals(SOURCE, credit);
        assertFalse(downed(id));
    }

    @Test void disconnectPreservesDownCountAndClockButCancelsRescue() {
        Actor helper = join(UUID.randomUUID());
        hit(runner, SOURCE, 100, "交战");
        vitals.assist(helper, runner);
        vitals.tick(100);
        hit(runner, SOURCE, 100, "交战");
        vitals.assist(helper, runner);
        vitals.tick(180);
        detach(id);
        vitals.tick(280);
        Actor rejoined = join(id);
        vitals.tick(281);
        assertTrue(downed(id));
        assertEquals(EntityPose.SWIMMING, rejoined.getPose());
        hit(runner, SOURCE, 1000, "旧连接");
        vitals.tick(779);
        assertTrue(lost.isEmpty());
        vitals.tick(780);
        assertEquals(List.of(id), lost);
    }

    @Test void selfReviveRequiresCarriedSupplyAndConsumesExactlyOnce() {
        give("revive_kit", 1);
        assertTrue(vitals.use(runner));
        vitals.tick(100);
        assertNotNull(inventory(id).at(3));
        hit(runner, SOURCE, 100, "交战");
        assertTrue(downed(id));
        assertTrue(vitals.use(runner));
        vitals.tick(179);
        assertTrue(vitals.use(runner));
        vitals.tick(180);
        vitals.tick(180);
        assertEquals("生命 35/100 · 正常", vitals.status(runner));
        assertNull(inventory(id).at(3));
        assertEquals(1, syncs);
        hit(runner, SOURCE, 35, "交战");
        assertEquals(List.of(id), lost);
    }

    @Test void selfReviveFromBackpackStaysInPlaceAndConsumesOnce() {
        Cargo bag = inventory(id);
        assertTrue(bag.accept(new ItemRecord("pack_1", 1), -1));
        var kit = give("revive_kit", 1);
        assertTrue(bag.move(3, 18));
        var other = give("painkiller", 2);
        assertFalse(vitals.selfRevive(runner));
        hit(runner, SOURCE, 100, "交战");
        assertTrue(vitals.selfRevive(runner));
        assertEquals(3, runner.getHeldSlot());
        assertTrue(vitals.use(runner));
        vitals.tick(35);
        runner.refreshHeldSlot((byte) 4);
        vitals.switched(runner);
        assertFalse(vitals.selfRevive(runner));
        vitals.tick(79);
        assertSame(kit, bag.at(18));
        assertTrue(downed(id));
        assertEquals(0, syncs);
        vitals.tick(80);
        vitals.tick(81);
        assertEquals("生命 35/100 · 正常", vitals.status(runner));
        assertNull(bag.at(18));
        assertSame(other, bag.at(3));
        assertEquals(2, other.amount);
        assertEquals(4, runner.getHeldSlot());
        assertEquals(1, syncs);
    }

    @Test void replacementOfSameKindInRigDoesNotInheritProgress() {
        Cargo bag = inventory(id);
        assertTrue(bag.accept(new ItemRecord("rig_1", 1), -1));
        var original = give("revive_kit", 1);
        assertTrue(bag.move(3, 9));
        hit(runner, SOURCE, 100, "交战");
        assertTrue(vitals.selfRevive(runner));
        vitals.tick(79);
        assertTrue(bag.move(9, 10));
        var replacement = give("revive_kit", 1);
        assertTrue(bag.move(3, 9));
        vitals.tick(80);
        assertTrue(downed(id));
        assertSame(original, bag.at(10));
        assertSame(replacement, bag.at(9));
        assertEquals(0, syncs);
        assertTrue(vitals.selfRevive(runner));
        vitals.tick(159);
        assertTrue(downed(id));
        vitals.tick(160);
        assertFalse(downed(id));
        assertNull(bag.at(9));
        assertSame(original, bag.at(10));
        assertEquals(1, syncs);
    }

    @Test void selfReviveRejectsSecureStorageUnrelatedItemsAndTeammateRescue() {
        Actor helper = join(UUID.randomUUID());
        give("revive_kit", 1);
        assertTrue(inventory(id).protect(3));
        var other = give("adrenaline", 1);
        hit(runner, SOURCE, 100, "交战");
        assertFalse(vitals.selfRevive(runner));
        assertTrue(vitals.use(runner));
        vitals.tick(30);
        assertFalse(vitals.boosted(id));
        assertTrue(vitals.assist(helper, runner));
        assertTrue(inventory(id).accept(new ItemRecord("revive_kit", 1), -1));
        assertFalse(vitals.selfRevive(runner));
        vitals.tick(130);
        assertFalse(downed(id));
        assertEquals(0, syncs);
        assertSame(other, inventory(id).at(3));
        assertEquals("revive_kit", inventory(id).at(4).id);
        assertEquals("revive_kit", inventory(id).secure().getFirst().id);
    }

    @Test void selfReviveDoesNotContinueAcrossConnections() {
        var kit = give("revive_kit", 1);
        hit(runner, SOURCE, 100, "交战");
        assertTrue(vitals.selfRevive(runner));
        vitals.tick(75);
        detach(id);
        var replacement = join(id);
        vitals.tick(80);
        assertTrue(downed(id));
        assertSame(kit, inventory(id).at(3));
        assertFalse(vitals.selfRevive(runner));
        assertTrue(vitals.selfRevive(replacement));
        vitals.tick(160);
        assertFalse(downed(id));
        assertEquals(1, syncs);
    }

    @Test void sameTickSwitchBackCancelsHeldUseButLateOldConnectionCannot() {
        var item = give("adrenaline", 1);
        assertTrue(vitals.use(runner));
        vitals.tick(29);
        runner.refreshHeldSlot((byte) 4);
        vitals.switched(runner);
        runner.refreshHeldSlot((byte) 3);
        vitals.switched(runner);
        vitals.tick(30);
        assertSame(item, inventory(id).at(3));
        assertFalse(vitals.boosted(id));
        assertEquals(0, syncs);
        detach(id);
        Actor replacement = join(id);
        assertTrue(vitals.use(replacement));
        vitals.switched(runner);
        vitals.tick(60);
        assertTrue(vitals.boosted(id));
        assertEquals(20, vitals.condition(id).adrenalineSeconds());
        assertEquals(1, syncs);
        vitals.tick(460);
        assertEquals(0, vitals.condition(id).adrenalineSeconds());
        assertFalse(vitals.boosted(id));
    }

    @Test void pooledKitUsesOnlyActualHealingAndPersistsOverReconnect() {
        ItemRecord item = give("medkit_s", 1);
        item.extraJson = "{\"color\":2}";
        assertTrue(vitals.use(runner));
        vitals.tick(60);
        assertEquals(0, syncs);
        hit(runner, null, 79, "事件");
        assertTrue(vitals.use(runner));
        vitals.tick(119);
        assertEquals("生命 21/100 · 正常", vitals.status(runner));
        vitals.tick(120);
        assertEquals(60, item.dura);
        assertEquals("生命 81/100 · 正常", vitals.status(runner));
        vitals.use(runner);
        detach(id);
        vitals.tick(200);
        assertEquals(60, item.dura);
        Actor replacement = join(id);
        vitals.tick(201);
        assertEquals("生命 81/100 · 正常", vitals.status(replacement));
        vitals.use(replacement);
        vitals.tick(261);
        assertEquals(41, item.dura);
        assertEquals("{\"color\":2}", item.extraJson);
        assertEquals(2, syncs);
        assertEquals("生命 100/100 · 正常", vitals.status(replacement));
    }

    @Test void swappingItemsOrHeldSlotsCancelsConsumption() {
        give("painkiller", 2);
        assertTrue(vitals.use(runner));
        runner.refreshHeldSlot((byte) 4);
        vitals.tick(5);
        runner.refreshHeldSlot((byte) 3);
        vitals.tick(35);
        assertEquals(0, syncs);
        assertTrue(vitals.use(runner));
        Cargo bag = inventory(id);
        assertTrue(bag.move(3, 4));
        assertTrue(bag.accept(new ItemRecord("adrenaline", 1), -1));
        vitals.tick(65);
        assertEquals(0, syncs);
        assertEquals("adrenaline", bag.at(3).id);
        assertEquals(2, bag.at(4).amount);
    }

    @Test void effectsExpireAndCleanupIsIdempotent() {
        var speed = runner.getAttribute(Attribute.MOVEMENT_SPEED);
        double initial = speed.getValue();
        give("painkiller", 2);
        hit(runner, null, 25, "坠落");
        assertTrue(speed.getValue() < initial);
        vitals.use(runner);
        vitals.tick(30);
        assertEquals(1, inventory(id).at(3).amount);
        assertEquals(initial, speed.getValue(), .00001);
        vitals.tick(2430);
        assertTrue(speed.getValue() < initial);
        vitals.close();
        vitals.close();
        assertEquals(initial, speed.getValue(), .00001);
        assertFalse(vitals.use(runner));
        assertFalse(downed(id));
    }

    @Test void injuriesUseConfiguredPricesAndOnePartPriority() {
        Wounds wounds = new Wounds();
        wounds.add(CHEST, LIGHT_BLEED, SOURCE);
        wounds.add(LEFT_LEG, FRACTURE, null);
        wounds.add(LEFT_LEG, HEAVY_BLEED, SOURCE);
        wounds.add(LEFT_LEG, LIGHT_BLEED, null);
        assertEquals(3.6, wounds.bleed(), .001);
        var surgery = wounds.plan(RULES.meds().get("surgery"), 160, 50, RULES.costs());
        assertEquals(2, surgery.treated());
        assertEquals(20, surgery.heal());
        assertEquals(60, surgery.remaining());
        assertEquals(1, surgery.after().bleed());
        assertEquals(0, surgery.after().legs());
        var kit = wounds.plan(RULES.meds().get("medkit_l"), 15, 0, RULES.costs());
        assertEquals(0, kit.remaining());
        assertEquals(1, kit.treated());
        assertEquals(1, kit.after().bleed());
        assertEquals(3.6, wounds.bleed(), .001);
    }

    @Test void detachedDownTimesOutWithoutRetainingAPlayer() {
        join(UUID.randomUUID());
        vitals.tick(73);
        hit(runner, SOURCE, 100, "交战");
        detach(id);
        vitals.tick(1272);
        assertTrue(downed(id));
        vitals.tick(1273);
        vitals.tick(1400);
        assertEquals(List.of(id), lost);
        assertEquals(SOURCE, credit);
        assertFalse(downed(id));
    }

    @Test void seatStateCannotLeakBetweenRaidsOrSurviveRemoval() {
        join(UUID.randomUUID());
        hit(runner, SOURCE, 100, "交战");
        Vitals next = new Vitals(this);
        assertTrue(downed(id));
        assertFalse(next.downed(id));
        assertEquals("生命 100/100 · 正常", next.status(runner));
        vitals.remove(id);
        vitals.remove(id);
        vitals.tick(1800);
        assertTrue(lost.isEmpty());
        assertFalse(downed(id));
        next.close();
    }

    @Test void depletedMedkitPaysOnlyOnceAndCannotHealPastItsRemainingPool() {
        ItemRecord kit = give("medkit_s", 1);
        kit.dura = 7.0;
        hit(runner, null, 15, "事件");
        assertTrue(vitals.use(runner));
        vitals.tick(60);
        vitals.tick(60);
        assertEquals("生命 92/100 · 正常", vitals.status(runner));
        assertNull(inventory(id).at(3));
        assertFalse(vitals.use(runner));
        assertEquals(1, syncs);
    }

    @Test void losingLastStandingAllyEndsDownUnlessSelfRescueIsAvailable() {
        var mate = join(UUID.randomUUID());
        hit(runner, SOURCE, 100, "交战");
        assertTrue(vitals.assist(mate, runner));
        detach(mate.getUuid());
        vitals.tick(1);
        assertEquals(List.of(id), lost);
        assertEquals(SOURCE, credit);
    }

    @Test void missingWoundsNeverConsumeSuppliesAndInjuriesCostPoolFirst() {
        give("bandage", 2);
        hit(runner, null, 40, "事件");
        assertTrue(vitals.use(runner));
        vitals.tick(60);
        assertEquals(2, inventory(id).at(3).amount);
        assertEquals(0, syncs);
        var wounds = new Wounds();
        wounds.add(CHEST, LIGHT_BLEED, SOURCE);
        var plan = wounds.plan(RULES.meds().get("medkit_s"), 60, 100, RULES.costs());
        assertEquals(45, plan.heal());
        assertEquals(0, plan.remaining());
        assertEquals(0, plan.after().bleed());
        assertNull(plan.after().source());
    }

    @Test void engineerReducesWearOnTheRaidCopyOnly() {
        var p = new Profile(id, "Runner");
        CATALOG.starter(p);
        double before = p.loadout.get(Cargo.ARMOR).dura;
        var bag = new Cargo(CATALOG, p, true);
        cargo.put(id, bag);
        var actions = new Actions(this, GuardLayout.EMPTY, new Cooldowns());
        try {
            operators.put(id, Operator.ENGINEER);
            actions.hit(runner, id, 20, "同队");
            actions.hit(runner, SOURCE, 20, "交战");
            assertEquals(before - 4.5, bag.at(Cargo.ARMOR).dura);
            operators.put(id, Operator.RECON);
            actions.hit(runner, null, 20, "守卫");
            assertEquals(before - 10.5, bag.at(Cargo.ARMOR).dura);
            assertEquals(before, p.loadout.get(Cargo.ARMOR).dura);
        } finally {
            actions.close();
        }
    }

    @Test void pulseOnlyReachesStandingSquadMembersIncludingTheBoundary() {
        operators.put(id, Operator.MEDIC);
        var near = join(UUID.randomUUID());
        var far = join(UUID.randomUUID());
        var down = join(UUID.randomUUID());
        var enemy = join(UUID.randomUUID());
        team.remove(enemy.getUuid());
        near.feet = runner.feet.add(8, 0, 0);
        far.feet = runner.feet.add(8.01, 0, 0);
        for (var p : players()) hit(p, null, 40, "事件");
        hit(down, null, 60, "事件");
        var cooldowns = new Cooldowns();
        var skills = new Skills(this, cooldowns, vitals, e -> false);
        skills.use(runner, 100);
        skills.use(runner, 101);
        assertEquals("生命 90/100 · 正常", vitals.status(runner));
        assertEquals(vitals.status(runner), vitals.status(near));
        assertEquals("生命 60/100 · 正常", vitals.status(far));
        assertEquals(vitals.status(far), vitals.status(enemy));
        assertEquals("生命 1/100 · 倒地", vitals.status(down));
        operators.put(down.getUuid(), Operator.MEDIC);
        skills.use(down, 110);
        assertEquals(0, cooldowns.left(down.getUuid(), 110));
        detach(id);
        skills.use(runner, 1400);
        assertEquals(0, cooldowns.left(id, 1400));
        skills.close();
    }

    @Test void medicSavesPoolAndCompletesRescueAtTheFirstWholeTick() {
        operators.put(id, Operator.MEDIC);
        var mate = join(UUID.randomUUID());
        var kit = give("medkit_s", 1);
        kit.dura = 30.0;
        hit(runner, null, 12, "事件");
        assertTrue(vitals.use(runner));
        vitals.tick(60);
        assertEquals(20.0, kit.dura, .00001);
        assertEquals("生命 100/100 · 正常", vitals.status(runner));
        hit(mate, null, 100, "事件");
        assertTrue(vitals.assist(runner, mate));
        vitals.tick(126);
        assertTrue(downed(mate.getUuid()));
        vitals.tick(127);
        assertFalse(downed(mate.getUuid()));
    }

    @Test void pulseRemovesBothBleedsAndCreditButNotFractures() {
        var wounds = new Wounds();
        wounds.add(CHEST, HEAVY_BLEED, SOURCE);
        wounds.add(LEFT_LEG, LIGHT_BLEED, SOURCE);
        wounds.add(LEFT_LEG, FRACTURE, SOURCE);
        wounds.clearBleeds();
        assertNull(wounds.source());
        assertEquals(0, wounds.bleed());
        assertEquals(1, wounds.legs());
    }

    @Test void squadMessagesUseDisplayNamesWithoutChangingIdentity() {
        Actor mate = join(UUID.randomUUID());
        Actor enemy = join(UUID.randomUUID());
        team.remove(enemy.getUuid());
        operators.put(id, Operator.MEDIC);
        var skills = new Skills(this, new Cooldowns(), vitals, e -> false);
        skills.use(runner, 1);
        assertTrue(mate.messages.contains("雨天 的急救脉冲 +30"));
        hit(mate, null, 100, "事件");
        assertTrue(vitals.assist(runner, mate));
        assertTrue(runner.messages.stream().anyMatch(line -> line.contains("队友 雪夜 倒地")));
        assertTrue(runner.messages.stream().anyMatch(line -> line.contains("正在救援 雪夜")));
        assertTrue(enemy.messages.isEmpty());
        assertEquals("Runner", runner.getUsername());
        assertEquals(id, runner.getUuid());
        skills.close();
    }

    @Test void rushFollowsTheSeatButOnlyItsCooldownFollowsTheAccount() {
        operators.put(id, Operator.VANGUARD);
        var clocks = new Cooldowns();
        var skills = new Skills(this, clocks, vitals, e -> false);
        skills.use(runner, 10);
        skills.disconnect(id);
        assertTrue(skills.sprinting(id, 169));
        assertFalse(skills.sprinting(id, 170));
        skills.close();
        assertFalse(skills.sprinting(id, 20));
        operators.put(id, Operator.MEDIC);
        var next = new Skills(this, clocks, vitals, e -> false);
        next.use(runner, 809);
        assertEquals(1, clocks.left(id, 809));
        next.use(runner, 810);
        assertEquals(60, clocks.left(id, 810));
        next.close();
    }
}
