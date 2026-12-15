package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Lever;
import net.kyori.adventure.text.TextComponent;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogBody;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type.*;
import static org.junit.jupiter.api.Assertions.*;

final class RaidInfoTest {
    private static final Pos FEET = new Pos(.5, 65, .5, 180, 0);
    private static final Pos DEST = FEET.add(3, 0, -4);
    private static final Lever LEVER = new Lever("lever", "北门电闸", new BlockVec(2, 65, 3));
    private static final RaidExits.Access FREE = new RaidExits.Access(5000, false);
    private final RaidExits exits = new RaidExits(new ExitLayout(List.of(
            new Exit("home", "常驻", FEET, 2, ALWAYS, 6, 0, 0, 0, "", 0, 1),
            new Exit("timed", "定时", DEST, 2, TIMED, 3, 0, 5, 15, "", 0, 1),
            new Exit("paid", "收费", DEST, 2, PAID, 4, 5000, 0, 0, "", 0, 1),
            new Exit("group", "巴士", DEST, 3, SWITCH, 99, 0, 0, 0, "lever", 0, 1),
            new Exit("pack", "小路", DEST, 2, NO_BACKPACK, 2, 0, 0, 0, "", 0, 1),
            new Exit("last", "末班车", DEST, 2, LIMITED, 2, 0, 0, 0, "", 1, 1),
            new Exit("off", "名字非常长的未开放撤离点", DEST, 2, ALWAYS, 4, 0, 0, 0, "", 0, 0),
            new Exit("missing", "未绑定", DEST, 2, SWITCH, 4, 0, 0, 0, "missing", 0, 1)),
            Map.of(LEVER.block(), LEVER)), 100, new Random(4));

    private RaidInfo info(long tick, RaidExits.Access access) {
        return new RaidInfo(exits, FEET, access, tick, 1300, 37, false);
    }

    private static String body(TerminalDialog page) {
        var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("返回", () -> {}));
        var text = new StringBuilder();
        for (var part : dialog.metadata().body()) {
            var line = assertInstanceOf(DialogBody.PlainMessage.class, part);
            assertTrue(line.width() <= 300);
            text.append(((TextComponent) line.contents()).content()).append('\n');
        }
        int width = dialog.actions().stream().mapToInt(b -> b.width()).max().orElseThrow();
        assertTrue(dialog.columns() * width + 10 * (dialog.columns() - 1) <= 300);
        return text.toString();
    }

    private static void press(TerminalDialog page, String prefix) {
        var dialog = assertInstanceOf(Dialog.MultiAction.class, page.build("返回", () -> {}));
        var button = dialog.actions().stream().filter(b -> ((TextComponent) b.label()).content().startsWith(prefix))
                .findFirst().orElseThrow();
        String command = assertInstanceOf(DialogAction.RunCommand.class, button.action()).command();
        page.action(command.substring("/cv ui ".length())).run();
    }

    private String detail(int index, long tick) { return body(info(tick, FREE).detail(index, () -> {})); }

    @Test void directionsFollowYawAndRetainTheWorldBearing() {
        assertEquals("↗ 5 米 · 东北", ExitView.guidance(FEET, DEST));
        assertEquals("↙ 5 米 · 东北", ExitView.guidance(FEET.withYaw(0), DEST));
        assertEquals("↑ 4 米 · 北", ExitView.guidance(FEET, FEET.sub(0, 0, 3.01)));
        assertEquals("当前位置 · 0 米", ExitView.guidance(FEET, FEET));
        assertEquals("正上方 · 4 米", ExitView.guidance(FEET, FEET.add(0, 4, 0)));
    }

    @Test void mapOrderIncludesUnavailableExitsAndButtonsUseAbsoluteIndices() {
        AtomicInteger index = new AtomicInteger(-1);
        var view = info(100, FREE);
        var first = view.list(0, index::set, index::set);
        var rows = body(first);
        assertTrue(rows.contains("行动剩余 60 秒"));
        assertTrue(rows.contains("1. 常驻") && rows.contains("3. 收费"));
        assertFalse(rows.contains("4. 巴士"));
        press(first, "下一页");
        assertEquals(3, index.get());
        var middle = view.list(index.get(), index::set, index::set);
        assertTrue(body(middle).contains("4. 巴士") && body(middle).contains("6. 末班车"));
        assertFalse(body(middle).contains("7. 名字"));
        press(middle, "下一页");
        assertEquals(6, index.get());
        var next = view.list(index.get(), index::set, index::set);
        assertTrue(body(next).contains("本局未开放"));
        press(next, "8.");
        assertEquals(7, index.get());
        assertTrue(detail(7, 100).contains("未绑定有效电闸"));
        press(next, "上一页");
        assertEquals(3, index.get());
        press(middle, "上一页");
        assertEquals(0, index.get());
    }

    private void fitsShortViewport(TerminalDialog page) {
        var dialog = (Dialog.MultiAction) page.build("返回", () -> fail());
        var message = assertInstanceOf(DialogBody.PlainMessage.class, dialog.metadata().body().getFirst());
        int rows = Math.ceilDiv(dialog.actions().size(), dialog.columns());
        long lines = ((TextComponent) message.contents()).content().lines().count();
        // 33 px each for title and footer, 8 for text padding, 10 before the first button.
        assertTrue(8 + 9 * lines + 10 + 20 * rows + 2 * (rows - 1) <= 180 - 2 * 33);
    }

    @Test void fourthPointRetainsItsSwitchAndPersonalConditionsBeforeAndAfterDeparture() {
        var blocked = info(100, new RaidExits.Access(4999, true));
        var text = blocked.listText(3);
        assertTrue(text.contains("4. 巴士 · 需拉闸") && text.contains("需要先开启北门电闸"));
        assertTrue(text.contains("5. 小路") && text.contains("此撤离点无法携带背包通过"));
        assertTrue(text.contains("剩余名额 1/1 人"));
        assertTrue(info(100, FREE).listText(3).contains("5. 小路 · 禁止背包"));
        assertTrue(exits.pull(LEVER, 100, 10));
        for (long tick : new long[]{101, 299, 300, 301}) {
            var view = info(tick, FREE);
            String detail = view.detailText(3);
            assertTrue(detail.contains("北门电闸 (2 65 3) · 电闸方向 · "));
            assertTrue(detail.contains("发车时须在圈内且符合条件 · 无需个人读秒"));
            assertEquals(text.lines().count(), view.listText(3).lines().count());
            fitsShortViewport(view.list(3, n -> fail(), n -> fail()));
            fitsShortViewport(view.detail(3, () -> fail()));
            exits.endTick(tick);
        }
    }

    @Test void liveChangesKeepTheSameHeightAndLeaveTheButtonsAboveTheFold() {
        var gate = exits.gates.get(5);
        for (long tick : new long[]{100, 199, 200, 210, 399, 400, 401}) {
            if (tick == 200) {
                assertTrue(exits.pull(LEVER, tick, 10));
                gate.reserve();
            }
            if (tick == 210) exits.blackout(500);
            if (tick == 401) gate.release();
            var viewer = new RaidInfo(exits, FEET, tick < 200 ? FREE : new RaidExits.Access(0, true),
                    tick, 1300, 10, tick >= 399);
            for (int first : new int[]{0, 3, 6}) {
                var page = viewer.list(first, n -> fail(), n -> fail());
                var dialog = (Dialog.MultiAction) page.build("返回", () -> fail());
                fitsShortViewport(page);
                int rows = Math.ceilDiv(dialog.actions().size(), dialog.columns());
                assertTrue(rows <= 2);
                assertEquals(first == 6 ? 4 : 6, viewer.listText(first).lines().count());
                assertTrue(dialog.actions().stream().anyMatch(button ->
                        ((TextComponent) button.label()).content().equals("刷新列表")));
            }
            assertEquals(7, viewer.detailText(1).lines().count()); // Timed
            assertEquals(7, viewer.detailText(2).lines().count()); // Paid
            assertEquals(8, viewer.detailText(3).lines().count()); // Switch
            assertEquals(8, viewer.detailText(4).lines().count()); // No backpack
            assertEquals(6, viewer.detailText(5).lines().count()); // Limited
            exits.endTick(tick);
        }
    }

    @Test void queriesDoNotResetHoldsConsumeAnnouncementsOrReservePlaces() {
        var hold = new RaidExits.Hold();
        assertTrue(exits.advance(hold, FEET, 100, FREE).step().started());
        assertTrue(detail(1, 199).contains("1 秒后开放"));
        assertTrue(detail(1, 200).contains("距关闭还有 10 秒"));
        assertTrue(exits.justOpened(exits.gates.get(1), 200));
        for (int i = 0; i < 10; i++) {
            assertTrue(body(info(210, FREE).list(0, n -> fail(), n -> fail())).contains("费用 ◈5000"));
            assertTrue(detail(5, 210).contains("剩余名额 1/1 人"));
        }
        assertEquals(10, exits.advance(hold, FEET, 210, FREE).step().ticksLeft());
        assertTrue(exits.advance(hold, FEET, 220, FREE).step().ready());
        assertTrue(detail(1, 400).contains("已关闭"));
        var gate = exits.gates.get(5);
        gate.reserve();
        assertTrue(detail(5, 400).contains("名额已满"));
        assertTrue(detail(5, 400).contains("剩余名额 0/1 人"));
        gate.release();
        assertTrue(detail(5, 400).contains("当前状态 · 可用"));
    }

    @Test void personalEligibilityDoesNotOverrideSharedState() {
        var blocked = info(100, new RaidExits.Access(4999, true));
        assertTrue(body(blocked.detail(2, () -> {})).contains("余额不足"));
        assertTrue(body(blocked.detail(4, () -> {})).contains("无法携带背包"));
        assertTrue(detail(2, 100).contains("当前状态 · 可用"));
        assertTrue(detail(4, 100).contains("当前符合背包限制"));
        var down = new RaidInfo(exits, FEET.add(0, 4, 0), FREE, 100, 1300, 37, true);
        var text = body(down.detail(0, () -> {}));
        assertTrue(text.contains("尚未进圈") && text.contains("倒地中"));
        assertFalse(text.contains("当前状态 · 可用"));
    }

    @Test void switchMustDepartStrictlyBeforeRaidEndEvenWhenBothClocksShowOneSecond() {
        assertTrue(exits.pull(LEVER, 200, 37)); // Departure tick 940.
        for (long end : new long[]{941, 940, 939}) {
            var info = new RaidInfo(exits, FEET, FREE, 921, end, 37, false);
            var list = body(info.list(3, n -> fail(), n -> fail()));
            String bus = list.substring(list.indexOf("4. 巴士"), list.indexOf("5. 小路"));
            String detail = body(info.detail(3, () -> {}));
            String status = end > 940 ? "可用" : "发车前行动将结束";
            assertTrue(bus.contains("↗ 5 米 · 东北 · " + status), bus);
            assertTrue(detail.contains("当前状态 · " + status), detail);
            assertEquals(end > 940, bus.contains("1 秒后统一发车"));
            assertEquals(end > 940, detail.contains("1 秒后统一发车"));
            assertTrue(body(info.list(0, n -> fail(), n -> fail())).contains("当前位置 · 0 米 · 可用"));
            assertNull(exits.option(exits.gates.get(3), 921, FREE).blocked());
            assertEquals(940L, exits.departure(LEVER));
        }
    }

    @Test void switchDetailsFollowSharedClockEvenAcrossAnOutageWithoutPullingTheLever() {
        String waiting = detail(3, 100);
        assertTrue(waiting.contains("北门电闸 (2 65 3)"));
        assertTrue(waiting.contains("拉闸后 37 秒"));
        assertFalse(waiting.contains("99 秒"));
        assertNull(exits.departure(LEVER));
        exits.blackout(200);
        assertTrue(detail(3, 180).contains("电网故障 · 1 秒后恢复"));
        assertTrue(exits.pull(LEVER, 200, 37));
        exits.blackout(1000);
        assertTrue(detail(3, 201).contains("37 秒后统一发车"));
        assertTrue(detail(3, 939).contains("1 秒后统一发车"));
        assertTrue(detail(3, 940).contains("正在统一发车"));
        assertEquals(940L, exits.departure(LEVER));
        exits.endTick(940);
        assertTrue(detail(3, 941).contains("电网故障"));
    }
}
