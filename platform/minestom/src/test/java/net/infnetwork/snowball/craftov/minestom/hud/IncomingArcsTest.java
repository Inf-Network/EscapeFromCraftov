package net.infnetwork.snowball.craftov.minestom.hud;

import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.TextComponent;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class IncomingArcsTest {
    @Test void allEightSegmentsFollowTheViewerAndIgnoreHeight() {
        for (float yaw : new float[]{0, 45, 179, 180, -90, -355, 720}) {
            var viewer = new Pos(7, 65, 9, yaw, 25);
            for (int i = 0; i < 8; i++) {
                var direction = new Pos(0, 0, 0, yaw + i * 45, 0).direction();
                assertEquals(i, IncomingArcs.side(viewer, viewer.add(direction).add(0, i, 0)));
            }
            assertEquals(-1, IncomingArcs.side(viewer, viewer.add(0, 2, 0)));
        }
        assertEquals(-1, IncomingArcs.side(Pos.ZERO, new Pos(Double.NaN, 0, 0)));
    }

    @Test void overlappingSegmentsHaveIndependentExpiryAndRepeatExtendsOnlyOne() {
        var arcs = new IncomingArcs();
        arcs.show(0, 10);
        arcs.show(2, 15);
        arcs.show(0, 19);
        assertEquals(5, arcs.mask());
        assertFalse(arcs.expire(44));
        assertTrue(arcs.expire(45));
        assertEquals(1, arcs.mask());
        assertFalse(arcs.expire(48));
        assertTrue(arcs.expire(49));
        assertEquals(0, arcs.mask());
        assertFalse(arcs.expire(1000));
    }

    @Test void fullCanvasesRemainAtTheOriginalOffsetsAndNeverMoveTheReticle() throws Exception {
        Path file = Path.of("../../build/minestom/pack/craftov.zip");
        assumeTrue(Files.isRegularFile(file));
        try (var zip = new ZipFile(file.toFile()); var in = new InputStreamReader(zip.getInputStream(
                zip.getEntry("assets/craftov/font/incoming.json")), StandardCharsets.UTF_8)) {
            var providers = JsonParser.parseReader(in).getAsJsonObject().getAsJsonArray("providers");
            assertEquals(8, providers.size());
            var atlas = new OverlayAtlas();
            IncomingArcs.draw(atlas, 255);
            int pen = 0, count = 0;
            for (var child : atlas.build().children()) {
                var part = (TextComponent) child;
                int code = part.content().codePointAt(0);
                if (Key.key("betterhud:space").equals(part.font())) {
                    pen += code - 0xd0000;
                    continue;
                }
                assertEquals(-48, pen);
                assertEquals(Key.key("craftov:incoming"), part.font());
                var entry = providers.get(count).getAsJsonObject();
                assertEquals(code, entry.getAsJsonArray("chars").get(0).getAsString().codePointAt(0));
                assertEquals(-8458191, entry.get("ascent").getAsInt());
                assertEquals(96, entry.get("height").getAsInt());
                var png = entry.get("file").getAsString().replace("craftov:", "assets/craftov/textures/");
                try (var content = zip.getInputStream(zip.getEntry(png))) {
                    var image = ImageIO.read(content);
                    assertEquals(96, image.getWidth());
                    assertEquals(96, image.getHeight());
                    int last = -1;
                    for (int x = 0; x < 96; x++) for (int y = 0; y < 96; y++) {
                        if ((image.getRGB(x, y) >>> 24) != 0) last = x;
                    }
                    pen += last + 2;
                }
                count++;
            }
            assertEquals(8, count);
            assertEquals(0, pen);
        }
    }
}
