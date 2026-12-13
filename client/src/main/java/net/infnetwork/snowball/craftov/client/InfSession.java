package net.infnetwork.snowball.craftov.client;

import org.jspecify.annotations.Nullable;

/** Per-connection presentation only. The server owns every phase change. */
final class InfSession {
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
    private long lastFrame;
    private float modifier;

    void reset() {
        negotiated = false;
        phase = null;
        lastFrame = 0;
    }

    boolean hello(int version) {
        reset();
        negotiated = version == 1;
        return negotiated;
    }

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

    float smooth(float target, boolean firstPerson, long now) {
        if (phase == null || !firstPerson) {
            lastFrame = 0;
            return target;
        }
        // Time-based easing is independent of frame rate. Never pull a new view towards a stale frame.
        long elapsed = now - lastFrame;
        if (lastFrame == 0 || elapsed > 250_000_000L) {
            modifier = target;
        } else {
            modifier += (target - modifier) * (1 - Math.exp(-elapsed / 32_000_000.0));
        }
        lastFrame = now;
        return modifier;
    }
}
