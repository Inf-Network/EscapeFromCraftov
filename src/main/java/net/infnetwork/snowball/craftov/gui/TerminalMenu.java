package net.infnetwork.snowball.craftov.gui;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.raid.ExtractPoint;
import net.infnetwork.snowball.craftov.raid.Raid;
import net.infnetwork.snowball.craftov.raid.RaidPlayer;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * In-raid tactical terminal, as a drawn panel (tools/art/panel.py "raid"): health and injuries, the
 * squad and every exit written out on cards, tiles for the injury details, secure container,
 * gunsmith, skill, daily tasks, test armory and giving up (which asks again first). Downed, the
 * hands are busy: the container, the gunsmith and the skill are dimmed and refuse.
 */
final class TerminalMenu {

    private final CraftovPlugin plugin;
    private final Player viewer;

    TerminalMenu(CraftovPlugin plugin, Player viewer) {
        this.plugin = plugin;
        this.viewer = viewer;
    }

    void open() {
        Raid raid = plugin.raids().raidOf(viewer);
        RaidPlayer rp = plugin.raids().session(viewer);
        if (raid == null || rp == null) {
            new DialogMenu(viewer, "<accent>战术终端").text("<muted>不在行动中。").open();
            return;
        }
        DialogMenu menu = new DialogMenu(viewer, "<accent>战术终端 <muted>· " + Text.escape(raid.map.name()));
        boolean down = plugin.downed().isDowned(viewer);
        // Injuries, packed into the card's two rows under the health line.
        List<String> wounds = new ArrayList<>();
        StringBuilder row = new StringBuilder();
        for (String w : plugin.hud().data().injuries(viewer).split(" ")) {
            if (w.isEmpty()) {
                continue;
            }
            if (row.length() + w.length() + 1 > 18 && !row.isEmpty()) {
                wounds.add("<accent>" + Text.escape(row.toString()));
                row.setLength(0);
            }
            row.append(row.isEmpty() ? "" : " ").append(w);
        }
        if (!row.isEmpty()) {
            wounds.add("<accent>" + Text.escape(row.toString()));
        }
        List<String> woundRows = new ArrayList<>();
        woundRows.add((down ? "<danger>倒地 " : "<ok>") + "❤ " + (int) Math.ceil(viewer.getHealth()) + "<muted>/" + (int) viewer.getMaxHealth());
        woundRows.addAll(wounds.isEmpty() ? List.of("<ok>身体状况良好") : wounds);
        List<String> squad = new ArrayList<>();
        for (RaidPlayer mate : raid.squadOf(rp)) {
            Player p = Bukkit.getPlayer(mate.uuid);
            squad.add("<white>" + Text.escape(mate.name) + " " + switch (mate.state) {
                case ALIVE -> "<ok>存活" + (p == null ? "" : " <muted>❤" + (int) Math.ceil(p.getHealth()));
                case DOWNED -> "<danger>倒地";
                case DEAD -> "<dim>阵亡";
                case EXTRACTED -> "<info>已撤离";
                case DISCONNECTED -> "<accent>断线";
                default -> "<muted>-";
            });
        }
        List<String> extracts = new ArrayList<>();
        for (ExtractPoint point : raid.extracts) {
            String state;
            if (!point.available) {
                state = "<dim>本局未开放";
            } else {
                String blocker = plugin.raids().extractBlocker(raid, point, viewer);
                state = blocker == null ? "<ok>可用" : "<accent>" + Text.escape(blocker);
            }
            int distance = point.center.getWorld() == viewer.getWorld() ? (int) point.center.distance(viewer.getLocation()) : -1;
            extracts.add("<white>" + Text.escape(point.def.name()) + " <muted>" + point.def.type().displayName() + " · "
                    + plugin.hud().data().arrow(viewer, point.center) + " " + distance + "m · " + state);
        }
        var op = plugin.operators().of(viewer);
        int cd = plugin.operators().cooldownLeft(viewer);
        Map<String, PanelLayout.Tile> tiles = new HashMap<>();
        tiles.put("health", menu.tile("normal", "<white>伤势详情\n<muted>每个部位的伤口与治疗方法", () -> new HealthMenu(plugin, viewer).open()));
        tiles.put("secure", menu.tile(down ? "dim" : "normal", down ? "<danger>倒地时无法使用安全箱" : "<white>安全箱\n<muted>阵亡也不会丢失的物品",
                () -> plugin.menus().openSecure(viewer)));
        tiles.put("gunsmith", menu.tile(down ? "dim" : "normal", down ? "<danger>倒地时无法改枪" : "<white>改枪台\n<muted>安装 / 拆下瞄准镜和配件",
                () -> plugin.menus().openGunsmith(viewer)));
        tiles.put("skill", menu.tile(down || cd > 0 ? "dim" : "normal", "<" + op.color() + ">" + op.skillName() + "\n"
                + (down ? "<danger>倒地时无法释放" : cd > 0 ? "<danger>冷却 " + cd + " 秒" : "<ok>点击释放 <muted>（也可以用 潜行+F）"), () -> {
            if (plugin.downed().isDowned(viewer)) {
                plugin.menus().refuse(viewer, "倒地时无法释放技能");
                return;
            }
            plugin.operators().activate(viewer);
        }));
        tiles.put("tasks", menu.tile("normal", "<white>每日任务\n<muted>查看今日任务进度", () -> new TaskMenu(plugin, viewer, true).open()));
        boolean catalog = plugin.canUseCatalog(viewer);
        tiles.put("catalog", menu.tile(catalog && !down ? "normal" : "dim", catalog ? (down ? "<danger>倒地时无法使用测试军械库"
                : "<white>测试军械库\n<muted>免费领取任意物品（测试模式）") : "<dim>只在测试模式开放", catalog ? () -> plugin.menus().openCatalog(viewer) : null));
        tiles.put("surrender", menu.tile("normal", "<danger>放弃行动\n<muted>视为阵亡，丢失除安全箱外的全部物品", this::confirmSurrender));
        menu.panel(PanelLayout.get(plugin, "raid"), tiles, Map.of(
                "wounds", DialogMenu.rows(woundRows.toArray(new String[0])),
                "squad", DialogMenu.rows(squad.toArray(new String[0])),
                "extracts", DialogMenu.rows(extracts.toArray(new String[0]))));
        menu.open();
    }

    private void confirmSurrender() {
        new DialogMenu(viewer, "<danger>放弃行动？")
                .text("<text>放弃视为阵亡：除安全箱和近战刀外，身上的东西全部留在遗体里。")
                .button("<danger><b>确认放弃", null, 120, () -> plugin.raids().surrender(viewer))
                .exit("<muted>‹ 返回终端", this::open)
                .open();
    }
}
