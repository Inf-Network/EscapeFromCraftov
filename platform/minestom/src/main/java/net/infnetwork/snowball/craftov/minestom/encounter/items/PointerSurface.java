package net.infnetwork.snowball.craftov.minestom.encounter.items;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.utils.block.BlockIterator;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.predicate.BlockPredicate;
import net.minestom.server.item.component.BlockPredicates;
import net.minestom.server.network.packet.server.play.BlockChangePacket;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/** A private, non-colliding pointer target lets the vanilla client report held mouse input.
 * There is no repeat timer: only actual hand packets can request an action. */
final class PointerSurface {
    static final Block SURFACE = Block.SCULK_VEIN.withProperties(Map.of("north", "true", "south", "true",
            "up", "true", "down", "true", "west", "true", "east", "true"));
    static final BlockPredicates ALLOWED = new BlockPredicates(new BlockPredicate(Block.SCULK_VEIN));
    private final Player viewer;
    private final RaidAccess access;
    private @Nullable BlockVec current;
    private long refresh;

    PointerSurface(Player viewer, RaidAccess access) {
        this.viewer = viewer;
        this.access = access;
    }

    private @Nullable Block read(BlockVec point) {
        var chunk = access.world().getChunk(point.blockX() >> 4, point.blockZ() >> 4);
        int section = point.blockY() >> 4;
        if (chunk == null || section < chunk.getMinSection() || section >= chunk.getMaxSection()) return null;
        var blocks = access.blocks();
        return blocks == null ? access.world().getBlock(point) : blocks.getBlock(point);
    }

    boolean enabled() { return access.pointerEnabled(viewer); }

    void tick(long now) {
        if (!enabled() || viewer.getInstance() != access.world()) {
            clear();
            return;
        }
        var pos = viewer.getPosition();
        var eye = pos.add(0, viewer.getEyeHeight(), 0);
        var next = eye.add(eye.direction().mul(3)).asBlockVec();
        if (!next.equals(current)) clear();
        // A visible interaction must win over this extra pointer surface. Check the raid's
        // own doors and switches, not just the unmodified terrain shared by other matches.
        var blocks = new BlockIterator(eye.asVec(), eye.direction(), 0, 4.5);
        while (blocks.hasNext()) {
            var block = read(blocks.next().asBlockVec());
            if (block == null || !block.isAir()) {
                clear();
                return;
            }
        }
        if (viewer.getLineOfSightEntity(4.5, other -> other instanceof Player
                || other.getEntityType() == EntityType.INTERACTION) != null) {
            clear();
            return;
        }
        if (current != null && now < refresh) return;
        viewer.sendPacket(new BlockChangePacket(next, SURFACE));
        current = next;
        refresh = now + 8;
    }

    void clear() {
        var old = current;
        current = null;
        if (old == null || !viewer.isOnline() || viewer.getInstance() != access.world()) return;
        var original = read(old);
        if (original != null) viewer.sendPacket(new BlockChangePacket(old, original));
    }
}
