package net.infnetwork.snowball.craftov.lobby;

import net.infnetwork.snowball.craftov.map.gen.Builder;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;

/**
 * Builds the operations hangar that serves as the lobby (#223): a hall of 53 by 45 under a copper
 * barrel vault on dark steel ribs, skylights along it and a band of high windows; the giant
 * hangar door at the south end behind the spawn, the command wall with its map screen at the north
 * end; mezzanine galleries along the long walls. On the floor: the briefing table in the middle,
 * walkways painted to every station, and a booth for each station with its own props, logistics
 * (stash, trader, market) along the west wall in amber, personnel (escort, operator, collection) along
 * the east in teal, the deploy station under the screen, the ranking podium by the door and the range
 * entrance's gun cage east of the table.
 *
 * <p>Planned the EasyBuildAi way: the mass first (a long hall, an arched roof), then a palette (light
 * concrete for the floor and walls so the hall reads bright, dark steel for the frame, teal copper
 * for the roof, amber and teal accents for the two wings), then the detail layers (pilasters, ribs,
 * window band, cornices of stairs, stair-stepped vault edges), and last the interior of each station.
 *
 * <p>A world built by an older version of this class is swept clean and built again on start-up
 * (LobbyService, {@link #VERSION}).
 */
final class LobbyBuilder {

    static final int Y = 64;
    /** The hall's walls stand at x = ±HX and z = ±HZ. */
    static final int HX = 27;
    static final int HZ = 23;
    /** What this build is: LobbyService rebuilds a lobby world whose marker names an older one. */
    static final int VERSION = 4;
    /** Half the side of the box swept before building: the old hangar (±22, 11 high) and the new. */
    static final int SWEEP = 34;
    /** The vault: its springing on the side walls and its crown over the middle. */
    private static final int SPRING = 11;
    private static final int CROWN = 18;

    /** The rank station's index in LobbyService.STATIONS_XZ. */
    private static final int RANK = 7;
    private static final String STEEL = "polished_blackstone";
    private static final String DARK = "polished_deepslate";
    private static final String ROOF = "waxed_weathered_cut_copper";

    private LobbyBuilder() {
    }

    /** The roof's height over column x (its top block). */
    static int roof(int x) {
        double t = Math.min(1, Math.abs(x) / (double) (HX + 1));
        return Y + SPRING + (int) Math.round((CROWN - SPRING) * Math.sqrt(1 - t * t));
    }

    static void build(World world) {
        Builder b = new Builder(world, 7L);
        b.sweep(-SWEEP, Y - 3, -SWEEP, SWEEP, Y + CROWN + 6, SWEEP);
        floor(b);
        walls(b);
        vault(b);
        hangarDoor(b);
        commandWall(b);
        mezzanines(b);
        briefingTable(b);
        for (int i = 0; i < LobbyService.STATIONS_XZ.length; i++) {
            int[] s = LobbyService.STATIONS_XZ[i];
            // The rank station's backdrop is the podium behind it.
            booth(b, s[0], s[1], facing(s[0], s[1]), accent(i), i != RANK);
        }
        booth(b, (int) Math.floor(LobbyService.RACK_X), (int) Math.floor(LobbyService.RACK_Z), BlockFace.WEST, "red", true);
        stash(b);
        trader(b);
        market(b);
        escort(b);
        operators(b);
        collection(b);
        podium(b);
        rangeGate(b);
        props(b);
        lights(b);
        b.connect();
    }

    /** The way a station's booth faces: towards the middle of the hall, along the longer axis. */
    static BlockFace facing(int x, int z) {
        if (Math.abs(x) >= Math.abs(z) || Math.abs(z) < 12) {
            return x > 0 ? BlockFace.WEST : x < 0 ? BlockFace.EAST : z > 0 ? BlockFace.NORTH : BlockFace.SOUTH;
        }
        return z > 0 ? BlockFace.NORTH : BlockFace.SOUTH;
    }

    /** Accent colours by station (LobbyService.STATIONS order): deploy amber, logistics orange, personnel cyan, rank gold. */
    private static String accent(int station) {
        return switch (station) {
            case 0 -> "yellow";
            case 1, 2, 3 -> "orange";
            case 7 -> "yellow";
            default -> "cyan";
        };
    }

    // ------------------------------------------------------------------ shell

    private static void floor(Builder b) {
        for (int x = -HX; x <= HX; x++) {
            for (int z = -HZ; z <= HZ; z++) {
                b.set(x, Y - 2, z, Material.DEEPSLATE);
                b.set(x, Y - 1, z, Material.DEEPSLATE);
                boolean joint = Math.floorMod(x, 6) == 0 || Math.floorMod(z, 6) == 0;
                b.set(x, Y, z, joint ? Material.LIGHT_GRAY_CONCRETE : Material.SMOOTH_STONE);
            }
        }
        // The walkway from the door to the table, and painted lines out to every station.
        for (int z = -2; z <= HZ - 1; z++) {
            for (int x = -2; x <= 2; x++) {
                b.set(x, Y, z, Math.abs(x) == 2 ? Material.YELLOW_CONCRETE : Material.POLISHED_ANDESITE);
            }
        }
        for (int[] s : LobbyService.STATIONS_XZ) {
            line(b, 0, -2, s[0], s[1]);
        }
        line(b, 0, -2, (int) Math.floor(LobbyService.RACK_X), (int) Math.floor(LobbyService.RACK_Z));
        // Floor drains: iron grates flush with the floor.
        for (int x = -18; x <= 18; x += 12) {
            for (int z = -12; z <= 12; z += 12) {
                if (x != 0) {
                    b.set(x, Y, z, "iron_trapdoor[half=top,facing=north,open=false]");
                    b.set(x, Y - 1, z, Material.AIR);
                }
            }
        }
    }

    /** A painted guide line (yellow, one block wide) from (x0, z0) to a station's pad, L-shaped. */
    private static void line(Builder b, int x0, int z0, int x1, int z1) {
        for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++) {
            if (b.type(x, Y, z0) != Material.POLISHED_ANDESITE) {
                b.set(x, Y, z0, Material.YELLOW_CONCRETE);
            }
        }
        for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) {
            if (b.type(x1, Y, z) != Material.POLISHED_ANDESITE) {
                b.set(x1, Y, z, Material.YELLOW_CONCRETE);
            }
        }
    }

    private static void walls(Builder b) {
        for (int y = Y + 1; y <= Y + SPRING; y++) {
            for (int z = -HZ; z <= HZ; z++) {
                b.set(-HX, y, z, sideWall(z, y));
                b.set(HX, y, z, sideWall(z, y));
            }
        }
        // Pilasters standing a block proud of the side walls every six, with a sconce on each.
        for (int z = -HZ + 2; z <= HZ - 2; z += 6) {
            for (int y = Y + 1; y <= Y + SPRING - 1; y++) {
                b.set(-HX + 1, y, z, DARK);
                b.set(HX - 1, y, z, DARK);
            }
            b.stairs(-HX + 1, Y + SPRING, z, "polished_deepslate_stairs", BlockFace.WEST, true);
            b.stairs(HX - 1, Y + SPRING, z, "polished_deepslate_stairs", BlockFace.EAST, true);
        }
        // The end walls rise to the vault: a dark plinth, light panels, a band of windows.
        for (int x = -HX; x <= HX; x++) {
            int top = roof(x) - 1;
            for (int y = Y + 1; y <= top; y++) {
                b.set(x, y, -HZ, endWall(x, y));
                b.set(x, y, HZ, endWall(x, y));
            }
        }
    }

    private static String sideWall(int z, int y) {
        int level = y - Y;
        if (level <= 2) {
            return "polished_blackstone_bricks";
        }
        boolean pier = Math.floorMod(z + HZ - 2, 6) == 0;
        if (level >= 7 && level <= 9 && !pier) {
            return "light_gray_stained_glass_pane";
        }
        if (level == 6 || level == 10 || level == SPRING) {
            return "gray_concrete";
        }
        return pier ? DARK : "light_gray_concrete";
    }

    private static String endWall(int x, int y) {
        int level = y - Y;
        if (level <= 2) {
            return "polished_blackstone_bricks";
        }
        boolean pier = Math.floorMod(x, 6) == 0;
        if (level >= 13 && level <= 15 && !pier) {
            return "light_gray_stained_glass_pane";
        }
        return pier ? DARK : level == 12 || level == 16 ? "gray_concrete" : "light_gray_concrete";
    }

    /**
     * The barrel vault: copper over the hall from wall to wall, the steps between columns of
     * different heights softened with copper stairs, three skylight strips along it, and dark ribs
     * under it every six blocks resting on the pilasters.
     */
    private static void vault(Builder b) {
        for (int x = -HX; x <= HX; x++) {
            int top = roof(x);
            int outer = x == 0 ? top : roof(x + Integer.signum(x));
            int low = Math.abs(x) == HX ? top : Math.min(top, outer + 1);
            boolean light = Math.abs(x) <= 1 || Math.abs(Math.abs(x) - 12) <= 0;
            for (int z = -HZ - 1; z <= HZ + 1; z++) {
                boolean window = light && Math.abs(z) < HZ - 1 && Math.floorMod(z + 3, 6) >= 1 && Math.floorMod(z + 3, 6) <= 4;
                for (int y = low; y <= top; y++) {
                    b.set(x, y, z, window && y == top ? "glass" : ROOF);
                }
                // The step down to the next column out, softened.
                if (x != 0 && Math.abs(x) < HX && outer < top) {
                    b.stairs(x + Integer.signum(x), outer + 1, z, ROOF + "_stairs", x > 0 ? BlockFace.WEST : BlockFace.EAST, false);
                }
            }
            // Ribs under the roof every six blocks, over the pilasters.
            for (int z = -HZ + 2; z <= HZ - 2; z += 6) {
                b.set(x, low - 1, z, STEEL);
            }
        }
        // Eaves along the long walls and a ridge cap.
        for (int z = -HZ - 1; z <= HZ + 1; z++) {
            b.stairs(-HX - 1, roof(-HX), z, ROOF + "_stairs", BlockFace.EAST, false);
            b.stairs(HX + 1, roof(HX), z, ROOF + "_stairs", BlockFace.WEST, false);
        }
    }

    /** The hangar door: tall panels with seams and a few windows, in a frame of yellow and black stripes. */
    private static void hangarDoor(Builder b) {
        int z = HZ;
        for (int x = -14; x <= 14; x++) {
            for (int y = Y + 1; y <= Y + 13; y++) {
                String m;
                if (Math.abs(x) == 14 || y == Y + 13) {
                    m = Math.floorMod(x + y, 2) == 0 ? "yellow_concrete" : "black_concrete";
                } else if (y == Y + 9 && Math.floorMod(x, 3) != 0) {
                    m = "light_gray_stained_glass";
                } else if (Math.floorMod(x, 7) == 0) {
                    m = "gray_concrete";
                } else {
                    m = Math.floorMod(y - Y, 3) == 0 ? "iron_block" : "light_gray_concrete";
                }
                b.set(x, y, z, m);
            }
            // The door's track on the floor.
            b.set(x, Y, z - 1, Math.floorMod(x, 2) == 0 ? Material.YELLOW_CONCRETE : Material.BLACK_CONCRETE);
        }
        // Bump stops either side of it.
        for (int x : new int[]{-15, 15}) {
            b.set(x, Y + 1, z - 1, "polished_blackstone_wall");
            b.set(x, Y + 2, z - 1, "polished_blackstone_wall");
        }
        // The spawn pad in front of it.
        for (int x = -2; x <= 2; x++) {
            for (int dz = 16; dz <= 20; dz++) {
                boolean rim = Math.abs(x) == 2 || dz == 16 || dz == 20;
                b.set(x, Y, dz, rim ? Material.YELLOW_CONCRETE : Material.POLISHED_ANDESITE);
            }
        }
    }

    /** The command wall: a big map screen framed in steel with a strip light, and consoles under it. */
    private static void commandWall(Builder b) {
        int z = -HZ + 1;
        for (int x = -11; x <= 11; x++) {
            for (int y = Y + 3; y <= Y + 10; y++) {
                boolean frame = Math.abs(x) == 11 || y == Y + 3 || y == Y + 10;
                b.set(x, y, z, frame ? STEEL : screen(x, y));
            }
            b.set(x, Y + 11, z, Material.SEA_LANTERN);
        }
        // Two status panels either side.
        for (int side : new int[]{-1, 1}) {
            for (int x = 14; x <= 19; x++) {
                for (int y = Y + 4; y <= Y + 8; y++) {
                    boolean frame = x == 14 || x == 19 || y == Y + 4 || y == Y + 8;
                    String m = frame ? STEEL : (y - Y) % 2 == 0 ? (side < 0 ? "lime_concrete" : "orange_concrete") : "black_concrete";
                    if (!frame && (y - Y) % 2 == 0 && x > 14 + (x * 7 + y) % 4) {
                        m = "black_concrete";
                    }
                    b.set(side * x, y, z, m);
                }
            }
        }
        // Consoles: desks of upside-down stairs with screens, chairs.
        for (int x = -9; x <= 9; x++) {
            if (Math.abs(x) <= 1) {
                continue;
            }
            b.stairs(x, Y + 1, z + 2, "polished_deepslate_stairs", BlockFace.NORTH, true);
            b.set(x, Y + 2, z + 2, x % 2 == 0 ? "black_stained_glass_pane" : "gray_stained_glass_pane");
            if (x % 3 == 0) {
                b.stairs(x, Y + 1, z + 4, "dark_oak_stairs", BlockFace.SOUTH, false);
            }
        }
    }

    /** One block of the map screen: dark sea, two coasts and roads, a few objectives in red. */
    private static String screen(int x, int y) {
        int u = x + 11;
        int v = y - Y - 3;
        double coast = 3 + 1.6 * Math.sin(u * 0.45);
        if (v < coast - 0.5) {
            return (u + v) % 5 == 0 ? "light_blue_concrete" : "blue_concrete";
        }
        if ((u == 6 || u == 15) && v >= 2 || v == 5 && u > 3) {
            return "white_concrete";
        }
        if ((u * 3 + v * 7) % 17 == 0) {
            return "red_concrete";
        }
        return (u + v) % 3 == 0 ? "lime_concrete" : "green_concrete";
    }

    /** Galleries along both long walls at the windows' height, stairs up at their south ends. */
    private static void mezzanines(Builder b) {
        int deck = Y + 6;
        for (int side : new int[]{-1, 1}) {
            int wall = side * HX;
            for (int z = -16; z <= 16; z++) {
                for (int i = 1; i <= 3; i++) {
                    if (b.type(wall - side * i, deck, z) != Material.POLISHED_DEEPSLATE) { // the pilasters run through
                        b.slab(wall - side * i, deck, z, "polished_andesite_slab", Builder.Half.TOP);
                    }
                }
                b.set(wall - side * 4, deck, z, STEEL);
                b.set(wall - side * 4, deck + 1, z, "iron_bars");
            }
            for (int z = -16; z <= 16; z += 4) {
                for (int y = Y + 1; y < deck; y++) {
                    b.set(wall - side * 4, y, z, "polished_blackstone_wall");
                }
            }
            for (int x = wall - side * 4; x != wall; x += side) {
                b.set(x, deck + 1, -16, "iron_bars");
            }
            // The stair: its foot out in the hall and climbing towards the wall (it used to run along
            // the wall into the south wall, so its foot was boxed in), two wide at z 20-21, onto a
            // landing at deck height that joins the gallery's south end. Solid underneath, a rail on
            // the hall side once it is a step high.
            for (int i = 0; i <= 5; i++) {
                int x = wall - side * (9 - i);
                for (int z = 20; z <= 21; z++) {
                    b.stairs(x, Y + 1 + i, z, "polished_andesite_stairs", side < 0 ? BlockFace.WEST : BlockFace.EAST, false);
                    if (i > 0) {
                        b.fill(x, Y + 1, z, x, Y + i, z, "polished_andesite");
                    }
                }
                if (i >= 1) {
                    b.fill(x, Y + 1, 19, x, Y + i, 19, "polished_andesite");
                    b.set(x, Y + 1 + i, 19, "iron_bars");
                }
            }
            for (int z = 17; z <= 22; z++) {
                for (int i = 1; i <= 3; i++) {
                    if (b.type(wall - side * i, deck, z) != Material.POLISHED_DEEPSLATE) { // the pilasters run through
                        b.slab(wall - side * i, deck, z, "polished_andesite_slab", Builder.Half.TOP);
                    }
                }
                if (z != 20 && z != 21) {
                    b.set(wall - side * 4, deck, z, STEEL);
                    b.set(wall - side * 4, deck + 1, z, "iron_bars");
                }
            }
            for (int y = Y + 1; y < deck; y++) {
                b.set(wall - side * 3, y, 17, "polished_blackstone_wall");
            }
            // Crates and a lookout's chair up there.
            for (int z = -14; z <= 14; z += 7) {
                b.set(wall - side, deck + 1, z, "barrel[facing=up]");
                b.set(wall - side, deck + 1, z + 1, "spruce_planks");
                b.slab(wall - side, deck + 2, z + 1, "spruce_slab", Builder.Half.BOTTOM);
            }
        }
    }

    /** The briefing table in the middle: a lit map table in a steel frame, stools around it. */
    private static void briefingTable(Builder b) {
        int x0 = -4;
        int x1 = 4;
        int z0 = -5;
        int z1 = 1;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                boolean rim = x == x0 || x == x1 || z == z0 || z == z1;
                if (rim) {
                    BlockFace out = x == x0 ? BlockFace.EAST : x == x1 ? BlockFace.WEST : z == z0 ? BlockFace.SOUTH : BlockFace.NORTH;
                    b.stairs(x, Y + 1, z, "polished_blackstone_brick_stairs", out, true);
                } else {
                    b.set(x, Y, z, Material.SEA_LANTERN);
                    b.set(x, Y + 1, z, (x + z) % 3 == 0 ? "cyan_stained_glass" : "light_blue_stained_glass");
                }
            }
        }
        for (int[] c : new int[][]{{x0 + 1, z0 + 1}, {x1 - 1, z0 + 1}, {x0 + 1, z1 - 1}, {x1 - 1, z1 - 1}}) {
            b.set(c[0], Y + 2, c[1], "end_rod[facing=up]");
        }
        for (int x = x0 + 1; x < x1; x += 2) {
            b.stairs(x, Y + 1, z1 + 2, "dark_oak_stairs", BlockFace.SOUTH, false);
        }
        for (int z = z0 + 1; z < z1; z += 2) {
            b.stairs(x0 - 2, Y + 1, z, "dark_oak_stairs", BlockFace.WEST, false);
            b.stairs(x1 + 2, Y + 1, z, "dark_oak_stairs", BlockFace.EAST, false);
        }
    }

    // ------------------------------------------------------------------ stations

    /**
     * A station's booth around its pedestal (a lodestone over a lamp, where the station's icon and
     * label float): a pad in the floor with corners in the accent colour, and behind the pedestal a
     * panel of steel posts, an accent face and a light strip, capped with slabs.
     */
    private static void booth(Builder b, int x, int z, BlockFace face, String accent, boolean panel) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                boolean corner = dx != 0 && dz != 0;
                b.set(x + dx, Y, z + dz, corner ? accent + "_concrete" : "polished_andesite");
            }
        }
        b.set(x, Y, z, Material.SEA_LANTERN);
        b.set(x, Y + 1, z, Material.LODESTONE);
        if (!panel) {
            return;
        }
        BlockFace back = face.getOppositeFace();
        int bx = x + back.getModX() * 2;
        int bz = z + back.getModZ() * 2;
        int px = face.getModZ() != 0 ? 1 : 0; // along the panel
        int pz = face.getModX() != 0 ? 1 : 0;
        for (int k = -1; k <= 1; k++) {
            int cx = bx + px * k;
            int cz = bz + pz * k;
            for (int y = Y + 1; y <= Y + 4; y++) {
                String m;
                if (k != 0) {
                    m = "polished_blackstone_wall";
                } else if (y == Y + 1) {
                    m = STEEL;
                } else if (y == Y + 4) {
                    m = "sea_lantern";
                } else {
                    m = accent + "_concrete";
                }
                b.set(cx, y, cz, m);
            }
            b.slab(cx, Y + 5, cz, "polished_blackstone_slab", Builder.Half.BOTTOM);
        }
    }

    private static void stash(Builder b) {
        // Shelving racks along the west wall: posts, plank shelves, crates and barrels on them.
        for (int z : new int[]{-14, -8, -4}) {
            for (int x = -22; x <= -17; x++) {
                boolean post = x == -22 || x == -17;
                b.set(x, Y + 1, z, post ? "stripped_spruce_log" : (x + z) % 2 == 0 ? "barrel[facing=up]" : "spruce_planks");
                b.set(x, Y + 2, z, post ? "stripped_spruce_log" : "spruce_slab[type=top]");
                b.set(x, Y + 3, z, post ? "stripped_spruce_log" : (x + z) % 3 == 0 ? "barrel[facing=north]" : "air");
                b.set(x, Y + 4, z, "spruce_slab[type=bottom]");
            }
        }
        // A pallet with wrapped crates, the crates on the floor beside it (wool on a bottom slab hung
        // half a block in the air).
        b.fill(-10, Y + 1, -15, -10, Y + 1, -14, "spruce_slab[type=bottom]");
        b.fill(-12, Y + 1, -15, -11, Y + 1, -14, "white_wool");
    }

    private static void trader(Builder b) {
        // A counter beside the booth and a weapon wall behind (the guns on it are item displays).
        for (int z = -3; z <= 5; z++) {
            if (Math.abs(z - 1) <= 1) {
                continue;
            }
            b.stairs(-20, Y + 1, z, "dark_oak_stairs", BlockFace.WEST, true);
        }
        for (int z = -3; z <= 5; z++) {
            for (int y = Y + 1; y <= Y + 5; y++) {
                b.set(-22, y, z, y == Y + 5 ? "dark_oak_slab[type=bottom]" : "dark_oak_planks");
            }
        }
        b.lantern(-21, Y + 5, -3, true);
        b.lantern(-21, Y + 5, 5, true);
        b.set(-21, Y + 6, -3, "dark_oak_planks");
        b.set(-21, Y + 6, 5, "dark_oak_planks");
    }

    private static void market(Builder b) {
        // Three trading terminals: a screen on a post, ticker lines in green and red.
        for (int z : new int[]{8, 11, 14}) {
            b.set(-20, Y + 1, z, "polished_blackstone_wall");
            b.set(-20, Y + 2, z, STEEL);
            b.set(-20, Y + 3, z, (z % 2 == 0) ? "lime_stained_glass" : "red_stained_glass");
            b.set(-21, Y + 3, z, "black_concrete");
            b.stairs(-19, Y + 1, z, "polished_deepslate_stairs", BlockFace.EAST, true);
        }
        // A ticker board over them.
        for (int z = 6; z <= 16; z++) {
            b.set(-23, Y + 5, z, z % 3 == 0 ? "lime_concrete" : z % 3 == 1 ? "black_concrete" : "red_concrete");
            b.set(-23, Y + 4, z, STEEL);
        }
    }

    private static void escort(Builder b) {
        // The comms desk: a radio and a mast, a map board on the wall.
        b.stairs(18, Y + 1, -11, "polished_deepslate_stairs", BlockFace.EAST, true);
        b.stairs(18, Y + 1, -10, "polished_deepslate_stairs", BlockFace.EAST, true);
        b.stairs(18, Y + 1, -9, "polished_deepslate_stairs", BlockFace.EAST, true);
        b.set(18, Y + 2, -11, "note_block");
        b.set(18, Y + 2, -9, "lightning_rod[facing=up]");
        for (int y = Y + 1; y <= Y + 7; y++) {
            b.set(21, y, -15, "iron_bars");
        }
        b.set(21, Y + 8, -15, "lightning_rod[facing=up]");
        for (int z = -14; z <= -4; z++) {
            for (int y = Y + 2; y <= Y + 4; y++) {
                boolean frame = z == -14 || z == -4 || y == Y + 2 || y == Y + 4;
                b.set(HX - 2, y, z, frame ? "dark_oak_planks" : (z + y) % 4 == 0 ? "red_wool" : "white_wool");
            }
        }
    }

    private static void operators(Builder b) {
        // A row of lockers along the east wall and a bench in front of them.
        for (int z = -3; z <= 5; z++) {
            if (z == 1) {
                continue;
            }
            b.set(HX - 3, Y + 1, z, "gray_concrete");
            b.set(HX - 3, Y + 2, z, "iron_trapdoor[half=bottom,facing=west,open=true]");
            b.set(HX - 2, Y + 2, z, "light_gray_concrete");
            b.set(HX - 3, Y + 3, z, "iron_trapdoor[half=top,facing=west,open=true]");
            b.set(HX - 2, Y + 3, z, "light_gray_concrete");
            b.set(HX - 3, Y + 4, z, "gray_concrete");
            b.set(HX - 2, Y + 1, z, "gray_concrete");
        }
        for (int z = -2; z <= 4; z++) {
            if (z != 1) {
                b.slab(20, Y + 1, z, "spruce_slab", Builder.Half.BOTTOM);
            }
        }
    }

    private static void collection(Builder b) {
        // Display pedestals (the collectibles on them are item displays) behind glass rails.
        for (int z : new int[]{8, 11, 14}) {
            for (int x : new int[]{18, 21}) {
                b.set(x, Y + 1, z, "polished_deepslate");
                b.slab(x, Y + 2, z, "polished_deepslate_slab", Builder.Half.BOTTOM);
                b.set(x - 1, Y + 1, z, "polished_blackstone_wall");
            }
        }
        for (int z = 6; z <= 16; z++) {
            b.set(23, Y + 5, z, "gold_block");
        }
    }

    /** The ranking podium behind the rank station: first in the middle on gold, second on iron, third on copper. */
    private static void podium(Builder b) {
        int[] s = LobbyService.STATIONS_XZ[7];
        int z = s[1] + 3;
        b.fill(s[0] - 1, Y + 1, z, s[0] + 1, Y + 1, z + 1, "polished_deepslate");
        b.set(s[0], Y + 2, z, "gold_block");
        b.set(s[0], Y + 2, z + 1, "gold_block");
        b.slab(s[0] - 1, Y + 2, z, "cut_copper_slab", Builder.Half.BOTTOM);
        b.slab(s[0] + 1, Y + 2, z, "smooth_stone_slab", Builder.Half.BOTTOM);
        b.set(s[0] - 1, Y + 2, z + 1, "cut_copper");
        b.set(s[0] + 1, Y + 2, z + 1, "iron_block");
        b.set(s[0], Y + 3, z + 1, "polished_blackstone_wall");
        b.set(s[0], Y + 4, z + 1, "polished_blackstone_wall");
    }

    /** The range entrance: a gun cage east of the table, sandbags, a target poster. */
    private static void rangeGate(Builder b) {
        int x = (int) Math.floor(LobbyService.RACK_X);
        int z = (int) Math.floor(LobbyService.RACK_Z);
        for (int dz = -3; dz <= 3; dz++) {
            for (int y = Y + 1; y <= Y + 4; y++) {
                if (Math.abs(dz) == 3 || y == Y + 4) {
                    b.set(x + 4, y, z + dz, "iron_bars");
                }
            }
            b.set(x + 4, Y + 5, z + dz, "polished_blackstone_slab[type=bottom]");
        }
        for (int dz = -2; dz <= 2; dz++) {
            for (int y = Y + 1; y <= Y + 3; y++) {
                b.set(x + 5, y, z + dz, (Math.abs(dz) + y) % 2 == 0 ? "white_concrete" : "red_concrete");
            }
        }
        b.set(x + 5, Y + 2, z, "black_concrete");
        for (int dz : new int[]{-3, 3}) {
            b.set(x + 1, Y + 1, z + dz, "packed_mud");
            b.slab(x + 1, Y + 2, z + dz, "mud_brick_slab", Builder.Half.BOTTOM);
            b.set(x + 2, Y + 1, z + dz, "packed_mud");
        }
    }

    // ------------------------------------------------------------------ props and lights

    private static void props(Builder b) {
        // A light utility vehicle parked by the door.
        int x = -10;
        int z = 15;
        b.fill(x, Y + 1, z, x + 2, Y + 1, z + 4, "green_terracotta");
        b.fill(x, Y + 2, z + 2, x + 2, Y + 2, z + 4, "green_terracotta");
        b.fill(x, Y + 2, z + 1, x + 2, Y + 2, z + 1, "glass_pane");
        b.slab(x, Y + 3, z + 2, "dark_oak_slab", Builder.Half.BOTTOM);
        b.slab(x + 2, Y + 3, z + 2, "dark_oak_slab", Builder.Half.BOTTOM);
        for (int[] w : new int[][]{{x - 1, z}, {x + 3, z}, {x - 1, z + 4}, {x + 3, z + 4}}) {
            b.set(w[0], Y + 1, w[1], "black_concrete");
        }
        // Fuel drums and supply crates in the corners.
        for (int[] d : new int[][]{{-13, 21}, {-12, 21}, {-13, 20}, {13, 21}, {12, 21}, {13, 20}}) {
            b.set(d[0], Y + 1, d[1], Math.floorMod(d[0] + d[1], 2) == 0 ? "red_terracotta" : "blue_terracotta");
            b.slab(d[0], Y + 2, d[1], "smooth_stone_slab", Builder.Half.BOTTOM);
        }
        for (int[] c : new int[][]{{-24, -20}, {-23, -20}, {-24, -19}, {24, -20}, {23, -20}}) {
            b.set(c[0], Y + 1, c[1], "spruce_planks");
            b.set(c[0], Y + 2, c[1], c[0] < 0 ? "barrel[facing=up]" : "spruce_planks");
        }
    }

    /** Lanterns on chains from every rib, and sconces on the pilasters. */
    private static void lights(Builder b) {
        for (int z = -HZ + 2; z <= HZ - 2; z += 6) {
            for (int x : new int[]{-14, -7, 7, 14}) {
                int under = roof(x) - 2;
                if (under - (Y + 9) >= 1) {
                    b.hangingLantern(x, Y + 9, z, under - (Y + 9), false);
                }
            }
            if (z <= 16) {
                // Not over the gallery stairs at the south end.
                b.lantern(-HX + 2, Y + 5, z, false);
                b.lantern(HX - 2, Y + 5, z, false);
                b.set(-HX + 2, Y + 4, z, "polished_blackstone_wall");
                b.set(HX - 2, Y + 4, z, "polished_blackstone_wall");
            }
        }
    }
}
