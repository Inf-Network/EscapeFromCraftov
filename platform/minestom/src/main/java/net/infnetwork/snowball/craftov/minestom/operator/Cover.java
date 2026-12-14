package net.infnetwork.snowball.craftov.minestom.operator;

import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.instance.Instance;
import org.jspecify.annotations.Nullable;
import net.minestom.server.utils.block.BlockIterator;

import java.util.HashMap;
import java.util.Map;

/** Per-instance glass overlay. Even a temporary setBlock would modify every shared match. */
final class Cover {
    private final RaidBlocks blocks;
    private final Map<BlockVec, Long> cells = new HashMap<>();

    Cover(Instance world) { this(world, null); }

    Cover(Instance world, @Nullable RaidBlocks blocks) {
        this.blocks = blocks != null ? blocks : new RaidBlocks(world, Map.of(), java.util.Set.of());
    }

    boolean deploy(Pos feet, long now) {
        var forward = feet.withPitch(0).direction();
        var base = feet.add(forward.mul(2));
        boolean placed = false;
        for (int w = -1; w <= 1; w++) {
            for (int h = 0; h < 2; h++) {
                var cell = base.add(-forward.z() * w, h, forward.x() * w).asBlockVec();
                if (!blocks.canCover(cell)
                        || cells.putIfAbsent(cell, now + 300) != null) continue;
                blocks.cover(cell, true);
                placed = true;
            }
        }
        return placed;
    }

    boolean blocks(Entity from, Entity to) {
        if (cells.isEmpty()) return false;
        return blocks(from.getPosition().add(0, from.getEyeHeight(), 0), to.getPosition().add(0, to.getEyeHeight(), 0));
    }

    boolean blocks(Pos start, Pos end) {
        double length = start.distance(end);
        if (length == 0) return false;
        var path = new BlockIterator(start.asVec(), end.sub(start).asVec(), 0, length, true);
        // Bound the walk even for segments ending exactly on a voxel boundary.
        int steps = 4 + (int) Math.ceil(2 * length);
        while (path.hasNext() && steps-- > 0) {
            var cell = path.next().asBlockVec();
            if (cells.containsKey(cell)) return true;
            if (cell.sameBlock(end)) break;
        }
        return false;
    }

    void tick(long now) {
        cells.entrySet().removeIf(entry -> {
            var cell = entry.getKey();
            boolean expired = now >= entry.getValue();
            if (expired) blocks.cover(cell, false);
            return expired;
        });
    }
}
