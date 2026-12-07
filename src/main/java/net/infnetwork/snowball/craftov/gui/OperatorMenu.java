package net.infnetwork.snowball.craftov.gui;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.operator.OperatorDef;
import net.infnetwork.snowball.craftov.operator.OperatorService;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;

/**
 * Picks the operator, as a drawn panel (tools/art/panel.py "operator"): a card per operator with
 * its portrait, name, role and skill, the chosen one framed in amber, and under them the chosen
 * operator's skill and passive written out. On the private range it picks one to try there only
 * (OperatorService): the title says so and the exit button leads back to the weapon rack.
 */
final class OperatorMenu {

    private final CraftovPlugin plugin;
    private final Player viewer;

    OperatorMenu(CraftovPlugin plugin, Player viewer) {
        this.plugin = plugin;
        this.viewer = viewer;
    }

    void open() {
        boolean range = plugin.range().isIn(viewer);
        OperatorDef current = plugin.operators().of(viewer);
        DialogMenu menu = new DialogMenu(viewer, range ? "<accent>干员 <muted>· 靶场试用（离开靶场后仍是 <white>"
                + plugin.operators().chosen(viewer).name() + "<muted>）" : "<accent>干员");
        PanelLayout layout = PanelLayout.get(plugin, "operator");
        Map<String, PanelLayout.Tile> tiles = new HashMap<>();
        for (OperatorDef def : OperatorService.OPERATORS.values()) {
            boolean on = def.id().equals(current.id());
            tiles.put(def.id(), menu.tile(on ? "next" : "normal", "<" + def.color() + "><b>" + def.name() + "</b> <muted>" + def.role()
                    + "\n<muted>技能 <" + def.color() + ">" + def.skillName() + " <muted>· 冷却 " + def.cooldownSeconds() + " 秒\n<text>"
                    + String.join("\n<text>", def.description()) + "\n" + (on ? (range ? "<ok>正在试用" : "<ok>当前干员")
                    : (range ? "<accent>点击试用（只在靶场有效）" : "<accent>点击选择")), () -> {
                plugin.operators().select(viewer, def.id());
                open();
            }));
        }
        String[] lines = current.description().toArray(new String[0]);
        menu.panel(layout, tiles, Map.of("info", DialogMenu.rows(
                "<" + current.color() + ">" + current.skillName() + " <muted>· 冷却 " + current.cooldownSeconds() + " 秒 · <text>"
                        + (lines.length > 0 ? lines[0].replaceFirst("^技能：", "") : ""),
                "<muted>" + (lines.length > 1 ? lines[1] : ""))));
        if (range) {
            menu.exit("<muted>‹ 返回武器架", () -> new RangeMenu(plugin, viewer).open());
        }
        menu.open();
    }
}
