package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.InjuryRecap;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.money;

/** A read-only result of one committed raid. Only presentation data follows the viewer through replay. */
final class SettlementScreen {
    private record Stack(String name, int count, long value) {}
    private final UUID owner;
    private final Profile.RaidReport report;
    private final String heading;
    private final boolean extracted;
    private final String details;
    private final List<Section> sections;

    // Only the frozen presentation travels between pages. Each click gets fresh terminal tokens.
    record Section(String title, String label, List<String> rows) {
        Section { rows = List.copyOf(rows); }

        TerminalDialog page(int offset, IntConsumer turn) {
            // Long sources can wrap to two lines. Use a stable page size in both directions.
            int limit = rows.stream().anyMatch(row -> row.codePointCount(0, row.length()) > 31) ? 3 : 5;
            int pages = Math.ceilDiv(rows.size(), limit);
            int first = Math.clamp(offset / limit, 0, pages - 1) * limit;
            var page = new TerminalDialog(null, title + " · " + (first / limit + 1) + "/" + pages);
            page.rows("entries", List.of(label + "\n" + String.join("\n", rows.subList(first, Math.min(first + limit, rows.size())))));
            if (first > 0) page.button("上一页", "", () -> turn.accept(first - limit));
            if (first + limit < rows.size()) page.button("下一页", "", () -> turn.accept(first + limit));
            return page;
        }
    }

    private SettlementScreen(UUID owner, Profile.RaidReport report, boolean extracted, String heading,
                             String details, List<Section> sections) {
        this.owner = owner;
        this.report = report;
        this.extracted = extracted;
        this.heading = heading;
        this.details = details;
        this.sections = List.copyOf(sections);
    }

    static @Nullable SettlementScreen capture(Profile profile, boolean extracted, long broughtIn, Cargo bag,
                                               Accounts.Receipt receipt, LootCatalog catalog, @Nullable String defeatedBy) {
        return capture(profile, extracted, broughtIn, bag, receipt, catalog, defeatedBy, 0, null);
    }

    static @Nullable SettlementScreen capture(Profile profile, boolean extracted, long broughtIn, Cargo bag,
                                               Accounts.Receipt receipt, LootCatalog catalog, @Nullable String defeatedBy,
                                               long started, @Nullable InjuryRecap recap) {
        if (profile.activeRaid != null || profile.deployment != null || profile.reports.isEmpty()) return null;
        var report = profile.reports.getFirst();
        if (report == null || (report.profit != null) != extracted) return null;
        // The account's mailbox may also contain old deliveries and market returns. Only the
        // detached bag knows which overflow came home in this raid. Never settle the cargo again.
        var kept = new ArrayList<>(profile.secure);
        if (extracted) {
            kept.addAll(profile.loadout.values());
            kept.addAll(bag.mailbox());
        }
        long out = kept.stream().mapToLong(catalog::gearValue).reduce(0L, Math::addExact);
        String net = report.profit != null ? "净收益 " + signed(report.profit) : "损失 " + money(report.lostValue);
        // A 180-high vanilla dialog has 114 pixels between header and footer. Six text lines
        // leave room for both action rows. Keep the numbers and the attribution on the receipt.
        boolean attributed = !extracted && defeatedBy != null;
        String result = extracted ? "撤离成功" : attributed ? RankPanel.plain(report.outcome, 6) : "行动失败";
        String heading = result + " · " + net + " · " + RankPanel.plain(report.tier, 8)
                + " · " + report.seconds / 60 + "分" + report.seconds % 60 + "秒";
        var lines = new ArrayList<String>();
        String outcome = attributed ? "击败者 · " + RankPanel.plain(defeatedBy, 16)
                : RankPanel.plain(report.outcome, 19);
        lines.add(RankPanel.plain(report.map, 8) + " · " + outcome);
        lines.add("击败干员 " + report.kills + " · 击败守卫 " + report.aiKills
                + " · 经验 +" + report.xp + " · 排位分 " + (report.rankDelta > 0 ? "+" : "") + report.rankDelta);
        lines.add("当前 Lv." + profile.level + " · " + RankRules.division(profile.rankPoints) + " · " + profile.rankPoints + " 分"
                + (report.levelReward == null ? "" : " · 升级奖励 " + money(report.levelReward)));
        lines.add("带入价值 " + money(broughtIn) + (extracted ? " · 带出价值 " : " · 安全箱带出 ") + money(out));
        var sections = new ArrayList<Section>();
        var stacks = new ArrayList<Stack>();
        for (ItemRecord item : extracted ? kept : receipt.remains) {
            if (item.isTest() || !catalog.known(item.id) || catalog.category(item.id) == LootCatalog.Category.MELEE) continue;
            stacks.add(new Stack(clean(catalog.name(item.id)), item.amount, catalog.gearValue(item)));
        }
        stacks.sort(Comparator.comparingLong(Stack::value).reversed());
        String label = extracted ? "带出物资" : "遗失物资";
        boolean unhurt = recap != null && recap.entries().isEmpty();
        String note = unhurt ? " · 本局受伤记录 · 无" : "";
        if (stacks.isEmpty()) lines.add(label + " · 无" + note);
        else {
            var names = stacks.stream().limit(2).map(stack -> RankPanel.plain(stack.name, unhurt ? 4 : 7)).toList();
            lines.add(label + " · " + String.join("、", names) + (stacks.size() > 2 ? "等 " + stacks.size() + " 组" : "") + note);
            var rows = stacks.stream().limit(10).map(stack -> stack.name + " ×" + stack.count + "    " + money(stack.value)).toList();
            sections.add(new Section("物资明细", label + " · 按价值排序" + (stacks.size() > 10 ? "，前 10 组" : ""), rows));
        }
        if (extracted && !receipt.found.isEmpty()) {
            sections.add(new Section("新收藏品", "新收藏品 · 共 " + receipt.found.size() + " 件",
                    receipt.found.stream().map(SettlementScreen::clean).toList()));
        }
        if (recap != null && !unhurt) sections.add(history(started, recap));
        return new SettlementScreen(profile.uuid, report, extracted, heading, String.join("\n", lines), sections);
    }

    // Keep absolute entry order and the original raid clock across page boundaries.
    private static Section history(long started, InjuryRecap recap) {
        var entries = recap.entries();
        String label = "本局受伤记录" + (recap.total() > entries.size() ? " · 仅列最近 " + entries.size() + " 条" : "");
        var rows = new ArrayList<String>();
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            long seconds = Math.max(0, entry.tick() - started) / 20;
            var text = new StringBuilder(String.format(Locale.ROOT, "%02d:%02d  ", seconds / 60, seconds % 60));
            if (i == entries.size() - 1) text.append("末次 · ");
            if (entry.offline()) text.append("离线 · ");
            text.append(entry.source().equals("交战") ? "干员交战" : entry.source()).append(" · ");
            if (entry.result() == InjuryRecap.Result.DOWN_HIT) text.append("倒地时间缩短");
            else {
                text.append("生命 ").append(points(entry.before())).append(" → ");
                text.append(entry.after() == null ? "阵亡" : points(entry.after()));
                if (entry.after() != null) text.append(switch (entry.result()) {
                    case DOWNED -> " · 倒地";
                    case REVIVED -> " · 起身";
                    default -> "";
                });
            }
            rows.add(text.toString());
        }
        return new Section("受伤记录", label, rows);
    }

    private static String points(double hp) {
        if (hp > 0 && hp < 0.1) return "不足0.1";
        long tenths = Math.round(hp * 10);
        return tenths % 10 == 0 ? Long.toString(tenths / 10) : Double.toString(tenths / 10.0);
    }

    private static String signed(long value) {
        return value < 0 ? "-" + money(-value) : "+" + money(value);
    }

    private static String clean(String text) { return text.replaceAll("[\\p{Cc}\\p{Cf}§]", " ").strip(); }

    /** Freeze just the owner's public map and personal figures. The outcome and detailed
     * sections can contain other participants' names, so never forward them to a camera. */
    @Nullable Component spectatorSummary(UUID viewer) {
        if (extracted || !owner.equals(viewer)) return null;
        String points = (report.rankDelta > 0 ? "+" : "") + report.rankDelta;
        return Component.text("本人结算 · 阵亡 · " + RankPanel.plain(report.map, 12) + " · "
                        + RankPanel.plain(report.tier, 8) + " · " + report.seconds / 60 + "分" + report.seconds % 60 + "秒",
                NamedTextColor.GOLD).append(Component.text(" · 损失 " + money(report.lostValue)
                        + " · 击败干员 " + report.kills + " · 守卫 " + report.aiKills
                        + " · 经验 +" + report.xp + " · 排位分 " + points, NamedTextColor.WHITE))
                .append(Component.text(" · /cv report 重看", NamedTextColor.GRAY));
    }

    boolean matches(@Nullable Profile profile) {
        return profile != null && owner.equals(profile.uuid) && profile.activeRaid == null && profile.deployment == null
                && !profile.reports.isEmpty() && profile.reports.getFirst() == report;
    }

    TerminalDialog page(Runnable stash, Runnable history, Runnable again, Consumer<Section> open) {
        var page = new TerminalDialog(null, "行动结算");
        // Each extra vanilla body widget costs vertical padding, even for one line.
        page.card("outcome", "normal", "", Component.text(heading, extracted ? NamedTextColor.GREEN : NamedTextColor.RED)
                .append(Component.text("\n" + details, NamedTextColor.WHITE)));
        page.button("打开仓库", "整理配装与带回的物资", stash);
        page.button("个人战报", "查看历次行动详情", history);
        page.button("再来一局", "选择地图与难度", again);
        for (var section : sections) page.button(section.title, section.label, () -> open.accept(section));
        return page;
    }

    void show(Game game, TerminalMenu terminal, Player player) {
        Profile profile = game.lobbyEditor(player);
        if (!matches(profile) || player.getOpenInventory() != null) return;
        show(game, terminal, player, profile, null, 0);
    }

    private void show(Game game, TerminalMenu terminal, Player player, Profile profile, @Nullable Section section, int offset) {
        var page = section == null ? page(() -> game.command(player, new String[]{"stash"}),
                () -> game.rankPanel().reports(player), () -> terminal.deploy(player),
                selected -> show(game, terminal, player, profile, selected, 0))
                : section.page(offset, next -> show(game, terminal, player, profile, section, next));
        terminal.show(player, page, section == null ? "返回大厅" : "‹ 返回结算",
                () -> { if (section != null) show(game, terminal, player, profile, null, 0); },
                () -> player.getOpenInventory() == null && game.lobbyEditor(player) == profile && matches(profile));
    }
}
