package net.infnetwork.snowball.craftov.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static net.infnetwork.snowball.craftov.client.HudEditor.Control.*;
import static org.junit.jupiter.api.Assertions.*;

final class HudSettingsTest {
    @TempDir Path temp;

    @Test void firstOpenAndCancelledEditsDoNotTouchDisk() throws IOException {
        var file = temp.resolve("config/inf-hud.json");
        var settings = HudSettings.load(file);
        assertEquals(new HudSettings(false, 84, true), settings);
        assertEquals(0xD7111921, settings.panel());
        var screen = new HudEditor(settings);
        screen.edit(DENSITY);
        screen.edit(OPACITY);
        screen.edit(COORDINATES);
        assertTrue(screen.changed());
        assertEquals(new HudSettings(true, 100, false), screen.draft());
        assertEquals(HudSettings.DEFAULT, HudSettings.load(file));
        assertFalse(Files.exists(file.getParent()));
        try (var contents = Files.list(temp)) { assertEquals(0, contents.count()); }
    }

    @Test void saveAndResetRequireExplicitCommit() throws IOException {
        var file = temp.resolve("config/inf-hud.json");
        var screen = new HudEditor(HudSettings.DEFAULT);
        screen.edit(DENSITY);
        screen.edit(COORDINATES);
        for (int opacity : new int[]{100, 45, 65, 84}) {
            screen.edit(OPACITY);
            assertEquals(opacity + "%", screen.value(OPACITY));
            assertTrue(screen.save(file));
            assertEquals(new HudSettings(true, opacity, false), HudSettings.load(file));
        }
        assertEquals("紧凑", screen.value(DENSITY));
        assertEquals("隐藏", screen.value(COORDINATES));
        var reopened = new HudEditor(HudSettings.load(file));
        assertFalse(reopened.changed());
        reopened.edit(RESET);
        assertEquals(HudSettings.DEFAULT, reopened.draft());
        assertTrue(reopened.changed());
        assertEquals(screen.draft(), HudSettings.load(file));
        assertTrue(reopened.save(file));
        assertEquals(HudSettings.DEFAULT, HudSettings.load(file));
        try (var contents = Files.list(file.getParent())) { assertEquals(List.of(file), contents.toList()); }
    }

    @Test void malformedFilesFallBackAsAWholeWithoutRewritingTheOriginal() throws IOException {
        var file = temp.resolve("inf-hud.json");
        for (String bad : List.of("", "null", "false", "[]", "{", "{density:'compact'}", "{\"density\":42}",
                "{\"coordinates\":false} {}", "{\"compact\":true,}", "{\"coordinates\":false,\"density\":\"unknown\"}",
                "{\"opacity\":45,\"coordinates\":0}", "{\"density\":\"compact\",\"coordinates\":\"true\"}",
                "{\"opacity\":45,\"opacity\":65}", "{\"coordinates\":false,\"opacity\":-1}",
                "{\"coordinates\":false,\"opacity\":101}", "{\"opacity\":\"65\"}", "{\"opacity\":65.3}",
                "{\"opacity\":45,\"density\":null}", " ".repeat(4096) + "{\"coordinates\":false}")) {
            Files.writeString(file, bad);
            assertEquals(HudSettings.DEFAULT, HudSettings.load(file), bad);
            assertEquals(bad, Files.readString(file));
        }
        Files.writeString(file, "{\"opacity\":65,\"newOption\":false}");
        assertEquals(new HudSettings(false, 65, true), HudSettings.load(file));
        Files.write(file, new byte[]{(byte) 0xff, 0});
        assertEquals(HudSettings.DEFAULT, HudSettings.load(file));
        assertEquals(HudSettings.DEFAULT, HudSettings.load(temp));
    }

    @Test void failedSavePreservesDraftAndAllowsRetry() throws IOException {
        var screen = new HudEditor(HudSettings.DEFAULT);
        screen.edit(COORDINATES);
        var file = temp.resolve("inf-hud.json");
        Files.createDirectory(file);
        assertFalse(screen.save(file));
        assertTrue(screen.failed());
        assertTrue(screen.status(null).contains("保存失败"));
        assertTrue(Files.isDirectory(file));
        try (var entries = Files.list(temp)) { assertEquals(List.of(file), entries.toList()); }
        Files.delete(file);
        assertTrue(screen.save(file));
        assertFalse(screen.failed());
        assertFalse(HudSettings.load(file).coordinates());
    }

    @Test void settingsLayoutKeepsEveryControlAndPreviewInBounds() {
        for (int width : new int[]{320, 321, 427, 519, 520, 521, 533, 636, 860, 1280, 5120}) {
            for (int height = 180; height <= 365; ++height) {
                var layout = HudEditor.Layout.fit(width, height);
                var f = layout.frame();
                var p = layout.preview();
                assertTrue(f.x() >= 6 && f.y() >= 6 && f.right() <= width - 6 && f.bottom() <= height - 6);
                assertTrue(p.w() >= 292 && p.h() >= 62);
                assertTrue(layout.canvasHeight() >= 122 && layout.canvasWidth() >= p.w());
                assertTrue(layout.previewScale() >= 0.5f && layout.previewScale() <= 1);
                if (height >= 240) {
                    assertTrue(p.h() >= 122);
                    assertEquals(1, layout.previewScale());
                }
                assertTrue(p.x() > f.x() && p.y() >= f.y() + 26 && p.right() < f.right() && p.bottom() < f.bottom());
                assertEquals(HudEditor.Control.values().length, layout.buttons().size());
                for (var key : HudEditor.Control.values()) {
                    var b = layout.button(key);
                    assertTrue(b.w() >= 72 && b.h() >= 26);
                    assertTrue(b.x() > f.x() && b.y() >= f.y() + 26 && b.right() < f.right() && b.bottom() < f.bottom());
                    separate(b, p);
                    for (var other : layout.buttons()) if (other != b) separate(b, other);
                }
            }
        }
        assertEquals(new HudEditor.Box(14, 32, 292, 122), HudEditor.Layout.fit(320, 240).preview());
        assertEquals(new HudEditor.Box(126, 58, 448, 262), HudEditor.Layout.fit(860, 360).preview());
    }

    private static void separate(HudEditor.Box a, HudEditor.Box b) {
        assertTrue(a.right() + 6 <= b.x() || b.right() + 6 <= a.x()
                || a.bottom() + 6 <= b.y() || b.bottom() + 6 <= a.y(), a + " overlaps " + b);
    }
}
