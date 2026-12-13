package net.infnetwork.snowball.craftov.minestom.world;

import net.minestom.server.coordinate.Point;
import net.minestom.server.event.player.PlayerMoveEvent;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/** Reject movement before Minestom extends the view around a new chunk. Keep the view itself intact. */
record MapBounds(double minX, double minZ, double maxX, double maxZ) {
    MapBounds {
        if (minX >= maxX || minZ >= maxZ) throw new IllegalArgumentException("Empty map bounds");
    }

    static @Nullable MapBounds read(@Nullable Object raw) {
        if (raw == null) return null; // Legacy maps and the hangar have no explicit rectangle.
        if (!(raw instanceof Map<?, ?> b)) throw new IllegalArgumentException("Invalid bounds");
        return new MapBounds(coordinate(b, "min-x"), coordinate(b, "min-z"),
                coordinate(b, "max-x"), coordinate(b, "max-z"));
    }

    private static double coordinate(Map<?, ?> bounds, String key) {
        double value = Double.parseDouble(String.valueOf(bounds.get(key)));
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Invalid bounds: " + key);
        return value;
    }

    boolean contains(Point point) {
        return point.x() >= minX && point.x() <= maxX && point.z() >= minZ && point.z() <= maxZ;
    }

    void check(PlayerMoveEvent event) {
        if (!contains(event.getNewPosition())) event.setCancelled(true);
    }

    static void checkTerrain(PlayerMoveEvent event) {
        var to = event.getNewPosition();
        if (to.sameChunk(event.getPlayer().getPosition())) return;
        var chunk = event.getInstance().getChunkAt(to);
        if (chunk == null || chunk.getSections().stream().allMatch(s -> s.blockPalette().isEmpty())) {
            event.setCancelled(true);
        }
    }
}
