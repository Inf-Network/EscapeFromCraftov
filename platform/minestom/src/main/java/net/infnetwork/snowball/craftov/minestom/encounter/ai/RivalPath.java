package net.infnetwork.snowball.craftov.minestom.encounter.ai;

import net.minestom.server.coordinate.Pos;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
import java.util.PriorityQueue;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/** Short, bounded routes through already loaded raid terrain. Never accept a partial path. */
final class RivalPath {
    private static final int LIMIT = 256;
    private static final int[] DX = {1, 0, -1, 0}, DZ = {0, 1, 0, -1};
    private record Node(Pos pos, @Nullable Node parent, int steps, double estimate) {}

    static ArrayDeque<Pos> find(Pos from, Pos goal, BiPredicate<Pos, Pos> step, Predicate<Pos> reached) {
        var queue = new PriorityQueue<>(Comparator.comparingDouble(Node::estimate));
        var seen = new HashSet<Pos>();
        Pos start = new Pos(from.blockX() + .5, from.blockY(), from.blockZ() + .5);
        seen.add(start);
        queue.add(new Node(start, null, 0, 0));
        var path = new ArrayDeque<Pos>();
        for (int count = 0; count < LIMIT && !queue.isEmpty(); count++) {
            Node node = queue.remove();
            if (reached.test(node.pos)) {
                while (node.parent != null) {
                    path.addFirst(node.pos);
                    node = node.parent;
                }
                return path;
            }
            for (int i = 0; i < 4; i++) {
                Pos flat = node.pos.add(DX[i], 0, DZ[i]);
                if (seen.contains(flat)) continue;
                Pos next = flat;
                if (!step.test(node.pos, flat)) {
                    next = flat.add(0, 1, 0);
                    if (!step.test(node.pos, next)) {
                        next = flat.sub(0, 1, 0);
                        if (!step.test(node.pos, next)) continue;
                    }
                }
                if (!seen.add(next)) continue;
                // Prefer progress on long open stretches over expanding all equally short routes.
                double remaining = Math.abs(next.x() - goal.x()) + Math.abs(next.z() - goal.z()) + Math.abs(next.y() - goal.y());
                queue.add(new Node(next, node, node.steps + 1, node.steps + 1 + 1.1 * remaining));
            }
        }
        return path;
    }
}
