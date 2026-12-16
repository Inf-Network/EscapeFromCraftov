package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** Quantized readout so sub-block movement doesn't rebuild the graphic title every tick. */
record OverlayBoard(String map, long seconds, long value, String target, String detail, boolean warning,
                    String skill, String first, String second, String objective, String location, int heading,
                    List<NoticeRows.Line> notices) {
    OverlayBoard(String map, long seconds, long value, String target, String detail, boolean warning,
                 String skill, String first, String second, String objective, String location, int heading) {
        this(map, seconds, value, target, detail, warning, skill, first, second, objective, location, heading, List.of());
    }

    private static final int GOLD = 0xF2B544, MUTED = 0xA4AAB3, TEXT = 0xE9E5DA, RED = 0xFF6565;

    static OverlayBoard capture(RaidHud.View view, RaidHud.Status status, String tier, String operator, long value) {
        return capture(view, status, tier, operator, value, List.of());
    }

    static OverlayBoard capture(RaidHud.View view, RaidHud.Status status, String tier, String operator, long value,
                                List<NoticeRows.Line> notices) {
        var point = view.target();
        String target = "暂无可用撤离点";
        String detail = "";
        boolean warning = false;
        String objective = "";
        if (point != null) {
            String name = RaidHud.shorten(point.name(), 6);
            warning = point.blocked();
            if (warning) target = name;
            else if (point.holdLeft() > 0 && point.holdTicks() > 0) {
                target = "撤离中 " + Math.ceilDiv(point.holdLeft(), 20L) + "秒 " + name;
                if (status.guideExit()) objective = "到了";
            } else {
                // Some zones are narrower than three blocks. Only the server's hold
                // confirms arrival, even when the rounded distance looks close.
                String distance = RaidHud.metres(view.position(), point.center()) + "m";
                target = RaidHud.direction(view.position(), point.center(), true) + " " + distance + " " + name;
                if (status.guideExit()) objective = distance;
            }
            detail = point.hint();
        }
        String skill = status.skill().isEmpty() ? "" : operator + " · " + status.skill() + " "
                + (status.cooldown() > 0 ? status.cooldown() + "秒" : "就绪");
        if ((status.flags() & HudFrame.HEAVY) != 0) skill = "超载 · " + skill;
        else if ((status.flags() & HudFrame.TIRED) != 0) skill = "力竭 · " + skill;
        return new OverlayBoard(view.map() + " · " + tier, Math.ceilDiv(Math.max(0, view.ticksLeft()), 20L),
                value, target, detail, warning, skill, mate(view, 0), mate(view, 1), objective,
                "小队 " + view.squad() + "  " + view.position().blockX() + "  " + view.position().blockY() + "  " + view.position().blockZ(),
                Math.round(view.position().yaw() / 5f) * 5, notices);
    }

    OverlayBoard withNotices(List<NoticeRows.Line> lines) {
        return new OverlayBoard(map, seconds, value, target, detail, warning, skill, first, second, objective,
                location, heading, lines);
    }

    private static String mate(RaidHud.View view, int index) {
        if (index >= view.mates().size()) return "";
        var mate = view.mates().get(index);
        String state = mate.position() == null ? "断线" : mate.down() ? "倒地" : mate.health() + "% " + RaidHud.metres(view.position(), mate.position()) + "m";
        return RaidHud.shorten(mate.name(), 6) + " " + state;
    }

    static String money(long amount) {
        if (amount < 10000) return Long.toString(amount);
        int magnitude = amount < 100_000_000 ? 4 : 8;
        return BigDecimal.valueOf(amount, magnitude).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                + (magnitude == 4 ? "万" : "亿");
    }

    void draw(OverlayAtlas layer) {
        OverlayCompass.draw(layer, heading);
        layer.icon(4, "panel_info");
        layer.text("1_14", 10, 129, MUTED, map);
        layer.text("2_15", 10, 65, seconds <= 60 ? RED : TEXT, RaidHud.clock(seconds));
        layer.text("5_18", 76, 65, GOLD, "◈ " + money(value));
        layer.text("6_19", 10, 130, warning ? GOLD : TEXT, target.contains("撤离") ? target : "撤离 " + target);
        if (!skill.isEmpty()) {
            layer.icon(4, "panel_skill");
            layer.text("1_20", 10, 129, TEXT, skill);
        }
        if (!first.isEmpty()) {
            layer.icon(4, "panel_mate");
            layer.text("1_21", 10, 129, TEXT, first);
        }
        if (!second.isEmpty()) {
            layer.icon(4, "panel_mate_2");
            layer.text("1_22", 10, 129, TEXT, second);
        }
        if (!objective.isEmpty()) {
            int mates = !second.isEmpty() ? 2 : !first.isEmpty() ? 1 : 0;
            String face = switch (mates) { case 0 -> "1_21"; case 1 -> "1_22"; default -> "1_25"; };
            layer.icon(4, "panel_raid_goal_" + mates);
            layer.text(face, 10, 129, GOLD, "目标 ");
            layer.continueText(face, 139, TEXT, "前往撤离点");
            layer.continueText(face, 139, MUTED, " · " + objective);
        }
        // Reserve independent space for both teammates even when an exit has restrictions.
        NoticeRows.draw(layer, notices);
        layer.icon(-180, "feed_band");
        layer.text("1_26", -6, -166, TEXT, location);
        if (!detail.isEmpty()) {
            layer.icon(-180, "feed_band_2");
            layer.text("1_27", -6, -166, warning ? RED : GOLD, detail);
        }
    }
}
