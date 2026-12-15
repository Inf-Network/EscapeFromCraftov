package net.infnetwork.snowball.craftov.minestom.encounter;

import net.minestom.server.collision.BoundingBox;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;

/** Clip a short, forward-only interaction ray to each candidate's actual box. */
final class InteractionView {
    private final Pos eye;
    private final Vec direction;
    private double near;
    private double far;

    InteractionView(Pos eye) {
        this.eye = eye;
        direction = eye.direction();
    }

    double entry(Pos at, BoundingBox box) {
        near = 0;
        far = 3;
        if (!clip(eye.x() - at.x(), direction.x(), box.minX(), box.maxX())
                || !clip(eye.y() - at.y(), direction.y(), box.minY(), box.maxY())
                || !clip(eye.z() - at.z(), direction.z(), box.minZ(), box.maxZ())) return Double.POSITIVE_INFINITY;
        return near;
    }

    private boolean clip(double origin, double delta, double min, double max) {
        if (Math.abs(delta) < 1e-9) return min <= origin && origin <= max;
        double first = (min - origin) / delta;
        double second = (max - origin) / delta;
        near = Math.max(near, Math.min(first, second));
        far = Math.min(far, Math.max(first, second));
        return near <= far;
    }
}
