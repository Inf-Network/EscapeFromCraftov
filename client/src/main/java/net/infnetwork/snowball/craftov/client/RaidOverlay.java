package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/** Compact first-party artwork, in scaled GUI pixels. Keep chat, the reticle and the hotbar free. */
final class RaidOverlay {
    private static final int PANEL = 0xD7111921, LINE = 0xFF35454E, INK = 0xFFF4F7F6, SUB = 0xFFB6C7CE;
    private static final int GOLD = 0xFFFFC758, GREEN = 0xFF6FE3B7, RED = 0xFFFF786C;

    private RaidOverlay() {}

    static void draw(GuiGraphics g, Font font, HudFrame sample, HudMotion motion, long now, boolean effects) {
        int left = 8 - Math.round(6 * (1 - motion.entrance(now)));
        boolean extracting = sample.holdTotal() > 0;
        boolean down = sample.has(HudFrame.DOWN);
        int accent = down ? RED : extracting ? GREEN : GOLD;
        int width = Math.min(176, g.guiWidth() / 2);
        int right = left + width;
        String phase = down ? "倒地" : extracting ? "撤离中" : "行动中";
        String details = !sample.hint().isEmpty() ? sample.hint() : sample.compass();
        int height = details.isEmpty() ? 33 : 46;
        g.fill(left, 8, right, 8 + height, PANEL);
        g.fill(left, 8, left + 2, 8 + height, accent);
        g.fill(left + 6, 24, right - 6, 25, LINE);
        g.drawString(font, trim(font, sample.map(), width - 92), left + 7, 12, INK, false);
        int seconds = Math.ceilDiv(sample.ticks(), 20);
        String clock = digits(seconds / 60) + ":" + digits(seconds % 60);
        int phaseX = right - 7 - font.width(phase);
        g.drawString(font, phase, phaseX, 12, accent, false);
        g.drawString(font, clock, phaseX - 10 - font.width(clock), 12, seconds <= 60 ? RED : INK, false);

        String target = down ? "等待救援" : sample.exit().isEmpty() ? "暂无可用撤离点" : sample.exit();
        String bearing = extracting ? Math.ceilDiv(sample.holdLeft(), 20) + " 秒" : sample.bearing();
        int color = down ? RED : sample.has(HudFrame.BLOCKED) ? GOLD : GREEN;
        g.drawString(font, trim(font, target, width - 24 - font.width(bearing)), left + 7, 29, color, false);
        g.drawString(font, bearing, right - 7 - font.width(bearing), 29, INK, false);
        if (!details.isEmpty()) {
            g.drawString(font, trim(font, details, width - 14), left + 7, 42,
                    sample.hint().isEmpty() ? SUB : GOLD, false);
        }
        if (extracting) meter(g, left + 2, 8 + height, width - 2, motion.progress(now), GREEN);

        int squadX = g.guiWidth() - 8;
        int squadY = effects ? 58 : 8;
        int squadW = Math.min(126, g.guiWidth() - right - 16);
        g.fill(squadX - squadW, squadY, squadX, squadY + 29 + 12 * sample.mates().size(), PANEL);
        g.fill(squadX - 2, squadY, squadX, squadY + 14, GOLD);
        String squad = "INF   /   小队 " + sample.squad() + (sample.mates().isEmpty() ? " · 单人" : "");
        g.drawString(font, trim(font, squad, squadW - 12), squadX - squadW + 6, squadY + 4, GOLD, false);
        int y = squadY + 17;
        var detail = sample.detail();
        for (int i = 0; i < sample.mates().size(); i++) {
            String mate = sample.mates().get(i);
            int hp = detail == null ? HudFrame.DISCONNECTED : detail.health().get(i);
            String status = hp == HudFrame.DOWNED ? "倒地" : hp == HudFrame.DISCONNECTED ? "" : hp + "%";
            int w = status.isEmpty() ? 0 : font.width(status) + 6;
            // Both protocols end each row in a distance or connection state. Reserve it
            // before trimming the display name, including names that contain spaces.
            int split = mate.lastIndexOf(' ');
            String suffix = split < 0 ? "" : mate.substring(split);
            String name = split < 0 ? mate : mate.substring(0, split);
            int available = squadW - 12 - w;
            int remaining = available - font.width(suffix);
            String row = remaining < font.width("…") ? trim(font, mate, available) : trim(font, name, remaining) + suffix;
            g.drawString(font, row, squadX - squadW + 6, y, INK, false);
            if (w > 0) g.drawString(font, status, squadX - w, y, hp == HudFrame.DOWNED || hp <= 30 ? RED : GREEN, false);
            y += 12;
        }
        String coordinates = "X " + sample.x() + "  Y " + sample.y() + "  Z " + sample.z();
        g.drawString(font, trim(font, coordinates, squadW - 12), squadX - squadW + 6, y, SUB, false);

        int bottom = g.guiHeight() - (g.guiWidth() < 440 ? 36 : 8);
        if (detail != null && !detail.skill().isEmpty() && !down && bottom - 52 > height + 16) {
            int top = bottom - 51;
            boolean ready = detail.cooldown() == 0;
            String text = ready ? "就绪" : detail.cooldown() + " 秒";
            int w = font.width(text);
            g.fill(left, top, left + 112, bottom - 33, PANEL);
            g.drawString(font, trim(font, detail.operator() + " · " + detail.skill(), 95 - w), left + 6, top + 3, INK, false);
            g.drawString(font, text, left + 106 - w, top + 3, ready ? GREEN : GOLD, false);
            float ratio = ready ? 1 : 1 - (float) detail.cooldown() / detail.duration();
            meter(g, left + 6, top + 13, 100, ratio, ready ? GREEN : GOLD);
        }
        g.fill(left, bottom - 31, left + 112, bottom, PANEL);
        vital(g, font, left + 6, bottom - 26, "生命", sample.health(), motion.health(now), sample.health() < 35 ? RED : GREEN);
        String label = sample.has(HudFrame.HEAVY) ? "超载" : sample.has(HudFrame.TIRED) ? "力竭" : "体力";
        vital(g, font, left + 6, bottom - 13, label, sample.stamina(), motion.stamina(now),
                sample.has(HudFrame.TIRED | HudFrame.HEAVY) ? RED : GOLD);
    }

    private static void vital(GuiGraphics g, Font font, int x, int y, String label, int value, float shown, int color) {
        g.drawString(font, label, x, y, SUB, false);
        meter(g, x + 24, y + 2, 54, shown / 100, color);
        String text = Integer.toString(value);
        g.drawString(font, text, x + 100 - font.width(text), y, INK, false);
    }

    private static void meter(GuiGraphics g, int x, int y, int width, float fraction, int color) {
        g.fill(x, y, x + width, y + 4, LINE);
        int filled = Math.round(width * fraction);
        if (filled > 0) g.fill(x, y, x + filled, y + 4, color);
    }

    private static String trim(Font font, String text, int limit) {
        return font.width(text) <= limit ? text : font.plainSubstrByWidth(text, Math.max(0, limit - font.width("…"))) + "…";
    }

    private static String digits(int value) { return value < 10 ? "0" + value : Integer.toString(value); }
}
