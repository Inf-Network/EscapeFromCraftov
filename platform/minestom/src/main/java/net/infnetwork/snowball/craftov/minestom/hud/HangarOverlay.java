package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.minestom.rank.RankRules;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;

import java.text.NumberFormat;
import java.util.Locale;

/** One local readout, including the guide when active, so the shader always sees the first row. */
public record HangarOverlay(String operator, long balance, long gear, int level, int points, String prompt) {
    private static final int MUTED = 0xA4AAB3, GOLD = 0xF2B544, PALE = 0xE9E5DA;

    public static HangarOverlay capture(Profile profile, long gear, String prompt) {
        Operator chosen = Operator.chosen(profile);
        return new HangarOverlay(chosen == null ? "未选择" : chosen.label, profile.money, gear,
                profile.level, profile.rankPoints, prompt);
    }

    public Component render(String objective, String bearing) {
        var layer = new OverlayAtlas();
        layer.icon(4, "panel_info");
        layer.text("1_14", 10, 130, MUTED, "大厅 · 干员 " + operator);
        layer.text("5_18", 10, 12, GOLD, "◈");
        layer.text("2_15", 22, 118, GOLD, balance < 1_000_000
                ? NumberFormat.getIntegerInstance(Locale.US).format(balance) : OverlayBoard.money(balance));
        layer.text("6_19", 10, 130, PALE, "战备值 ◈ " + OverlayBoard.money(gear));
        layer.icon(-180, "feed_band");
        layer.text("1_26", -6, -166, PALE, "Lv." + level + "  " + RankRules.division(points));
        if (!objective.isEmpty()) {
            layer.icon(4, "panel_objective");
            layer.text("1_20", 10, 188, GOLD, "下一站 · " + objective);
            layer.icon(4, "panel_mate");
            layer.text("1_21", 10, 130, PALE, bearing);
        }
        layer.prompt(prompt);
        Reticle.DOT.draw(layer);
        return layer.build();
    }
}
