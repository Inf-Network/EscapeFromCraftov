package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Check the actual compact panel, including its blank hit areas and its pack-free equivalent. */
final class ConditionCardTest {
    private static final PlainTextComponentSerializer TEXT = PlainTextComponentSerializer.plainText();
    private static final PanelLayout RAID = new PanelLayout("raid");
    private static final Vitals.Condition MIXED = new Vitals.Condition(100, 0, 0, 0, 120, 0, List.of(
            new Vitals.Injury("胸部", false, true, false), new Vitals.Injury("腹部", false, true, false),
            new Vitals.Injury("头部", false, true, false), new Vitals.Injury("左臂", true, false, true),
            new Vitals.Injury("右臂", true, false, true), new Vitals.Injury("左腿", true, false, true),
            new Vitals.Injury("右腿", true, false, true)));

    @Test void firstViewportAndLowerButtonShareOneActionWithAllInjuryLocations() {
        var page = new TerminalDialog(RAID, "行动终端");
        Runnable open = () -> {};
        ConditionMenu.card(page, MIXED, Operator.MEDIC, "冷却 60 秒", open);
        var body = page.build("关闭", () -> {}).metadata().body();
        assertEquals(1, body.size());
        var panel = assertInstanceOf(DialogBody.PlainMessage.class, body.getFirst()).contents();
        var text = TEXT.serialize(panel);
        assertTrue(text.contains("生命 100/100 · 受伤"));
        assertTrue(text.contains("大出血 3  轻出血 4  骨折 4"));
        assertTrue(text.contains("白鸮·急救脉冲 冷却 60 秒"));
        assertFalse(text.contains("…"));

        int y = 37;
        var hits = new ArrayList<Integer>();
        var commands = new ArrayList<String>();
        for (var part : panel.children()) {
            if (part.equals(Component.newline())) y += 9;
            if (part.clickEvent() == null) continue;
            hits.add(y);
            commands.add(assertInstanceOf(ClickEvent.Payload.Text.class, part.clickEvent().payload()).value());
            var hover = TEXT.serialize(assertInstanceOf(Component.class, part.hoverEvent().value()));
            assertTrue(hover.contains("大出血 胸部、腹部、头部"));
            assertTrue(hover.contains("轻出血 左臂、右臂、左腿、右腿"));
            assertTrue(hover.contains("骨折 左臂、右臂、左腿、右腿"));
        }
        // Each middle row consists of the left margin, text and right margin. The last three
        // hits are the existing button below the y=147 clip on a 320x180 Unicode screen.
        assertEquals(List.of(46, 55, 55, 55, 64, 64, 64, 73, 73, 73, 82, 154, 163, 172), hits);
        assertEquals(1, commands.stream().distinct().count());
        assertSame(open, page.action(commands.getFirst().substring("/cv ui ".length())));
    }

    @Test void plainDialogKeepsOneNamedButtonAndThreeBodyRows() {
        var page = new TerminalDialog(null, "行动终端");
        Runnable open = () -> {};
        var broken = new Vitals.Condition(50, 0, 0, 0, 120, 0, List.of(
                new Vitals.Injury("左腿", false, false, true), new Vitals.Injury("右腿", false, false, true)));
        ConditionMenu.card(page, broken, Operator.VANGUARD, "就绪", open);
        var menu = assertInstanceOf(Dialog.MultiAction.class, page.build("关闭", () -> {}));
        assertEquals(List.of("生命 50/100 · 受伤", "骨折 2", "掠影·掠步 就绪"), menu.metadata().body().stream()
                .map(block -> TEXT.serialize(((DialogBody.PlainMessage) block).contents())).toList());
        assertEquals(1, menu.actions().size());
        var button = menu.actions().getFirst();
        assertEquals("生命状态", TEXT.serialize(button.label()));
        var command = assertInstanceOf(DialogAction.RunCommand.class, button.action()).command();
        assertSame(open, page.action(command.substring("/cv ui ".length())));
    }

    @Test void downTakesPriorityAndNeverClipsTheSkillState() {
        var down = new Vitals.Condition(1, 1, 50, 0, 0, 0, List.of(new Vitals.Injury("胸部", false, true, false)));
        for (var op : Operator.values()) {
            var page = new TerminalDialog(RAID, "行动终端");
            ConditionMenu.card(page, down, op, "倒地时无法释放", () -> {});
            var block = (DialogBody.PlainMessage) page.build("关闭", () -> {}).metadata().body().getFirst();
            var text = TEXT.serialize(block.contents());
            assertTrue(text.contains("生命 1/100 · 倒地"));
            assertTrue(text.contains("大出血 1"));
            assertTrue(text.contains(op.label + "·" + op.skill + " 倒地时无法释放"));
        }
    }

    @Test void healthyPlayerWithoutAnOperatorSeesNoSpuriousInjuryOrSkill() {
        var page = new TerminalDialog(RAID, "行动终端");
        ConditionMenu.card(page, new Vitals.Condition(100, 0, 0, 0, 0, 0, List.of()), null, "就绪", () -> {});
        var block = (DialogBody.PlainMessage) page.build("关闭", () -> {}).metadata().body().getFirst();
        var text = TEXT.serialize(block.contents());
        assertTrue(text.contains("生命 100/100 · 正常"));
        assertTrue(text.contains("无出血 · 无骨折"));
        assertTrue(text.contains("暂无可用干员"));
        assertFalse(text.contains("就绪"));
    }
}
