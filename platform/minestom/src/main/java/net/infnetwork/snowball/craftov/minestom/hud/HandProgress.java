package net.infnetwork.snowball.craftov.minestom.hud;

/** The original 32 animation frames and the remaining time share the action's actual deadline. */
public record HandProgress(String icon, String label, long tenths, int frame) {
    public static final HandProgress IDLE = new HandProgress("", "", 0, 0);
    private static final String[] DRAW = frames("draw_bar");
    private static final String[] RESTORE = frames("reload_bar");

    private static String[] frames(String bar) {
        String[] values = new String[32];
        for (int i = 0; i < values.length; i++) values[i] = bar + "_left_32_" + (i + 1);
        return values;
    }

    public static HandProgress draw(long start, long end, long now) { return at(DRAW, "拔枪中", start, end, now); }
    public static HandProgress restore(long start, long end, long now) { return at(RESTORE, "换弹中", start, end, now); }

    private static HandProgress at(String[] frames, String label, long start, long end, long now) {
        if (now < start || now >= end) return IDLE;
        int frame = (int) ((now - start) * 31 / Math.max(1L, end - start - 1));
        return new HandProgress(frames[frame], label, Math.ceilDiv(end - now, 2), frame + 1);
    }

    String text() { return label + " " + tenths / 10 + "." + tenths % 10 + "秒"; }

    void draw(OverlayAtlas layer) {
        if (tenths <= 0) return;
        layer.icon(-118, icon);
        layer.text("6_12", -6, -110, 0xF2B544, text());
    }
}
