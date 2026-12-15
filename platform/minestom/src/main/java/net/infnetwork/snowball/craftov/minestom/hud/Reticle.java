package net.infnetwork.snowball.craftov.minestom.hud;

/** The exported Paper atlas contains sixteen arm spacings and one interaction dot. */
public final class Reticle {
    private static final int[] GAPS = {3, 4, 5, 6, 7, 8, 10, 12, 14, 16, 19, 22, 26, 30, 35, 40};
    private static final Reticle[] FRAMES = new Reticle[GAPS.length];
    public static final Reticle DOT = new Reticle(GAPS.length);
    public static final Reticle HIDDEN = new Reticle(-1);
    public static final Reticle FOCUSED = new Reticle(-1);
    private final String icon;

    static {
        for (int i = 0; i < FRAMES.length; i++) FRAMES[i] = new Reticle(i);
    }

    private Reticle(int frame) { icon = "crosshair_" + frame; }

    static Reticle nearest(double gap) {
        int best = 0;
        for (int i = 1; i < GAPS.length; i++) {
            if (Math.abs(GAPS[i] - gap) < Math.abs(GAPS[best] - gap)) best = i;
        }
        return FRAMES[best];
    }

    void draw(OverlayAtlas layer) {
        if (this != HIDDEN && this != FOCUSED) layer.icon(-46, icon);
    }

    /** A presentation clock owned by one uninterrupted hand. No simulation reads these pixels. */
    public static final class Motion {
        private final double idle;
        private final double travel;
        private long last;
        private double pulse;
        private double stride;

        public Motion(double idle, double travel) {
            this.idle = idle;
            this.travel = travel;
        }

        public void confirm(long now) {
            decay(now);
            pulse = Math.min(12, pulse + 5);
        }

        private void decay(long now) {
            if (now <= last) return;
            pulse = Math.max(0, pulse - (now - last));
            last = now;
        }

        public Reticle frame(long now, boolean focused, boolean moving, boolean sprint, boolean sneak, boolean grounded) {
            decay(now);
            double target = moving ? (sprint ? 1.5 : 1) : 0;
            stride += Math.clamp(target - stride, -.25, .5);
            if (focused) return FOCUSED;
            double gap = idle + stride * travel + pulse;
            return nearest(!grounded ? gap * 1.6 : sneak ? gap * .75 : gap);
        }
    }
}
