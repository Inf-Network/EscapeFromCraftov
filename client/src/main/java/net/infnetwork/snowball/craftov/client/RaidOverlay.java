package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.core.hud.HandFrame;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.GuiGraphics;
import org.joml.Matrix3x2fStack;

import java.util.List;

/** Compact first-party artwork, in scaled GUI pixels. Keep chat, the reticle and the hotbar free. */
final class RaidOverlay {
    private static final int LINE = 0xFF35454E, INK = 0xFFF4F7F6, SUB = 0xFFB6C7CE;
    private static final int GOLD = 0xFFFFC758, GREEN = 0xFF6FE3B7, RED = 0xFFFF786C;

    private static final int EDGE = 8, EFFECTS_BOTTOM = 58, HOTBAR_CLEARANCE = 78, VITAL_WIDTH = 112;
    private static final int RETICLE_RADIUS = 8, SKILL_HEIGHT = 20, GEAR_HEIGHT = 17;
    // Only the server knows whether a teammate, a carried kit or enough time remains.
    private static final String DOWN_STATUS = "暂时无法撤离";

    private RaidOverlay() {}

    // Layout uses Minecraft GUI units throughout. Tests record the very same draw calls without a window.
    interface Canvas {
        int guiWidth();
        int guiHeight();
        Font font();
        Matrix3x2fStack pose();
        void fill(int left, int top, int right, int bottom, int color);
        void text(String value, int x, int y, int color);
        void large(String value, int x, int y, int color);
        default int chatWidth() { return guiWidth(); }
    }

    record Screen(GuiGraphics gui, Font font, int guiWidth, int guiHeight) implements Canvas {
        Screen(GuiGraphics gui, Font font) { this(gui, font, gui.guiWidth(), gui.guiHeight()); }
        @Override public Matrix3x2fStack pose() { return gui.pose(); }
        @Override public int chatWidth() {
            return ChatComponent.getWidth(Minecraft.getInstance().options.chatWidth().get()) + 12;
        }
        @Override public void large(String value, int x, int y, int color) {
            var matrix = pose();
            matrix.pushMatrix();
            try {
                matrix.translate(x, y).scale(2f);
                text(value, 0, 0, color);
            } finally {
                matrix.popMatrix();
            }
        }
        @Override public void fill(int left, int top, int right, int bottom, int color) {
            gui.fill(left, top, right, bottom, color);
        }
        @Override public void text(String value, int x, int y, int color) {
            gui.drawString(font, value, x, y, color, false);
        }
    }

    private static void badge(Canvas g, InfSession.Phase phase, String label, float entrance, int effects) {
        int right = g.guiWidth() - EDGE;
        int divider = right - 14 - g.font().width(label);
        int left = divider - 22 - g.font().width("INF");
        int top = (effects == 0 ? EDGE : EFFECTS_BOTTOM) - Math.round(6 * (1 - entrance));
        g.fill(left, top, right, top + 18, 0xD3101923);
        for (int i = 0; i < 3; i++) {
            int x = left + 5 + i * 3;
            g.fill(x, top + 10 - i * 3, x + 2, top + 13, phase.color);
        }
        g.text("INF", left + 17, top + 5, 0xFFF2F6FA);
        g.fill(divider, top + 4, divider + 1, top + 14, 0xFF506171);
        g.text(label, divider + 7, top + 5, phase.color);
    }

    static void draw(Canvas g, InfSession.Phase phase, HudMotion motion, long now, int effects, HudSettings style) {
        draw(g, phase, motion, now, effects, style, g.guiHeight());
    }

    static void draw(Canvas g, InfSession.Phase phase, HudMotion motion, long now, int effects, HudSettings style, int chatTop) {
        draw(g, phase, motion, now, effects, style, chatTop, phase.label);
    }

    static void draw(Canvas g, InfSession.Phase phase, HudMotion motion, long now, int effects, HudSettings style,
                     int chatTop, String badgeLabel) {
        HudFrame sample = motion.current(now);
        if (sample == null) {
            badge(g, phase, badgeLabel, motion.entrance(now), effects);
            return;
        }
        panels(g, sample, style, EDGE - Math.round(6 * (1 - motion.entrance(now))), effects,
                motion.progress(now), motion.health(now), motion.stamina(now), false, chatTop, motion.hand(now), motion.notices(now));
    }

    // The preview has its own bounds and no vanilla hotbar. It never feeds data into HudMotion.
    static void preview(Canvas g, HudFrame sample, HudSettings style) {
        float progress = sample.holdTotal() == 0 ? 0 : 1f - (float) sample.holdLeft() / sample.holdTotal();
        panels(g, sample, style, EDGE, 0, progress, sample.health(), sample.stamina(), true, g.guiHeight(), HandFrame.EMPTY, List.of());
    }

    private static void panels(Canvas g, HudFrame sample, HudSettings style, int left, int effects,
                               float progress, float health, float stamina, boolean preview, int chatTop, HandFrame hand,
                               List<HudNotices.Row> notices) {
        // Reserve the native hotbar, offhand, item name and action line before scaling the HUD.
        int hotbarLeft = g.guiWidth() / 2 - 120;
        int vitalWidth = style.compact() ? 100 : VITAL_WIDTH;
        var condition = sample.detail() == null || sample.has(HudFrame.DOWN) ? null : sample.detail().condition();
        int gear = condition == null ? 0 : GEAR_HEIGHT;
        boolean aboveHotbar = !preview && hotbarLeft < EDGE + vitalWidth + 4;
        int bottom = g.guiHeight() - (aboveHotbar ? HOTBAR_CLEARANCE : EDGE);
        int effectsLeft = g.guiWidth() - effects * 25;
        int squadTop = effects == 0 ? EDGE : EFFECTS_BOTTOM;
        int maxWidth = style.compact() ? 152 : 176;
        float scale = preview || gear == 0 && g.guiHeight() >= 240 ? 1f
                : liveScale(g.guiHeight(), bottom, effectsLeft, squadTop, maxWidth, style.compact(), gear);
        if (preview && gear > 0) scale = Math.min(1, (bottom - EDGE - 5f) / (101 + gear));
        // Reserve the reticle column from the beginning of the entrance animation. In a
        // tall, narrow window the added gear row would otherwise force a permanent summary.
        if (!preview && gear > 0 && chatTop - 3 >= bottom) {
            float beside = (g.guiWidth() / 2 - RETICLE_RADIUS - 1f) / (EDGE + vitalWidth);
            if (beside >= .75f) scale = Math.min(scale, beside);
        }
        // A wide, low window may need a summary on the left while the entire right
        // column is clear. Reserve the natural hand position before scaling either side.
        int available = aboveHotbar ? 120 : Math.min(120, hotbarLeft - EDGE - 2);
        int teamHeight = (style.compact() ? 15 : 17) + sample.mates().size() * (style.compact() ? 10 : 12);
        int pinnedLimit = Integer.MAX_VALUE;
        if (!hand.name().isEmpty() && scale == 1 && chatTop - 3 < bottom
                && g.guiWidth() - EDGE - available > g.chatWidth() && bottom >= squadTop + teamHeight + 47) {
            held(g, hand, g.guiWidth() - EDGE, available, squadTop + teamHeight + 3, bottom, style);
            pinnedLimit = bottom - 47;
            hand = HandFrame.EMPTY;
        }
        if (!preview && chatTop - 3 < bottom) {
            // Move only the lower stack when it fits. Never change the player's chat size,
            // lifetime, wrapping or scroll position to make room for our panels.
            bottom = chatTop - 3;
            float fit = liveScale(Math.min(g.guiHeight(), bottom + HOTBAR_CLEARANCE), bottom,
                    effectsLeft, squadTop, maxWidth, style.compact(), gear);
            if (fit < Math.min(scale, .75f) || bottom < EFFECTS_BOTTOM && effects > 0) {
                summary(g, sample, style, bottom, effectsLeft, hand);
                return;
            }
            scale = Math.min(scale, fit);
        }
        int panelBottom = (int) (bottom / scale);
        int vitalsTop = panelBottom - (style.compact() ? 27 : 31) - gear;
        boolean skill = sample.detail() != null && !sample.detail().skill().isEmpty() && !sample.has(HudFrame.DOWN);
        int stackTop = skill ? vitalsTop - SKILL_HEIGHT : vitalsTop;
        // Chat can lift either part of the stack over the crosshair on portrait windows.
        // Project the same integer bounds used below back into native GUI coordinates.
        if (!preview && (left + vitalWidth) * scale > g.guiWidth() / 2 - RETICLE_RADIUS
                && stackTop * scale < g.guiHeight() / 2 + RETICLE_RADIUS
                && panelBottom * scale > g.guiHeight() / 2 - RETICLE_RADIUS) {
            summary(g, sample, style, bottom, effectsLeft, hand);
            return;
        }
        int canvasWidth = (int) (g.guiWidth() / scale);
        int width = Math.min(maxWidth, canvasWidth / 2);
        int top = effectsLeft < Math.round((EDGE + width + 4) * scale) ? EFFECTS_BOTTOM : EDGE;
        if (scale < 1) g.pose().pushMatrix().scale(scale, scale);
        try {
            navigation(g, sample, left, (int) Math.ceil(top / scale), width, progress, style);
            int rosterBottom = squad(g, sample, (int) Math.ceil(squadTop / scale), canvasWidth, width, style,
                    hand.name().isEmpty() ? pinnedLimit : panelBottom - 47);
            if (!notices.isEmpty()) {
                int end = Math.min(pinnedLimit, panelBottom - (hand.name().isEmpty() ? 0 : 47));
                notices(g, notices, canvasWidth, width, rosterBottom + 3, end, style);
            }
            if (!hand.name().isEmpty()) {
                // The native hotbar and item title span 120 GUI pixels on either side.
                int panelWidth = Math.min(120, canvasWidth / 2 - EDGE - 16);
                if (!aboveHotbar) panelWidth = Math.min(panelWidth, hotbarLeft - EDGE - 2);
                // A left-only message in a wide window should not move the opposite panel.
                int handBottom = panelBottom;
                if (chatTop < g.guiHeight() && (canvasWidth - EDGE - panelWidth) * scale > g.chatWidth()) {
                    handBottom = (int) ((g.guiHeight() - (aboveHotbar ? HOTBAR_CLEARANCE : EDGE)) / scale);
                }
                held(g, hand, canvasWidth - EDGE, panelWidth, rosterBottom + 3, handBottom, style);
            }
            vitals(g, sample, left, stackTop, vitalsTop, panelBottom, vitalWidth, health, stamina, style);
        } finally {
            if (scale < 1) g.pose().popMatrix();
        }
    }

    // A full page of messages can leave only 50 GUI pixels at 320x180. Keep the
    // essential live values together instead of shrinking the font below legibility.
    private static void summary(Canvas g, HudFrame sample, HudSettings style, int bottom, int effectsLeft, HandFrame hand) {
        int right = Math.min(effectsLeft, g.guiWidth() - EDGE);
        int top = EDGE;
        if (right - EDGE < 156) {
            top = EFFECTS_BOTTOM;
            right = g.guiWidth() - EDGE;
        }
        // The full-width strip must stop before the reticle, even under two rows of effects.
        int lines = Math.min(2, (Math.min(bottom, g.guiHeight() / 2 - RETICLE_RADIUS) - top - 4) / 11);
        if (lines < 1) return;
        int width = right - EDGE - 12;
        g.fill(EDGE, top, right, top + 4 + lines * 11, style.panel());
        Font font = g.font();
        boolean down = sample.has(HudFrame.DOWN);
        boolean holding = !down && sample.holdTotal() > 0;
        String urgent = down ? DOWN_STATUS : holding ? "撤离中 " + Math.ceilDiv(sample.holdLeft(), 20) + " 秒"
                : sample.has(HudFrame.BLOCKED) ? sample.hint() : "";
        String health = "生命 " + sample.health();
        String vitals = health + "  体力 " + sample.stamina();
        String status = vitals;
        var detail = sample.detail();
        if (down) status += "  倒地";
        else if (detail != null && !detail.skill().isEmpty()) {
            status += "  " + detail.skill() + (detail.cooldown() == 0 ? " 就绪" : " " + detail.cooldown() + " 秒");
        }
        if (lines == 1 && !urgent.isEmpty()) {
            // Reserve room for the exit before spending the last pixels on a skill or stamina.
            int room = width - font.width("  " + urgent);
            if (font.width(status) > room) {
                status = down ? health + "  倒地" : font.width(vitals) <= room ? vitals : health;
            }
            status += "  " + exitHint(font, urgent, width - font.width(status + "  "));
        }
        // Do not displace an urgent restriction or a countdown in a one-line summary.
        int statusWidth = width;
        if (!hand.name().isEmpty() && (lines > 1 || urgent.isEmpty())) {
            String count = count(font, hand, width - font.width(vitals) - 6);
            if (!count.isEmpty()) {
                int countWidth = font.width(count);
                statusWidth -= countWidth + 6;
                g.text(count, right - 6 - countWidth, top + 3, hand.remaining() == 0 ? RED : GOLD);
            }
        }
        g.text(trim(font, status, statusWidth), EDGE + 6, top + 3, INK);
        if (lines == 1) return;

        int seconds = Math.ceilDiv(sample.ticks(), 20);
        String timer = holding ? urgent : digits(seconds / 60) + ":" + digits(seconds % 60);
        String navigation;
        if (!holding && !urgent.isEmpty()) {
            // Never let a long exit name push the rejection (including its price) off screen.
            String reason = timer + "  " + urgent;
            if (font.width(reason) > width) reason = urgent;
            String named = down ? reason : reason + "  " + sample.exit();
            navigation = font.width(named) <= width ? named : exitHint(font, reason, width);
        } else navigation = timer + "  " + sample.exit() + "  " + sample.bearing();
        g.text(trim(font, navigation, width), EDGE + 6, top + 14, GOLD);
    }

    // Forced Unicode can round GUI scale up to four at 720p. Always budget for extraction and
    // a skill so the layout stays still when the timer starts. Keep five pixels for gap and rounding.
    private static float liveScale(int height, int bottom, int effectsLeft, int squadTop, int maxWidth, boolean compact, int gear) {
        int stack = (compact ? 44 + 27 : 50 + 31) + SKILL_HEIGHT + gear;
        // Use the larger fit beside the vanilla icons or below both rows.
        float beside = Math.min((bottom - EDGE - 5f) / stack, (float) effectsLeft / (EDGE + maxWidth + 4));
        float below = (bottom - EFFECTS_BOTTOM - 5f) / stack;
        // The squad can have two teammates and three wrapped coordinate rows.
        // A compact two-person roster and the two-line readout need 35 + 3 + 28
        // pixels. Reserve two more because their two edges round in opposite directions.
        int roster = compact ? (gear > 0 ? 68 : 65) : 77;
        float team = (height - HOTBAR_CLEARANCE - squadTop - 1f) / roster;
        return Math.clamp(Math.min(team, Math.max(beside, below)), 0.25f, 1f);
    }

    private static void navigation(Canvas g, HudFrame sample, int left, int top, int width, float progress, HudSettings style) {
        Font font = g.font();
        boolean down = sample.has(HudFrame.DOWN);
        boolean extracting = !down && sample.holdTotal() > 0;
        int accent = down ? RED : extracting ? GREEN : GOLD;
        int right = left + width;
        String phase = down ? "倒地" : extracting ? "撤离中" : "行动中";
        String details = down ? "" : !sample.hint().isEmpty() ? sample.hint() : sample.compass();
        int step = style.compact() ? 11 : 13;
        int second = style.compact() ? 17 : 21;
        int height = second + 12 + (details.isEmpty() ? 0 : step);
        g.fill(left, top, right, top + height, style.panel());
        g.fill(left, top, left + 2, top + height, accent);
        g.fill(left + 6, top + (style.compact() ? 14 : 16), right - 6, top + (style.compact() ? 15 : 17), LINE);
        int seconds = Math.ceilDiv(sample.ticks(), 20);
        String clock = digits(seconds / 60) + ":" + digits(seconds % 60);
        int phaseX = right - 7 - font.width(phase);
        int x = left + 7;
        // Keep the entire clock on a portrait screen even with a wider bitmap font.
        if (phaseX - x < font.width(clock) + 3 && !down && !extracting) {
            phase = "";
            phaseX = right - 4;
        }
        int space = phaseX - font.width(clock) - x;
        // Very long timers in a portrait window may need the padding for the map ellipsis.
        boolean tight = space < 14 + font.width("…");
        int clockX = x + space - (tight ? 3 : 8);
        String name = trim(font, sample.map(), clockX - x - (tight ? 3 : 6));
        if (!name.isEmpty()) g.text(name, x, top + 4, INK);
        if (clockX >= x) g.text(clock, clockX, top + 4, seconds <= 60 ? RED : INK);
        if (!phase.isEmpty()) g.text(phase, phaseX, top + 4, accent);

        String target = down ? DOWN_STATUS : sample.exit().isEmpty() ? "暂无可用撤离点" : sample.exit();
        String bearing = down ? "" : extracting ? Math.ceilDiv(sample.holdLeft(), 20) + " 秒" : sample.bearing();
        int color = down ? RED : sample.has(HudFrame.BLOCKED) ? GOLD : GREEN;
        // Leave some room for the exit even when a custom bearing exceeds the whole panel.
        bearing = withSuffix(font, bearing, width - 20 - Math.min(40, font.width(target)));
        int bearingX = right - 7 - font.width(bearing);
        g.text(trim(font, target, bearingX - x - (bearing.isEmpty() ? 0 : 6)), x, top + second, color);
        if (!bearing.isEmpty()) g.text(bearing, bearingX, top + second, INK);
        if (!details.isEmpty()) {
            String line = sample.hint().isEmpty() ? trim(font, details, width - 14) : exitHint(font, details, width - 14);
            g.text(line, x, top + second + step, sample.hint().isEmpty() ? SUB : GOLD);
        }
        if (extracting) meter(g, left + 2, top + height, width - 2, progress, GREEN);
    }

    private static int squad(Canvas g, HudFrame sample, int top, int canvasWidth, int navigationWidth, HudSettings style,
                             int limit) {
        Font font = g.font();
        int right = canvasWidth - EDGE;
        // Keep the squad away from the reticle even with effect icons and wrapped coordinates.
        int left = Math.max(Math.max(EDGE + navigationWidth + 8, canvasWidth / 2 + 12), right - (style.compact() ? 144 : 180));
        int width = right - left - 12;
        String x = "X " + sample.x(), y = "Y " + sample.y(), z = "Z " + sample.z();
        String xy = x + "  " + y;
        String coordinates = xy + "  " + z;
        // Never cut digits from a coordinate when even one axis exceeds a portrait panel.
        boolean showCoordinates = style.coordinates() && font.width(x) <= width && font.width(y) <= width
                && font.width(z) <= width;
        boolean wrap = showCoordinates && font.width(coordinates) > width;
        boolean split = wrap && font.width(xy) > width;
        int rowHeight = style.compact() ? 10 : 12;
        int extra = (split ? 2 : wrap ? 1 : 0) * rowHeight;
        int rows = sample.mates().size() + (showCoordinates ? 1 : 0);
        int header = style.compact() ? 15 : 17;
        // Coordinates can take three rows. Keep both teammates and the action hint first.
        if (showCoordinates && top + header + rows * rowHeight + extra > limit) {
            showCoordinates = false;
            extra = 0;
            rows--;
        }
        g.fill(left, top, right, top + header + rows * rowHeight + extra, style.panel());
        g.fill(right - 2, top, right, top + 14, GOLD);
        String team = "小队 " + sample.squad() + (sample.mates().isEmpty() ? " · 单人" : "");
        String title = style.compact() ? team : "INF   /   " + team;
        if (font.width(title) > width) title = team;
        if (font.width(title) > width) title = "小队 " + sample.squad();
        g.text(trim(font, title, width), left + 6, top + 4, GOLD);
        int row = top + header;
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
            row += rowHeight;
        }
        int bottom = top + header + rows * rowHeight + extra;
        if (!showCoordinates) return bottom;
        if (!wrap) g.text(coordinates, left + 6, row, SUB);
        else {
            g.text(split ? x : xy, left + 6, row, SUB);
            if (split) g.text(y, left + 6, row + rowHeight, SUB);
            g.text(z, left + 6, row + extra, SUB);
        }
        return bottom;
    }

    // Use only the space between the squad and the reserved hand panel. An unseen line goes to chat.
    private static void notices(Canvas g, List<HudNotices.Row> rows, int canvasWidth, int navigationWidth,
                                int top, int bottom, HudSettings style) {
        int right = canvasWidth - EDGE;
        int left = Math.max(Math.max(EDGE + navigationWidth + 8, canvasWidth / 2 + 16), right - 180);
        int width = right - left - 12;
        Font font = g.font();
        for (int i = 0; i < rows.size() && top + 13 <= bottom; i++) {
            var row = rows.get(i);
            var value = row.notice();
            int room = width - font.width(value.message()) - 5;
            if (room < font.width("甲…")) continue;
            String name = trim(font, value.sender(), room);
            if (name.isEmpty() || name.equals("…")) continue;
            int color = 0xFF000000 | value.color();
            g.fill(left, top, right, top + 13, style.panel());
            g.fill(right - 2, top, right, top + 13, color);
            g.text(name, left + 6, top + 2, INK);
            g.text(value.message(), right - 6 - font.width(value.message()), top + 2, color);
            row.shown();
            top += 15;
        }
    }

    // Always preserve the actual remaining count. A truncated number would change its meaning.
    private static String count(Font font, HandFrame hand, int limit) {
        String remaining = Integer.toString(hand.remaining());
        String full = remaining + " / " + hand.reserve();
        return font.width(full) <= limit ? full : font.width(remaining) <= limit ? remaining : "";
    }

    private static void held(Canvas g, HandFrame hand, int right, int width, int availableTop, int bottom, HudSettings style) {
        int space = bottom - availableTop;
        if (space < 16 || width < 50) return;
        int height = space >= 44 ? 44 : space >= 28 ? 28 : 16;
        int left = right - width, top = bottom - height;
        int start = left + 6, end = right - 6, inner = end - start;
        int tone = switch (hand.tone()) {
            case HandFrame.RED -> RED;
            case HandFrame.GREEN -> GREEN;
            case HandFrame.GOLD -> GOLD;
            default -> SUB;
        };
        Font font = g.font();
        g.fill(left, top, right, bottom, style.panel());
        g.fill(right - 2, top, right, bottom, GOLD);
        if (height == 44) {
            String name = trim(font, hand.name(), inner);
            if (!name.isEmpty()) g.text(name, end - font.width(name), top + 4, INK);
            top += 14;
        }
        int countColor = hand.remaining() == 0 ? RED : INK;
        String current = Integer.toString(hand.remaining());
        String reserve = " / " + hand.reserve();
        int big = font.width(current) * 2;
        int modeWidth = font.width(hand.mode());
        int countWidth = big + font.width(reserve);
        if (height == 44 && countWidth + 5 + modeWidth <= inner) {
            g.large(current, start, top - 1, countColor);
            g.text(reserve, start + big, top + 5, SUB);
        } else {
            String number = count(font, hand, inner);
            countWidth = font.width(number);
            if (!number.isEmpty()) g.text(number, start, top + 3, countColor);
        }
        if (!hand.mode().isEmpty() && modeWidth + countWidth + 5 <= inner) {
            g.text(hand.mode(), end - modeWidth, top + 3, GOLD);
        }
        if (height >= 28 && !hand.hint().isEmpty()) {
            String hint = withSuffix(font, hand.hint(), inner);
            if (!hint.isEmpty()) g.text(hint, end - font.width(hint), top + (height == 44 ? 17 : 15), tone);
        }
        if (hand.progress() > 0) {
            g.fill(left, bottom - 2, right - 2, bottom, LINE);
            g.fill(left, bottom - 2, left + (width - 2) * hand.progress() / 32, bottom, tone);
        }
    }

    private static void vitals(Canvas g, HudFrame sample, int left, int top, int vitalsTop, int bottom, int width,
                               float health, float stamina, HudSettings style) {
        Font font = g.font();
        int inner = width - 12;
        var detail = sample.detail();
        if (top < vitalsTop && detail != null) {
            boolean ready = detail.cooldown() == 0;
            String text = ready ? "就绪" : detail.cooldown() + " 秒";
            int w = font.width(text);
            g.fill(left, top, left + width, vitalsTop - 2, style.panel());
            String skill = detail.operator() + " · " + detail.skill();
            int available = inner - w - 5;
            if (detail.operator().isEmpty() || font.width(skill) > available) skill = detail.skill();
            g.text(trim(font, skill, available), left + 6, top + 3, INK);
            g.text(text, left + 6 + inner - w, top + 3, ready ? GREEN : GOLD);
            float ratio = ready ? 1 : 1 - (float) detail.cooldown() / detail.duration();
            meter(g, left + 6, top + 13, inner, ratio, ready ? GREEN : GOLD);
        }
        g.fill(left, vitalsTop, left + width, bottom, style.panel());
        int x = left + 6;
        if (detail != null && detail.condition() != null && !sample.has(HudFrame.DOWN)) {
            var status = detail.condition();
            body(g, x, vitalsTop + (style.compact() ? 4 : 6), status);
            x += 21;
            inner -= 21;
            int first = (inner - 5) / 2;
            protection(g, x, bottom - GEAR_HEIGHT, first, "盔", status.helmet(), status.headGrade());
            protection(g, x + first + 5, bottom - GEAR_HEIGHT, inner - first - 5, "甲", status.armor(), status.bodyGrade());
            bottom -= GEAR_HEIGHT;
        }
        vital(g, x, vitalsTop + (style.compact() ? 3 : 5), inner, "生命", sample.health(), health,
                sample.health() < 35 ? RED : GREEN);
        String label = sample.has(HudFrame.HEAVY) ? "超载" : sample.has(HudFrame.TIRED) ? "力竭" : "体力";
        vital(g, x, bottom - 13, inner, label, sample.stamina(), stamina,
                sample.has(HudFrame.TIRED | HudFrame.HEAVY) ? RED : GOLD);
    }

    private static void protection(Canvas g, int x, int y, int width, String label, int durability, int grade) {
        // Empty slots and equipped but broken items must remain distinguishable.
        int color = durability < 0 ? SUB : durability <= 20 ? RED : 0xFF97C4FF;
        String name = label + (durability < 0 ? "–" : Integer.toString(grade));
        g.text(trim(g.font(), name, width), x, y, color);
        g.fill(x, y + 10, x + width, y + 13, LINE);
        if (durability > 0) {
            int occupied = Math.max(1, Math.round(width * (durability / 100f)));
            g.fill(x, y + 10, x + occupied, y + 13, color);
        }
    }

    // Anatomical left is screen right, matching the server resource pack's front view.
    private static void body(Canvas g, int x, int y, HudFrame.Condition status) {
        segment(g, status, 0, x + 5, y, 6, 5);
        segment(g, status, 1, x + 4, y + 6, 8, 6);
        segment(g, status, 2, x + 4, y + 13, 8, 5);
        segment(g, status, 3, x + 13, y + 6, 3, 12);
        segment(g, status, 4, x, y + 6, 3, 12);
        segment(g, status, 5, x + 9, y + 19, 3, 9);
        segment(g, status, 6, x + 4, y + 19, 3, 9);
        if (status.painkiller()) {
            g.fill(x + 4, y + 32, x + 12, y + 34, GREEN);
            g.fill(x + 7, y + 29, x + 9, y + 37, GREEN);
        }
    }

    private static void segment(Canvas g, HudFrame.Condition status, int part, int x, int y, int w, int h) {
        int mask = 1 << part;
        int color = (status.heavyBleeding() & mask) != 0 ? RED
                : (status.bleeding() & mask) != 0 ? GOLD : 0xFF768792;
        g.fill(x, y, x + w, y + h, color);
        if ((status.fractures() & mask) != 0) {
            int middle = y + (h - 2) / 2;
            g.fill(x - 1, middle, x + w + 1, middle + 2, INK);
        }
    }

    private static void vital(Canvas g, int x, int y, int width, String label, int value, float shown, int color) {
        String text = Integer.toString(value);
        int start = Math.max(24, g.font().width(label) + 4);
        int valueWidth = g.font().width(text);
        int end = width - Math.max(valueWidth, g.font().width("100")) - 4;
        g.text(label, x, y, SUB);
        meter(g, x + start, y + 2, end - start, shown / 100, color);
        g.text(text, x + width - valueWidth, y, INK);
    }

    private static void meter(Canvas g, int x, int y, int width, float fraction, int color) {
        g.fill(x, y, x + width, y + 4, LINE);
        int filled = Math.round(width * fraction);
        if (filled > 0) g.fill(x, y, x + filled, y + 4, color);
    }

    // Only abbreviate known server wording when it overflows. Keep the value and unit
    // together: truncating a timer or price can change the player's decision.
    private static String exitHint(Font font, String hint, int limit) {
        if (font.width(hint) <= limit) return hint;
        if (hint.equals("此撤离点无法携带背包通过")) return trim(font, "禁止背包", limit);

        String label, value;
        if (hint.startsWith("电网故障 · ") && hint.endsWith(" 秒后恢复")) {
            label = "停电";
            String recovery = label + " " + hint.substring("电网故障 · ".length());
            if (font.width(recovery) <= limit) return recovery;
            value = hint.substring("电网故障 · ".length(), hint.length() - "后恢复".length());
        } else if (hint.startsWith("余额不足，撤离需要支付 ◈")) {
            label = "余额不足";
            value = hint.substring(hint.indexOf('◈'));
        } else return trim(font, hint, limit);

        String shortHint = label + " " + value;
        if (font.width(shortHint) <= limit) return shortHint;
        if (font.width(label + value) <= limit) return label + value;
        return font.width(value) <= limit ? value : trim(font, label, limit);
    }

    // Preserve the trailing distance or connection state when shortening a label.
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
