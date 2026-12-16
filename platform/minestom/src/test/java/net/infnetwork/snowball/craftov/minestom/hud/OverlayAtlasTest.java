package net.infnetwork.snowball.craftov.minestom.hud;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.play.BossBarPacket;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Positions, substitutions and fonts are part of the resource pack's wire contract. */
final class OverlayAtlasTest {
    private static final UUID BAR = new UUID(0, 734);

    private static byte[] bytes(Component component) {
        return NetworkBuffer.makeArray(BossBarPacket.SERIALIZER,
                new BossBarPacket(BAR, new BossBarPacket.UpdateTitleAction(component)));
    }

    private static Component spacing(int shift) {
        return Component.text(Character.toString(0xd0000 + shift)).font(Key.key("betterhud:space"));
    }

    @Test void movementIsOneSignedGlyphOnEitherSideOfTheTableBoundary() {
        var mark = Component.text("A");
        for (int delta : new int[]{-600, -257, -256, -17, -1, 0, 1, 17, 256, 257, 600}) {
            var layer = new OverlayAtlas();
            layer.glyph(delta, mark, 0);
            var expected = Component.text().shadowColor(ShadowColor.none());
            if (delta != 0) expected.append(spacing(delta));
            expected.append(mark);
            if (delta != 0) expected.append(spacing(-delta));
            assertArrayEquals(bytes(expected.build()), bytes(layer.build()));
        }
    }

    @Test void unsupportedCharactersDoNotConsumeTheNextLabelOrSplitSurrogates() {
        // In this exported face A advances 7 pixels, a replacement 6 and a space 4.
        check("1_14", 0xA4AAB3, "A🌿 A", 24, "A? A", 24);
        check("1_14", 0xA4AAB3, "A🌿 A", -23, "A? ", 17);
        check("1_14", 0xA4AAB3, "A🌿", 12, "A", 7);
        check("1_14", 0xA4AAB3, "A🌿", 6, "", 0);
        check("1_14", 0xA4AAB3, "A\ud800A\udfff", 26, "A?A?", 26);
        check("2_15", 0xFFFFFF, "AA", 28, "AA", 28);
        check("1_67", 0x123456, "AAA", 14, "AA", 14);
        check("1_999", 0x123456, "AA", -14, "AA", 14);
    }

    @Test void adjacentSpansAndCenteredLabelsKeepTheSamePen() {
        var layer = new OverlayAtlas();
        layer.text("1_21", 32, -24, 0xE9E5DA, "AA");
        layer.continueText("1_21", 43, 0xA4AAB3, " A A");
        layer.center("1_56", 14, 0x7FD1AE, "AA");
        var row = Key.key("betterhud:hud_craftov_hud_text_1_21_1");
        var expected = Component.text().shadowColor(ShadowColor.none())
                .append(spacing(18))
                .append(Component.text("AA", TextColor.color(0xE9E5DA)).font(row))
                .append(Component.text(" A", TextColor.color(0xA4AAB3)).font(row))
                .append(spacing(-50))
                .append(Component.text("AA", TextColor.color(0x7FD1AE))
                        .font(Key.key("betterhud:hud_craftov_hud_text_1_56_1")))
                .append(spacing(-7)).build();
        assertArrayEquals(bytes(expected), bytes(layer.build()));
    }

    private static void check(String face, int color, String text, int limit, String expectedText, int width) {
        var atlas = new OverlayAtlas();
        atlas.text(face, 10, limit, color, text);
        int start = limit < 0 ? 10 - width : 10;
        var expected = Component.text().shadowColor(ShadowColor.none());
        if (start != 0) expected.append(spacing(start));
        expected.append(Component.text(expectedText, TextColor.color(color))
                .font(Key.key("betterhud:hud_craftov_hud_text_" + face + "_1")));
        if (start + width != 0) expected.append(spacing(-start - width));
        assertArrayEquals(bytes(expected.build()), bytes(atlas.build()));
    }
}
