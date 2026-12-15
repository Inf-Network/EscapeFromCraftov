package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.minestom.hud.HangarOverlay;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.List;
import java.util.UUID;

import static net.infnetwork.snowball.craftov.minestom.Guide.Step.*;
import static org.junit.jupiter.api.Assertions.*;

/** Private guide displays must never leak between connections or erase another HUD. */
final class GuideWaypointsTest {
    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    private final Instance lobby = MinecraftServer.getInstanceManager().createInstanceContainer();
    private final GuideWaypoints guide = new GuideWaypoints(lobby, player -> ((Visitor) player).loaded);

    private final class Visitor extends Player {
        boolean loaded;
        Pos position = new Pos(.5, 65, 18.5, 180, 0);
        Instance world = lobby;
        Visitor(UUID id) {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(id, "Visitor"));
        }
        @Override public Pos getPosition() { return position; }
        @Override public Instance getInstance() { return world; }
        @Override public void sendActionBar(Component line) { fail("Guide overwrote the action bar"); }
    }

    @AfterEach void cleanup() {
        guide.close();
        MinecraftServer.getInstanceManager().unregisterInstance(lobby);
    }

    private List<Entity> seen(Player player) {
        return lobby.getEntities().stream().filter(entity -> entity.isViewer(player)).toList();
    }

    @Test void sixStepsHaveOnlyTwoRealDestinations() {
        assertNull(TERMINAL.station());
        assertNull(FOV.station());
        assertEquals(LobbyStations.Station.RANGE, RANGE.station());
        assertEquals(RANGE.station(), MODULE.station());
        assertEquals(LobbyStations.Station.DEPLOY, DEPLOY.station());
        assertEquals(DEPLOY.station(), EXTRACT.station());
        try (var empty = new LobbyStations(lobby, p -> true, () -> fail())) {
            empty.guide(5, p -> fail(), p -> fail());
            assertTrue(lobby.getEntities().isEmpty());
        }
    }

    @Test void departureAndReturnCanReuseAnArrowBetweenTicks() {
        var player = new Visitor(UUID.randomUUID());
        guide.update(player, RANGE);
        var before = seen(player);
        assertEquals(1, before.size());
        guide.update(player, null);
        assertTrue(seen(player).isEmpty());
        assertFalse(guide.guiding(player));
        guide.update(player, RANGE);
        assertEquals(before, seen(player));
        assertEquals(1, MinecraftServer.getBossBarManager().getPlayerBossBars(player).size());
    }

    @Test void bearingUsesThePlayersYawAndHorizontalDistance() {
        var target = new Pos(0, 65, 10);
        var labels = List.of("前方", "右前", "右侧", "右后", "后方", "左后", "左侧", "左前");
        for (int i = 0; i < 8; i++) {
            var from = new Pos(0, 64, 0, 360 - 45 * i, 80);
            assertEquals(labels.get(i) + "  10 米", GuideWaypoints.bearing(from, target));
        }
        var home = new Pos(.5, 65, 18.5, -180, 0);
        assertEquals("前方  27 米", GuideWaypoints.bearing(home, DEPLOY.station().base));
        assertEquals("附近 · 右键站点", GuideWaypoints.bearing(target, target));
        assertEquals("附近 · 右键站点", GuideWaypoints.bearing(target.add(3, 0, 0), target));
    }

    @Test void packsAndGoalsArePrivateAndCompletionPreservesUnrelatedBars() {
        var a = new Visitor(UUID.randomUUID());
        var b = new Visitor(UUID.randomUUID());
        var manager = MinecraftServer.getBossBarManager();
        var other = BossBar.bossBar(Component.text("其他提示"), .7f, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
        a.showBossBar(other);
        try {
            guide.update(a, RANGE);
            var plain = seen(a).getFirst();
            assertFalse(plain.isAutoViewable());
            assertTrue(((TextDisplayMeta) plain.getEntityMeta()).isSeeThrough());
            assertTrue(seen(b).isEmpty());
            guide.update(b, MODULE);
            assertEquals(List.of(plain), seen(b));
            a.loaded = true;
            guide.update(a, RANGE);
            var arrow = seen(a).getFirst();
            assertEquals(1, seen(a).size());
            assertFalse(arrow.isAutoViewable());
            assertTrue(arrow.isGlowing());
            assertEquals(EntityType.ITEM_DISPLAY, arrow.getEntityType());
            var item = (ItemDisplayMeta) arrow.getEntityMeta();
            assertEquals("craftov:ui/waypoint", item.getItemStack().get(DataComponents.ITEM_MODEL));
            assertEquals(0xf2b544, item.getGlowColorOverride());
            assertEquals(10, item.getTransformationInterpolationDuration());
            assertTrue(arrow.getPosition().samePoint(RANGE.station().labelPosition().add(0, 1, 0)));
            assertEquals(List.of(plain), seen(b));
            guide.update(a, DEPLOY);
            assertTrue(seen(a).getFirst().getPosition().samePoint(DEPLOY.station().labelPosition().add(0, 1, 0)));
            assertEquals(2, manager.getPlayerBossBars(a).size());
            var profile = new Profile();
            Guide.RULES.advance(profile, Guide.Step.values());
            guide.update(a, Guide.RULES.next(profile));
            assertTrue(seen(a).isEmpty());
            assertEquals(List.of(other), List.copyOf(manager.getPlayerBossBars(a)));
            assertEquals(List.of(plain), seen(b));
            guide.close();
            assertTrue(lobby.getEntities().isEmpty());
            assertTrue(manager.getPlayerBossBars(b).isEmpty());
        } finally {
            manager.destroyBossBar(other);
        }
    }

    @Test void bothArrowTypesClearTheNameAtTheBottomOfTheirTravel() {
        var player = new Visitor(UUID.randomUUID());
        for (Guide.Step step : List.of(RANGE, DEPLOY)) {
            var label = step.station().labelPosition();
            player.loaded = false;
            guide.update(player, step);
            var text = seen(player).getFirst();
            assertEquals(EntityType.TEXT_DISPLAY, text.getEntityType());
            assertTrue(text.getPosition().y() - label.y() >= .5);
            player.loaded = true;
            guide.update(player, step);
            var item = seen(player).getFirst();
            var meta = (ItemDisplayMeta) item.getEntityMeta();
            assertTrue(item.getPosition().y() - meta.getScale().y() / 2 - label.y() >= .45);
        }
    }

    @Test void panelAndGuideShareOneRowWithoutLosingTheDistanceOrLeakingTheBalance() {
        var visitor = new Visitor(UUID.randomUUID());
        var other = new Visitor(UUID.randomUUID());
        visitor.loaded = true;
        var manager = MinecraftServer.getBossBarManager();
        var text = PlainTextComponentSerializer.plainText();
        var panel = new HangarOverlay("掠影", 123456, 7000, 9, 1200, "");
        guide.update(visitor, EXTRACT, panel);
        guide.update(other, EXTRACT);
        var bars = manager.getPlayerBossBars(visitor);
        assertEquals(1, bars.size());
        var bar = bars.iterator().next();
        var title = text.serialize(bar.name());
        for (String field : List.of("123,456", "掠影", "战备值 ◈ 7000", "下一站 · 开始行动 · 成功撤离", "前方  27 米")) {
            assertTrue(title.contains(field), field);
        }
        assertFalse(text.serialize(manager.getPlayerBossBars(other).iterator().next().name()).contains("123,456"));
        var original = bar.name();
        guide.update(visitor, EXTRACT, panel);
        assertSame(original, bar.name());
        visitor.position = DEPLOY.station().base;
        guide.update(visitor, EXTRACT, panel);
        assertTrue(text.serialize(bar.name()).contains("附近 · 右键站点"));
        guide.update(visitor, null, panel);
        assertFalse(guide.guiding(visitor));
        assertFalse(text.serialize(bar.name()).contains("下一站"));
        assertTrue(text.serialize(bar.name()).contains("123,456"));
        assertEquals(1, manager.getPlayerBossBars(visitor).size());
        guide.update(visitor, null);
        assertTrue(manager.getPlayerBossBars(visitor).isEmpty());
    }

    @Test void onlyTheApproachingViewerLosesTheArrowAndKeepsTheBearing() {
        var visitor = new Visitor(UUID.randomUUID());
        var distant = new Visitor(UUID.randomUUID());
        var manager = MinecraftServer.getBossBarManager();
        guide.update(visitor, EXTRACT);
        guide.update(distant, DEPLOY);
        var shared = seen(visitor).getFirst();
        var bar = manager.getPlayerBossBars(visitor).iterator().next();
        var base = DEPLOY.station().base;
        visitor.position = base.add(0, 0, 4.5);
        guide.update(visitor, EXTRACT);
        assertTrue(seen(visitor).isEmpty());
        assertEquals(List.of(shared), seen(distant));
        visitor.loaded = true;
        visitor.position = base.add(0, 0, 2.5);
        guide.update(visitor, EXTRACT);
        assertTrue(guide.guiding(visitor));
        assertTrue(seen(visitor).isEmpty());
        assertTrue(bar.name().toString().contains("附近 · 右键站点"));
        visitor.position = base.add(0, 0, 4.9);
        guide.update(visitor, EXTRACT);
        assertTrue(seen(visitor).isEmpty());
        visitor.position = base.add(0, 0, 5);
        guide.update(visitor, EXTRACT);
        assertEquals(EntityType.ITEM_DISPLAY, seen(visitor).getFirst().getEntityType());
        assertSame(bar, manager.getPlayerBossBars(visitor).iterator().next());
        visitor.position = base.add(0, 0, 4.6);
        guide.update(visitor, EXTRACT);
        assertEquals(1, seen(visitor).size());
        visitor.position = base;
        guide.update(visitor, EXTRACT);
        guide.update(visitor, null);
        assertTrue(manager.getPlayerBossBars(visitor).isEmpty());
        assertEquals(List.of(shared), seen(distant));
    }

    @Test void aMissingVisitorAndAWorldChangeReleaseTheirOwnViews() {
        UUID id = UUID.randomUUID();
        var old = new Visitor(id);
        guide.update(old, EXTRACT);
        assertTrue(guide.guiding(old));
        // The instance no longer lists this connection even if its final disconnect is pending.
        guide.tick(10, p -> fail());
        assertFalse(guide.guiding(old));
        assertTrue(seen(old).isEmpty());
        assertTrue(MinecraftServer.getBossBarManager().getPlayerBossBars(old).isEmpty());
        var fresh = new Visitor(id);
        guide.update(fresh, MODULE);
        assertTrue(guide.guiding(fresh));
        assertTrue(seen(old).isEmpty());
        fresh.world = null;
        guide.update(fresh, MODULE);
        assertTrue(seen(fresh).isEmpty());
        assertTrue(MinecraftServer.getBossBarManager().getPlayerBossBars(fresh).isEmpty());
    }
}
