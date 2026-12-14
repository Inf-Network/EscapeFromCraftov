package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.minestom.server.collision.BoundingBox;
import net.minestom.server.collision.ShapeImpl;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.instance.block.Block;

import java.util.function.Predicate;

/** Server-owned feet on the current raid's collision shapes, including virtual doors and cover. */
final class SlidePath {
    private static final MovementRules.Slide RULE = MovementRules.INSTANCE.slide;
    private static final double HALF = .3, EPS = 1e-7;
    private static final BoundingBox BODY = new BoundingBox(new Vec(-HALF, .01, -HALF), new Vec(HALF, 1.5 - EPS, HALF));
    private final double pace;
    private double yaw, speed;
    private Pos at;
    private int ticks;

    enum Result { MOVED, STOP, WALL, LEDGE, JUMP }

    SlidePath(Pos start, double heading, double pace) {
        at = start.withView((float) heading, 0);
        yaw = heading;
        this.pace = pace;
        speed = Math.min(RULE.max, pace * RULE.boost);
    }

    Pos feet() { return at; }
    int ticks() { return ticks; }

    Vec momentum(Result result) {
        double carry = switch (result) {
            case JUMP -> Math.min(speed, pace) * .546;
            case LEDGE, STOP -> speed;
            default -> 0;
        };
        return at.direction().mul(carry * 20);
    }

    Result advance(Block.Getter blocks, Predicate<Pos> inside, boolean left, boolean right, boolean jump) {
        if (jump) return Result.JUMP;
        if (left != right) yaw += left ? -RULE.steer : RULE.steer;
        double angle = Math.toRadians(yaw);
        for (int part = 1; part <= 2; part++) {
            double x = at.x() - Math.sin(angle) * speed / part;
            double z = at.z() + Math.cos(angle) * speed / part;
            var next = new Pos(x, at.y(), z, (float) yaw, 0);
            if (!inside.test(next)) continue;
            double y = floor(blocks, next, at.y() - RULE.drop, at.y() + RULE.step);
            if (!Double.isFinite(y)) return part == 1 ? Result.LEDGE : Result.WALL;
            if (!clear(blocks, next.withY(y))) continue;
            double rise = y - at.y();
            at = next.withY(y);
            speed *= rise > .01 ? RULE.up : rise < -.01 ? RULE.down : RULE.flat;
            ticks++;
            return speed < RULE.stop || ticks >= RULE.duration ? Result.STOP : Result.MOVED;
        }
        return Result.WALL;
    }

    static boolean grounded(Block.Getter blocks, Pos feet) {
        return Double.isFinite(floor(blocks, feet, feet.y() - .06, feet.y() + EPS));
    }

    private static double floor(Block.Getter blocks, Pos pos, double low, double high) {
        double best = Double.NEGATIVE_INFINITY;
        for (int x = (int) Math.floor(pos.x() - HALF); x <= Math.floor(pos.x() + HALF - EPS); x++) {
            for (int z = (int) Math.floor(pos.z() - HALF); z <= Math.floor(pos.z() + HALF - EPS); z++) {
                for (int y = (int) Math.floor(high); y >= (int) Math.floor(low) - 1; y--) {
                    var block = blocks.getBlock(x, y, z);
                    if (block.isAir() || !(block.registry().collisionShape() instanceof ShapeImpl shape)) continue;
                    for (var part : shape.boundingBoxes()) {
                        double top = y + part.maxY();
                        if (top > high + 1e-6 || top < low - 1e-6 || top <= best) continue;
                        if (x + part.maxX() <= pos.x() - HALF || x + part.minX() >= pos.x() + HALF
                                || z + part.maxZ() <= pos.z() - HALF || z + part.minZ() >= pos.z() + HALF) continue;
                        best = top;
                    }
                }
            }
        }
        return best;
    }

    private static boolean clear(Block.Getter blocks, Pos feet) {
        for (int x = (int) Math.floor(feet.x() - HALF); x <= Math.floor(feet.x() + HALF - EPS); x++) {
            for (int z = (int) Math.floor(feet.z() - HALF); z <= Math.floor(feet.z() + HALF - EPS); z++) {
                for (int y = feet.blockY() - 1; y <= Math.floor(feet.y() + 1.5 - EPS); y++) {
                    var block = blocks.getBlock(x, y, z);
                    if (!block.isAir() && block.registry().collisionShape().intersectBox(feet.sub(x, y, z), BODY)) return false;
                }
            }
        }
        return true;
    }
}
