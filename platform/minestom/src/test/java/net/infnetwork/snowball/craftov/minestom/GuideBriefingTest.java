package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.JsonParser;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class GuideBriefingTest {
    private static final PlainTextComponentSerializer TEXT = PlainTextComponentSerializer.plainText();

    private static Dialog.MultiAction dialog(Profile profile, int index) {
        var page = GuideBriefing.page(profile, index, i -> fail(), () -> fail(), () -> fail());
        return assertInstanceOf(Dialog.MultiAction.class, page.build("关闭", () -> {}));
    }

    private static String body(Dialog.MultiAction dialog) {
        assertEquals(1, dialog.metadata().body().size());
        var block = assertInstanceOf(DialogBody.PlainMessage.class, dialog.metadata().body().getFirst());
        assertEquals(288, block.width());
        return TEXT.serialize(block.contents());
    }

    @Test void allThreePagesFitOneButtonRowInTheSmallestViewport() throws IOException {
        try (var stream = getClass().getResourceAsStream("/content/ui/fontwidth.json")) {
            assertNotNull(stream);
            var font = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            var widths = font.getAsJsonObject("widths");
            for (int i = 0; i < 3; i++) {
                var dialog = dialog(new Profile(), i);
                assertEquals("新手指引 · " + (i + 1) + "/3", TEXT.serialize(dialog.metadata().title()));
                var lines = body(dialog).lines().toList();
                for (String line : lines) {
                    double packed = line.codePoints().mapToObj(Character::toString)
                            .mapToDouble(c -> (widths.has(c) ? widths.get(c) : font.get("default")).getAsDouble()).sum();
                    int plain = line.codePoints().map(c -> c < 128 ? 7 : 10).sum();
                    assertTrue(Math.max(plain, packed) <= 280, line + " " + packed + " / " + plain);
                }
                assertEquals(i == 1 ? 4 : 3, dialog.columns());
                assertEquals(dialog.columns(), dialog.actions().size());
                int width = dialog.actions().stream().mapToInt(b -> b.width()).max().orElseThrow();
                assertTrue(width * dialog.columns() + 10 * (dialog.columns() - 1) <= 300);
                // 320x180 starts at y=37 and clips at y=147. Allow a gap before the 20px row.
                assertTrue(37 + lines.size() * 9 + 10 + 20 <= 147);
                assertEquals("关闭", TEXT.serialize(dialog.exitAction().label()));
            }
        }
    }

    @Test void numberedStepsUseTheirOriginalBitsAndNeverPayForReadingOrTurning() {
        for (int mask = 0; mask <= 63; mask++) {
            var profile = new Profile();
            profile.tutorialMask = mask;
            profile.guideMuted = true;
            for (int i = 0; i < 3; i++) {
                String text = body(dialog(profile, i));
                assertTrue(text.contains("进度 " + Integer.bitCount(mask) + "/6 · 完成奖励 ◈20,000"));
                for (var step : Guide.Step.values()) {
                    String prefix = (mask & step.bit) == 0 ? "· " : "✔ ";
                    String line = prefix + (step.ordinal() + 1) + ". " + step.hint;
                    assertEquals(i == step.ordinal() / 2, text.lines().anyMatch(line::equals), text);
                }
            }
            assertEquals(mask, profile.tutorialMask);
            assertTrue(profile.guideMuted);
            assertFalse(profile.briefed);
            assertEquals(0, profile.money);
        }
    }

    @Test void eachPageBindsOnlyItsOwnChoicesAndCloseIsIndependent() {
        var profile = new Profile();
        var calls = new ArrayList<String>();
        TerminalDialog previous = null;
        for (int i = 0; i < 3; i++) {
            var page = GuideBriefing.page(profile, i, next -> calls.add("page " + next),
                    () -> calls.add("开始指引"), () -> calls.add("跳过指引"));
            var dialog = (Dialog.MultiAction) page.build("关闭", () -> calls.add("关闭"));
            var actions = new ArrayList<>(dialog.actions());
            actions.add(dialog.exitAction());
            for (var button : actions) {
                var command = assertInstanceOf(DialogAction.RunCommand.class, button.action()).command();
                assertTrue(command.startsWith("/cv ui "));
                String token = command.substring("/cv ui ".length());
                if (previous != null) assertNull(previous.action(token));
                page.action(token).run();
                String label = TEXT.serialize(button.label());
                assertEquals(switch (label) {
                    case "上一页" -> "page " + (i - 1);
                    case "下一页" -> "page " + (i + 1);
                    default -> label;
                }, calls.getLast());
            }
            previous = page;
        }
        assertEquals(List.of("page 1", "开始指引", "跳过指引", "关闭", "page 0", "page 2", "开始指引", "跳过指引", "关闭",
                "page 1", "开始指引", "跳过指引", "关闭"), calls);
    }

    @Test void completedGuideCanStillTurnPagesWithoutRestarting() {
        var profile = new Profile();
        profile.tutorialDone = true;
        profile.tutorialMask = 63;
        for (int i = 0; i < 3; i++) {
            var page = dialog(profile, i);
            assertTrue(body(page).contains("进度 6/6 · 指引已结束"));
            assertEquals(i == 1 ? 2 : 1, page.actions().size());
            assertTrue(page.actions().stream().allMatch(b -> TEXT.serialize(b.label()).endsWith("一页")));
        }
    }
}
