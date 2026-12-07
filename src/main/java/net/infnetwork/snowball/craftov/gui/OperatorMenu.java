package net.infnetwork.snowball.craftov.gui;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.operator.OperatorDef;
import net.infnetwork.snowball.craftov.operator.OperatorService;
import org.bukkit.entity.Player;

/**
 * Picks the operator, as a dialog: one row per operator with its role, skill and what the skill
 * does, written out instead of hidden in an icon's tooltip, and a button each. On the private range
 * it picks one to try there only (OperatorService): the title and the buttons say so, and a button
 * leads back to the weapon rack.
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
        String current = plugin.operators().of(viewer).id();
        DialogMenu menu = new DialogMenu(viewer, range ? "<accent>干员 <muted>· 靶场试用" : "<accent>干员");
        if (range) {
            menu.text("<muted>试用的干员只在靶场有效，离开靶场后仍是 <white>" + plugin.operators().chosen(viewer).name() + "<muted>。");
        }
        for (OperatorDef def : OperatorService.OPERATORS.values()) {
            boolean on = def.id().equals(current);
            menu.row(def.icon(), (on ? "<accent>▶ " : "") + "<" + def.color() + "><b>" + def.name() + "</b> <muted>" + def.role()
                    + "\n<muted>技能 <" + def.color() + ">" + def.skillName() + " <muted>· 冷却 " + def.cooldownSeconds() + " 秒"
                    + "\n<text>" + String.join("", def.description()));
        }
        for (OperatorDef def : OperatorService.OPERATORS.values()) {
            boolean on = def.id().equals(current);
            menu.button(on ? "<ok>✔ " + def.name() : "<" + def.color() + ">" + (range ? "试用 " : "选择 ") + def.name(),
                    on ? (range ? "正在试用" : "当前干员") : def.skillName(), 100, () -> {
                        plugin.operators().select(viewer, def.id());
                        open();
                    });
        }
        menu.columns(OperatorService.OPERATORS.size());
        if (range) {
            menu.exit("<muted>‹ 返回武器架", () -> new RangeMenu(plugin, viewer).open());
        }
        menu.open();
    }
}
