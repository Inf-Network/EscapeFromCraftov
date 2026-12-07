package net.infnetwork.snowball.craftov.gui;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.raid.ExtractPoint;
import net.infnetwork.snowball.craftov.raid.Raid;
import net.infnetwork.snowball.craftov.raid.RaidPlayer;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * In-raid tactical terminal, as a dialog: injuries, the exits and the squad written out at a glance,
 * buttons for the secure container, the gunsmith, the skill, the daily tasks and giving up (which
 * asks again first). Downed, the hands are busy: the container, the gunsmith and the skill say so
 * and refuse.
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
        DialogMenu menu = new DialogMenu(viewer, "<accent>战术终端");
        if (raid == null || rp == null) {
            menu.text("<muted>不在行动中。").open();
            return;
        }
        boolean down = plugin.downed().isDowned(viewer);
        String wounds = plugin.hud().data().injuries(viewer);
        menu.row("craftov:ui/body_chest", "<danger><b>伤势</b>\n" + (wounds.isEmpty() ? "<ok>身体状况良好" : "<accent>" + Text.escape(wounds)));
        StringBuilder extracts = new StringBuilder("<ok><b>撤离点</b>");
        for (ExtractPoint point : raid.extracts) {
            String state;
            if (!point.available) {
                state = "<dim>本局未开放";
            } else {
                String blocker = plugin.raids().extractBlocker(raid, point, viewer);
                state = blocker == null ? "<ok>可用" : "<accent>" + Text.escape(blocker);
            }
            int distance = point.center.getWorld() == viewer.getWorld() ? (int) point.center.distance(viewer.getLocation()) : -1;
            extracts.append("\n<white>").append(Text.escape(point.def.name())).append(" <muted>").append(point.def.type().displayName())
                    .append(" · ").append(plugin.hud().data().arrow(viewer, point.center)).append(" ").append(distance).append("m · ").append(state);
        }
        menu.row("craftov:ui/icon_map", extracts.toString());
        StringBuilder squad = new StringBuilder("<info><b>小队</b>");
        for (RaidPlayer mate : raid.squadOf(rp)) {
            Player p = Bukkit.getPlayer(mate.uuid);
            String hp = p == null ? "" : " <muted>❤" + (int) Math.ceil(p.getHealth());
            squad.append("\n<white>").append(Text.escape(mate.name)).append(" ").append(switch (mate.state) {
                case ALIVE -> "<ok>存活" + hp;
                case DOWNED -> "<danger>倒地";
                case DEAD -> "<dim>阵亡";
                case EXTRACTED -> "<info>已撤离";
                case DISCONNECTED -> "<accent>断线";
                default -> "<muted>-";
            });
        }
        menu.row("craftov:ui/icon_party", squad.toString());
        var op = plugin.operators().of(viewer);
        int cd = plugin.operators().cooldownLeft(viewer);
        menu.button(down ? "<dim>伤势详情" : "<danger>伤势详情", "每个部位的伤口与治疗方法", 100, () -> new HealthMenu(plugin, viewer).open());
        menu.button(down ? "<dim>安全箱" : "<info>安全箱", down ? "倒地时无法使用" : "阵亡也不会丢失的物品", 100, () -> plugin.menus().openSecure(viewer));
        menu.button(down ? "<dim>改枪台" : "<accent>改枪台", down ? "倒地时无法改枪" : "安装 / 拆下瞄准镜和配件", 100, () -> plugin.menus().openGunsmith(viewer));
        menu.button(down ? "<dim>" + op.skillName() : "<" + op.color() + ">" + op.skillName() + (cd > 0 ? " <danger>" + cd + "s" : ""),
                down ? "倒地时无法释放" : cd > 0 ? "冷却中" : "释放干员技能（也可以用 潜行+F）", 100, () -> {
                    if (plugin.downed().isDowned(viewer)) {
                        plugin.menus().refuse(viewer, "倒地时无法释放技能");
                        return;
                    }
                    plugin.operators().activate(viewer);
                });
        menu.button("<accent>每日任务", "查看今日任务进度", 100, () -> new TaskMenu(plugin, viewer, true).open());
        if (plugin.canUseCatalog(viewer)) {
            menu.button(down ? "<dim>测试军械库" : "<accent>测试军械库", "免费领取任意物品（测试模式）", 100, () -> plugin.menus().openCatalog(viewer));
        }
        menu.button("<danger>放弃行动", "视为阵亡，丢失除安全箱外的全部物品", 100, this::confirmSurrender);
        menu.columns(4).open();
    }

    private void confirmSurrender() {
        new DialogMenu(viewer, "<danger>放弃行动？")
                .text("<text>放弃视为阵亡：除安全箱和近战刀外，身上的东西全部留在遗体里。")
                .button("<danger><b>确认放弃", null, 120, () -> plugin.raids().surrender(viewer))
                .exit("<muted>‹ 返回终端", this::open)
                .open();
    }
}
