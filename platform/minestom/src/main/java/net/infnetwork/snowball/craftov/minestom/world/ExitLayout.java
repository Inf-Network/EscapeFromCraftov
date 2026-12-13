package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;

import java.util.List;
import java.util.Map;

/** Immutable map markers. Availability, departure times and remaining seats belong to a raid. */
public record ExitLayout(List<Exit> points, Map<BlockVec, Lever> switches) {
    public ExitLayout {
        points = List.copyOf(points);
        switches = Map.copyOf(switches);
        if (points.stream().noneMatch(Exit::permanent)) throw new IllegalArgumentException("No guaranteed ALWAYS extract");
    }

    public enum Type {
        ALWAYS("常驻撤离"), TIMED("限时开放"), PAID("付费撤离"), SWITCH("需拉闸"), NO_BACKPACK("禁止背包"), LIMITED("限员撤离");

        public final String label;
        Type(String label) { this.label = label; }
    }

    public record Lever(String id, String name, BlockVec block) {}

    public record Exit(String id, String name, Pos center, double radius, Type type, int seconds,
                       long cost, int opens, int closes, String switchId, int capacity, double chance) {
        public Exit {
            if (radius <= 0 || !Double.isFinite(radius) || seconds <= 0 || cost < 0 || opens < 0 || closes < 0
                    || capacity < 0 || !(chance >= 0 && chance <= 1)) {
                throw new IllegalArgumentException("Invalid extract: " + id);
            }
        }

        public boolean contains(Pos feet) {
            double dx = feet.x() - center.x(), dz = feet.z() - center.z();
            return dx * dx + dz * dz <= radius * radius && Math.abs(feet.y() - center.y()) < 4;
        }

        public boolean permanent() { return type == Type.ALWAYS && chance == 1; }
        public long fee() { return type == Type.PAID ? cost : 0; }
    }

    public Exit primary() { return points.stream().filter(Exit::permanent).findFirst().orElseThrow(); }
}
