package net.infnetwork.snowball.craftov.client;

import org.jspecify.annotations.Nullable;

/** Per-connection presentation only. The server owns every phase change. */
final class InfSession {
    private static final int SIX_ROW_HEIGHT = 222;

    enum Phase {
        LOBBY("大厅", 0xFF70E6CE), QUEUE("排队", 0xFFF2C94C),
        RAID("局内", 0xFFFF9566), EXTRACTING("撤离中", 0xFF94EE8B);

        final String label;
        final int color;

        Phase(String label, int color) {
            this.label = label;
            this.color = color;
        }
    }

    private boolean negotiated;
    private @Nullable Phase phase;
    private boolean layoutEnabled;
    private boolean iconsReported;
    private int lastLayout = -1;
    private long lastFrame;
    private double modifier, velocity;

    void reset() {
        negotiated = false;
        phase = null;
        layoutEnabled = false;
        iconsReported = false;
        lastLayout = -1;
        lastFrame = 0;
    }

    boolean hello(int version) {
        reset();
        negotiated = version == 1;
        return negotiated;
    }

    boolean negotiated() { return negotiated; }

    void state(int id) {
        if (!negotiated) return;
        phase = switch (id) {
            case 0 -> Phase.LOBBY;
            case 1 -> Phase.QUEUE;
            case 2 -> Phase.RAID;
            case 3 -> Phase.EXTRACTING;
            default -> null;
        };
        if (phase == null) lastFrame = 0;
    }

    @Nullable Phase phase() {
        return phase;
    }

    static boolean needsCompact(int guiHeight) { return guiHeight > 0 && guiHeight < SIX_ROW_HEIGHT; }

    boolean reportIcons() {
        if (phase == null || iconsReported) return false;
        iconsReported = true;
        return true;
    }

    void offerLayout(int version) {
        // A phase can only be confirmed after this connection's successful hello.
        layoutEnabled = phase != null && version == 1;
    }

    /** Return just the fit bit, or -1 when no update is due. Repeated offers must not undo a manual choice. */
    int layoutHint(int guiHeight) {
        if (!layoutEnabled || phase == null || guiHeight <= 0) return -1;
        int compact = needsCompact(guiHeight) ? 1 : 0;
        if (compact == lastLayout) return -1;
        lastLayout = compact;
        return compact;
    }

    float smooth(float target, boolean firstPerson, long now) {
        if (phase == null || !firstPerson) {
            lastFrame = 0;
            return target;
        }
        // Exact critically damped step. Preserve the speed through intermediate render samples,
        // but discard momentum that would widen the view immediately after reversing direction.
        long elapsed = now - lastFrame;
        if (lastFrame == 0 || elapsed < 0 || elapsed > 250_000_000L || !Float.isFinite(target)) {
            modifier = target;
            velocity = 0;
        } else if (elapsed > 0) {
            double dt = elapsed * 1e-9;
            double frequency = 66.0;
            double offset = modifier - target;
            if (velocity * offset >= 0) velocity = 0;
            double slope = velocity + frequency * offset;
            double decay = Math.exp(-frequency * dt);
            double next = (offset + slope * dt) * decay;
            if (next * offset <= 0) {
                modifier = target;
                velocity = 0;
            } else {
                modifier = target + next;
                velocity = (velocity - frequency * slope * dt) * decay;
            }
        }
        lastFrame = Float.isFinite(target) ? now : 0;
        return (float) modifier;
    }
}
