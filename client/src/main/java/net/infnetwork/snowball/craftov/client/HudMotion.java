package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import org.jspecify.annotations.Nullable;

import java.io.IOException;

/** Render-thread display state. Interpolation stops at the most recent server measurement. */
final class HudMotion {
    private static final long EXPIRES = 2_000_000_000L;
    private static final long RENEW = 1_000_000_000L;
    private boolean enabled;
    private @Nullable HudFrame frame;
    private long received, phaseChanged, renewed;
    private InfSession.@Nullable Phase phase;
    private float previousHp, previousStamina, previousProgress;

    boolean enabled() { return enabled; }

    void reset() {
        enabled = false;
        frame = null;
        phase = null;
    }

    void phase(InfSession.@Nullable Phase next, long now) {
        if (phase == next) return;
        phase = next;
        frame = null;
        phaseChanged = now;
    }

    boolean offer(int version, long now) {
        enabled = phase != null && version == HudFrame.VERSION;
        renewed = now;
        frame = null;
        return enabled;
    }

    /** Return an acknowledgement only for a live, valid stream. Zero tells the host to fall back. */
    int receive(byte[] bytes, long now) {
        if (!enabled || (phase != InfSession.Phase.RAID && phase != InfSession.Phase.EXTRACTING)) return -1;
        HudFrame next;
        try {
            next = HudFrame.decode(bytes);
        } catch (IOException malformed) {
            frame = null;
            enabled = false;
            return 0;
        }
        if ((next.holdLeft() > 0) != (phase == InfSession.Phase.EXTRACTING)) return -1;
        HudFrame old = current(now);
        previousHp = old == null ? next.health() : health(now);
        previousStamina = old == null ? next.stamina() : stamina(now);
        previousProgress = old == null || !next.exit().equals(old.exit()) || next.holdLeft() > old.holdLeft()
                ? progressOf(next) : progress(now);
        received = now;
        frame = next;
        if (now - renewed < RENEW) return -1;
        renewed = now;
        return HudFrame.VERSION;
    }

    @Nullable HudFrame current(long now) {
        return frame != null && now - received < EXPIRES ? frame : null;
    }

    float entrance(long now) { return ease(now - phaseChanged, 180_000_000f); }
    float health(long now) { return blend(previousHp, frame.health(), now); }
    float stamina(long now) { return blend(previousStamina, frame.stamina(), now); }
    float progress(long now) { return blend(previousProgress, progressOf(frame), now); }

    private static float progressOf(HudFrame sample) {
        return sample.holdTotal() == 0 ? 0 : 1f - (float) sample.holdLeft() / sample.holdTotal();
    }

    private float blend(float start, float target, long now) {
        return start + (target - start) * ease(now - received, 240_000_000f);
    }

    private static float ease(long elapsed, float duration) {
        float t = Math.clamp(elapsed / duration, 0, 1);
        return t * t * (3 - 2 * t);
    }
}
