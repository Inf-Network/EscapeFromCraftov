package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.minestom.server.coordinate.Pos;

/** Double taps use packet time, while eligibility and heading use movement sampled at 20 Hz. */
final class SlideTrack {
    private static final MovementRules.Slide RULE = MovementRules.INSTANCE.slide;
    private final Pos[] recent = new Pos[8];
    private int count, next;
    private long first, released, sprintSeen, paceUntil, readyAt;
    private long sprintTicks = RULE.sprintTicks;
    private double pace;
    private boolean sprintAtFirst, pending;

    void sprint(long nanos) { sprintSeen = nanos; }

    void sneak(boolean pressed, boolean sprinting, boolean forward, long nanos) {
        if (!pressed) {
            if (first != 0 && released == 0) released = nanos;
        } else if (first != 0 && released != 0 && nanos - first <= RULE.window && released - first <= RULE.hold) {
            pending = sprintAtFirst && forward;
            first = released = 0;
        } else {
            first = nanos;
            released = 0;
            sprintAtFirst = sprinting || sprintSeen != 0 && nanos - sprintSeen <= RULE.grace;
        }
    }

    void sample(Pos at, boolean sprinting, double speed, long tick, long nanos) {
        if (count > 0 && at.distanceSquared(back(0)) > 16) count = 0;
        recent[next] = at;
        next = (next + 1) % recent.length;
        count = Math.min(count + 1, recent.length);
        if (sprinting) {
            sprint(nanos);
            sprintTicks++;
            pace = speed * 2.1585;
            paceUntil = tick + 10;
        }
    }

    boolean requested() {
        boolean result = pending;
        pending = false;
        return result;
    }

    boolean cooled(long now) { return now >= readyAt && sprintTicks >= RULE.sprintTicks; }
    double pace(long now) { return Math.max(RULE.pace, now <= paceUntil ? pace : 0); }

    void ended(long now) {
        readyAt = now + RULE.cooldown;
        sprintTicks = 0;
        resetInput();
    }

    void resetInput() {
        paceUntil = 0;
        sprintSeen = first = released = 0;
        pending = false;
        count = 0;
    }

    private Pos back(int n) { return recent[Math.floorMod(next - 1 - n, recent.length)]; }

    // The second fastest two-tick sample filters a lone position correction.
    boolean moving() {
        int matches = 0;
        for (int i = 0; i + 2 < count; i++) {
            var a = back(i);
            var b = back(i + 2);
            if (Math.hypot(a.x() - b.x(), a.z() - b.z()) >= RULE.minimum * 2 && ++matches >= 2) return true;
        }
        return false;
    }

    double heading() {
        var last = back(0);
        int n = Math.min(3, count - 1);
        if (n > 0) {
            var prior = back(n);
            double dx = last.x() - prior.x(), dz = last.z() - prior.z();
            if (Math.hypot(dx, dz) >= .05 * n) return Math.toDegrees(Math.atan2(-dx, dz));
        }
        return last.yaw();
    }
}
