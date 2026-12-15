package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import org.jspecify.annotations.Nullable;

/** Center progress sampled from the same deadlines as the original action or extraction. */
public record ActionClock(Kind kind, String label, long tenths, int frame) {
    public enum Kind { EXIT, MEDICAL, DOWN }

    public static @Nullable ActionClock capture(RaidHud.@Nullable Target target, Vitals.@Nullable Progress action) {
        if (action != null && action.remaining() > 0 && action.total() > 0) {
            return sample(action.down() ? Kind.DOWN : Kind.MEDICAL, action.label(), action.remaining(), action.total());
        }
        if (target == null || target.blocked() || target.holdLeft() <= 0 || target.holdTicks() <= 0) return null;
        return sample(Kind.EXIT, "撤离中", target.holdLeft(), target.holdTicks());
    }

    private static ActionClock sample(Kind kind, String label, long left, long total) {
        double fraction = Math.min(left, total) / (double) total;
        // The down timer drains. Other bars fill and never show completion before the event.
        int frame = kind == Kind.DOWN ? (int) Math.ceil(fraction * 32) : (int) Math.floor((1 - fraction) * 32);
        return new ActionClock(kind, label, Math.ceilDiv(left, 2), Math.clamp(frame, 1, 32));
    }

    void draw(OverlayAtlas layer) {
        String time = tenths / 10 + "." + tenths % 10 + "秒";
        String bar;
        if (kind == Kind.EXIT) {
            layer.center("1_56", 116, 0x7FD1AE, label);
            layer.center("2_57", 116, 0xFFFFFF, time);
            layer.icon(-60, "progress_empty");
            bar = "extract_bar";
        } else {
            boolean down = kind == Kind.DOWN;
            layer.center("1_58", 190, down ? 0xFF6565 : 0x7FC8D1, label + " · " + time);
            layer.icon(-60, "progress_empty_2");
            bar = down ? "downed_bar" : "med_bar";
        }
        layer.icon(-60, bar + "_left_32_" + frame);
    }
}
