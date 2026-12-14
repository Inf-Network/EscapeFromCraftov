package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.kyori.adventure.text.Component;

import java.util.ArrayList;

import static net.kyori.adventure.text.format.NamedTextColor.*;

/** A compact, on-demand view of the current raid character. Each line fits the plain dialog body. */
final class ConditionMenu {
    private ConditionMenu() {}

    static TerminalDialog page(Vitals.Condition state, int stamina, boolean exhausted, boolean overloaded, Runnable refresh) {
        var page = new TerminalDialog(null, "伤势详情");
        var lines = new ArrayList<Component>();
        boolean down = state.downSeconds() > 0;
        lines.add(Component.text("生命 " + state.health() + "/100", down ? RED : WHITE)
                .append(Component.text("  ·  体力 " + stamina + "%", exhausted ? GOLD : AQUA)));
        lines.add(Component.text(down ? "倒地 · 剩余 " + state.downSeconds() + " 秒" : "未倒地", down ? RED : GREEN)
                .append(Component.text("  ·  本局倒地 " + state.downs() + " 次", GRAY)));
        if (state.rescueSeconds() > 0) lines.add(Component.text("队友救援中 · 剩余 " + state.rescueSeconds() + " 秒", AQUA));

        lines.add(Component.text("部位伤势", GOLD));
        if (state.injuries().isEmpty()) lines.add(Component.text("暂无伤势", GRAY));
        for (var injury : state.injuries()) {
            var row = Component.text(injury.part(), WHITE);
            if (injury.heavyBleed()) row = row.append(Component.text("  大出血", RED));
            if (injury.lightBleed()) row = row.append(Component.text("  出血", RED));
            if (injury.fracture()) row = row.append(Component.text("  骨折", GOLD));
            lines.add(row);
        }

        lines.add(Component.text("当前效果", GOLD));
        if (exhausted) lines.add(Component.text("力竭", RED));
        if (overloaded) lines.add(Component.text("严重超重", RED));
        if (state.painkillerSeconds() > 0) lines.add(Component.text("止痛 · 剩余 " + state.painkillerSeconds() + " 秒", AQUA));
        if (state.adrenalineSeconds() > 0) lines.add(Component.text("肾上腺素 · 剩余 " + state.adrenalineSeconds() + " 秒", AQUA));
        if (!exhausted && !overloaded && state.painkillerSeconds() == 0 && state.adrenalineSeconds() == 0) {
            lines.add(Component.text("暂无效果", GRAY));
        }
        page.card("condition", "normal", "", lines.toArray(Component[]::new));
        page.button("刷新状态", "重新读取当前伤势与剩余时间", refresh);
        return page;
    }
}
