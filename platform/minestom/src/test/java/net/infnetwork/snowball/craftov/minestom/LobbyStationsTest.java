package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.storage.RankIndex;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class LobbyStationsTest {
    private static final LootCatalog CATALOG = new LootCatalog();
    private Instance lobby;
    private LobbyStations stations;
    private int reads;

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @BeforeEach void open() {
        lobby = MinecraftServer.getInstanceManager().createInstanceContainer();
        stations = new LobbyStations(lobby, player -> false, () -> {
            var leader = new RankIndex.Row(UUID.randomUUID(), "Player" + ++reads, 3100, 9999);
            return new RankIndex.Board(List.of(leader), List.of(), false, false);
        });
        stations.install(CATALOG);
    }

    @AfterEach void close() {
        stations.close();
        MinecraftServer.getInstanceManager().unregisterInstance(lobby);
    }

    private List<Entity> entities(EntityType type) {
        return lobby.getEntities().stream().filter(e -> e.getEntityType() == type).toList();
    }

    private static String text(Component node) {
        StringBuilder result = new StringBuilder(((TextComponent) node).content());
        node.children().forEach(child -> result.append(text(child)));
        return result.toString();
    }

    @Test void installationIsIdempotentAndCleanupOnlyRemovesOwnedEntities() {
        var other = new Entity(EntityType.INTERACTION);
        other.setInstance(lobby, Pos.ZERO).join();
        stations.install(CATALOG);
        assertEquals(11, entities(EntityType.INTERACTION).size());
        assertEquals(10, entities(EntityType.TEXT_DISPLAY).size());
        assertEquals(28, entities(EntityType.ITEM_DISPLAY).size());
        stations.close();
        stations.tick(40);
        assertEquals(1, reads);
        assertEquals(List.of(other), List.copyOf(lobby.getEntities()));
        other.remove();
    }

    @Test void eachBoothHasOneHitVolumeAndTwoMutuallyExclusiveModelChoices() {
        var hits = entities(EntityType.INTERACTION);
        var models = entities(EntityType.ITEM_DISPLAY);
        for (var station : LobbyStations.Station.values()) {
            boolean range = station == LobbyStations.Station.RANGE;
            var hit = hits.stream().filter(e -> e.getPosition().samePoint(station.base)).findFirst().orElseThrow();
            assertEquals(range ? 1.2 : 1.6, hit.getBoundingBox().width(), .001);
            assertEquals(range ? 2.2 : 3.2, hit.getBoundingBox().height(), .001);
            assertEquals(hit.getBoundingBox().height() / 2, hit.getEyeHeight());
            var choices = models.stream().filter(e -> e.getPosition().samePoint(station.base.add(0, 1.6, range ? -.1 : 0)))
                    .map(e -> (ItemDisplayMeta) e.getEntityMeta()).toList();
            assertEquals(2, choices.size());
            assertTrue(choices.stream().anyMatch(m -> m.getItemStack().material() == station.fallback));
            assertTrue(choices.stream().anyMatch(m -> ("craftov:station/" + station.command)
                    .equals(m.getItemStack().get(DataComponents.ITEM_MODEL))));
            for (var meta : choices) {
                assertEquals(0xf000f0, meta.getBrightnessOverride());
                assertEquals(ItemDisplayMeta.DisplayContext.FIXED, meta.getDisplayContext());
                assertEquals(80, meta.getTransformationInterpolationDuration());
            }
        }
    }

    @Test void rotationAndBoardRefreshUseSeparateClocks() {
        var podium = entities(EntityType.TEXT_DISPLAY).stream().filter(e -> e.getPosition().samePoint(new Pos(7.5, 69.2, 20.5)))
                .map(e -> (TextDisplayMeta) e.getEntityMeta()).findFirst().orElseThrow();
        var sculpture = entities(EntityType.ITEM_DISPLAY).stream().map(e -> (ItemDisplayMeta) e.getEntityMeta())
                .filter(m -> m.getTransformationInterpolationDuration() == 80).findFirst().orElseThrow();
        for (int tick = 1; tick <= 39; tick++) stations.tick(tick);
        assertEquals(.5f, sculpture.getLeftRotation()[3], .0001f);
        assertEquals(1, reads);
        assertTrue(text(podium.getText()).contains("Player1"));
        for (int tick = 40; tick < 640; tick++) stations.tick(tick);
        assertEquals(2, reads);
        assertTrue(text(podium.getText()).contains("Player2"));
        stations.tick(640);
        assertEquals(3, reads);
        assertTrue(text(podium.getText()).contains("Player3"));
    }

    @Test void boardShowsPublicPointsOnlyAndSanitizesSingleLineNames() {
        var first = new RankIndex.Row(UUID.randomUUID(), "A\nB§🟢", 3021, 424242);
        var other = new RankIndex.Row(UUID.randomUUID(), "Hidden", 44, 1000000);
        var result = text(LobbyStations.leaders(new RankIndex.Board(List.of(first), List.of(other), false, true)));
        assertTrue(result.contains("1. A B 🟢"));
        assertTrue(result.contains("3021"));
        assertTrue(result.contains("部分档案不可用"));
        assertFalse(result.contains("Hidden") || result.contains("424242") || result.contains(first.id().toString()));
        assertTrue(text(LobbyStations.leaders(new RankIndex.Board(List.of(), List.of(), false, false))).contains("暂无数据"));
        assertTrue(text(LobbyStations.leaders(new RankIndex.Board(List.of(), List.of(), true, false))).contains("读取中"));
    }

    private static final class Visitor extends Player {
        Instance world;
        Pos at;
        boolean visible;
        Visitor() {
            super(new PlayerConnection() {
                @Override public void sendPacket(SendablePacket packet) {}
                @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
            }, new GameProfile(UUID.randomUUID(), "Visitor"));
        }
        @Override public Instance getInstance() { return world; }
        @Override public Pos getPosition() { return at; }
        @Override public boolean hasLineOfSight(Entity target) { return visible; }
    }

    @Test void interactionRequiresOwnedTargetLobbyProximityVisibilityAndFreshClick() {
        var player = new Visitor();
        var station = LobbyStations.Station.DEPLOY;
        var hit = entities(EntityType.INTERACTION).stream().filter(e -> e.getPosition().samePoint(station.base))
                .findFirst().orElseThrow();
        player.world = lobby;
        player.at = station.base.add(0, 0, 2);
        player.visible = true;
        assertNull(stations.interact(player, hit, 1));
        assertTrue(hit.addViewer(player));
        player.world = null;
        assertNull(stations.interact(player, hit, 1));
        player.world = lobby;
        player.at = station.base.add(0, 0, 8);
        assertNull(stations.interact(player, hit, 1));
        player.at = station.base.add(0, 0, 2);
        player.visible = false;
        assertNull(stations.interact(player, hit, 1));
        player.visible = true;
        assertNull(stations.interact(player, new Entity(EntityType.INTERACTION), 1));
        assertEquals(station, stations.interact(player, hit, 1));
        assertNull(stations.interact(player, hit, 5));
        assertEquals(station, stations.interact(player, hit, 6));
        hit.removeViewer(player);
        stations.close();
        assertNull(stations.interact(player, hit, 11));
    }
}
