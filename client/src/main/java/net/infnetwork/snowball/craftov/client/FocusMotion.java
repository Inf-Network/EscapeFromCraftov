package net.infnetwork.snowball.craftov.client;

/** One clock drives the world projection and the local model between confirmed poses. */
final class FocusMotion {
    private static final long RETURN_NANOS = 105_000_000L;
    private long start, duration, viewStart, viewDuration;
    private float from, to, startView;
    private boolean bound, blending;

    void clear() {
        bound = blending = false;
        duration = 0;
    }

    void sample(boolean focused, int ticks, float previousView, long now) {
        float target = focused ? 1 : 0;
        if (!bound || now < start || !Float.isFinite(previousView)) {
            bound = true;
            blending = false;
            from = to = target;
            start = now;
            duration = 0;
        } else if (target != to) {
            // On a reversal start where the prior animation is, even between two renders.
            from = pose(now);
            to = target;
            start = now;
            startView = previousView;
            // The item mark reaches the renderer after the server's first animation tick.
            // Keep the per-item order and avoid adding another full tick of visual delay.
            long length = focused ? Math.clamp((ticks - 1L) * 37_500_000L, 95_000_000L, 340_000_000L) : RETURN_NANOS;
            blending = true;
            duration = Math.round(length * (double) Math.abs(to - from));
            viewStart = start;
            viewDuration = duration;
        }
    }

    private static float fraction(long now, long start, long duration) {
        if (duration == 0 || now < start || now - start >= duration) return 1;
        float t = (now - start) / (float) duration;
        return t * t * (3 - 2 * t);
    }

    float pose(long now) {
        return from + (to - from) * fraction(now, start, duration);
    }

    boolean moving(long now) {
        return bound && duration > 0 && now >= start && now - start < duration;
    }

    // Movement or an accessibility setting can change the projection without a pose
    // change. Retarget from the exact boundary value, leaving the hand clock alone.
    void retarget(float previousTarget, long now) {
        if (!blending) return;
        startView = projection(previousTarget, previousTarget, now);
        viewDuration = Math.max(50_000_000L, duration - (now - start));
        viewStart = now;
    }

    float projection(float target, float ordinary, long now) {
        if (!blending) return ordinary;
        float t = fraction(now, viewStart, viewDuration);
        return t == 1 ? target : startView + (target - startView) * t;
    }

    // Deliver one exact endpoint before handing control back to ordinary camera smoothing.
    float frame(float target, long now) {
        float shown = projection(target, Float.NaN, now);
        if (blending && now - viewStart >= viewDuration) blending = false;
        return shown;
    }
}
