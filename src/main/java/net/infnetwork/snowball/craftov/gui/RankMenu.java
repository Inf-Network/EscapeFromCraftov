package net.infnetwork.snowball.craftov.gui;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.profile.ProfileService;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.entity.Player;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

/** Rankings and the player's record, as a drawn panel (tools/art/panel.py "rank"): the player's line, both top eights and the last five raids. */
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
        List<String> top = new ArrayList<>();
        int i = 1;
        for (ProfileService.Summary s : plugin.profiles().leaderboard((a, b) -> Integer.compare(b.rankPoints(), a.rankPoints()), 8)) {
            top.add("<muted>" + i++ + ". <white>" + Text.escape(s.name()) + " <muted>" + plugin.ranks().tierName(s.rankPoints())
                    + " <accent>" + s.rankPoints());
        }
        List<String> rich = new ArrayList<>();
        i = 1;
        for (ProfileService.Summary s : plugin.profiles().leaderboard((a, b) -> Long.compare(b.extracted(), a.extracted()), 8)) {
            rich.add("<muted>" + i++ + ". <white>" + Text.escape(s.name()) + " <accent>◈" + Text.moneyShort(s.extracted()));
        }
        List<String> reports = new ArrayList<>();
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm");
        for (Profile.RaidReport r : p.reports) {
            if (reports.size() >= 5) {
                break;
            }
            boolean ok = r.outcome != null && r.outcome.startsWith("撤离成功");
            reports.add((ok ? "<ok>" : "<danger>") + Text.escape(r.outcome == null ? "" : r.outcome) + " <muted>" + fmt.format(new Date(r.time))
                    + " · " + Text.escape(r.map) + " " + Text.escape(r.tier) + " · " + Text.duration(r.seconds) + " · 击败 " + r.kills + "/" + r.aiKills
                    + " · " + (r.extractedValue > 0 ? "<ok>+◈" + Text.money(r.extractedValue) : "<danger>-◈" + Text.money(r.lostValue))
                    + (r.rankDelta != 0 ? " <muted>排位 " + (r.rankDelta > 0 ? "+" : "") + r.rankDelta : ""));
        }
        if (reports.isEmpty()) {
            reports.add("<muted>还没有行动记录");
        }
        menu.panel(PanelLayout.get(plugin, "rank"), Map.of(), Map.of(
                "me", DialogMenu.rows("<white>" + plugin.ranks().tierName(p.rankPoints) + " <accent>" + p.rankPoints + " 分 <muted>· 撤离 <white>"
                                + p.stat("extracts") + " <muted>· 阵亡 <white>" + p.stat("deaths") + " <muted>· 出击 <white>" + p.stat("raids"),
                        "<muted>击败干员 <white>" + p.stat("kills") + " <muted>· 击败敌兵 <white>" + p.stat("ai_kills")
                                + " <muted>· 累计带出 <accent>◈" + Text.money(p.stat("extracted_value"))),
                "top", DialogMenu.rows(top.isEmpty() ? new String[]{"<muted>暂无"} : top.toArray(new String[0])),
                "rich", DialogMenu.rows(rich.isEmpty() ? new String[]{"<muted>暂无"} : rich.toArray(new String[0])),
                "reports", DialogMenu.rows(reports.toArray(new String[0]))));
        menu.open();
    }
}
