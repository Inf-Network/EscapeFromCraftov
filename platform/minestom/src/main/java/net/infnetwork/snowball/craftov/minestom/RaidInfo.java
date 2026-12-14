package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.minestom.server.coordinate.Pos;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** Read-only exit queries for one terminal display. Never advance a hold or reserve a seat here. */
record RaidInfo(RaidExits exits, Pos feet, RaidExits.Access access, long now, long end, int switchSeconds, boolean downed) {
    static final int PAGE = 6;

    TerminalDialog list(int start, IntConsumer turn, IntConsumer inspect) {
        int count = exits.gates.size();
        int pages = Math.ceilDiv(count, PAGE);
        int first = Math.clamp(start / PAGE, 0, pages - 1) * PAGE;
        var page = new TerminalDialog(null, "撤离点情报 · " + (first / PAGE + 1) + "/" + pages);
        var lines = new ArrayList<String>();
        lines.add("行动剩余 " + seconds(end) + " 秒 · 余额 ◈" + access.balance());
        lines.add("箭头相对当前朝向 · 点击刷新更新状态");
        if (downed) lines.add("倒地中，暂不能撤离。");
        for (int i = first; i < Math.min(first + PAGE, count); i++) {
            int index = i;
            var gate = exits.gates.get(i);
            var exit = gate.exit;
            var option = exits.option(gate, now, access);
            String name = exit.name();
            lines.add((i + 1) + ". " + name + " · " + exit.type().label);
            lines.add(ExitView.guidance(feet, exit.center()) + " · " + status(option));
            var hints = new ArrayList<String>();
            if (exit.fee() > 0) hints.add("费用 ◈" + exit.fee());
            if (exit.capacity() > 0) hints.add(places(gate));
            if (gate.available && option.window().closesIn() > 0) hints.add(option.window().closesIn() + " 秒后关闭");
            Long until = option.window().departure();
            if (gate.available && until != null && until < end) hints.add(departure(until));
            if (!hints.isEmpty()) lines.add(String.join(" · ", hints));
            String shortName = name.codePointCount(0, name.length()) <= 7 ? name : name.substring(0, name.offsetByCodePoints(0, 6)) + "…";
            page.button((i + 1) + ". " + shortName, "查看「" + name + "」详情", () -> inspect.accept(index));
        }
        page.rows("points", List.of(String.join("\n", lines)));
        if (first > 0) page.button("上一页", "", () -> turn.accept(first - PAGE));
        if (first + PAGE < count) page.button("下一页", "", () -> turn.accept(first + PAGE));
        page.button("刷新列表", "更新方向、时间与可用状态", () -> turn.accept(first));
        return page;
    }

    TerminalDialog detail(int index, Runnable refresh) {
        var gate = exits.gates.get(index);
        var exit = gate.exit;
        var option = exits.option(gate, now, access);
        var page = new TerminalDialog(null, "撤离点详情 · " + (index + 1));
        var lines = new ArrayList<String>();
        lines.add(exit.name() + " · " + exit.type().label);
        lines.add("当前状态 · " + status(option));
        if (downed && option.blocked() != null) lines.add("倒地中，暂不能撤离。");
        lines.add(ExitView.guidance(feet, exit.center()) + ExitView.coords(exit.center()));
        lines.add((exit.contains(feet) ? "已在圈内" : "尚未进圈") + " · 半径 " + exit.radius() + " 格 · 高度差小于 4 格");
        lines.add("行动剩余 " + seconds(end) + " 秒");
        if (exit.opens() > 0 || exit.closes() > 0) {
            String opens = exit.opens() == 0 ? "开局即开放" : "开局后 " + exit.opens() + " 秒开放";
            String closes = exit.closes() == 0 ? "至行动结束" : "开局后 " + exit.closes() + " 秒关闭";
            lines.add("开放时段 · " + opens + " · " + closes);
            if (gate.available && option.window().closesIn() > 0) lines.add("距关闭还有 " + option.window().closesIn() + " 秒");
        }
        lines.add(places(gate));
        if (exit.fee() > 0) {
            lines.add("费用 ◈" + exit.fee() + " · 当前余额 ◈" + access.balance());
            lines.add("撤离成功时扣费，查看情报免费。");
        } else lines.add("免费撤离");
        if (exit.type() == Type.NO_BACKPACK) {
            lines.add("禁止装备背包或用光标携带装有物品的背包。");
            lines.add(access.backpack() ? "当前携带背包，不符合条件。" : "当前符合背包限制。");
        }
        if (exit.type() == Type.SWITCH) lever(lines, option);
        else lines.add("需连续在圈内停留 " + exit.seconds() + " 秒，离圈后重新计时。");
        page.rows("detail", List.of(String.join("\n", lines)));
        page.button("刷新详情", "重新查询本局状态", refresh);
        return page;
    }

    private String status(RaidExits.Option option) {
        if (option.blocked() != null) return option.blocked();
        // Game checks raid expiry first, including on the departure tick. Compare unrounded deadlines.
        Long until = option.window().departure();
        if (until != null && until >= end) return "发车前行动将结束";
        return downed ? "倒地中，暂不能撤离" : "可用";
    }

    private static String places(RaidExits.Gate gate) {
        return gate.exit.capacity() == 0 ? "名额不限" : "剩余名额 " + gate.remaining() + "/" + gate.exit.capacity() + " 人";
    }

    private long seconds(long deadline) { return Math.max(0, Math.ceilDiv(deadline - now, 20L)); }

    private String departure(long deadline) {
        return deadline <= now ? "正在统一发车" : seconds(deadline) + " 秒后统一发车";
    }

    private void lever(List<String> lines, RaidExits.Option option) {
        var gate = option.gate();
        var lever = gate.lever;
        if (lever == null) {
            lines.add("未绑定有效电闸。");
            return;
        }
        if (!gate.available) return;
        lines.add(lever.name() + ExitView.coords(lever.block()));
        lines.add("电闸方向 · " + ExitView.guidance(feet, new Pos(lever.block()).add(.5, .5, .5)));
        Long until = option.window().departure();
        if (until != null) {
            if (until >= end) {
                lines.add("电闸已开启，请改选其他撤离点。");
                return;
            }
            lines.add("电闸已开启 · " + departure(until));
            if (exits.outage(now) > 0) lines.add("电网故障不影响已启动的发车。");
        } else {
            lines.add("需在地图上开启电闸，拉闸后 " + switchSeconds + " 秒统一发车。");
        }
        lines.add("发车时需在圈内并满足撤离条件，无需个人读秒。");
    }
}
