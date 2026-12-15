package net.infnetwork.snowball.craftov.minestom.hud;

import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

final class HitMarkerTest {
    @Test void fourTicksAndOneHighestPriorityMarker() {
        var first = HitMarker.HIT.start(15, null);
        assertEquals(19, first.until());
        var down = HitMarker.DOWN.start(16, first);
        assertEquals(HitMarker.DOWN, down.kind());
        assertSame(down, HitMarker.HIT.start(17, down));
        var defeat = HitMarker.DEFEAT.start(18, down);
        assertEquals(22, defeat.until());
        assertSame(defeat, HitMarker.DOWN.start(21, defeat));
        var later = HitMarker.HIT.start(22, defeat);
        assertEquals(HitMarker.HIT, later.kind());
        assertEquals(26, later.until());
        assertEquals(29, HitMarker.HIT.start(25, later).until());
    }

    @Test void listenerFailureInvalidatesEvenAStationaryOverlay() {
        Component idle = Component.text("原图");
        var bar = BossBar.bossBar(idle, 0f, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);
        var badListener = new BossBar.Listener() {
            @Override public void bossBarNameChanged(BossBar changed, Component old, Component name) {
                throw new IllegalStateException("interrupted notification");
            }
        };
        bar.addListener(badListener);
        var cached = new java.util.concurrent.atomic.AtomicReference<>(idle);
        assertThrows(IllegalStateException.class, () -> RaidHud.replaceTitle(bar, Component.text("提示"), () -> cached.set(null)));
        assertNull(cached.get());
        bar.removeListener(badListener);
        if (!idle.equals(cached.get())) RaidHud.replaceTitle(bar, idle, () -> fail("unexpected invalidation"));
        assertEquals(idle, bar.name());
    }

    @Test void confirmedIconsRemainCenteredInTheExportedPack() throws Exception {
        var file = Path.of("../../build/minestom/pack/craftov.zip");
        assumeTrue(Files.isRegularFile(file));
        try (var zip = new ZipFile(file.toFile())) {
            for (HitMarker marker : HitMarker.values()) {
                var atlas = new OverlayAtlas();
                marker.draw(atlas);
                int pen = 0;
                int icons = 0;
                for (var component : atlas.build().children()) {
                    var part = (TextComponent) component;
                    int code = part.content().codePointAt(0);
                    if (Key.key("betterhud:space").equals(part.font())) {
                        pen += code - 0xd0000;
                        continue;
                    }
                    String path = "assets/betterhud/font/" + part.font().value() + ".json";
                    try (var input = new InputStreamReader(zip.getInputStream(zip.getEntry(path)), StandardCharsets.UTF_8)) {
                        var providers = JsonParser.parseReader(input).getAsJsonObject().getAsJsonArray("providers");
                        var bitmap = providers.get(1).getAsJsonObject();
                        assertEquals(code, bitmap.getAsJsonArray("chars").get(0).getAsString().codePointAt(0));
                        String png = bitmap.get("file").getAsString().replace("betterhud:", "assets/betterhud/textures/");
                        try (var stream = zip.getInputStream(zip.getEntry(png))) {
                            int width = ImageIO.read(stream).getWidth();
                            assertEquals(-width / 2, pen);
                            pen += width + 1;
                            icons++;
                        }
                    }
                }
                assertEquals(1, icons);
                assertEquals(0, pen);
            }
        }
    }
}
