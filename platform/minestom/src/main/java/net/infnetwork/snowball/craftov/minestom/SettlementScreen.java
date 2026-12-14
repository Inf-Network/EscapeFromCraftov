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

import static net.infnetwork.snowball.craftov.minestom.trader.Trader.money;

/** A read-only result of one committed raid. Only presentation data follows the viewer through replay. */
final class SettlementScreen {
    private record Stack(String name, int count, long value) {}
    private final UUID owner;
    private final Profile.RaidReport report;
    private final String heading;
    private final boolean extracted;
    private final String details;
    private final String items;

    private SettlementScreen(UUID owner, Profile.RaidReport report, boolean extracted, String heading,
                             String details, String items) {
        this.owner = owner;
        this.report = report;
        this.extracted = extracted;
        this.heading = heading;
        this.details = details;
        this.items = items;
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
        var lines = new ArrayList<String>();
        lines.add(clean(report.outcome));
        if (!extracted && defeatedBy != null) lines.add("击败者 · " + clean(defeatedBy));
        lines.add(clean(report.map) + " · " + clean(report.tier) + " · " + report.seconds / 60 + "分" + report.seconds % 60 + "秒");
        lines.add("击败干员 " + report.kills + " · 击败守卫 " + report.aiKills);
        lines.add("经验 +" + report.xp + " · 排位分 " + (report.rankDelta > 0 ? "+" : "") + report.rankDelta);
        lines.add("当前 Lv." + profile.level + " · " + RankRules.division(profile.rankPoints) + " · " + profile.rankPoints + " 分");
        if (report.levelReward != null) lines.add("升级奖励 " + money(report.levelReward));
        lines.add("带入价值 " + money(broughtIn) + (extracted ? " · 带出价值 " : " · 安全箱带出 ") + money(out));
        if (extracted && !receipt.found.isEmpty()) lines.add("新收藏品 · " + clean(String.join("、", receipt.found)));
        var stacks = new ArrayList<Stack>();
        for (ItemRecord item : extracted ? kept : receipt.remains) {
            if (item.isTest() || !catalog.known(item.id) || catalog.category(item.id) == LootCatalog.Category.MELEE) continue;
            stacks.add(new Stack(clean(catalog.name(item.id)), item.amount, catalog.gearValue(item)));
        }
        stacks.sort(Comparator.comparingLong(Stack::value).reversed());
        var rows = new ArrayList<String>();
        String label = extracted ? "带出物资" : "遗失物资";
        rows.add(label + (stacks.isEmpty() ? " · 无" : " · 按价值排序" + (stacks.size() > 10 ? "，前 10 组" : "")));
        for (var stack : stacks.subList(0, Math.min(stacks.size(), 10))) {
            rows.add(stack.name + " ×" + stack.count + "    " + money(stack.value));
        }
        if (recap != null) rows.add(history(started, recap));
        return new SettlementScreen(profile.uuid, report, extracted, (extracted ? "撤离成功" : "行动失败") + " · " + net,
                String.join("\n", lines), String.join("\n", rows));
    }

    // Keep all text in the existing three scrollable blocks. Use the raid clock, never replay or save time.
    private static String history(long started, InjuryRecap recap) {
        var entries = recap.entries();
        if (entries.isEmpty()) return "本局受伤记录 · 无";
        var text = new StringBuilder("本局受伤记录");
        if (recap.total() > entries.size()) text.append(" · 仅列最近 ").append(entries.size()).append(" 条");
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            long seconds = Math.max(0, entry.tick() - started) / 20;
            text.append(String.format(Locale.ROOT, "\n%02d:%02d  ", seconds / 60, seconds % 60));
            if (i == entries.size() - 1) text.append("末次 · ");
            if (entry.offline()) text.append("离线 · ");
            text.append(entry.source().equals("交战") ? "干员交战" : entry.source()).append(" · ");
            if (entry.result() == InjuryRecap.Result.DOWN_HIT) {
                text.append("倒地时间缩短");
                continue;
            }
            text.append("生命 ").append(points(entry.before())).append(" → ");
            if (entry.after() == null) {
                text.append("阵亡");
                continue;
            }
            text.append(points(entry.after()));
            text.append(switch (entry.result()) {
                case DOWNED -> " · 倒地";
                case REVIVED -> " · 起身";
                default -> "";
            });
        }
        return text.toString();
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

    boolean matches(@Nullable Profile profile) {
        return profile != null && owner.equals(profile.uuid) && profile.activeRaid == null && profile.deployment == null
                && !profile.reports.isEmpty() && profile.reports.getFirst() == report;
    }

    TerminalDialog page(Runnable stash, Runnable history, Runnable again) {
        var page = new TerminalDialog(null, "行动结算");
        page.card("outcome", "normal", "", Component.text(heading, extracted ? NamedTextColor.GREEN : NamedTextColor.RED));
        page.rows("details", List.of(details));
        page.rows("items", List.of(items));
        page.button("打开仓库", "整理配装与带回的物资", stash);
        page.button("个人战报", "查看历次行动详情", history);
        page.button("再来一局", "选择地图与难度", again);
        return page;
    }

    void show(Game game, TerminalMenu terminal, Player player) {
        Profile profile = game.lobbyEditor(player);
        if (!matches(profile) || player.getOpenInventory() != null) return;
        var page = page(() -> game.command(player, new String[]{"stash"}),
                () -> game.rankPanel().reports(player), () -> terminal.deploy(player));
        terminal.show(player, page, "返回大厅", () -> {}, () -> player.getOpenInventory() == null
                && game.lobbyEditor(player) == profile && matches(profile));
    }
}
