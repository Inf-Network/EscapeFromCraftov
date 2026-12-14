package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.rank.RaidProgress;
import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.storage.RankIndex;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.money;

/** Read-only vanilla lobby pages. Only the owner can navigate their private raid history. */
final class RankPanel {
    // Three records and up to six actions fit together at 320 x 180.
    private static final int PAGE = 3;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)
            .withZone(ZoneId.systemDefault());
    private final Game game;
    private final TerminalMenu terminal;
    private final RankIndex standings;

    RankPanel(Game game, TerminalMenu terminal, RankIndex standings) {
        this.game = game;
        this.terminal = terminal;
        this.standings = standings;
    }

    void open(Player viewer) {
        Profile p = game.lobbyEditor(viewer);
        if (p == null) return;
        var page = overview(p, standings.board(), () -> reports(viewer), () -> open(viewer));
        terminal.show(viewer, page, "‹ 返回终端", () -> terminal.main(viewer), () -> game.lobbyEditor(viewer) == p);
    }

    void reports(Player viewer) { history(viewer, 0); }

    private void history(Player viewer, int offset) {
        Profile p = game.lobbyEditor(viewer);
        if (p == null) return;
        var records = p.reports;
        var page = list(p, offset, next -> history(viewer, next), index -> detail(viewer, index), () -> open(viewer));
        terminal.show(viewer, page, "‹ 返回终端", () -> terminal.main(viewer),
                () -> game.lobbyEditor(viewer) == p && p.reports == records);
    }

    private void detail(Player viewer, int index) {
        Profile p = game.lobbyEditor(viewer);
        if (p == null) return;
        var records = p.reports;
        if (index < 0 || index >= size(p) || records.get(index) == null) {
            reports(viewer);
            return;
        }
        var page = single(p, index, next -> detail(viewer, next));
        terminal.show(viewer, page, "‹ 返回个人战报", () -> history(viewer, index / PAGE * PAGE),
                () -> game.lobbyEditor(viewer) == p && p.reports == records);
    }

    // Vanilla adds vertical padding between every body widget. Keep each group in one
    // widget so a small screen can show a whole table without scrolling between rows.
    private static void section(TerminalDialog page, String id, List<String> lines) {
        page.rows(id, List.of(String.join("\n", lines)));
    }

    static TerminalDialog overview(Profile p, RankIndex.Board board, Runnable history, Runnable refresh) {
        var page = new TerminalDialog(null, "排位战绩 · " + RankRules.division(p.rankPoints));
        int required = RankRules.INSTANCE.minLevel();
        String xp = p.level >= RankRules.MAX_LEVEL ? "已满级" : "经验 " + p.xp + "/" + RankRules.nextLevel(p.level);
        section(page, "me", List.of("账号 Lv." + p.level + " · " + xp,
                "排位分 " + p.rankPoints + " · " + (p.level >= required ? "可报名排位" : "排位需 Lv." + required),
                "出击 " + p.stat("raids") + " · 撤离 " + p.stat("extracts") + " · 阵亡 " + p.stat("deaths"),
                "击败干员 " + p.stat("kills") + " · 击败守卫 " + p.stat("ai_kills"),
                "累计带出 " + money(p.stat("extracted_value"))));
        if (board.loading()) section(page, "status", List.of("正在读取离线战绩，请稍后刷新榜单。"));
        else if (board.incomplete()) section(page, "status", List.of("部分档案无法读取，榜单仅含有效战绩。"));
        section(page, "rank", leaders(board.points(), true));
        section(page, "value", leaders(board.extracted(), false));
        section(page, "recent", recent(p));
        page.button("个人战报", "查看行动详情", history);
        page.button("刷新榜单", "更新排位分与累计带出榜", refresh);
        return page;
    }

    private static List<String> leaders(List<RankIndex.Row> rows, boolean ranked) {
        var lines = new ArrayList<String>();
        lines.add(ranked ? "排位分榜 · 前八名" : "累计带出榜 · 前八名");
        if (rows.isEmpty()) lines.add("暂无战绩");
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            String value = ranked ? RankRules.division(row.points()) + " · " + row.points() : shortMoney(row.extracted());
            lines.add((i + 1) + ". " + plain(row.name(), 16) + " · " + value);
        }
        return lines;
    }

    static TerminalDialog list(Profile p, int offset, IntConsumer turn, IntConsumer select, Runnable overview) {
        int size = size(p);
        int pages = Math.max(1, Math.ceilDiv(size, PAGE));
        int first = Math.clamp(offset / PAGE, 0, pages - 1) * PAGE;
        var page = new TerminalDialog(null, "个人战报 · " + (first / PAGE + 1) + "/" + pages);
        var lines = new ArrayList<String>();
        for (int i = first; i < Math.min(first + PAGE, size); i++) {
            int index = i;
            var r = p.reports.get(i);
            if (r == null) continue;
            lines.add("#" + (i + 1) + " · " + date(r) + " · " + plain(r.map, 7) + " · " + plain(r.tier, 8) + " · " + duration(r));
            lines.add(plain(r.outcome, 12) + " · " + result(r) + " · 排位 " + signed(r.rankDelta));
            page.button("战报 #" + (i + 1), "查看本场详情 · 干员 " + r.kills + " / 守卫 " + r.aiKills,
                    () -> select.accept(index));
        }
        if (lines.isEmpty()) lines.add("还没有行动记录");
        section(page, "reports", lines);
        if (first > 0) page.button("上一页", "较新的行动", () -> turn.accept(first - PAGE));
        if (first + PAGE < size) page.button("下一页", "较早的行动", () -> turn.accept(first + PAGE));
        page.button("排位战绩", "查看累计战绩和榜单", overview);
        return page;
    }

    private static int size(Profile p) { return Math.min(RaidProgress.HISTORY, p.reports.size()); }

    private static List<String> recent(Profile p) {
        var lines = new ArrayList<String>();
        int end = Math.min(5, size(p));
        for (int i = 0; i < end; i++) {
            var r = p.reports.get(i);
            if (r == null) continue;
            lines.add("#" + (i + 1) + " · " + date(r) + " · " + plain(r.outcome, 12));
            lines.add(plain(r.map, 12) + " · " + plain(r.tier, 8) + " · " + duration(r));
            lines.add("干员 " + r.kills + " / 守卫 " + r.aiKills + " · " + result(r) + " · 排位 " + signed(r.rankDelta));
        }
        if (lines.isEmpty()) lines.add("还没有行动记录");
        return lines;
    }

    static TerminalDialog single(Profile p, int index, IntConsumer move) {
        var r = p.reports.get(index);
        var page = new TerminalDialog(null, "战报 #" + (index + 1) + " · " + date(r));
        // Let the two long names wrap independently. One button row leaves eight text lines.
        var lines = List.of(plain(r.map, 48), plain(r.outcome, 64),
                plain(r.tier, 32) + " · " + duration(r) + " · 击败干员 " + r.kills + " · 击败守卫 " + r.aiKills,
                result(r) + (r.levelReward == null ? "" : " · 升级奖励 " + money(r.levelReward)),
                "经验 +" + r.xp + " · 排位分 " + signed(r.rankDelta));
        section(page, "detail", lines);
        if (index > 0 && p.reports.get(index - 1) != null) page.button("较新一场", "", () -> move.accept(index - 1));
        if (index + 1 < size(p) && p.reports.get(index + 1) != null) page.button("较早一场", "", () -> move.accept(index + 1));
        return page;
    }

    private static String date(Profile.RaidReport r) { return DATE.format(Instant.ofEpochMilli(r.time)); }
    private static String duration(Profile.RaidReport r) { return r.seconds / 60 + "分" + r.seconds % 60 + "秒"; }
    private static String signed(int value) { return value > 0 ? "+" + value : Integer.toString(value); }
    private static String result(Profile.RaidReport r) {
        if (r.profit != null) return "净收益 " + money(r.profit);
        return r.lostValue != 0 ? "损失 " + money(r.lostValue) : "带出 " + money(r.extractedValue);
    }

    private static String shortMoney(long amount) {
        if (amount < 10_000) return "◈" + amount;
        boolean large = amount >= 100_000_000;
        return "◈" + BigDecimal.valueOf(amount, large ? 8 : 4).setScale(2, RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString() + (large ? "亿" : "万");
    }

    static String plain(@Nullable String text, int limit) {
        if (text == null || text.isBlank()) return "未知";
        String clean = text.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}§]", " ").strip();
        return clean.codePointCount(0, clean.length()) <= limit ? clean : clean.substring(0, clean.offsetByCodePoints(0, limit - 1)) + "…";
    }
}
