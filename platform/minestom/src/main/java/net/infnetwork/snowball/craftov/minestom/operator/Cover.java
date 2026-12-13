package net.infnetwork.snowball.craftov.minestom.operator;

import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.block.Block;
import net.minestom.server.network.packet.server.play.BlockChangePacket;
import net.minestom.server.utils.block.BlockIterator;

import java.util.HashMap;
import java.util.Map;

/** Per-instance glass overlay. Even a temporary setBlock would modify every shared match. */
final class Cover {
    private final Instance world;
    private final Map<BlockVec, Long> cells = new HashMap<>();

    Cover(Instance world) { this.world = world; }

    boolean deploy(Pos feet, long now) {
        var forward = feet.withPitch(0).direction();
        var base = feet.add(forward.mul(2));
        boolean placed = false;
        for (int w = -1; w <= 1; w++) {
            for (int h = 0; h < 2; h++) {
                var cell = base.add(-forward.z() * w, h, forward.x() * w).asBlockVec();
                if (world.getChunkAt(cell) == null || !world.getBlock(cell).isAir()
                        || cells.putIfAbsent(cell, now + 300) != null) continue;
                show(cell, Block.TINTED_GLASS);
                placed = true;
            }
        }
        return placed;
    }

    private void show(BlockVec cell, Block block) {
        var packet = new BlockChangePacket(cell, block);
        for (var player : world.getPlayers()) player.sendPacket(packet);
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
            if (expired && world.getChunkAt(cell) != null) show(cell, world.getBlock(cell));
            else if (!expired && now % 10 == 0) show(cell, Block.TINTED_GLASS);
            return expired;
        });
    }
}
