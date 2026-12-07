package net.infnetwork.snowball.craftov.gui;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.profile.ProfileService;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.entity.Player;

import java.text.SimpleDateFormat;
import java.util.Date;

/** Rankings and the player's record, as a dialog: the player's own line, both top tens and the last raids, all as text. */
final class RankMenu {

    private final CraftovPlugin plugin;
    private final Player viewer;

    RankMenu(CraftovPlugin plugin, Player viewer) {
        this.plugin = plugin;
        this.viewer = viewer;
    }

    void open() {
        Profile p = plugin.profiles().get(viewer);
        DialogMenu menu = new DialogMenu(viewer, "<accent>排位 <muted>· 战绩");
        menu.row("craftov:ui/icon_rank", "<white><b>" + plugin.ranks().tierName(p.rankPoints) + "</b> <accent>" + p.rankPoints + " 分"
                + "\n<muted>撤离 <white>" + p.stat("extracts") + " <muted>· 阵亡 <white>" + p.stat("deaths") + " <muted>· 出击 <white>" + p.stat("raids")
                + "\n<muted>击败干员 <white>" + p.stat("kills") + " <muted>· 击败敌兵 <white>" + p.stat("ai_kills")
                + " <muted>· 累计带出 <accent>◈" + Text.money(p.stat("extracted_value")));
        StringBuilder top = new StringBuilder("<accent><b>排位榜</b>");
        int i = 1;
        for (ProfileService.Summary s : plugin.profiles().leaderboard((a, b) -> Integer.compare(b.rankPoints(), a.rankPoints()), 10)) {
            top.append("\n<muted>").append(i++).append(". <white>").append(Text.escape(s.name())).append(" <muted>")
                    .append(plugin.ranks().tierName(s.rankPoints())).append(" <accent>").append(s.rankPoints());
        }
        StringBuilder rich = new StringBuilder("<accent><b>收益榜</b>");
        i = 1;
        for (ProfileService.Summary s : plugin.profiles().leaderboard((a, b) -> Long.compare(b.extracted(), a.extracted()), 10)) {
            rich.append("\n<muted>").append(i++).append(". <white>").append(Text.escape(s.name()))
                    .append(" <accent>◈").append(Text.moneyShort(s.extracted()));
        }
        menu.text(top.toString(), 300).text(rich.toString(), 300);
        if (!p.reports.isEmpty()) {
            SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm");
            StringBuilder reports = new StringBuilder("<accent><b>最近行动</b>");
            int n = 0;
            for (Profile.RaidReport r : p.reports) {
                if (n++ >= 8) {
                    break;
                }
                boolean ok = r.outcome != null && r.outcome.startsWith("撤离成功");
                reports.append("\n").append(ok ? "<ok>" : "<danger>").append(Text.escape(r.outcome == null ? "" : r.outcome))
                        .append(" <muted>").append(fmt.format(new Date(r.time))).append(" · ").append(Text.escape(r.map)).append(" ")
                        .append(Text.escape(r.tier)).append(" · ").append(Text.duration(r.seconds)).append(" · 击败 ")
                        .append(r.kills).append("/").append(r.aiKills).append(" · ")
                        .append(r.extractedValue > 0 ? "<ok>+◈" + Text.money(r.extractedValue) : "<danger>-◈" + Text.money(r.lostValue));
                if (r.rankDelta != 0) {
                    reports.append(" <muted>排位 ").append(r.rankDelta > 0 ? "+" : "").append(r.rankDelta);
                }
            }
            menu.text(reports.toString(), 360);
        }
        menu.open();
    }
}
