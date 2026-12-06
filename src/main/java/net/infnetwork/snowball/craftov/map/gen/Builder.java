package net.infnetwork.snowball.craftov.map.gen;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockSupport;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Fence;
import org.bukkit.block.data.type.Gate;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.Wall;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Thin block-placing helper with cached block data and no physics updates.
 *
 * <p>Blocks go in without physics, so nothing settles the way it does when a player builds: a pane
 * stands alone as a post, a fence never reaches its neighbour, stairs never turn a corner. The
 * shapes and the joins below were added for buildings with some finish (the way the EasyBuildAi
 * recipe helpers work: boxes, lines and cylinders, and block states worked out for the builder):
 * <ul>
 *   <li>{@link #slab} and {@link #stairs} take the half and the facing as arguments instead of a
 *       state string, and {@link #water}, {@link #lava} and {@link #waterlog} place fluids. A fluid
 *       placed here never flows (no physics, no scheduled tick), so a pool, a channel or a
 *       waterlogged slab stays exactly as built;</li>
 *   <li>{@link #connect()} gives every pane, iron bar, fence, wall and stair placed so far the state
 *       a player's placement would have given it: panes and fences join their neighbours, walls
 *       raise their posts, stairs turn inner and outer corners. Generators call it once at the end;
 *       states written by hand before then are worked out again.</li>
 * </ul>
 */
public final class Builder {

    /** The halves of a slab: the lower, the upper, or both (a full block of it). */
    public enum Half { BOTTOM, TOP, DOUBLE }

    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};

    private final World world;
    private final Random random;
    private final Map<String, BlockData> cache = new HashMap<>();
    /** Panes, bars, fences, walls and stairs placed so far, for {@link #connect()}. */
    private final Set<Long> joints = new LinkedHashSet<>();
    private long placed;

    public Builder(World world, long seed) {
        this.world = world;
        this.random = new Random(seed);
    }

    public World world() {
        return world;
    }

    public Random random() {
        return random;
    }

    public long placed() {
        return placed;
    }

    public BlockData data(String spec) {
        return cache.computeIfAbsent(spec, s -> Bukkit.createBlockData(s.contains(":") ? s : "minecraft:" + s));
    }

    public void set(int x, int y, int z, Material material) {
        world.getBlockAt(x, y, z).setType(material, false);
        remember(x, y, z, material);
        placed++;
    }

    public void set(int x, int y, int z, String spec) {
        set(x, y, z, data(spec));
    }

    public void set(int x, int y, int z, BlockData data) {
        world.getBlockAt(x, y, z).setBlockData(data, false);
        remember(x, y, z, data.getMaterial());
        placed++;
    }

    public Material type(int x, int y, int z) {
        return world.getBlockAt(x, y, z).getType();
    }

    public void fill(int x1, int y1, int z1, int x2, int y2, int z2, Material material) {
        for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++) {
            for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++) {
                for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                    set(x, y, z, material);
                }
            }
        }
    }

    public void fill(int x1, int y1, int z1, int x2, int y2, int z2, String spec) {
        fill(x1, y1, z1, x2, y2, z2, data(spec));
    }

    public void fill(int x1, int y1, int z1, int x2, int y2, int z2, BlockData data) {
        for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++) {
            for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++) {
                for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                    set(x, y, z, data);
                }
            }
        }
    }

    public void clear(int x1, int y1, int z1, int x2, int y2, int z2) {
        fill(x1, y1, z1, x2, y2, z2, Material.AIR);
    }

    /**
     * Air over everything in the box that is not air already: cheaper than {@link #clear} over a
     * box that is mostly empty, and it counts only what it removed.
     */
    public void sweep(int x1, int y1, int z1, int x2, int y2, int z2) {
        for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++) {
            for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++) {
                    Block block = world.getBlockAt(x, y, z);
                    if (!block.getType().isAir()) {
                        block.setType(Material.AIR, false);
                        placed++;
                    }
                }
            }
        }
    }

    /** Hollow rectangle of walls between y1..y2. */
    public void walls(int x1, int z1, int x2, int z2, int y1, int y2, Material material) {
        for (int y = y1; y <= y2; y++) {
            for (int x = x1; x <= x2; x++) {
                set(x, y, z1, material);
                set(x, y, z2, material);
            }
            for (int z = z1; z <= z2; z++) {
                set(x1, y, z, material);
                set(x2, y, z, material);
            }
        }
    }

    /** The six faces of a box (the recipes' hollowBox): walls, floor and ceiling. */
    public void box(int x1, int y1, int z1, int x2, int y2, int z2, String spec) {
        BlockData data = data(spec);
        int xa = Math.min(x1, x2), xb = Math.max(x1, x2);
        int ya = Math.min(y1, y2), yb = Math.max(y1, y2);
        int za = Math.min(z1, z2), zb = Math.max(z1, z2);
        for (int x = xa; x <= xb; x++) {
            for (int y = ya; y <= yb; y++) {
                for (int z = za; z <= zb; z++) {
                    if (x == xa || x == xb || y == ya || y == yb || z == za || z == zb) {
                        set(x, y, z, data);
                    }
                }
            }
        }
    }

    /** A straight line of blocks between two points, every block it passes through once. */
    public void line(int x1, int y1, int z1, int x2, int y2, int z2, String spec) {
        BlockData data = data(spec);
        int steps = Math.max(Math.abs(x2 - x1), Math.max(Math.abs(y2 - y1), Math.abs(z2 - z1)));
        if (steps == 0) {
            set(x1, y1, z1, data);
            return;
        }
        long last = Long.MIN_VALUE;
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            int x = (int) Math.round(x1 + (x2 - x1) * t);
            int y = (int) Math.round(y1 + (y2 - y1) * t);
            int z = (int) Math.round(z1 + (z2 - z1) * t);
            long key = key(x, y, z);
            if (key != last) {
                set(x, y, z, data);
                last = key;
            }
        }
    }

    /**
     * An upright cylinder around the column (cx, cz) from y1 to y2, radius {@code r} measured to
     * block centres. Hollow: only the blocks of its outer shell, one thick.
     */
    public void cylinder(int cx, int cz, int y1, int y2, double r, String spec, boolean hollow) {
        BlockData data = data(spec);
        int reach = (int) Math.ceil(r);
        double outer = r * r;
        double inner = (r - 1) * (r - 1);
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                double d = dx * dx + dz * dz;
                if (d > outer || hollow && d < inner && r > 1) {
                    continue;
                }
                for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++) {
                    set(cx + dx, y, cz + dz, data);
                }
            }
        }
    }

    /**
     * A cylinder lying along the x axis (a tank, a turbine casing, a pipe) from x1 to x2, centred on
     * (cy, cz). Hollow: its shell only, the ends left open.
     */
    public void cylinderX(int x1, int x2, int cy, int cz, double r, String spec, boolean hollow) {
        BlockData data = data(spec);
        int reach = (int) Math.ceil(r);
        double outer = r * r;
        double inner = (r - 1) * (r - 1);
        for (int dy = -reach; dy <= reach; dy++) {
            for (int dz = -reach; dz <= reach; dz++) {
                double d = dy * dy + dz * dz;
                if (d > outer || hollow && d < inner && r > 1) {
                    continue;
                }
                for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++) {
                    set(x, cy + dy, cz + dz, data);
                }
            }
        }
    }

    /** The same lying along the z axis. */
    public void cylinderZ(int z1, int z2, int cx, int cy, double r, String spec, boolean hollow) {
        BlockData data = data(spec);
        int reach = (int) Math.ceil(r);
        double outer = r * r;
        double inner = (r - 1) * (r - 1);
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dy = -reach; dy <= reach; dy++) {
                double d = dx * dx + dy * dy;
                if (d > outer || hollow && d < inner && r > 1) {
                    continue;
                }
                for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                    set(cx + dx, cy + dy, z, data);
                }
            }
        }
    }

    // ------------------------------------------------------------------ slabs, stairs, fluids

    /** A slab ({@code material} is the slab's own id, "smooth_stone_slab") in the given half. */
    public void slab(int x, int y, int z, String material, Half half) {
        set(x, y, z, material + "[type=" + half.name().toLowerCase() + "]");
    }

    /** A row of slabs over a box, all in one half. */
    public void slabs(int x1, int y, int z1, int x2, int z2, String material, Half half) {
        fill(x1, y, z1, x2, y, z2, material + "[type=" + half.name().toLowerCase() + "]");
    }

    /**
     * Stairs ({@code material} is the stairs' own id, "stone_brick_stairs") climbing towards
     * {@code facing}: the tall back of the step is on that side. Upside down hangs the step from the
     * top of the block (eaves, cornices, a counter's lip). The shape is worked out by {@link #connect()}.
     */
    public void stairs(int x, int y, int z, String material, BlockFace facing, boolean upsideDown) {
        set(x, y, z, material + "[facing=" + facing.name().toLowerCase() + ",half=" + (upsideDown ? "top" : "bottom") + "]");
    }

    /** A run of stairs along a line, all facing one way. */
    public void stairsLine(int x1, int y, int z1, int x2, int z2, String material, BlockFace facing, boolean upsideDown) {
        for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++) {
            for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                stairs(x, y, z, material, facing, upsideDown);
            }
        }
    }

    /** A still water source: it never spreads (blocks go in without physics). */
    public void water(int x, int y, int z) {
        set(x, y, z, "water[level=0]");
    }

    /** A still lava source: it never spreads, and lights its surroundings. */
    public void lava(int x, int y, int z) {
        set(x, y, z, "lava[level=0]");
    }

    public void water(int x1, int y1, int z1, int x2, int y2, int z2) {
        fill(x1, y1, z1, x2, y2, z2, "water[level=0]");
    }

    public void lava(int x1, int y1, int z1, int x2, int y2, int z2) {
        fill(x1, y1, z1, x2, y2, z2, "lava[level=0]");
    }

    /**
     * Fills the block at (x, y, z) with water if it can hold it (a slab, stairs, a fence, a pane, a
     * wall, a ladder); anything else is left as it is. Returns whether it holds water now.
     */
    public boolean waterlog(int x, int y, int z) {
        Block block = world.getBlockAt(x, y, z);
        if (block.getBlockData() instanceof Waterlogged w) {
            w.setWaterlogged(true);
            block.setBlockData(w, false);
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ fixtures

    public void door(int x, int y, int z, BlockFace facing, String wood) {
        String f = facing.name().toLowerCase();
        set(x, y, z, wood + "_door[facing=" + f + ",half=lower,hinge=left,open=false]");
        set(x, y + 1, z, wood + "_door[facing=" + f + ",half=upper,hinge=left,open=false]");
    }

    /** An iron door, both halves, closed: what a keycard lock is put on. */
    public void ironDoor(int x, int y, int z, BlockFace facing) {
        String f = facing.name().toLowerCase();
        set(x, y, z, "iron_door[facing=" + f + ",half=lower,hinge=left,open=false]");
        set(x, y + 1, z, "iron_door[facing=" + f + ",half=upper,hinge=left,open=false]");
    }

    public void pane(int x, int y, int z, String glass) {
        set(x, y, z, glass);
    }

    /** A lantern standing on the block below or, {@code hanging}, from the block above. */
    public void lantern(int x, int y, int z, boolean hanging) {
        set(x, y, z, "lantern[hanging=" + hanging + "]");
    }

    /** A lantern on a chain of {@code links} hanging below a ceiling at y + links + 1. */
    public void hangingLantern(int x, int y, int z, int links, boolean soul) {
        for (int i = 1; i <= links; i++) {
            set(x, y + i, z, "iron_chain[axis=y]");
        }
        set(x, y, z, (soul ? "soul_lantern" : "lantern") + "[hanging=true]");
    }

    /** A ladder on the block behind it: {@code facing} is the way a climber looks out. */
    public void ladder(int x, int y1, int y2, int z, BlockFace facing) {
        for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++) {
            set(x, y, z, "ladder[facing=" + facing.name().toLowerCase() + "]");
        }
    }

    /** A block with a facing, from its id ("barrel", "furnace", "lever[face=wall]"...). */
    public void facing(int x, int y, int z, String spec, BlockFace facing) {
        String f = "facing=" + facing.name().toLowerCase();
        set(x, y, z, spec.endsWith("]") ? spec.substring(0, spec.length() - 1) + "," + f + "]" : spec + "[" + f + "]");
    }

    // ------------------------------------------------------------------ joins

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (long) y & 0xFFF;
    }

    private static int keyX(long key) {
        return (int) (key >> 38);
    }

    private static int keyZ(long key) {
        return (int) (key << 26 >> 38);
    }

    private static int keyY(long key) {
        return (int) (key << 52 >> 52);
    }

    private void remember(int x, int y, int z, Material material) {
        if (joins(material)) {
            joints.add(key(x, y, z));
        }
    }

    private static boolean joins(Material material) {
        String n = material.name();
        return n.endsWith("_PANE") || n.endsWith("_BARS") || n.endsWith("_FENCE") || n.endsWith("_WALL")
                || n.endsWith("_STAIRS");
    }

    /**
     * Gives every pane, iron bar, fence, wall and stair placed so far the state vanilla placement
     * would: panes and bars join panes, bars, walls and solid faces; fences join fences of their
     * kind (wood or nether brick), gates across them and solid faces; walls join walls, panes, bars,
     * gates and solid faces, run tall under a block and raise a post at ends, corners and under
     * whatever stands on them; stairs turn into inner and outer corners against stairs of the same
     * half. Higher blocks are done first, since a wall's post depends on the post above it.
     */
    public void connect() {
        List<Long> todo = new ArrayList<>(joints);
        todo.sort((a, b) -> Integer.compare(keyY(b), keyY(a)));
        for (long k : todo) {
            int x = keyX(k), y = keyY(k), z = keyZ(k);
            Block block = world.getBlockAt(x, y, z);
            BlockData data = block.getBlockData();
            BlockData shaped = shaped(block, data.clone());
            if (shaped != null && !shaped.matches(data)) {
                block.setBlockData(shaped, false);
            }
        }
        joints.clear();
    }

    private BlockData shaped(Block block, BlockData data) {
        if (data instanceof Stairs stairs) {
            stairs.setShape(stairShape(block, stairs));
            return stairs;
        }
        if (data instanceof Wall wall) {
            Block above = block.getRelative(BlockFace.UP);
            BlockData up = above.getBlockData();
            boolean tallAbove = up.isFaceSturdy(BlockFace.DOWN, BlockSupport.FULL);
            boolean[] joined = new boolean[4];
            for (int i = 0; i < 4; i++) {
                joined[i] = wallJoins(block.getRelative(SIDES[i]), SIDES[i]);
                wall.setHeight(SIDES[i], !joined[i] ? Wall.Height.NONE : tallAbove ? Wall.Height.TALL : Wall.Height.LOW);
            }
            // Vanilla's post: under another post, at an end, a corner or a T, or on a lone wall;
            // along a straight run or at a cross only under something that is not a full block.
            boolean end = !joined[0] && !joined[1] && !joined[2] && !joined[3] || joined[0] != joined[2] || joined[1] != joined[3];
            boolean straightTall = tallAbove && (joined[0] && joined[2] || joined[1] && joined[3]);
            wall.setUp(up instanceof Wall w && w.isUp() || end || !straightTall && !above.getType().isAir());
            return wall;
        }
        if (data instanceof MultipleFacing facing && (data instanceof Fence || isPane(data.getMaterial()))) {
            boolean fence = data.getMaterial().name().endsWith("_FENCE");
            for (BlockFace side : SIDES) {
                if (!facing.getAllowedFaces().contains(side)) {
                    continue;
                }
                Block next = block.getRelative(side);
                facing.setFace(side, fence ? fenceJoins(data.getMaterial(), next, side) : paneJoins(next, side));
            }
            return facing;
        }
        return null;
    }

    /** Glass panes and bars (iron or copper): the blocks that join like a pane. */
    private static boolean isPane(Material m) {
        return m.name().endsWith("_BARS") || m.name().endsWith("_PANE");
    }

    /** Blocks vanilla never joins a pane, fence or wall to, however solid their faces. */
    private static boolean exception(Material m) {
        String n = m.name();
        return m == Material.BARRIER || n.endsWith("_LEAVES") || n.endsWith("SHULKER_BOX") || m == Material.PUMPKIN
                || m == Material.CARVED_PUMPKIN || m == Material.JACK_O_LANTERN || m == Material.MELON;
    }

    private static boolean sturdy(Block next, BlockFace side) {
        return !exception(next.getType()) && next.getBlockData().isFaceSturdy(side.getOppositeFace(), BlockSupport.FULL);
    }

    /** A fence gate set across the line from its neighbour to it, so the neighbour may join its post. */
    private static boolean gateAcross(Block next, BlockFace side) {
        return next.getBlockData() instanceof Gate gate && gate.getFacing() != side && gate.getFacing() != side.getOppositeFace();
    }

    private static boolean paneJoins(Block next, BlockFace side) {
        Material m = next.getType();
        return isPane(m) || next.getBlockData() instanceof Wall || sturdy(next, side);
    }

    private static boolean fenceJoins(Material self, Block next, BlockFace side) {
        Material m = next.getType();
        if (m.name().endsWith("_FENCE")) {
            return (self == Material.NETHER_BRICK_FENCE) == (m == Material.NETHER_BRICK_FENCE);
        }
        return gateAcross(next, side) || sturdy(next, side);
    }

    private static boolean wallJoins(Block next, BlockFace side) {
        return next.getBlockData() instanceof Wall || isPane(next.getType()) || gateAcross(next, side) || sturdy(next, side);
    }

    /** Vanilla's stair shape: a corner where stairs of the same half meet side-on in front or behind. */
    private static Stairs.Shape stairShape(Block block, Stairs self) {
        BlockFace facing = self.getFacing();
        Bisected.Half half = self.getHalf();
        if (block.getRelative(facing).getBlockData() instanceof Stairs front && front.getHalf() == half
                && axis(front.getFacing()) != axis(facing) && canTurn(block, self, front.getFacing().getOppositeFace())) {
            return front.getFacing() == counterClockwise(facing) ? Stairs.Shape.OUTER_LEFT : Stairs.Shape.OUTER_RIGHT;
        }
        if (block.getRelative(facing.getOppositeFace()).getBlockData() instanceof Stairs back && back.getHalf() == half
                && axis(back.getFacing()) != axis(facing) && canTurn(block, self, back.getFacing())) {
            return back.getFacing() == counterClockwise(facing) ? Stairs.Shape.INNER_LEFT : Stairs.Shape.INNER_RIGHT;
        }
        return Stairs.Shape.STRAIGHT;
    }

    private static boolean canTurn(Block block, Stairs self, BlockFace side) {
        return !(block.getRelative(side).getBlockData() instanceof Stairs other) || other.getFacing() != self.getFacing()
                || other.getHalf() != self.getHalf();
    }

    private static boolean axis(BlockFace face) {
        return face == BlockFace.EAST || face == BlockFace.WEST;
    }

    private static BlockFace counterClockwise(BlockFace face) {
        return switch (face) {
            case NORTH -> BlockFace.WEST;
            case WEST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.EAST;
            default -> BlockFace.NORTH;
        };
    }

    // ------------------------------------------------------------------ randomness

    public boolean chance(double p) {
        return random.nextDouble() < p;
    }

    public int between(int min, int max) {
        return min + random.nextInt(Math.max(1, max - min + 1));
    }

    public <T> T pick(T[] values) {
        return values[random.nextInt(values.length)];
    }
}
