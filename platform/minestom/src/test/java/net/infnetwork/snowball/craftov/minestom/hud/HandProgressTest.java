package net.infnetwork.snowball.craftov.minestom.hud;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

final class HandProgressTest {
    @Test void bothAnimationsHaveAllFramesAndEndPreciselyAtTheDeadline() {
        for (boolean draw : new boolean[]{true, false}) {
            var rendered = new HashSet<String>();
            for (long tick = -1; tick <= 32; tick++) {
                var progress = draw ? HandProgress.draw(0, 32, tick) : HandProgress.restore(0, 32, tick);
                assertEquals(tick < 0 || tick >= 32 ? 0 : tick + 1, progress.frame());
                var layer = new OverlayAtlas();
                progress.draw(layer);
                String output = PlainTextComponentSerializer.plainText().serialize(layer.build());
                if (tick < 0 || tick >= 32) {
                    assertSame(HandProgress.IDLE, progress);
                    assertTrue(output.isEmpty());
                } else {
                    assertTrue(output.contains(draw ? "拔枪中" : "换弹中"));
                    rendered.add(output);
                }
            }
            assertEquals(32, rendered.size());
        }
        assertSame(HandProgress.IDLE, HandProgress.restore(20, 20, 20));
        assertSame(HandProgress.IDLE, HandProgress.draw(5, 4, 5));
    }

    @Test void aPendingConfirmationSurvivesAnAnimation() {
        var overlay = new RaidOverlay(-1, 100, false, null,
                "测试", 10, 20, "库存", "全自动", 30, false, Reticle.nearest(8), HandProgress.restore(0, 100, 14), "", null);
        var frame = overlay.render(null, HitMarker.DOWN);
        assertTrue(frame.toString().contains("popup_craftov_hit_knock_image"));
        String text = PlainTextComponentSerializer.plainText().serialize(frame);
        assertTrue(text.contains("换弹中"));
        assertFalse(text.contains("库存"));
    }
}
