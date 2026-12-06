package net.infnetwork.snowball.craftov.lobby;

import net.infnetwork.snowball.craftov.map.gen.Builder;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;

/**
 * Builds a whole range plot (#223): a covered firing gallery and three open-air lanes downrange,
 * shot from one firing line. The plot is built fresh for every session (RangeService), so a new
 * design reaches every server at once; what an older build left on the plot is swept first.
 *
 * <pre>
 *   x  -36             -10          6                 24
 *  z-62                 +--------------------------+   berm behind the 50 m calibration target
 *                       |      long lanes (open)    |
 *  z-46 +---------------+  floor a step lower past  |
 *       | berm          |  here, so the target's    |
 *       | moving        |  lower edge shows)        |
 *       | rails 30 m    |  bullseye   |  silhouettes |
 *       |       20 m    |  25 m       |              |
 *       |       10 m    |  10 m       |  4 / 7 / 11 m |
 *  z -9 +====== firing rail (baffles overhead downrange) =====+
 *       | gallery under a roof: the weapon rack, benches        |
 *  z  0 +-------------------------------------------------------+
 * </pre>
 *
 * Every lane's distances are counted from the firing rail (z = -9), as they always were, and the
 * coordinates of the targets (RangeTargets), the rack and where the range puts the player
 * (RangeService) are the ones the old plot had. The calibration target stands 50 m straight down the
 * silhouette lane from that spot. All coordinates are the plot's; a plot is {@code dx} blocks east.
 */
final class RangeBuilder {

    static final int Y = LobbyBuilder.Y;
    /** The rail along the firing line; lane distances are counted from it. */
    static final int RAIL_Z = -9;
    static final int WEST = -36;
    static final int EAST = 24;
    /** The moving lane's far wall. */
    static final int FAR = -46;
    /** The far end of the long lanes (bullseye and silhouettes), past the calibration target. */
    static final int LONG_FAR = -63;
    static final int BACK = 0;
    /** The divider between the bullseye lane (east of it) and the moving lane. */
    static final int DIVIDER_X = -10;
    /** The divider between the silhouette lane (east of it) and the bullseye lane. */
    static final int DIVIDER2_X = 6;
    /** Moving targets' rails: from RAIL_X0 to RAIL_X1, at 10, 20 and 30 m. */
    static final int RAIL_X0 = -31;
    static final int RAIL_X1 = -13;
    static final int[] RAILS_Z = {RAIL_Z - 10, RAIL_Z - 20, RAIL_Z - 30};
    /** Bullseye stands (x, z): 10 m and 25 m, apart so the near one never hides the far one. */
    static final int[][] BULLSEYES = {{-5, RAIL_Z - 10}, {1, RAIL_Z - 25}};
    /** Silhouettes (x, z): 4, 7 and 11 m, down the lane in front of where the range puts the player. */
    static final int[][] SILHOUETTES = {{11, RAIL_Z - 4}, {15, RAIL_Z - 7}, {19, RAIL_Z - 11}};
    /** The middle of each lane along the firing line, for its sign: silhouettes, bullseyes, moving. */
    static final double[] LANE_SIGN_X = {14.5, -1.5, -21.5};
    /** The gallery's ceiling over the firing line. */
    private static final int ROOF = Y + 6;
    /** The tops of the walls downrange, where the baffles rest. */
    private static final int TOP = Y + 7;
    /** Baffles across the lanes at these z, catching what goes high. */
    private static final int[] BAFFLES = {-15, -22, -29, -36};
    /** Where the long lanes' floor steps down a block (the target's lower edge shows over it). */
    private static final int STEP_Z = -46;
    /** The calibration target's frame: its posts' x and its z (RangeService puts it at z -55.5). */
    private static final int[] FRAME_X = {11, 18};
    private static final int FRAME_Z = -56;

    private RangeBuilder() {
    }

    /** The plot {@code dx} blocks east of the plot origin, built over whatever was left there. */
    static void build(World world, int dx) {
        Builder b = new Builder(world, 7L);
        // What any earlier build left on this plot (the old hangar corner with its annex included).
        b.sweep(dx + WEST - 2, Y - 3, LONG_FAR - 3, dx + EAST + 2, Y + 14, BACK + 3);
        floors(b, dx);
        walls(b, dx);
        gallery(b, dx);
        lanes(b, dx);
        baffles(b, dx);
        calibrationYard(b, dx);
        lights(b, dx);
        b.connect();
    }

    // ------------------------------------------------------------------ ground

    private static void floors(Builder b, int dx) {
        for (int x = WEST; x <= EAST; x++) {
            for (int z = LONG_FAR; z <= BACK; z++) {
                boolean longLane = x > DIVIDER_X;
                if (!longLane && z < FAR) {
                    continue;
                }
                b.set(x + dx, Y - 2, z, Material.DEEPSLATE);
                boolean low = longLane && z < STEP_Z;
                b.set(x + dx, Y - 1, z, Material.DEEPSLATE);
                Material m = floor(x, z);
                if (low) {
                    b.set(x + dx, Y - 1, z, m);
                } else if (longLane && z == STEP_Z) {
                    b.set(x + dx, Y - 1, z, Material.SMOOTH_STONE);
                    b.slab(x + dx, Y, z, "smooth_stone_slab", Builder.Half.BOTTOM);
                } else {
                    b.set(x + dx, Y, z, m);
                }
            }
        }
    }

    /** The gallery's tiles, and downrange each lane's own floor with a white line every five metres. */
    private static Material floor(int x, int z) {
        if (z >= RAIL_Z) {
            return Math.floorMod(x, 6) == 0 || Math.floorMod(z, 6) == 0 ? Material.LIGHT_GRAY_CONCRETE : Material.POLISHED_DEEPSLATE;
        }
        if (x == DIVIDER_X || x == DIVIDER2_X || x == WEST || x == EAST) {
            return Material.POLISHED_DEEPSLATE;
        }
        boolean metre5 = Math.floorMod(RAIL_Z - z, 5) == 0;
        if (x > DIVIDER2_X) {
            return metre5 ? Material.WHITE_CONCRETE : x == DIVIDER2_X + 1 || x == EAST - 1 ? Material.YELLOW_CONCRETE : Material.SMOOTH_STONE;
        }
        if (x > DIVIDER_X) {
            return metre5 ? Material.WHITE_CONCRETE : Material.GRAVEL;
        }
        return metre5 && Math.floorMod(RAIL_Z - z, 10) == 0 ? Material.WHITE_CONCRETE : Material.TUFF;
    }

    // ------------------------------------------------------------------ walls

    private static void walls(Builder b, int dx) {
        // The long sides: a dark base, concrete panels, buttresses every six, coping on top.
        for (int z = LONG_FAR; z <= BACK; z++) {
            if (z >= FAR) {
                sideWall(b, WEST + dx, z, BlockFace.EAST);
            }
            sideWall(b, EAST + dx, z, BlockFace.WEST);
            if (z < FAR) {
                sideWall(b, DIVIDER_X + dx, z, BlockFace.EAST);
            }
        }
        // The moving lane's far wall with an earth berm in front of it.
        for (int x = WEST; x <= DIVIDER_X; x++) {
            for (int y = Y + 1; y <= TOP; y++) {
                b.set(x + dx, y, FAR, y <= Y + 2 ? "polished_blackstone_bricks" : y == TOP ? "smooth_stone" : "gray_concrete");
            }
        }
        berm(b, WEST + 1 + dx, DIVIDER_X - 1 + dx, FAR + 1, Y);
        // The back wall behind the gallery.
        for (int x = WEST; x <= EAST; x++) {
            for (int y = Y + 1; y < ROOF; y++) {
                b.set(x + dx, y, BACK, y <= Y + 2 ? "polished_blackstone_bricks" : Math.floorMod(x, 6) == 0 ? "polished_deepslate" : "light_gray_concrete");
            }
        }
    }

    private static void sideWall(Builder b, int x, int z, BlockFace inward) {
        boolean buttress = Math.floorMod(z, 6) == 3;
        // From the floor's own level: past the step the floor is a block lower.
        for (int y = Y; y <= TOP; y++) {
            String m = y <= Y + 2 ? "polished_blackstone_bricks" : y == TOP ? "smooth_stone" : buttress ? "polished_deepslate" : "gray_concrete";
            b.set(x, y, z, m);
        }
        if (buttress && z < RAIL_Z) {
            int ix = x + inward.getModX();
            for (int y = Y; y < TOP; y++) {
                b.set(ix, y, z, "polished_deepslate");
            }
            b.stairs(ix, TOP, z, "polished_deepslate_stairs", inward.getOppositeFace(), false);
        }
    }

    /**
     * An earth berm against a far wall, from x0 to x1: four rows from {@code z} (against the wall,
     * the tallest) towards the shooters, each step softened with a stair climbing towards the wall,
     * and a last stair at its foot.
     */
    private static void berm(Builder b, int x0, int x1, int z, int ground) {
        int[] heights = {6, 5, 3, 1};
        for (int x = x0; x <= x1; x++) {
            for (int i = 0; i < heights.length; i++) {
                int zz = z + i;
                for (int y = ground + 1; y <= ground + heights[i]; y++) {
                    b.set(x, y, zz, Math.floorMod(x + y + zz, 3) == 0 ? "packed_mud" : "coarse_dirt");
                }
                if (i + 1 < heights.length) {
                    b.stairs(x, ground + heights[i + 1] + 1, zz + 1, "mud_brick_stairs", BlockFace.NORTH, false);
                }
            }
            b.stairs(x, ground + 1, z + heights.length, "mud_brick_stairs", BlockFace.NORTH, false);
        }
    }

    // ------------------------------------------------------------------ gallery

    private static void gallery(Builder b, int dx) {
        // The roof over the firing line: lights set in it, a steel fascia at its front with a lip.
        for (int x = WEST; x <= EAST; x++) {
            for (int z = RAIL_Z; z <= BACK; z++) {
                boolean lamp = z == -4 && Math.floorMod(x, 4) == 2;
                b.set(x + dx, ROOF, z, lamp ? "sea_lantern" : z == RAIL_Z ? "polished_blackstone" : "smooth_stone");
            }
            b.stairs(x + dx, ROOF, RAIL_Z - 1, "polished_blackstone_brick_stairs", BlockFace.NORTH, true);
            b.slab(x + dx, ROOF + 1, RAIL_Z, "polished_blackstone_slab", Builder.Half.BOTTOM);
        }
        // The firing rail: a slab-high bench line the length of the gallery.
        for (int x = WEST + 1; x < EAST; x++) {
            b.slab(x + dx, Y + 1, RAIL_Z, "polished_blackstone_slab", Builder.Half.BOTTOM);
        }
        // Stall partitions between the lanes, short so the line of fire stays open.
        for (int px : new int[]{DIVIDER_X, DIVIDER2_X}) {
            for (int z = RAIL_Z + 1; z <= RAIL_Z + 3; z++) {
                b.set(px + dx, Y + 1, z, "polished_blackstone_wall");
                b.set(px + dx, Y + 2, z, "polished_blackstone_wall");
            }
            b.slab(px + dx, Y + 3, RAIL_Z + 1, "polished_blackstone_slab", Builder.Half.BOTTOM);
        }
        // The armoury corner behind the weapon rack: a gun wall and a counter.
        int rx = (int) Math.floor(LobbyService.RACK_X);
        for (int x = rx - 3; x <= rx + 3; x++) {
            for (int y = Y + 1; y <= Y + 4; y++) {
                b.set(x + dx, y, BACK - 1, y == Y + 4 ? "dark_oak_slab[type=top]" : "dark_oak_planks");
            }
            if (Math.floorMod(x, 2) == 0) {
                b.set(x + dx, Y + 2, BACK - 2, "iron_bars");
                b.set(x + dx, Y + 3, BACK - 2, "iron_bars");
            }
        }
        b.lantern(rx - 3 + dx, Y + 5, BACK - 1, false);
        b.lantern(rx + 3 + dx, Y + 5, BACK - 1, false);
        // Benches and ammunition crates along the back wall.
        for (int x = WEST + 2; x <= -2; x += 3) {
            b.slab(x + dx, Y + 1, BACK - 1, "spruce_slab", Builder.Half.BOTTOM);
            b.slab(x + 1 + dx, Y + 1, BACK - 1, "spruce_slab", Builder.Half.BOTTOM);
            b.set(x + 2 + dx, Y + 1, BACK - 1, Math.floorMod(x, 2) == 0 ? "barrel[facing=up]" : "green_terracotta");
        }
        for (int x = EAST - 3; x < EAST; x++) {
            b.set(x + dx, Y + 1, BACK - 1, "green_terracotta");
            b.set(x + dx, Y + 2, BACK - 1, x == EAST - 2 ? "green_terracotta" : "air");
        }
    }

    // ------------------------------------------------------------------ downrange

    private static void lanes(Builder b, int dx) {
        // Kerbs along the dividers downrange.
        for (int z = FAR + 1; z < RAIL_Z; z++) {
            b.slab(DIVIDER_X + dx, Y + 1, z, "polished_deepslate_slab", Builder.Half.BOTTOM);
        }
        for (int z = STEP_Z + 1; z < RAIL_Z; z++) {
            b.slab(DIVIDER2_X + dx, Y + 1, z, "polished_deepslate_slab", Builder.Half.BOTTOM);
        }
        // The moving lane's rails on a track bed, stops at both ends.
        for (int z : RAILS_Z) {
            for (int x = RAIL_X0 - 1; x <= RAIL_X1 + 1; x++) {
                b.set(x + dx, Y, z, Material.STONE_BRICKS);
                b.set(x + dx, Y, z - 1, Material.GRAVEL);
                b.set(x + dx, Y, z + 1, Material.GRAVEL);
            }
            for (int x = RAIL_X0; x <= RAIL_X1; x++) {
                b.set(x + dx, Y + 1, z, "rail[shape=east_west]");
            }
            b.set(RAIL_X0 - 1 + dx, Y + 1, z, "polished_blackstone_wall");
            b.set(RAIL_X1 + 1 + dx, Y + 1, z, "polished_blackstone_wall");
            b.set(RAIL_X0 - 1 + dx, Y + 2, z, "yellow_concrete");
            b.set(RAIL_X1 + 1 + dx, Y + 2, z, "yellow_concrete");
        }
        for (int[] stand : BULLSEYES) {
            b.set(stand[0] + dx, Y + 1, stand[1], "dark_oak_fence");
            b.set(stand[0] + dx, Y, stand[1], "polished_andesite");
        }
        // Distance posts by the east wall: a post and a number board every five metres.
        for (int m = 5; m <= 35; m += 5) {
            int z = RAIL_Z - m;
            b.set(EAST - 1 + dx, Y + 1, z, "polished_blackstone_wall");
            b.set(EAST - 1 + dx, Y + 2, z, m % 10 == 0 ? "yellow_concrete" : "white_concrete");
        }
    }

    /**
     * Baffles across all three lanes at the walls' height: a single slanted row of upside-down
     * stairs, its slope towards the line, light enough not to wall off the sky downrange.
     */
    private static void baffles(Builder b, int dx) {
        for (int z : BAFFLES) {
            for (int x = WEST + 1; x < EAST; x++) {
                b.stairs(x + dx, TOP, z, "polished_deepslate_stairs", BlockFace.NORTH, true);
            }
        }
    }

    /**
     * The far end of the long lanes: the calibration target's frame (posts, a dark backboard) and an
     * earth berm behind it. The target itself (an item display) and its label are RangeService's.
     */
    private static void calibrationYard(Builder b, int dx) {
        for (int x : FRAME_X) {
            for (int y = Y; y <= Y + 6; y++) {
                b.set(x + dx, y, FRAME_Z, "polished_blackstone_wall");
            }
        }
        for (int x = FRAME_X[0]; x <= FRAME_X[1]; x++) {
            b.set(x + dx, Y + 7, FRAME_Z, "polished_blackstone");
            for (int y = Y; y <= Y + 6; y++) {
                b.set(x + dx, y, FRAME_Z - 1, "black_concrete");
            }
        }
        berm(b, DIVIDER_X + 1 + dx, EAST - 1 + dx, LONG_FAR + 1, Y - 1);
        for (int x = DIVIDER_X; x <= EAST; x++) {
            for (int y = Y; y <= TOP; y++) {
                b.set(x + dx, y, LONG_FAR, y == TOP ? "smooth_stone" : "gray_concrete");
            }
        }
    }

    /** Floodlights along the walls downrange and a lamp over each lane's sign. */
    private static void lights(Builder b, int dx) {
        for (int z = RAIL_Z - 3; z >= LONG_FAR + 4; z -= 6) {
            b.set(EAST + dx, Y + 5, z, "sea_lantern");
            if (z >= FAR) {
                b.set(WEST + dx, Y + 5, z, "sea_lantern");
            } else {
                b.set(DIVIDER_X + dx, Y + 5, z, "sea_lantern");
            }
        }
        for (int z : BAFFLES) {
            for (int x = WEST + 5; x < EAST; x += 10) {
                b.hangingLantern(x + dx, TOP - 1, z, 0, false);
            }
        }
    }
}
