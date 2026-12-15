package net.infnetwork.snowball.craftov.minestom.hud;

import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class OverlayCompassTest {
    private static final Key FONT = Key.key("betterhud:compass_craftov_compass");
    private static final Key SPACE = Key.key("betterhud:space");
    private static final int[] WIDTHS = {12, 10, 10, 15, 18, 15, 17, 14, 1, 7};

    private static Component render(float yaw) {
        var atlas = new OverlayAtlas();
        OverlayCompass.draw(atlas, yaw);
        return atlas.build();
    }

    private static Map<Integer, Integer> centers(float yaw) {
        var marks = new HashMap<Integer, Integer>();
        int pen = 0, pointers = 0;
        for (var part : render(yaw).children()) {
            String value = ((TextComponent) part).content();
            assertEquals(1, value.codePointCount(0, value.length()));
            int code = value.codePointAt(0);
            if (SPACE.equals(part.font())) {
                pen += code - 0xd0000;
                continue;
            }
            assertEquals(FONT, part.font());
            int index = code - 0xc0000;
            assertTrue(index >= 0 && index < 100 && index % 10 == 0);
            int width = WIDTHS[index / 10];
            assertTrue(pen >= -44 && pen + width <= 44);
            if (code == 0xc005a) {
                assertEquals(-3, pen);
                pointers++;
            } else assertNull(marks.put(pen + width / 2, code));
            pen += width + 1;
        }
        assertEquals(0, pen);
        assertEquals(Float.isFinite(yaw) ? 1 : 0, pointers);
        return marks;
    }

    @Test void headingsFollowMinecraftYawAndWrapAcrossNorth() {
        int[] clockwise = {0xc0014, 0xc003c, 0xc001e, 0xc0028, 0xc0000, 0xc0032, 0xc000a, 0xc0046};
        for (int i = 0; i < 8; i++) {
            var marks = centers(i * 45);
            assertEquals(clockwise[i], marks.get(0));
            assertEquals(clockwise[(i + 7) % 8], marks.get(-33));
            assertEquals(clockwise[(i + 1) % 8], marks.get(33));
            assertEquals(0xc0050, marks.get(-11));
            assertEquals(0xc0050, marks.get(11));
            assertEquals(render(i * 45), render(i * 45 - 360));
        }
        assertEquals(0xc0014, centers(15).get(-11));
        assertEquals(0xc0050, centers(15).get(0));
        assertEquals(render(-179), render(181));
    }

    @Test void everyOffsetIsBoundedAndReturnsThePenToZero() {
        for (int i = -720; i <= 720; i++) {
            var marks = centers(i / 4f);
            assertTrue(marks.size() >= 6);
        }
        assertTrue(centers(Float.NaN).isEmpty());
        assertTrue(centers(Float.POSITIVE_INFINITY).isEmpty());
    }

    @Test void exportedCompassMatchesTheFixedGlyphsAndTopCenterAnchor() throws Exception {
        var file = Path.of("../../build/minestom/pack/craftov.zip");
        assumeTrue(Files.isRegularFile(file));
        String[] names = {"n", "e", "s", "w", "nw", "ne", "sw", "se", "chain", "point"};
        try (var zip = new ZipFile(file.toFile()); var reader = new InputStreamReader(zip.getInputStream(
                zip.getEntry("assets/betterhud/font/compass_craftov_compass.json")), StandardCharsets.UTF_8)) {
            var providers = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("providers");
            int found = 0;
            for (var entry : providers) {
                var p = entry.getAsJsonObject();
                if (!p.has("file")) continue;
                int i = p.getAsJsonArray("chars").get(0).getAsString().codePointAt(0) - 0xc0000;
                if (i < 0 || i >= 100 || i % 10 != 0) continue;
                String name = "compass_image_craftov_compass_" + names[i / 10] + "_1.png";
                assertEquals("betterhud:" + name, p.get("file").getAsString());
                int encoded = -p.get("ascent").getAsInt();
                assertEquals(6, (encoded >> 13) - 1024);
                assertEquals(i == 90 ? 0 : 6, (encoded & 8191) - 4095);
                try (var in = zip.getInputStream(zip.getEntry("assets/betterhud/textures/" + name))) {
                    var image = ImageIO.read(in);
                    assertEquals(WIDTHS[i / 10] * image.getHeight(), image.getWidth() * p.get("height").getAsInt());
                }
                found++;
            }
            assertEquals(names.length, found);
        }
    }
}
