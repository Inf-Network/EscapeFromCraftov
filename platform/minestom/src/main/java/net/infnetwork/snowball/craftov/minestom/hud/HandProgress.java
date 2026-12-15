package net.infnetwork.snowball.craftov.minestom.hud;

/** One of the original 32 animation frames, evaluated from the current action's own clock. */
public final class HandProgress {
    public static final HandProgress IDLE = new HandProgress("", "", 0);
    private static final HandProgress[] DRAW = frames("draw_bar", "切换中");
    private static final HandProgress[] RESTORE = frames("reload_bar", "补充中");
    private final String icon;
    private final String text;
    private final int frame;

    private HandProgress(String bar, String label, int frame) {
        this.frame = frame;
        icon = bar + "_left_32_" + frame;
        text = label;
    }

    private static HandProgress[] frames(String bar, String label) {
        HandProgress[] values = new HandProgress[32];
        for (int i = 0; i < values.length; i++) values[i] = new HandProgress(bar, label, i + 1);
        return values;
    }

    public static HandProgress draw(long start, long end, long now) { return at(DRAW, start, end, now); }
    public static HandProgress restore(long start, long end, long now) { return at(RESTORE, start, end, now); }

    private static HandProgress at(HandProgress[] frames, long start, long end, long now) {
        if (now < start || now >= end) return IDLE;
        return frames[(int) ((now - start) * 31 / Math.max(1L, end - start - 1))];
    }

    void draw(OverlayAtlas layer) {
        if (frame == 0) return;
        layer.icon(-118, icon);
        layer.text("6_12", -6, -110, 0xF2B544, text);
    }
}
