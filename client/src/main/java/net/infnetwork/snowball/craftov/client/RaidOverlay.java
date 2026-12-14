package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Compact first-party artwork, in scaled GUI pixels. Keep chat, the reticle and the hotbar free. */
final class RaidOverlay {
    private static final int PANEL = 0xD7111921, LINE = 0xFF35454E, INK = 0xFFF4F7F6, SUB = 0xFFB6C7CE;
    private static final int GOLD = 0xFFFFC758, GREEN = 0xFF6FE3B7, RED = 0xFFFF786C;

    private static final int EDGE = 8, EFFECTS_BOTTOM = 58, VITAL_WIDTH = 112;

    private RaidOverlay() {}

    // Layout uses Minecraft GUI units throughout. Tests record the very same draw calls without a window.
    interface Canvas {
        int guiWidth();
        int guiHeight();
        Font font();
        void fill(int left, int top, int right, int bottom, int color);
        void text(String value, int x, int y, int color);
    }

    record Screen(GuiGraphics gui, Font font) implements Canvas {
        @Override public int guiWidth() { return gui.guiWidth(); }
        @Override public int guiHeight() { return gui.guiHeight(); }
        @Override public void fill(int left, int top, int right, int bottom, int color) {
            gui.fill(left, top, right, bottom, color);
        }
        @Override public void text(String value, int x, int y, int color) {
            gui.drawString(font, value, x, y, color, false);
        }
    }

    private static void badge(Canvas g, InfSession.Phase phase, float entrance, int effects) {
        int right = g.guiWidth() - EDGE;
        int divider = right - 14 - g.font().width(phase.label);
        int left = divider - 22 - g.font().width("INF");
        int top = (effects == 0 ? EDGE : EFFECTS_BOTTOM) - Math.round(6 * (1 - entrance));
        g.fill(left, top, right, top + 18, 0xD3101923);
        for (int i = 0; i < 3; i++) {
            int x = left + 5 + i * 3;
            g.fill(x, top + 10 - i * 3, x + 2, top + 13, phase.color);
        }
        g.text("INF", left + 17, top + 5, 0xFFF2F6FA);
        g.fill(divider, top + 4, divider + 1, top + 14, 0xFF506171);
        g.text(phase.label, divider + 7, top + 5, phase.color);
    }

    static void draw(Canvas g, InfSession.Phase phase, HudMotion motion, long now, int effects) {
        HudFrame sample = motion.current(now);
        if (sample == null) {
            badge(g, phase, motion.entrance(now), effects);
            return;
        }
        int left = EDGE - Math.round(6 * (1 - motion.entrance(now)));
        int width = Math.min(176, g.guiWidth() / 2);
        // Each vanilla effect takes 25 pixels. Reserve both rows when even the left panel is in range.
        int top = g.guiWidth() - effects * 25 < EDGE + width + 4 ? EFFECTS_BOTTOM : EDGE;
        navigation(g, sample, left, top, width, motion.progress(now));
        squad(g, sample, effects == 0 ? EDGE : EFFECTS_BOTTOM, width);
        vitals(g, sample, left, motion.health(now), motion.stamina(now));
    }

    private static void navigation(Canvas g, HudFrame sample, int left, int top, int width, float progress) {
        Font font = g.font();
        boolean extracting = sample.holdTotal() > 0;
        boolean down = sample.has(HudFrame.DOWN);
        int accent = down ? RED : extracting ? GREEN : GOLD;
        int right = left + width;
        String phase = down ? "倒地" : extracting ? "撤离中" : "行动中";
        String details = !sample.hint().isEmpty() ? sample.hint() : sample.compass();
        int height = details.isEmpty() ? 33 : 46;
        g.fill(left, top, right, top + height, PANEL);
        g.fill(left, top, left + 2, top + height, accent);
        g.fill(left + 6, top + 16, right - 6, top + 17, LINE);
        int seconds = Math.ceilDiv(sample.ticks(), 20);
        String clock = digits(seconds / 60) + ":" + digits(seconds % 60);
        int phaseX = right - 7 - font.width(phase);
        int clockX = phaseX - 8 - font.width(clock);
        int x = left + 7;
        g.text(trim(font, sample.map(), clockX - x - 6), x, top + 4, INK);
        g.text(clock, clockX, top + 4, seconds <= 60 ? RED : INK);
        g.text(phase, phaseX, top + 4, accent);

        String target = down ? "等待救援" : sample.exit().isEmpty() ? "暂无可用撤离点" : sample.exit();
        String bearing = extracting ? Math.ceilDiv(sample.holdLeft(), 20) + " 秒" : sample.bearing();
        int color = down ? RED : sample.has(HudFrame.BLOCKED) ? GOLD : GREEN;
        // Leave some room for the exit even when a custom bearing exceeds the whole panel.
        bearing = withSuffix(font, bearing, width - 20 - Math.min(40, font.width(target)));
        int bearingX = right - 7 - font.width(bearing);
        g.text(trim(font, target, bearingX - x - (bearing.isEmpty() ? 0 : 6)), x, top + 21, color);
        if (!bearing.isEmpty()) g.text(bearing, bearingX, top + 21, INK);
        if (!details.isEmpty()) {
            g.text(trim(font, details, width - 14), x, top + 34, sample.hint().isEmpty() ? SUB : GOLD);
        }
        if (extracting) meter(g, left + 2, top + height, width - 2, progress, GREEN);
    }

    private static void squad(Canvas g, HudFrame sample, int top, int navigationWidth) {
        Font font = g.font();
        int right = g.guiWidth() - EDGE;
        // Keep the squad away from the reticle even with effect icons and wrapped coordinates.
        int left = Math.max(Math.max(EDGE + navigationWidth + 8, g.guiWidth() / 2 + 12), right - 180);
        int width = right - left - 12;
        String x = "X " + sample.x(), y = "Y " + sample.y(), z = "Z " + sample.z();
        String xy = x + "  " + y;
        String coordinates = xy + "  " + z;
        boolean wrap = font.width(coordinates) > width;
        boolean split = wrap && font.width(xy) > width;
        int extra = split ? 24 : wrap ? 12 : 0;
        g.fill(left, top, right, top + 29 + 12 * sample.mates().size() + extra, PANEL);
        g.fill(right - 2, top, right, top + 14, GOLD);
        String team = "小队 " + sample.squad() + (sample.mates().isEmpty() ? " · 单人" : "");
        String title = "INF   /   " + team;
        if (font.width(title) > width) title = team;
        if (font.width(title) > width) title = "小队 " + sample.squad();
        g.text(trim(font, title, width), left + 6, top + 4, GOLD);
        int row = top + 17;
        var detail = sample.detail();
        for (int i = 0; i < sample.mates().size(); i++) {
            String mate = sample.mates().get(i);
            int hp = detail == null ? -1 : detail.health().get(i);
            String status = switch (hp) {
                case -1 -> "";
                case HudFrame.DISCONNECTED -> "断线";
                case HudFrame.DOWNED -> "倒地";
                default -> hp + "%";
            };
            int reserved = status.isEmpty() ? 0 : font.width(status) + 6;
            String label = !status.isEmpty() && mate.endsWith(" " + status)
                    ? trim(font, mate.substring(0, mate.length() - status.length() - 1), width - reserved)
                    : withSuffix(font, mate, width - reserved);
            g.text(label, left + 6, row, INK);
            int color = hp == HudFrame.DISCONNECTED ? SUB : hp == HudFrame.DOWNED || hp <= 30 ? RED : GREEN;
            if (reserved > 0) g.text(status, right - reserved, row, color);
            row += 12;
        }
        if (!wrap) g.text(coordinates, left + 6, row, SUB);
        else {
            g.text(split ? x : xy, left + 6, row, SUB);
            if (split) g.text(y, left + 6, row + 12, SUB);
            g.text(z, left + 6, row + extra, SUB);
        }
    }

    private static void vitals(Canvas g, HudFrame sample, int left, float health, float stamina) {
        Font font = g.font();
        // Hotbar half-width 91 + left offhand 29. Use the settled edge throughout the slide.
        // At narrow widths also clear armor/hearts, the item name and the centered action line.
        int hotbarLeft = g.guiWidth() / 2 - 120;
        int bottom = g.guiHeight() - (hotbarLeft < EDGE + VITAL_WIDTH + 4 ? 78 : EDGE);
        var detail = sample.detail();
        if (detail != null && !detail.skill().isEmpty() && !sample.has(HudFrame.DOWN)) {
            int top = bottom - 51;
            boolean ready = detail.cooldown() == 0;
            String text = ready ? "就绪" : detail.cooldown() + " 秒";
            int w = font.width(text);
            g.fill(left, top, left + VITAL_WIDTH, bottom - 33, PANEL);
            String skill = detail.operator() + " · " + detail.skill();
            if (detail.operator().isEmpty() || font.width(skill) > 95 - w) skill = detail.skill();
            g.text(trim(font, skill, 95 - w), left + 6, top + 3, INK);
            g.text(text, left + 106 - w, top + 3, ready ? GREEN : GOLD);
            float ratio = ready ? 1 : 1 - (float) detail.cooldown() / detail.duration();
            meter(g, left + 6, top + 13, 100, ratio, ready ? GREEN : GOLD);
        }
        g.fill(left, bottom - 31, left + VITAL_WIDTH, bottom, PANEL);
        vital(g, left + 6, bottom - 26, "生命", sample.health(), health, sample.health() < 35 ? RED : GREEN);
        String label = sample.has(HudFrame.HEAVY) ? "超载" : sample.has(HudFrame.TIRED) ? "力竭" : "体力";
        vital(g, left + 6, bottom - 13, label, sample.stamina(), stamina,
                sample.has(HudFrame.TIRED | HudFrame.HEAVY) ? RED : GOLD);
    }

    private static void vital(Canvas g, int x, int y, String label, int value, float shown, int color) {
        String text = Integer.toString(value);
        int start = Math.max(24, g.font().width(label) + 4);
        int valueWidth = g.font().width(text);
        int end = 100 - Math.max(valueWidth, g.font().width("100")) - 4;
        g.text(label, x, y, SUB);
        meter(g, x + start, y + 2, end - start, shown / 100, color);
        g.text(text, x + 100 - valueWidth, y, INK);
    }

    private static void meter(Canvas g, int x, int y, int width, float fraction, int color) {
        g.fill(x, y, x + width, y + 4, LINE);
        int filled = Math.round(width * fraction);
        if (filled > 0) g.fill(x, y, x + filled, y + 4, color);
    }

    // A distance or connection state follows the last space, including on v1. Fit the name first.
    private static String withSuffix(Font font, String text, int limit) {
        if (font.width(text) <= limit) return text;
        int split = text.lastIndexOf(' ');
        if (split <= 0) return trim(font, text, limit);
        String suffix = text.substring(split);
        int remaining = limit - font.width(suffix);
        return remaining < 0 ? trim(font, text, limit) : trim(font, text.substring(0, split), remaining) + suffix;
    }

    private static String trim(Font font, String text, int limit) {
        if (font.width(text) <= limit) return text;
        int room = limit - font.width("…");
        return room < 0 ? "" : font.plainSubstrByWidth(text, room) + "…";
    }

    private static String digits(int value) { return value < 10 ? "0" + value : Integer.toString(value); }
}
