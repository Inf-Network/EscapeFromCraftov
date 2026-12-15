package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.minestom.world.PracticeWorld;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.item.Material;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.network.packet.server.play.SoundEffectPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import net.minestom.server.particle.Particle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Use Minestom display metadata and a single in-memory connection without opening a listening socket. */
final class RangeVisualTest {
    private static final Pos START = new Pos(14.5, 65, -18);
    private final List<SendablePacket> packets = new ArrayList<>();
    private PracticeWorld world;
    private Player owner;

    @BeforeAll static void init() {
        if (MinecraftServer.process() == null) MinecraftServer.init();
    }

    @BeforeEach void open() {
        world = new PracticeWorld(null);
        world.viewDistance(2);
        Transfers.load(world, PracticeWorld.RANGE, 3).join();
        var link = new PlayerConnection() {
            @Override public void sendPacket(SendablePacket packet) { packets.add(packet); }
            @Override public SocketAddress getRemoteAddress() { return new InetSocketAddress(0); }
        };
        owner = new Player(link, new GameProfile(UUID.randomUUID(), "PracticeTest"));
        link.setPlayer(owner);
        link.setClientState(ConnectionState.PLAY);
        link.setServerState(ConnectionState.PLAY);
        owner.setInstance(world, PracticeWorld.RANGE).join();
    }

    @AfterEach void close() {
        owner.remove();
        world.close();
        assertFalse(world.isRegistered());
    }

    private Entity part(EntityType type) {
        return world.getEntities().stream().filter(e -> e.getEntityType() == type).findFirst().orElseThrow();
    }

    private ItemDisplayMeta face() { return (ItemDisplayMeta) part(EntityType.ITEM_DISPLAY).getEntityMeta(); }
    private String label() {
        var text = (TextDisplayMeta) part(EntityType.TEXT_DISPLAY).getEntityMeta();
        return PlainTextComponentSerializer.plainText().serialize(text.getText());
    }

    private List<String> sounds() {
        return packets.stream().filter(SoundEffectPacket.class::isInstance).map(SoundEffectPacket.class::cast)
                .peek(s -> assertEquals(Sound.Source.BLOCK, s.source())).map(s -> s.soundEvent().key().asString()).toList();
    }

    @Test void boardFlashesAndChangesModelWithoutLosingItsIndependentTally() {
        try (var visual = new RangeVisual(owner, 0, 0, "固定靶", .5, false)) {
            visual.spawn(START);
            var plate = part(EntityType.ITEM_DISPLAY);
            assertEquals(Material.TARGET, face().getItemStack().material());
            assertTrue(label().contains("命中 0 次"));
            visual.hit(11, 100, 0, false);
            assertTrue(plate.isGlowing());
            assertTrue(label().contains("命中 1 次"));
            assertTrue(packets.stream().anyMatch(p -> p instanceof ParticlePacket fx && fx.particle() instanceof Particle.Block));
            visual.hit(13, 100, 0, true);
            assertEquals("craftov:fx/target_bullseye", face().getItemStack().get(DataComponents.ITEM_MODEL));
            visual.tick(14, true);
            assertTrue(plate.isGlowing());
            visual.tick(16, true);
            assertFalse(plate.isGlowing());
            assertEquals("固定靶 · 近\n命中 2 次", label());
            assertEquals(List.of("minecraft:block.wood.hit", "craftov:impact.wood"), sounds());
            packets.clear();
            for (int i = 17; i < 80; i++) visual.tick(i, true);
            assertTrue(packets.isEmpty());
        }
        assertEquals(List.of(owner), List.copyOf(world.getEntities()));
    }

    @Test void resetUsesTheExistingDeadlineAndKeepsTheHingeAboveTheFloorDuringPackChanges() {
        try (var visual = new RangeVisual(owner, 1, 0, "复位靶", .6, true)) {
            visual.spawn(START);
            assertEquals("craftov:fx/target_silhouette", face().getItemStack().get(DataComponents.ITEM_MODEL));
            assertTrue(label().contains("100/100"));
            visual.hit(10, 63.5, 0, true);
            assertTrue(label().contains("64/100"));
            assertTrue(packets.stream().anyMatch(p -> p instanceof ParticlePacket fx && fx.particle() == Particle.ELECTRIC_SPARK));
            visual.hit(20, 0, 80, true);
            assertTrue(label().contains("2 次 · 3 秒复位"));
            assertAngle(-24, 3);
            visual.tick(23, true);
            assertAngle(-90, 3);
            visual.tick(26, true);
            assertAngle(-80, 2);
            visual.tick(28, true);
            assertAngle(-90, 2);
            visual.tick(40, false);
            assertEquals(Material.TARGET, face().getItemStack().material());
            assertEquals(.12, face().getTranslation().y(), 1e-6);
            assertTrue(label().contains("2 秒复位"));
            visual.tick(60, true);
            assertTrue(label().contains("1 秒复位"));
            assertEquals(.12, face().getTranslation().y(), 1e-6);
            visual.tick(72, true);
            assertTrue(label().contains("复位中"));
            assertAngle(6, 8);
            visual.tick(79, true);
            assertFalse(label().contains("100/100"));
            visual.tick(80, true);
            assertAngle(0, 2);
            assertTrue(label().contains("100/100"));
            assertEquals(List.of("craftov:impact.metal", "craftov:impact.metal", "minecraft:block.iron_trapdoor.close",
                    "minecraft:block.anvil.land", "minecraft:block.piston.extend"), sounds());
            visual.hit(85, 0, 145, true);
            assertTrue(label().contains("1 次 · 3 秒复位"));
        }
        assertEquals(1, world.getEntities().size());
    }

    private void assertAngle(int degrees, int ticks) {
        var rotation = face().getLeftRotation();
        assertEquals(degrees, Math.toDegrees(2 * Math.atan2(rotation[0], rotation[3])), .001);
        assertEquals(ticks, face().getTransformationInterpolationDuration());
    }

    @Test void resetLabelsClearTheCenterLineAtBothCaptureSizes() {
        double previous = 0;
        for (int row = 0; row < 3; row++) {
            Pos at = START.sub(0, 0, row * 10);
            try (var visual = new RangeVisual(owner, 1, row, "复位靶", .6, false)) {
                visual.spawn(at);
                var label = part(EntityType.TEXT_DISPLAY);
                var meta = (TextDisplayMeta) label.getEntityMeta();
                double depth = PracticeWorld.RANGE.z() - at.z();
                double offset = label.getPosition().x() - PracticeWorld.RANGE.x();
                assertTrue(offset > previous);
                previous = offset;
                // Include half of a 90-font-pixel line at 40 pixels per block, not just its origin.
                double left = offset - 45 * meta.getScale().x() / 40;
                for (int width : List.of(1280, 1600)) {
                    for (int fov : List.of(70, 80)) {
                        double focal = width * 9.0 / 32 / Math.tan(Math.toRadians(fov / 2.0));
                        assertTrue(left * focal / depth > Math.max(100, width * .11));
                    }
                }
                assertEquals(at.x(), part(EntityType.ITEM_DISPLAY).getPosition().x());
            }
        }
    }

    @Test void modelExtentsMatchTheOriginalBodyWithAndWithoutThePack() throws IOException {
        var models = Path.of("../../src/main/resources/pack/craftov/resourcepack/assets/craftov/models/item/fx");
        for (int lane = 0; lane < 3; lane++) {
            var type = lane == 0 ? EntityType.ARMOR_STAND : EntityType.HUSK;
            var bounds = new Entity(type).getBoundingBox();
            var file = models.resolve(lane == 0 ? "target_bullseye.json" : "target_silhouette.json");
            var json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            double left = 16, right = 0;
            for (var element : json.getAsJsonArray("elements")) {
                var box = element.getAsJsonObject();
                left = Math.min(left, box.getAsJsonArray("from").get(0).getAsDouble());
                right = Math.max(right, box.getAsJsonArray("to").get(0).getAsDouble());
            }
            try (var visual = new RangeVisual(owner, lane, 0, "目标", bounds.width(), true)) {
                visual.spawn(START);
                assertEquals(-bounds.width() / 2, (left - 8) / 16 * face().getScale().x(), 1e-6);
                assertEquals(bounds.width() / 2, (right - 8) / 16 * face().getScale().x(), 1e-6);
                visual.tick(1, false);
                assertEquals(bounds.width(), face().getScale().x(), 1e-6);
                assertEquals(0, face().getTranslation().x());
                assertTrue(face().getTranslation().y() + face().getScale().y() / 2 <= bounds.height() + 1e-6);
            }
        }
    }

    @Test void fastestRailFollowsEveryBodyStepThroughBothTurnsWithoutExtraInterpolation() {
        var body = new Entity(EntityType.HUSK);
        var start = new Pos(24.5, 65, -38);
        body.setInstance(world, start).join();
        try (var visual = new RangeVisual(owner, 2, 2, "移动靶", body.getBoundingBox().width(), true)) {
            visual.spawn(start);
            for (int tick = 0; tick <= 48; tick += 2) {
                double x = Math.abs(tick * Guide.RULES.speeds.get(2) / 20 % 12 - 6) - 3;
                var at = start.add(x, 0, 0);
                body.teleport(at).join();
                visual.move(at);
                for (var part : world.getEntities()) {
                    if (!(part.getEntityMeta() instanceof AbstractDisplayMeta meta)) continue;
                    assertEquals(0, meta.getPosRotInterpolationDuration());
                    assertEquals(0, body.getPosition().distance(part.getPosition()), 1e-6);
                }
            }
        } finally {
            body.remove();
        }
    }

    @Test void movingTargetOnlyFollowsItsBodyAndNeverUsesTheResetTimeline() {
        try (var visual = new RangeVisual(owner, 2, 2, "移动靶", .6, false)) {
            visual.spawn(START);
            visual.move(START.add(1, 0, 0));
            for (var part : world.getEntities()) {
                if (part != owner) assertEquals(START.x() + 1, part.getPosition().x());
            }
            assertEquals(0, face().getPosRotInterpolationDuration());
            for (int n = 1; n <= 5; n++) visual.hit(n, 100, 0, false);
            visual.tick(100, false);
            assertEquals("移动靶 · 快速\n命中 5 次", label());
            assertEquals(java.util.Collections.nCopies(5, "minecraft:block.metal.hit"), sounds());
            assertFalse(part(EntityType.ITEM_DISPLAY).isGlowing());
        }
    }
}
