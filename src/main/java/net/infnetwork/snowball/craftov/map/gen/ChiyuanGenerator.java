package net.infnetwork.snowball.craftov.map.gen;

import net.infnetwork.snowball.craftov.map.ExtractType;
import net.infnetwork.snowball.craftov.map.MapDef;
import net.infnetwork.snowball.craftov.map.Pos;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;

import java.util.List;

/**
 * Builds the original "赤渊地热站 / Chiyuan Geothermal Station", the hard map: played at 机密 and
 * 绝密 only, its soldiers one gear level up, more of them than on 锈港, two bosses with guards.
 *
 * <p>A power station built in a volcanic caldera at dusk. Cliffs of basalt and tuff ring the map;
 * a lava rift crosses it from cliff to cliff, so the two northern spawns must cross one of three
 * bridges (road, pipe and catwalk) to reach the south. North of the rift: the rail depot and its
 * tunnel out, the workers' camp and two cooling towers (a sniper on the big one's rim). South: the
 * four-storey control spire on its plaza (the overseer and his guards in the control room, a
 * keycard archive on the top floor, the landing pad on the roof, and under it the deep vault behind
 * a keycard door, a lava pocket glowing through a bulletproof window, its warden there half the
 * time), the turbine hall with its locked control booth, the pump house over a settling basin, the
 * substation with the lever for the drain, the logistics depot with its locked dispatch office and
 * the slag yard with its heaps, conveyor and supply drop.
 *
 * <p>Seven exits of all six kinds: the north tunnel (always), the slag yard gate (always, half of
 * the raids), the west cable car (timed), the cargo pod (paid), the east drain (lever at the
 * substation), the vent shaft (no backpacks) and the spire's landing pad (two at most).
 *
 * <p>Design notes (the EasyBuildAi way of planning a build): every building is first a mass with a
 * plinth, a body and a crown; each has a palette of a main, a secondary and an accent material and
 * a trim; then the detail layers: pilasters and window bands, cornices of upside-down stairs, slab
 * and stair roofs, and the interior furnished for what the room is for. Fluids are placed still
 * ({@link Builder#lava}, {@link Builder#water}) and kept away from each other and from glass that a
 * round could break: the vault's lava window is tinted glass, which stops rounds.
 */
public final class ChiyuanGenerator implements MapGenerator {

    public static final String ID = "chiyuan";
    static final int S = 184;
    static final int G = 64;
    /** The width of the cliff band around the map. */
    private static final int EDGE = 9;

    private final Builder b;
    private final Blueprint bp = new Blueprint();

    /** A building's palette: plinth, main and secondary wall, trim, floor, roof stairs and slab, glass, door wood. */
    private record Style(String base, String wall, String rib, String trim, String floor, String roofStairs, String roofSlab,
                         String glass, String wood) {
    }

    private static final Style DORM = new Style("stone_bricks", "white_terracotta", "light_gray_terracotta", "spruce_planks",
            "spruce_planks", "deepslate_tile_stairs", "deepslate_tile_slab", "glass_pane", "spruce");
    private static final Style CANTEEN = new Style("stone_bricks", "bricks", "stone_bricks", "polished_andesite",
            "polished_andesite", "dark_oak_stairs", "dark_oak_slab", "glass_pane", "dark_oak");
    private static final Style DEPOT = new Style("stone_bricks", "red_terracotta", "brown_terracotta", "polished_andesite",
            "smooth_stone", "cobbled_deepslate_stairs", "cobbled_deepslate_slab", "gray_stained_glass_pane", "spruce");
    private static final Style HUT = new Style("polished_andesite", "light_gray_concrete", "gray_concrete", "yellow_terracotta",
            "smooth_stone", "polished_deepslate_stairs", "polished_deepslate_slab", "glass_pane", "spruce");

    public ChiyuanGenerator(World world) {
        this.b = new Builder(world, 0xC41E3AL);
    }

    @Override
    public MapDef generate() {
        terrain();
        roads();
        rift();
        railDepot();
        camp();
        coolingTowers();
        spirePlaza();
        spire();
        vault();
        turbineHall();
        pumpHouse();
        substation();
        logistics();
        slagYard();
        exits();
        props();
        spawns();
        b.connect();
        return new MapDef(ID, "赤渊地热站",
                "建在火山口里的地热电站，熔岩裂谷把它劈成两半。只开放机密和绝密：敌兵更多、装备更好，主控塔和地下金库有首领坐镇。",
                "craftov_tpl_" + ID, 25 * 60, new Pos(92, G + 70, 96, 0),
                List.copyOf(bp.spawns), List.copyOf(bp.extracts), List.copyOf(bp.containers), List.copyOf(bp.ai),
                List.copyOf(bp.bosses), List.copyOf(bp.doors), List.copyOf(bp.switches), 0, 0, S - 1, S - 1, "dusk", false, true,
                List.of("CONFIDENTIAL", "SECRET"), 1);
    }

    @Override
    public long blocksPlaced() {
        return b.placed();
    }

    // ------------------------------------------------------------------ terrain

    /** Distance to the nearest map edge (negative outside the map). */
    private static int edge(int x, int z) {
        return Math.min(Math.min(x, z), Math.min(S - 1 - x, S - 1 - z));
    }

    /**
     * Where an exit is cut through the cliffs: those columns stay at ground level. The tunnel, the
     * drain and the vent are bored into the rock instead, so they are not cut.
     */
    private static boolean cut(int x, int z) {
        return x >= 85 && x <= 98 && z > S - 1 - EDGE - 2     // slag yard gate
                || z >= 101 && z <= 117 && x < EDGE + 2;      // cable car station
    }

    /**
     * Height of the caldera's rim above the ground at (x, z): 0 inside, rising in an S-curve to a
     * crest three blocks past the map's edge (about 15) and falling away beyond it, roughened by noise.
     */
    private static int cliff(int x, int z) {
        int d = edge(x, z);
        if (d >= EDGE || cut(x, z) && d >= 0) {
            return 0;
        }
        double t = (EDGE - d) / (double) EDGE;
        double n = Math.sin(x * 0.23) * 1.4 + Math.cos(z * 0.19) * 1.4 + Math.sin((x + z) * 0.08) * 1.8;
        double h;
        if (d >= -3) {
            double u = Math.min(1, (EDGE - d) / (double) (EDGE + 3));
            h = 15 * u * u * (3 - 2 * u);
        } else {
            h = 15 - (-3 - d) * 1.2;
        }
        return (int) Math.max(1, Math.min(20, Math.round(h + n * Math.min(1, t))));
    }

    /** The rock of the rim at height y: wavy bands of tuff, basalt, blackstone and deepslate. */
    private static Material stratum(int x, int y, int z) {
        double wobble = Math.sin(x * 0.31 + z * 0.17) * 1.5 + Math.cos(z * 0.23 - x * 0.11);
        Material[] strata = {Material.TUFF, Material.BASALT, Material.BLACKSTONE, Material.SMOOTH_BASALT, Material.DEEPSLATE,
                Material.BASALT, Material.TUFF, Material.COBBLED_DEEPSLATE};
        return strata[Math.floorMod((int) Math.floor((y + wobble) / 2.0), strata.length)];
    }

    private static double riftCenter(int x) {
        return 53.5 + 3.2 * Math.sin(x * 0.055) + 1.4 * Math.sin(x * 0.17 + 1.3);
    }

    private static double riftHalf(int x) {
        return 2.6 + 1.0 * Math.sin(x * 0.09 + 2.1);
    }

    /** 0 inside the rift, 1 on its banks, else -1. */
    private static int rift(int x, int z) {
        double d = Math.abs(z - riftCenter(x)) - riftHalf(x);
        return d <= 0 ? 0 : d <= 1.6 ? 1 : -1;
    }

    private void terrain() {
        Material[] ash = {Material.TUFF, Material.ANDESITE, Material.COARSE_DIRT, Material.TUFF, Material.GRAVEL, Material.PACKED_MUD,
                Material.ANDESITE};
        Material[] rock = {Material.BASALT, Material.BLACKSTONE, Material.TUFF, Material.SMOOTH_BASALT, Material.DEEPSLATE};
        for (int x = -14; x < S + 14; x++) {
            for (int z = -14; z < S + 14; z++) {
                b.fill(x, G - 7, z, x, G - 5, z, Material.DEEPSLATE);
                b.fill(x, G - 4, z, x, G - 1, z, Material.STONE);
                // Patches of ash rather than confetti: the noise picks the material, a little jitter frays the edges.
                double n = Math.sin(x * 0.13) + Math.cos(z * 0.11) + Math.sin((x - z) * 0.07) + b.random().nextDouble() * 0.7;
                Material top = n > 1.9 ? Material.BASALT : n > 0.9 ? Material.TUFF : n > -0.3 ? Material.ANDESITE
                        : n > -1.2 ? (b.chance(0.5) ? Material.GRAVEL : Material.TUFF) : n > -1.9 ? Material.COARSE_DIRT : ash[5];
                if (rift(x, z) >= 0 || Math.abs(z - riftCenter(x)) - riftHalf(x) < 4 && b.chance(0.5)) {
                    top = b.chance(0.25) ? Material.MAGMA_BLOCK : b.chance(0.5) ? Material.BLACKSTONE : Material.BASALT;
                }
                b.set(x, G, z, top);
                int h = cliff(x, z);
                for (int y = 1; y <= h; y++) {
                    Material m = y < h ? stratum(x, y, z)
                            : b.chance(0.45) ? Material.COARSE_DIRT : b.chance(0.5) ? Material.TUFF : rock[b.random().nextInt(rock.length)];
                    b.set(x, G + y, z, m);
                }
                if (h == 0 && top == Material.COARSE_DIRT && b.chance(0.05)) {
                    b.set(x, G + 1, z, Material.DEAD_BUSH);
                }
            }
        }
        // Soften the rim's steps: a stair on every lower neighbour of a rock column, climbing towards it.
        String[] steps = {"tuff_stairs", "blackstone_stairs", "cobbled_deepslate_stairs", "tuff_stairs"};
        BlockFace[] sides = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};
        for (int x = -13; x < S + 13; x++) {
            for (int z = -13; z < S + 13; z++) {
                int h = cliff(x, z);
                if (h == 0 || rift(x, z) >= 0) {
                    continue;
                }
                for (BlockFace side : sides) {
                    int nx = x + side.getModX();
                    int nz = z + side.getModZ();
                    int hn = cliff(nx, nz);
                    if (hn < h && rift(nx, nz) < 0 && b.type(nx, G + hn + 1, nz) == Material.AIR) {
                        b.stairs(nx, G + hn + 1, nz, steps[Math.floorMod(nx * 3 + nz, steps.length)], side.getOppositeFace(), false);
                    }
                }
            }
        }
        // Invisible walls at the map's edge, as on the other maps.
        for (int i = -1; i <= S; i++) {
            for (int y = G + 1; y <= G + 44; y++) {
                b.set(i, y, -1, Material.BARRIER);
                b.set(i, y, S, Material.BARRIER);
                b.set(-1, y, i, Material.BARRIER);
                b.set(S, y, i, Material.BARRIER);
            }
        }
    }

    // ------------------------------------------------------------------ roads

    private void roads() {
        // The bank road along the south of the rift, the north road, the main road to the spire and
        // on south to the slag gate, and the depot road in the south.
        road(14, 64, 170, 69, true);
        road(14, 38, 170, 42, true);
        road(88, 42, 95, 76, false);
        road(88, 116, 95, S - 2, false);
        road(14, 122, 170, 127, true);
        road(60, 69, 66, 122, false);
        road(116, 69, 122, 122, false);
        for (int x = 18; x <= 168; x += 16) {
            lamp(x, 63, BlockFace.SOUTH);
            lamp(x + 8, 70, BlockFace.NORTH);
            lamp(x, 43, BlockFace.NORTH);
            lamp(x + 8, 128, BlockFace.NORTH);
        }
        for (int z = 136; z <= 176; z += 14) {
            lamp(87, z, BlockFace.EAST);
            lamp(96, z, BlockFace.WEST);
        }
    }

    private static boolean paved(Material m) {
        return m == Material.GRAY_CONCRETE || m == Material.YELLOW_CONCRETE || m == Material.POLISHED_ANDESITE
                || m == Material.CRACKED_STONE_BRICKS;
    }

    /** A road from (x1, z1) to (x2, z2), the centre line dashed along its length. */
    private void road(int x1, int z1, int x2, int z2, boolean alongX) {
        for (int x = x1; x <= x2; x++) {
            for (int z = z1; z <= z2; z++) {
                if (cliff(x, z) > 0 || rift(x, z) == 0) {
                    continue;
                }
                boolean centre = alongX ? z == (z1 + z2) / 2 && Math.floorMod(x, 4) < 2 : x == (x1 + x2) / 2 && Math.floorMod(z, 4) < 2;
                boolean kerb = alongX ? z == z1 || z == z2 : x == x1 || x == x2;
                Material m = centre ? Material.YELLOW_CONCRETE : kerb ? Material.POLISHED_ANDESITE
                        : b.chance(0.06) ? Material.ANDESITE : b.chance(0.04) ? Material.CRACKED_STONE_BRICKS : Material.GRAY_CONCRETE;
                b.set(x, G, z, m);
                if (b.type(x, G + 1, z) == Material.DEAD_BUSH) {
                    b.set(x, G + 1, z, Material.AIR);
                }
            }
        }
    }

    /** A street light: a post, an arm towards {@code arm} and a lantern under it. */
    private void lamp(int x, int z, BlockFace arm) {
        if (b.type(x, G + 1, z) != Material.AIR || cliff(x, z) > 0 || rift(x, z) >= 0 || paved(b.type(x, G, z))) {
            return;
        }
        for (int y = 1; y <= 5; y++) {
            b.set(x, G + y, z, "polished_blackstone_wall");
        }
        b.set(x, G + 6, z, "polished_blackstone_slab[type=bottom]");
        int ax = x + arm.getModX();
        int az = z + arm.getModZ();
        b.set(ax, G + 6, az, "polished_blackstone_slab[type=bottom]");
        b.lantern(ax, G + 5, az, true);
    }

    // ------------------------------------------------------------------ the rift

    /** Bridges over the rift: x ranges of the road bridge, the pipe bridge and the east catwalk. */
    private static final int[][] BRIDGES = {{88, 95}, {29, 32}, {126, 128}};

    private static boolean onBridge(int x) {
        for (int[] br : BRIDGES) {
            if (x >= br[0] - 1 && x <= br[1] + 1) {
                return true;
            }
        }
        return false;
    }

    private void rift() {
        for (int x = -14; x < S + 14; x++) {
            double c = riftCenter(x);
            double h = riftHalf(x);
            for (int z = (int) Math.floor(c - h - 3); z <= (int) Math.ceil(c + h + 3); z++) {
                int r = rift(x, z);
                int top = G + cliff(x, z);
                if (r == 0) {
                    // Two blocks down to still lava two deep, on a basalt bed.
                    for (int y = G - 1; y <= top; y++) {
                        b.set(x, y, z, Material.AIR);
                    }
                    b.lava(x, G - 3, z, x, G - 2, z);
                    b.set(x, G - 4, z, Material.BASALT);
                } else if (r == 1) {
                    for (int y = G - 4; y < G; y++) {
                        b.set(x, y, z, b.chance(0.3) ? Material.MAGMA_BLOCK : b.chance(0.5) ? Material.BLACKSTONE : Material.BASALT);
                    }
                    if (x >= EDGE && x <= S - 1 - EDGE && !onBridge(x) && top == G) {
                        // A low wall along the banks: cover, and nobody walks into the lava by mistake.
                        b.set(x, G + 1, z, b.chance(0.85) ? "blackstone_wall" : "polished_blackstone_wall");
                    }
                }
            }
            // Steam from vents in the rift's walls: signal campfires on basalt ledges just over the lava.
            if (Math.floorMod(x, 13) == 4 && x > 2 && x < S - 2) {
                int z = (int) Math.round(c + (Math.floorMod(x, 26) == 4 ? -h : h));
                if (rift(x, z) == 0) {
                    b.set(x, G - 2, z, Material.BASALT);
                    b.set(x, G - 1, z, "campfire[lit=true,signal_fire=true,facing=north]");
                }
            }
        }
        roadBridge(BRIDGES[0][0], BRIDGES[0][1]);
        catwalkBridge(BRIDGES[1][0], BRIDGES[1][1], true);
        catwalkBridge(BRIDGES[2][0], BRIDGES[2][1], false);
    }

    /** The z range a bridge at x0..x1 has to span (the rift and both banks). */
    private int[] span(int x0, int x1) {
        int zMin = Integer.MAX_VALUE;
        int zMax = Integer.MIN_VALUE;
        for (int x = x0; x <= x1; x++) {
            double c = riftCenter(x);
            double h = riftHalf(x);
            zMin = Math.min(zMin, (int) Math.floor(c - h - 2));
            zMax = Math.max(zMax, (int) Math.ceil(c + h + 2));
        }
        return new int[]{zMin, zMax};
    }

    private void roadBridge(int x0, int x1) {
        int[] s = span(x0, x1);
        for (int z = s[0]; z <= s[1]; z++) {
            for (int x = x0; x <= x1; x++) {
                b.set(x, G, z, x == (x0 + x1) / 2 && Math.floorMod(z, 4) < 2 ? Material.YELLOW_CONCRETE : Material.GRAY_CONCRETE);
                b.set(x, G - 1, z, Material.POLISHED_DEEPSLATE);
            }
            // Parapets: a wall with bars on it, a post every fourth block.
            for (int x : new int[]{x0 - 1, x1 + 1}) {
                b.set(x, G, z, Material.POLISHED_DEEPSLATE);
                b.set(x, G - 1, z, Material.POLISHED_DEEPSLATE);
                boolean post = Math.floorMod(z, 4) == 0;
                b.set(x, G + 1, z, post ? "polished_blackstone_wall" : "deepslate_brick_wall");
                b.set(x, G + 2, z, post ? "polished_blackstone_wall" : "iron_bars");
            }
        }
        // Piers down into the lava, and lights on the parapet.
        int mid = (s[0] + s[1]) / 2;
        for (int x : new int[]{x0, x1}) {
            b.fill(x, G - 4, mid, x, G - 2, mid + 1, Material.POLISHED_BLACKSTONE_BRICKS);
        }
        b.lantern(x0 - 1, G + 3, s[0] + 1, false);
        b.lantern(x1 + 1, G + 3, s[1] - 1, false);
        // The yellow and black edge where the deck meets the banks.
        for (int x = x0; x <= x1; x++) {
            b.set(x, G, s[0], Math.floorMod(x, 2) == 0 ? Material.YELLOW_CONCRETE : Material.BLACK_CONCRETE);
            b.set(x, G, s[1], Math.floorMod(x, 2) == 0 ? Material.YELLOW_CONCRETE : Material.BLACK_CONCRETE);
        }
    }

    /** A steel catwalk across the rift, with a pipe run beside the west one. */
    private void catwalkBridge(int x0, int x1, boolean pipes) {
        int[] s = span(x0, x1);
        for (int z = s[0]; z <= s[1]; z++) {
            for (int x = x0; x <= x1; x++) {
                b.set(x, G, z, x == x0 || x == x1 ? "smooth_stone" : "waxed_cut_copper");
            }
            b.set(x0 - 1, G, z, "polished_andesite");
            b.set(x1 + 1, G, z, "polished_andesite");
            b.set(x0 - 1, G + 1, z, Math.floorMod(z, 3) == 0 ? "andesite_wall" : "iron_bars");
            b.set(x1 + 1, G + 1, z, Math.floorMod(z, 3) == 0 ? "andesite_wall" : "iron_bars");
        }
        int mid = (s[0] + s[1]) / 2;
        b.fill(x0, G - 4, mid, x0, G - 1, mid, Material.POLISHED_ANDESITE);
        b.fill(x1, G - 4, mid, x1, G - 1, mid, Material.POLISHED_ANDESITE);
        if (pipes) {
            // Two steam mains crossing beside the catwalk, on saddles.
            b.cylinderZ(s[0] - 6, s[1] + 6, x1 + 4, G + 2, 1.6, "light_gray_concrete", false);
            b.cylinderZ(s[0] - 6, s[1] + 6, x1 + 8, G + 2, 1.6, "white_terracotta", false);
            for (int z = s[0] - 6; z <= s[1] + 6; z += 5) {
                b.fill(x1 + 2, G, z, x1 + 10, G, z, Material.POLISHED_BLACKSTONE);
                b.cylinderZ(z, z, x1 + 4, G + 2, 1.9, "polished_blackstone", false);
                b.cylinderZ(z, z, x1 + 8, G + 2, 1.9, "polished_blackstone", false);
            }
        }
    }

    // ------------------------------------------------------------------ buildings

    /**
     * A small building of one or two floors with a stair gable roof running along x: a plinth, walls
     * with corner piers and window bands, a ceiling under the roof, rooms along a corridor or a hall,
     * doors on the long sides, and loot along the walls.
     */
    private void house(String name, int x0, int z0, int x1, int z1, int floors, Style s, String[] loot, int tier, boolean patrol) {
        int top = G + floors * 5;
        b.clear(x0 - 1, G + 1, z0 - 1, x1 + 1, top + 8, z1 + 1);
        for (int x = x0 - 1; x <= x1 + 1; x++) {
            for (int z = z0 - 1; z <= z1 + 1; z++) {
                boolean rim = x == x0 - 1 || x == x1 + 1 || z == z0 - 1 || z == z1 + 1;
                b.set(x, G, z, rim ? s.base() : s.floor());
            }
        }
        for (int f = 0; f < floors; f++) {
            int y = G + f * 5;
            if (f > 0) {
                b.fill(x0, y, z0, x1, y, z1, s.floor());
            }
            for (int yy = y + 1; yy <= y + 4; yy++) {
                for (int x = x0; x <= x1; x++) {
                    wallBlock(x, yy, z0, yy - y, Math.floorMod(x - x0, 3) == 2 && x > x0 + 1 && x < x1 - 1, s, x == x0 || x == x1);
                    wallBlock(x, yy, z1, yy - y, Math.floorMod(x - x0, 3) == 2 && x > x0 + 1 && x < x1 - 1, s, x == x0 || x == x1);
                }
                for (int z = z0; z <= z1; z++) {
                    wallBlock(x0, yy, z, yy - y, Math.floorMod(z - z0, 3) == 2 && z > z0 + 1 && z < z1 - 1, s, z == z0 || z == z1);
                    wallBlock(x1, yy, z, yy - y, Math.floorMod(z - z0, 3) == 2 && z > z0 + 1 && z < z1 - 1, s, z == z0 || z == z1);
                }
            }
            // Window sills: upside-down stairs under each window, outside.
            for (int x = x0 + 2; x < x1 - 1; x++) {
                if (Math.floorMod(x - x0, 3) == 2) {
                    b.stairs(x, y + 1, z0 - 1, s.roofStairs(), BlockFace.SOUTH, true);
                    b.stairs(x, y + 1, z1 + 1, s.roofStairs(), BlockFace.NORTH, true);
                }
            }
            interior(name, x0, z0, x1, z1, y, f, floors, s, loot, tier, patrol);
        }
        // Ceiling, then the roof over it: steep stairs over a narrow house, a shallow slab roof over a
        // deep one (a 45-degree roof over a deep hall would stand taller than its walls).
        b.fill(x0, top, z0, x1, top, z1, s.floor());
        if (z1 - z0 > 11) {
            slabRoof(x0, z0, x1, z1, top + 1, s.roofSlab(), s.wall());
        } else {
            gableRoof(x0, z0, x1, z1, top + 1, s.roofStairs(), s.roofSlab(), s.wall());
        }
        // Doors in the middle of both long sides, a lamp over each.
        int mx = (x0 + x1) / 2;
        b.clear(mx, G + 1, z0, mx, G + 2, z0);
        b.door(mx, G + 1, z0, BlockFace.SOUTH, s.wood());
        b.clear(mx, G + 1, z1, mx, G + 2, z1);
        b.door(mx, G + 1, z1, BlockFace.NORTH, s.wood());
        // No window sill in front of either door.
        b.set(mx, G + 1, z0 - 1, Material.AIR);
        b.set(mx, G + 1, z1 + 1, Material.AIR);
        b.lantern(mx + 1, G + 3, z1 + 1, false);
        b.set(mx + 1, G + 2, z1 + 1, "polished_blackstone_wall");
        b.set(mx + 1, G + 1, z1 + 1, "polished_blackstone_wall");
    }

    /** One block of a house's wall, {@code level} 1..4 above its floor: a window, a pier or the wall. */
    private void wallBlock(int x, int y, int z, int level, boolean window, Style s, boolean corner) {
        if (corner) {
            b.set(x, y, z, s.trim());
        } else if (level == 1) {
            b.set(x, y, z, s.rib());
        } else if (window && (level == 2 || level == 3)) {
            b.pane(x, y, z, s.glass());
        } else {
            b.set(x, y, z, s.wall());
        }
    }

    /**
     * A 45-degree roof of stairs over x0..x1, z0..z1 with its ridge along x, from {@code y} (the eave
     * row, one block outside the walls) up, and the gable ends filled with {@code gable}.
     */
    private void gableRoof(int x0, int z0, int x1, int z1, int y, String stairs, String slab, String gable) {
        int k = 0;
        while (z0 - 1 + k < z1 + 1 - k) {
            int zn = z0 - 1 + k;
            int zs = z1 + 1 - k;
            for (int x = x0 - 1; x <= x1 + 1; x++) {
                b.stairs(x, y + k, zn, stairs, BlockFace.SOUTH, false);
                b.stairs(x, y + k, zs, stairs, BlockFace.NORTH, false);
            }
            // The gable ends, up to under this pair of rows.
            for (int z = zn; z <= zs; z++) {
                if (k > 0) {
                    b.set(x0, y + k - 1, z, gable);
                    b.set(x1, y + k - 1, z, gable);
                }
            }
            k++;
        }
        if (z0 - 1 + k == z1 + 1 - k) {
            for (int x = x0 - 1; x <= x1 + 1; x++) {
                b.slab(x, y + k, z0 - 1 + k, slab, Builder.Half.BOTTOM);
            }
            b.set(x0, y + k - 1, z0 - 1 + k, gable);
            b.set(x1, y + k - 1, z0 - 1 + k, gable);
        }
    }

    private void interior(String name, int x0, int z0, int x1, int z1, int y, int floor, int floors, Style s, String[] loot,
                          int tier, boolean patrol) {
        // A straight stair along the west wall to the floor above.
        if (floor < floors - 1) {
            for (int i = 0; i < 5; i++) {
                b.stairs(x0 + 1 + i, y + 1 + i, z0 + 1, s.roofStairs().replace("deepslate_tile", "stone_brick"), BlockFace.EAST, false);
                for (int fill = y + 1; fill < y + 1 + i; fill++) {
                    b.set(x0 + 1 + i, fill, z0 + 1, Material.STONE_BRICKS);
                }
            }
            b.clear(x0 + 1, y + 5, z0 + 1, x0 + 4, y + 5, z0 + 1);
            for (int x = x0 + 1; x <= x0 + 4; x++) {
                b.set(x, y + 6, z0 + 2, "iron_bars");
            }
        }
        int wallX = x0 + 7;
        if (wallX < x1 - 3) {
            // A partition with a doorway between the stair hall and the rooms.
            b.fill(wallX, y + 1, z0 + 1, wallX, y + 4, z1 - 1, s.trim());
            b.clear(wallX, y + 1, z0 + 2, wallX, y + 2, z0 + 3);
            int x = wallX;
            while (x < x1 - 4) {
                int xe = Math.min(x1, x + b.between(5, 7));
                if (xe < x1 - 1) {
                    b.fill(xe, y + 1, z0 + 1, xe, y + 4, z1 - 1, s.trim());
                    b.clear(xe, y + 1, z0 + 2, xe, y + 2, z0 + 3);
                }
                furnish(name, x + 1, z0 + 1, xe - 1, z1 - 1, y, s);
                lootIn(x + 1, z0 + 1, xe - 1, z1 - 1, y, loot, b.between(2, 3), tier);
                b.lantern((x + xe) / 2, y + 4, (z0 + z1) / 2, true);
                x = xe;
            }
        } else {
            furnish(name, x0 + 1, z0 + 1, x1 - 1, z1 - 1, y, s);
            lootIn(x0 + 1, z0 + 1, x1 - 1, z1 - 1, y, loot, 2, tier);
        }
        b.lantern(x0 + 3, y + 4, z1 - 2, true);
        if (patrol) {
            bp.ai((x0 + x1) / 2.0, y + 1, (z0 + z1) / 2.0, 1, 6, "patrol");
        }
    }

    private void furnish(String name, int xa, int za, int xb, int zb, int y, Style s) {
        if (xb - xa < 2 || zb - za < 2) {
            return;
        }
        switch (name) {
            case "dorm" -> {
                b.set(xb, y + 1, zb, "gray_bed[facing=south,part=head]");
                b.set(xb, y + 1, zb - 1, "gray_bed[facing=south,part=foot]");
                b.stairs(xa, y + 1, zb, "spruce_stairs", BlockFace.NORTH, false);
                b.set(xb - 1, y + 1, za, "barrel[facing=up]");
            }
            case "canteen" -> {
                for (int x = xa + 1; x < xb; x += 3) {
                    for (int z = za + 1; z < zb; z += 3) {
                        b.set(x, y + 1, z, "dark_oak_fence");
                        b.set(x, y + 2, z, "dark_oak_pressure_plate");
                        b.stairs(x - 1, y + 1, z, "dark_oak_stairs", BlockFace.WEST, false);
                    }
                }
            }
            case "office" -> {
                int tx = (xa + xb) / 2;
                int tz = (za + zb) / 2;
                b.stairs(tx, y + 1, tz, "spruce_stairs", BlockFace.NORTH, true);
                b.stairs(tx + 1, y + 1, tz, "spruce_stairs", BlockFace.NORTH, true);
                b.set(tx, y + 1, tz + 1, "spruce_stairs[facing=north]");
            }
            default -> b.set(xb, y + 1, zb, "barrel[facing=up]");
        }
    }

    /** {@code count} containers along the walls of a room, on free floor. */
    private void lootIn(int xa, int za, int xb, int zb, int y, String[] loot, int count, int tier) {
        int[][] spots = {{xa, za, 0}, {xb, za, 0}, {xa, zb, 180}, {xb - 1, zb, 180}, {(xa + xb) / 2, za, 0}};
        int placed = 0;
        for (int[] spot : spots) {
            if (placed >= count) {
                break;
            }
            if (b.type(spot[0], y + 1, spot[1]) == Material.AIR && b.type(spot[0], y + 2, spot[1]) == Material.AIR) {
                bp.container(b.pick(loot), spot[0], y + 1, spot[1], spot[2], tier);
                placed++;
            }
        }
    }

    // ------------------------------------------------------------------ north: rail depot

    private void railDepot() {
        // Two tracks from the tunnel south to buffers short of the north road.
        for (int x : new int[]{23, 27}) {
            for (int z = -12; z <= 34; z++) {
                b.set(x - 1, G, z, Material.GRAVEL);
                b.set(x, G, z, Material.GRAVEL);
                b.set(x + 1, G, z, Material.GRAVEL);
                b.set(x, G + 1, z, "rail[shape=north_south]");
                if (Math.floorMod(z, 2) == 0) {
                    b.set(x - 1, G, z, Material.STRIPPED_SPRUCE_WOOD);
                    b.set(x + 1, G, z, Material.STRIPPED_SPRUCE_WOOD);
                }
            }
            b.set(x, G + 1, 35, "polished_blackstone_wall");
            b.set(x, G + 2, 35, "red_concrete");
        }
        // Boxcars on the east track, their doors open to the platform.
        boxcar(27, 12, "red_terracotta");
        boxcar(27, 22, "brown_terracotta");
        // The platform with its canopy.
        for (int z = 12; z <= 33; z++) {
            for (int x = 30; x <= 34; x++) {
                b.set(x, G + 1, z, x == 30 ? "smooth_stone_slab[type=top]" : "polished_andesite");
            }
            if (Math.floorMod(z, 6) == 0) {
                for (int y = G + 2; y <= G + 5; y++) {
                    b.set(33, y, z, "dark_oak_fence");
                }
            }
            for (int x = 30; x <= 35; x++) {
                b.slab(x, G + 6, z, "dark_oak_slab", Builder.Half.BOTTOM);
            }
            b.stairs(29, G + 6, z, "dark_oak_stairs", BlockFace.EAST, true);
            if (Math.floorMod(z, 8) == 3) {
                b.lantern(32, G + 5, z, true);
            }
        }
        b.stairs(35, G + 1, 20, "polished_andesite_stairs", BlockFace.WEST, false);
        b.stairs(35, G + 1, 21, "polished_andesite_stairs", BlockFace.WEST, false);
        bp.container("parcel", 32, G + 2, 15, 90f, 0);
        bp.container("crate", 32, G + 2, 30, 90f, 0);
        // The depot shed: brick walls, a stair roof, rooms along its length.
        house("depot", 38, 12, 58, 28, 1, DEPOT, new String[]{"crate", "toolbox", "ammo_box", "crate", "filing_cabinet"}, 0, false);
        bp.ai(44, G + 1, 33, 2, 10, "patrol");
        bp.ai(48, G + 1, 20, 1, 4, "guard");
    }

    private void boxcar(int x, int z0, String paint) {
        int z1 = z0 + 7;
        for (int z = z0; z <= z1; z++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int y = G + 2; y <= G + 4; y++) {
                    boolean shell = dx != 0 || y == G + 4 || z == z0 || z == z1;
                    b.set(x + dx, y, z, shell ? paint : "air");
                }
                b.set(x + dx, G + 5, z, "dark_oak_slab[type=bottom]");
            }
        }
        for (int z : new int[]{z0 + 1, z1 - 1}) {
            b.set(x - 1, G + 1, z, Material.POLISHED_BLACKSTONE);
            b.set(x + 1, G + 1, z, Material.POLISHED_BLACKSTONE);
        }
        // The sliding door on the platform side stands open.
        b.clear(x + 1, G + 2, z0 + 3, x + 1, G + 3, z0 + 4);
        b.set(x + 1, G + 2, z0 + 5, "iron_bars");
        bp.container(b.chance(0.5) ? "weapon_case" : "crate", x, G + 2, z0 + 3, 90f, 1);
    }

    // ------------------------------------------------------------------ north: workers' camp

    private void camp() {
        String[] dormLoot = {"locker", "crate", "parcel", "med_box", "locker"};
        house("dorm", 64, 14, 79, 23, 2, DORM, dormLoot, 0, true);
        house("dorm", 64, 26, 79, 35, 2, DORM, dormLoot, 0, true);
        house("dorm", 104, 14, 119, 23, 1, DORM, dormLoot, 1, true);
        house("canteen", 84, 14, 100, 32, 1, CANTEEN, new String[]{"crate", "parcel", "toolbox", "med_box"}, 0, false);
        // A chimney on the canteen, and the yard between the blocks.
        b.fill(98, G + 6, 16, 99, G + 13, 17, Material.BRICKS);
        b.set(98, G + 14, 16, "campfire[lit=true,signal_fire=false,facing=north]");
        b.set(99, G + 14, 17, "campfire[lit=true,signal_fire=false,facing=north]");
        for (int x = 66; x <= 118; x += 13) {
            b.set(x, G + 1, 37, "spruce_fence");
            b.set(x + 1, G + 1, 37, "spruce_fence");
        }
        // Washing lines and a few crates in the yard.
        for (int x = 104; x <= 118; x++) {
            b.set(x, G + 3, 30, x == 104 || x == 118 ? "spruce_fence" : "iron_chain[axis=x]");
        }
        b.fill(104, G + 1, 30, 104, G + 2, 30, "spruce_fence");
        b.fill(118, G + 1, 30, 118, G + 2, 30, "spruce_fence");
        bp.container("crate", 82, G + 1, 35, 0f, 0);
        bp.container("parcel", 102, G + 1, 26, 0f, 0);
        bp.ai(91, G + 1, 35, 2, 10, "patrol");
        bp.ai(92, G + 1, 23, 1, 4, "guard");
    }

    // ------------------------------------------------------------------ north: cooling towers

    private void coolingTowers() {
        tower(140, 26, 11, 8, 9, 30, true);
        tower(164, 26, 8, 6, 6.5, 22, false);
        // A service column with a ladder on the big tower's west side and a bridge to its rim.
        int top = G + 30;
        for (int y = G + 1; y <= top + 1; y++) {
            b.set(127, y, 26, Material.GRAY_CONCRETE);
        }
        b.ladder(128, G + 1, top - 1, 26, BlockFace.EAST);
        for (int x = 128; x <= 131; x++) {
            for (int z = 25; z <= 27; z++) {
                b.set(x, top, z, "polished_andesite");
            }
            b.set(x, top + 1, 24, "iron_bars");
            b.set(x, top + 1, 28, "iron_bars");
        }
        b.set(128, top, 26, "ladder[facing=east]");
        b.set(127, top + 2, 26, "lightning_rod[facing=up]");
        bp.ai(131, top + 1, 26, 1, 3, "sniper");
        bp.ai(150, G + 1, 41, 2, 6, "guard");
        // On the walkways inside the towers, between the curb and the shell.
        bp.container("weapon_case", 140, G + 1, 34, 180f, 1);
        bp.container("ammo_box", 148, G + 1, 26, 270f, 1);
        bp.container("toolbox", 164, G + 1, 31, 180f, 0);
    }

    /**
     * A hyperbolic cooling tower: a concrete shell from radius {@code base} at the ground in to
     * {@code waist} at two thirds of its height and out to {@code rim} at the top, open between legs
     * at the bottom, a still pool inside behind a walkway.
     */
    private void tower(int cx, int cz, double base, double waist, double rim, int height, boolean stripe) {
        double knee = height * 0.66;
        for (int k = 1; k <= height; k++) {
            double t;
            double r;
            if (k <= knee) {
                t = 1 - k / knee;
                r = waist + (base - waist) * t * t;
            } else {
                t = (k - knee) / (height - knee);
                r = waist + (rim - waist) * t * t;
            }
            int reach = (int) Math.ceil(r);
            for (int dx = -reach; dx <= reach; dx++) {
                for (int dz = -reach; dz <= reach; dz++) {
                    double d = Math.sqrt(dx * dx + dz * dz);
                    if (d > r || d <= r - 1.6) {
                        continue;
                    }
                    if (k <= 4 && Math.sin(6 * Math.atan2(dz, dx)) > 0.25) {
                        continue; // between the legs
                    }
                    String m = k == height ? "polished_andesite" : stripe && (k == height - 3 || k == height - 5) ? "red_concrete"
                            : stripe && k == height - 4 ? "white_concrete" : k % 6 == 0 ? "white_concrete" : "light_gray_concrete";
                    b.set(cx + dx, G + k, cz + dz, m);
                }
            }
        }
        // The pool, a walkway ring inside the legs, and a ring of curb at the pool's edge.
        int pool = (int) Math.floor(base - 4);
        for (int dx = -pool; dx <= pool; dx++) {
            for (int dz = -pool; dz <= pool; dz++) {
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d < pool - 0.5) {
                    b.set(cx + dx, G - 3, cz + dz, Material.STONE);
                    b.water(cx + dx, G - 2, cz + dz);
                    b.water(cx + dx, G - 1, cz + dz);
                    b.set(cx + dx, G, cz + dz, Material.AIR);
                } else if (d < pool + 0.5) {
                    b.set(cx + dx, G, cz + dz, Material.STONE_BRICKS);
                    b.set(cx + dx, G + 1, cz + dz, "stone_brick_slab[type=bottom]");
                } else if (d <= base) {
                    b.set(cx + dx, G, cz + dz, Material.SMOOTH_STONE);
                }
            }
        }
        // Spray pipes over the pool.
        b.line(cx - pool + 1, G + 3, cz, cx + pool - 1, G + 3, cz, "iron_bars");
        b.line(cx, G + 3, cz - pool + 1, cx, G + 3, cz + pool - 1, "iron_bars");
        b.set(cx, G + 3, cz, "polished_andesite");
        b.fill(cx, G - 2, cz, cx, G + 2, cz, "polished_andesite");
    }

    // ------------------------------------------------------------------ south: spire and plaza

    private static final int SX0 = 80;
    private static final int SZ0 = 84;
    private static final int SX1 = 103;
    private static final int SZ1 = 107;

    private void spirePlaza() {
        for (int x = 72; x <= 111; x++) {
            for (int z = 76; z <= 115; z++) {
                boolean border = x == 72 || x == 111 || z == 76 || z == 115;
                boolean grid = Math.floorMod(x - 72, 4) == 0 || Math.floorMod(z - 76, 4) == 0;
                b.set(x, G, z, border ? Material.SMOOTH_STONE : grid ? Material.POLISHED_DEEPSLATE : Material.POLISHED_ANDESITE);
                b.set(x, G + 1, z, Material.AIR);
            }
        }
        // Planters at the corners: a raised bed with a curb of stairs, moss and azaleas.
        for (int[] p : new int[][]{{74, 78}, {106, 78}, {74, 110}, {106, 110}}) {
            planter(p[0], p[1]);
        }
        // Bollards along the plaza's edges, a gap where the roads come in.
        for (int x = 73; x <= 110; x += 3) {
            if (x < 86 || x > 97) {
                b.set(x, G + 1, 76, "polished_blackstone_wall");
                b.set(x, G + 1, 115, "polished_blackstone_wall");
            }
        }
        // Light posts lining the walk up to the entrance.
        for (int z = 109; z <= 114; z += 5) {
            for (int x : new int[]{87, 96}) {
                b.set(x, G + 1, z, "polished_deepslate_wall");
                b.set(x, G + 2, z, "polished_deepslate_wall");
                b.lantern(x, G + 3, z, false);
            }
        }
        bp.ai(91, G + 1, 113, 2, 5, "guard");
    }

    private void planter(int x, int z) {
        for (int dx = 0; dx < 4; dx++) {
            for (int dz = 0; dz < 4; dz++) {
                boolean rim = dx == 0 || dx == 3 || dz == 0 || dz == 3;
                if (rim) {
                    BlockFace out = dx == 0 ? BlockFace.EAST : dx == 3 ? BlockFace.WEST : dz == 0 ? BlockFace.SOUTH : BlockFace.NORTH;
                    b.stairs(x + dx, G + 1, z + dz, "polished_blackstone_brick_stairs", out, true);
                } else {
                    b.set(x + dx, G + 1, z + dz, Material.MOSS_BLOCK);
                    b.set(x + dx, G + 2, z + dz, (dx + dz) % 2 == 0 ? "flowering_azalea" : "azalea");
                }
            }
        }
    }

    /**
     * The control spire: four storeys of a curtain wall between dark piers, a dark band at each floor,
     * a cornice of upside-down stairs and a parapet. Ground floor lobby (reception, a stair down to
     * the vault), offices, the control room (the overseer), the archive (a keycard records room), and
     * the roof with the landing pad.
     */
    private void spire() {
        b.clear(SX0, G + 1, SZ0, SX1, G + 24, SZ1);
        int roof = G + 20;
        // Every slab first, lights set into them: each floor's stair then cuts its opening through
        // the slab above (the roof's included).
        for (int f = 0; f <= 4; f++) {
            int y = G + f * 5;
            b.fill(SX0, y, SZ0, SX1, y, SZ1, f == 0 ? "polished_andesite" : "smooth_stone");
            if (f > 0) {
                for (int x = SX0 + 4; x < SX1; x += 6) {
                    for (int z = SZ0 + 4; z < SZ1; z += 6) {
                        b.set(x, y, z, Material.SEA_LANTERN);
                    }
                }
            }
        }
        for (int f = 0; f < 4; f++) {
            int y = G + f * 5;
            for (int x = SX0; x <= SX1; x++) {
                b.set(x, y, SZ0, Material.POLISHED_DEEPSLATE);
                b.set(x, y, SZ1, Material.POLISHED_DEEPSLATE);
            }
            for (int z = SZ0; z <= SZ1; z++) {
                b.set(SX0, y, z, Material.POLISHED_DEEPSLATE);
                b.set(SX1, y, z, Material.POLISHED_DEEPSLATE);
            }
            for (int yy = y + 1; yy <= y + 4; yy++) {
                // The ground floor is glazed down to the floor, a shop front for the lobby.
                int level = f == 0 && yy - y == 1 ? 2 : yy - y;
                for (int i = 0; i <= SX1 - SX0; i++) {
                    facade(SX0 + i, yy, SZ0, i, SX1 - SX0, level);
                    facade(SX0 + i, yy, SZ1, i, SX1 - SX0, level);
                }
                for (int i = 0; i <= SZ1 - SZ0; i++) {
                    facade(SX0, yy, SZ0 + i, i, SZ1 - SZ0, level);
                    facade(SX1, yy, SZ0 + i, i, SZ1 - SZ0, level);
                }
            }
            spireStair(y);
        }
        // The piers stand a block proud of the glass the full height, up to the cornice; banners
        // hang between them over the entrance.
        for (int i = 1; i < SX1 - SX0; i += 4) {
            for (int y = G + 1; y < G + 20; y++) {
                boolean entrance = y <= G + 4 && SX0 + i >= 88 && SX0 + i <= 95;
                if (!entrance) {
                    b.set(SX0 + i, y, SZ0 - 1, Material.POLISHED_DEEPSLATE);
                    b.set(SX0 + i, y, SZ1 + 1, Material.POLISHED_DEEPSLATE);
                }
            }
        }
        for (int i = 1; i < SZ1 - SZ0; i += 4) {
            for (int y = G + 1; y < G + 20; y++) {
                b.set(SX0 - 1, y, SZ0 + i, Material.POLISHED_DEEPSLATE);
                b.set(SX1 + 1, y, SZ0 + i, Material.POLISHED_DEEPSLATE);
            }
        }
        for (int x : new int[]{87, 88, 95, 96}) {
            b.set(x, G + 14, SZ1 + 1, (x < 90 ? "red" : "orange") + "_wall_banner[facing=south]");
        }
        // Cornice and parapet.
        for (int x = SX0 - 1; x <= SX1 + 1; x++) {
            b.stairs(x, roof, SZ0 - 1, "polished_deepslate_stairs", BlockFace.SOUTH, true);
            b.stairs(x, roof, SZ1 + 1, "polished_deepslate_stairs", BlockFace.NORTH, true);
        }
        for (int z = SZ0; z <= SZ1; z++) {
            b.stairs(SX0 - 1, roof, z, "polished_deepslate_stairs", BlockFace.EAST, true);
            b.stairs(SX1 + 1, roof, z, "polished_deepslate_stairs", BlockFace.WEST, true);
        }
        b.walls(SX0, SZ0, SX1, SZ1, roof + 1, roof + 1, Material.POLISHED_DEEPSLATE_WALL);
        lobby();
        offices();
        controlRoom();
        archive();
        rooftop(roof);
    }

    /** One block of the spire's curtain wall: piers at the corners and every fourth block, glass between bands. */
    private void facade(int x, int y, int z, int i, int len, int level) {
        boolean corner = i <= 1 || i >= len - 1;
        boolean pier = Math.floorMod(i, 4) == 1;
        if (corner) {
            b.set(x, y, z, Material.POLISHED_DEEPSLATE);
        } else if (pier) {
            b.set(x, y, z, level == 4 ? Material.POLISHED_DEEPSLATE : Material.GRAY_CONCRETE);
        } else if (level == 1) {
            b.set(x, y, z, Material.LIGHT_GRAY_CONCRETE);
        } else if (level == 4) {
            b.set(x, y, z, Material.POLISHED_ANDESITE);
        } else {
            b.pane(x, y, z, "cyan_stained_glass_pane");
        }
    }

    /** The spire's stair along its west wall, one floor up from {@code y}, the opening above railed. */
    private void spireStair(int y) {
        int zs = SZ0 + 2;
        for (int i = 0; i < 5; i++) {
            for (int dz = 0; dz < 2; dz++) {
                b.stairs(SX0 + 1 + i, y + 1 + i, zs + dz, "polished_deepslate_stairs", BlockFace.EAST, false);
                for (int fill = y + 1; fill < y + 1 + i; fill++) {
                    b.set(SX0 + 1 + i, fill, zs + dz, Material.POLISHED_DEEPSLATE);
                }
            }
        }
        b.clear(SX0 + 1, y + 5, zs, SX0 + 4, y + 5, zs + 1);
        for (int x = SX0 + 1; x <= SX0 + 4; x++) {
            b.set(x, y + 6, zs + 2, "iron_bars");
        }
        b.set(SX0 + 1, y + 6, zs - 1, "iron_bars");
    }

    private void lobby() {
        int y = G;
        // The entrance on the south: a four-wide opening under a canopy on two columns.
        b.clear(90, y + 1, SZ1, 93, y + 3, SZ1);
        for (int x = 88; x <= 95; x++) {
            for (int z = SZ1 + 1; z <= SZ1 + 3; z++) {
                b.slab(x, y + 4, z, "polished_deepslate_slab", Builder.Half.TOP);
            }
        }
        for (int x : new int[]{88, 95}) {
            for (int yy = y + 1; yy <= y + 3; yy++) {
                b.set(x, yy, SZ1 + 3, "polished_deepslate_wall");
            }
        }
        b.lantern(91, y + 3, SZ1 + 2, true);
        b.lantern(92, y + 3, SZ1 + 2, true);
        // The back door to the north.
        b.clear(91, y + 1, SZ0, 92, y + 2, SZ0);
        b.door(91, y + 1, SZ0, BlockFace.SOUTH, "dark_oak");
        b.set(92, y + 1, SZ0, "dark_oak_door[facing=south,half=lower,hinge=right,open=false]");
        b.set(92, y + 2, SZ0, "dark_oak_door[facing=south,half=upper,hinge=right,open=false]");
        // Reception: a counter of upside-down stairs and a back wall with the station's name in lights.
        for (int x = 87; x <= 96; x++) {
            b.stairs(x, y + 1, 99, "polished_deepslate_stairs", BlockFace.NORTH, true);
        }
        b.stairs(86, y + 1, 99, "polished_deepslate_stairs", BlockFace.EAST, true);
        b.stairs(97, y + 1, 99, "polished_deepslate_stairs", BlockFace.WEST, true);
        for (int x = 87; x <= 96; x++) {
            b.set(x, y + 3, 95, x % 2 == 0 ? Material.RED_CONCRETE : Material.ORANGE_CONCRETE);
            b.set(x, y + 4, 95, Material.SHROOMLIGHT);
        }
        b.fill(87, y + 1, 95, 96, y + 2, 95, Material.POLISHED_BLACKSTONE_BRICKS);
        // Seating by the windows and four columns.
        for (int z = 101; z <= 104; z++) {
            b.stairs(82, y + 1, z, "dark_oak_stairs", BlockFace.WEST, false);
            b.stairs(101, y + 1, z, "dark_oak_stairs", BlockFace.EAST, false);
        }
        for (int[] c : new int[][]{{86, 91}, {97, 91}, {86, 104}, {97, 104}}) {
            b.fill(c[0], y + 1, c[1], c[0], y + 4, c[1], Material.POLISHED_DEEPSLATE);
        }
        bp.container("filing_cabinet", 89, y + 1, 96, 180f, 1);
        bp.container("computer", 94, y + 1, 96, 180f, 1);
        bp.container("med_box", 81, y + 1, 106, 0f, 0);
        bp.ai(91, y + 1, 102, 1, 5, "patrol");
    }

    private void offices() {
        int y = G + 5;
        // A corridor east-west, offices north and south of it.
        int zc0 = 94;
        int zc1 = 97;
        b.fill(SX0 + 7, y + 1, zc0, SX1 - 1, y + 4, zc0, Material.WHITE_CONCRETE);
        b.fill(SX0 + 7, y + 1, zc1, SX1 - 1, y + 4, zc1, Material.WHITE_CONCRETE);
        b.fill(SX0 + 7, y + 1, SZ0 + 1, SX0 + 7, y + 4, SZ1 - 1, Material.WHITE_CONCRETE);
        b.clear(SX0 + 7, y + 1, zc0 + 1, SX0 + 7, y + 2, zc0 + 2);
        String[] loot = {"filing_cabinet", "computer", "locker", "filing_cabinet", "crate"};
        int x = SX0 + 7;
        while (x < SX1 - 3) {
            int xe = Math.min(SX1, x + 5);
            if (xe < SX1) {
                b.fill(xe, y + 1, SZ0 + 1, xe, y + 4, zc0, Material.WHITE_CONCRETE);
                b.fill(xe, y + 1, zc1, xe, y + 4, SZ1 - 1, Material.WHITE_CONCRETE);
            }
            int door = x + 2;
            b.clear(door, y + 1, zc0, door, y + 2, zc0);
            b.door(door, y + 1, zc0, BlockFace.SOUTH, "birch");
            b.clear(door, y + 1, zc1, door, y + 2, zc1);
            b.door(door, y + 1, zc1, BlockFace.NORTH, "birch");
            furnish("office", x + 1, SZ0 + 1, xe - 1, zc0 - 1, y, HUT);
            furnish("office", x + 1, zc1 + 1, xe - 1, SZ1 - 1, y, HUT);
            lootIn(x + 1, SZ0 + 1, xe - 1, zc0 - 1, y, loot, 1, 1);
            lootIn(x + 1, zc1 + 1, xe - 1, SZ1 - 1, y, loot, 1, 1);
            x = xe;
        }
        bp.ai(95, y + 1, 95.5, 1, 6, "patrol");
    }

    private void controlRoom() {
        int y = G + 10;
        // The north wall: a map of the station in light on a black screen.
        for (int xx = 87; xx <= 100; xx++) {
            for (int yy = y + 1; yy <= y + 4; yy++) {
                boolean frame = xx == 87 || xx == 100 || yy == y + 1 || yy == y + 4;
                Material m = frame ? Material.POLISHED_BLACKSTONE : Material.BLACK_CONCRETE;
                if (!frame && (xx * 3 + yy * 5) % 7 == 0) {
                    m = Material.CYAN_CONCRETE;
                } else if (!frame && yy == y + 2 && xx % 3 == 0) {
                    m = Material.ORANGE_CONCRETE;
                }
                b.set(xx, yy, SZ0 + 1, m);
            }
        }
        // Three rows of consoles facing it, raised one step at the back.
        for (int row = 0; row < 3; row++) {
            int z = 91 + row * 4;
            int base = y + (row == 2 ? 1 : 0);
            if (row == 2) {
                b.fill(87, y + 1, z - 1, 100, y + 1, z + 1, "smooth_stone_slab[type=double]");
            }
            for (int xx = 88; xx <= 99; xx++) {
                if (xx == 93 || xx == 94) {
                    continue;
                }
                b.slab(xx, base + 1, z, "polished_deepslate_slab", Builder.Half.TOP);
                b.set(xx, base + 2, z, xx % 2 == 0 ? "black_stained_glass_pane" : "gray_stained_glass_pane");
                b.stairs(xx, base + 1, z + 1, "dark_oak_stairs", BlockFace.SOUTH, false);
            }
        }
        bp.bosses.add(new MapDef.BossDef("overseer", "熔核主管", new Pos(93.5, y + 1, 97.5, 180), 4, 1.0, 120));
        bp.container("weapon_case", 82, y + 1, 105, 0f, 2);
        bp.container("computer", 101, y + 1, 90, 270f, 1);
        bp.container("computer", 101, y + 1, 99, 270f, 1);
        bp.ai(97, y + 1, 104, 1, 4, "guard");
    }

    private void archive() {
        int y = G + 15;
        // Rows of shelves.
        for (int z : new int[]{91, 94, 97}) {
            for (int xx = 87; xx <= 96; xx++) {
                if (xx == 91) {
                    continue;
                }
                b.set(xx, y + 1, z, xx % 3 == 0 ? Material.CHISELED_BOOKSHELF : Material.BOOKSHELF);
                b.set(xx, y + 2, z, Material.BOOKSHELF);
                b.slab(xx, y + 3, z, "spruce_slab", Builder.Half.BOTTOM);
            }
        }
        // The records room in the south-east corner, behind a keycard door.
        int rx0 = 96;
        int rz0 = 100;
        b.fill(rx0, y + 1, rz0, SX1 - 1, y + 4, rz0, Material.IRON_BLOCK);
        b.fill(rx0, y + 1, rz0, rx0, y + 4, SZ1 - 1, Material.IRON_BLOCK);
        b.clear(rx0, y + 1, 103, rx0, y + 2, 103);
        b.ironDoor(rx0, y + 1, 103, BlockFace.WEST);
        // (No buttons by keycard doors: a powered block next to an iron door opens it.)
        bp.doors.add(new MapDef.DoorDef("cy_archive", new Pos(rx0 + 0.5, y + 1, 103 + 0.5, 0)));
        bp.container("safe", 101, y + 1, 101, 180f, 2);
        bp.container("safe", 102, y + 1, 105, 0f, 2);
        bp.container("computer", 98, y + 1, 106, 0f, 2);
        bp.container("filing_cabinet", 82, y + 1, 105, 0f, 1);
        bp.container("filing_cabinet", 101, y + 1, 87, 180f, 1);
        bp.ai(89, y + 1, 99, 2, 5, "guard");
    }

    private void rooftop(int roof) {
        // The stair's opening on the roof, railed.
        for (int x = SX0 + 1; x <= SX0 + 5; x++) {
            b.set(x, roof + 1, SZ0 + 4, "iron_bars");
        }
        // The landing pad: a ring and an H in yellow on dark concrete.
        int cx = 93;
        int cz = 97;
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                double d = Math.sqrt(dx * dx + dz * dz);
                boolean ring = d > 4 && d <= 5;
                boolean h = (Math.abs(dx) == 2 && Math.abs(dz) <= 2) || (dz == 0 && Math.abs(dx) <= 2);
                if (d <= 5.4) {
                    b.set(cx + dx, roof, cz + dz, ring || h ? Material.YELLOW_CONCRETE : Material.GRAY_CONCRETE);
                }
            }
        }
        for (int[] l : new int[][]{{cx - 6, cz}, {cx + 6, cz}, {cx, cz - 6}, {cx, cz + 6}}) {
            b.set(l[0], roof + 1, l[1], "redstone_lamp[lit=true]");
        }
        // An antenna mast and air handlers.
        for (int y = roof + 1; y <= roof + 10; y++) {
            b.set(101, y, 86, "iron_bars");
        }
        b.set(101, roof + 11, 86, "lightning_rod[facing=up]");
        b.set(101, roof + 6, 86, "red_concrete");
        for (int x = 82; x <= 86; x += 4) {
            b.fill(x, roof + 1, 102, x + 2, roof + 2, 104, Material.IRON_BLOCK);
            b.fill(x, roof + 3, 102, x + 2, roof + 3, 104, "iron_trapdoor[half=bottom,facing=north,open=false]");
        }
        bp.extract("spire_pad", "主控塔停机坪", cx, roof + 1, cz, 3, ExtractType.LIMITED, 12, 0, 300, 1380, "", 2, 1.0);
        bp.ai(101, roof + 1, 104, 1, 3, "sniper");
        bp.container("ammo_box", 83, roof + 1, 92, 90f, 1);
    }

    // ------------------------------------------------------------------ south: the deep vault

    private void vault() {
        int floor = G - 6;
        // The stair down from the lobby's north-east corner, two wide, railed at the top: six steps
        // from the lobby floor to the last one, standing on the vault level's floor.
        for (int i = 0; i <= 5; i++) {
            for (int x = 100; x <= 101; x++) {
                b.stairs(x, G - i, 86 + i, "polished_deepslate_stairs", BlockFace.NORTH, false);
                for (int y = G - i + 1; y <= G; y++) {
                    b.set(x, y, 86 + i, Material.AIR);
                }
                b.fill(x, floor, 86 + i, x, G - i - 1, 86 + i, Material.POLISHED_DEEPSLATE);
            }
        }
        for (int z = 87; z <= 91; z++) {
            b.set(99, G + 1, z, "iron_bars");
            b.set(102, G + 1, z, "iron_bars");
        }
        b.set(100, G + 1, 92, "iron_bars");
        b.set(101, G + 1, 92, "iron_bars");
        // Rooms: the landing and corridor, the antechamber, the vault.
        carve(99, floor, 92, 102, 95);
        carve(84, floor, 95, 102, 99);
        carve(84, floor, 101, 101, 106);
        for (int x = 84; x <= 101; x++) {
            b.set(x, floor + 1 + 4, 100, Material.POLISHED_BLACKSTONE_BRICKS);
            for (int y = floor + 1; y <= floor + 4; y++) {
                b.set(x, y, 100, Material.POLISHED_BLACKSTONE_BRICKS);
            }
        }
        b.ironDoor(92, floor + 1, 100, BlockFace.SOUTH);
        b.set(92, floor + 3, 100, Material.POLISHED_BLACKSTONE_BRICKS);
        bp.doors.add(new MapDef.DoorDef("cy_vault", new Pos(92.5, floor + 1, 100.5, 0)));
        // The lava window: tinted glass (it stops rounds) in an obsidian frame on the vault's south side.
        for (int x = 86; x <= 99; x++) {
            for (int y = floor; y <= floor + 5; y++) {
                b.set(x, y, 107, x == 86 || x == 99 || y == floor || y == floor + 5 ? Material.OBSIDIAN : Material.TINTED_GLASS);
            }
            for (int z = 108; z <= 110; z++) {
                b.set(x, floor, z, Material.OBSIDIAN);
                for (int y = floor + 1; y <= floor + 4; y++) {
                    b.set(x, y, z, x == 86 || x == 99 || z == 110 ? Material.OBSIDIAN : Material.LAVA);
                }
                b.set(x, floor + 5, z, Material.OBSIDIAN);
            }
        }
        // Lights, vault doors along the walls, and the loot.
        for (int x = 86; x <= 100; x += 5) {
            b.set(x, floor + 5, 97, Material.SEA_LANTERN);
            b.set(x, floor + 5, 103, Material.SEA_LANTERN);
        }
        for (int x = 84; x <= 101; x += 3) {
            b.set(x, floor + 1, 101, "iron_trapdoor[half=bottom,facing=south,open=true]");
        }
        bp.container("vault", 85, floor + 1, 104, 90f, 2);
        bp.container("vault", 100, floor + 1, 104, 270f, 2);
        bp.container("safe", 89, floor + 1, 106, 0f, 2);
        bp.container("safe", 96, floor + 1, 106, 0f, 2);
        bp.container("weapon_case", 92, floor + 1, 102, 180f, 2);
        bp.container("ammo_box", 85, floor + 1, 96, 90f, 1);
        bp.bosses.add(new MapDef.BossDef("warden", "深井守卫长", new Pos(90.5, floor + 1, 97.5, 0), 3, 0.6, 150));
        bp.ai(96, floor + 1, 97, 2, 4, "guard");
    }

    /** Hollows a room four blocks high on a floor of polished deepslate, its walls and ceiling of the rock around it. */
    private void carve(int x0, int floor, int z0, int x1, int z1) {
        b.fill(x0, floor, z0, x1, floor, z1, Material.POLISHED_DEEPSLATE);
        b.clear(x0, floor + 1, z0, x1, floor + 4, z1);
    }

    // ------------------------------------------------------------------ south: turbine hall

    private void turbineHall() {
        int x0 = 18;
        int z0 = 72;
        int x1 = 58;
        int z1 = 102;
        int h = 13;
        b.clear(x0, G + 1, z0, x1, G + h + 1, z1);
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                b.set(x, G, z, Math.floorMod(x, 8) == 0 && Math.floorMod(z, 8) == 0 ? Material.POLISHED_ANDESITE : Material.SMOOTH_STONE);
            }
        }
        // Walls: a stone base, corrugated cladding, a band of high windows, a dark top band.
        for (int y = G + 1; y <= G + h; y++) {
            for (int x = x0; x <= x1; x++) {
                b.set(x, y, z0, hallWall(x - x0, y));
                b.set(x, y, z1, hallWall(x - x0, y));
            }
            for (int z = z0; z <= z1; z++) {
                b.set(x0, y, z, hallWall(z - z0, y));
                b.set(x1, y, z, hallWall(z - z0, y));
            }
        }
        // Roof with skylight strips and girders under it.
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                b.set(x, G + h + 1, z, Math.floorMod(z - z0, 6) == 3 && x > x0 + 1 && x < x1 - 1 ? Material.GLASS : Material.SMOOTH_STONE);
            }
        }
        for (int x = x0 + 4; x < x1; x += 6) {
            for (int z = z0 + 1; z < z1; z++) {
                b.stairs(x, G + h, z, "polished_blackstone_brick_stairs", BlockFace.EAST, true);
            }
        }
        for (int x = x0 - 1; x <= x1 + 1; x++) {
            b.stairs(x, G + h + 1, z0 - 1, "deepslate_tile_stairs", BlockFace.SOUTH, true);
            b.stairs(x, G + h + 1, z1 + 1, "deepslate_tile_stairs", BlockFace.NORTH, true);
        }
        for (int z = z0; z <= z1; z++) {
            b.stairs(x0 - 1, G + h + 1, z, "deepslate_tile_stairs", BlockFace.EAST, true);
            b.stairs(x1 + 1, G + h + 1, z, "deepslate_tile_stairs", BlockFace.WEST, true);
        }
        // Three turbines on plinths, generators at their east ends, hazard lines around them.
        int[] rows = {78, 87, 96};
        for (int cz : rows) {
            for (int x = 22; x <= 49; x++) {
                for (int z = cz - 3; z <= cz + 3; z++) {
                    boolean line = z == cz - 3 || z == cz + 3 || x == 22 || x == 49;
                    if (line) {
                        b.set(x, G, z, Math.floorMod(x + z, 2) == 0 ? Material.YELLOW_CONCRETE : Material.BLACK_CONCRETE);
                    }
                }
            }
            b.cylinderX(24, 46, G + 3, cz, 2.6, "cyan_terracotta", false);
            for (int x = 24; x <= 46; x += 6) {
                b.cylinderX(x, x, G + 3, cz, 2.8, "iron_block", false);
            }
            b.cylinderX(23, 23, G + 3, cz, 1.6, "polished_andesite", false);
            b.fill(47, G + 1, cz - 2, 52, G + 5, cz + 2, Material.YELLOW_CONCRETE);
            b.fill(47, G + 3, cz - 2, 52, G + 3, cz + 2, Material.BLACK_CONCRETE);
            b.fill(48, G + 6, cz - 1, 51, G + 6, cz + 1, "iron_trapdoor[half=bottom,facing=north,open=false]");
            // A steam pipe from each generator up through the roof.
            b.fill(50, G + 6, cz, 50, G + h + 3, cz, "light_gray_concrete");
            b.set(50, G + h + 4, cz, "polished_andesite_slab[type=bottom]");
        }
        // Catwalks along the north and south walls and one across over the turbines, at G + 8.
        int deck = G + 7;
        for (int x = x0 + 1; x < x1; x++) {
            for (int z : new int[]{z0 + 1, z0 + 2, z1 - 2, z1 - 1}) {
                b.slab(x, deck, z, "smooth_stone_slab", Builder.Half.TOP);
            }
            b.set(x, deck + 1, z0 + 3, "iron_bars");
            b.set(x, deck + 1, z1 - 3, "iron_bars");
        }
        for (int z = z0 + 3; z <= z1 - 3; z++) {
            b.slab(36, deck, z, "smooth_stone_slab", Builder.Half.TOP);
            b.slab(37, deck, z, "smooth_stone_slab", Builder.Half.TOP);
            b.set(35, deck + 1, z, "iron_bars");
            b.set(38, deck + 1, z, "iron_bars");
        }
        b.clear(36, deck + 1, z0 + 3, 37, deck + 1, z0 + 3);
        b.clear(36, deck + 1, z1 - 3, 37, deck + 1, z1 - 3);
        // Stairs up to both catwalks at the east end, the deck over them taken away for headroom
        // and the rail stepping down beside them.
        for (int i = 0; i < 7; i++) {
            int x = 56 - i;
            for (int z : new int[]{z0 + 1, z0 + 2, z1 - 2, z1 - 1}) {
                if (i < 6) {
                    b.set(x, deck, z, Material.AIR);
                }
                b.stairs(x, G + 1 + i, z, "stone_brick_stairs", BlockFace.WEST, false);
                b.fill(x, G + 1, z, x, G + i, z, Material.STONE_BRICKS);
            }
            for (int z : new int[]{z0 + 3, z1 - 3}) {
                // A stepped stringer wall on the open side, a rail along its top.
                b.fill(x, G + 1, z, x, G + 1 + i, z, Material.STONE_BRICKS);
                b.set(x, G + 2 + i, z, "iron_bars");
                if (G + 3 + i <= deck + 1) {
                    b.fill(x, G + 3 + i, z, x, deck + 1, z, Material.AIR);
                }
            }
        }
        b.set(57, deck + 1, z0 + 3, Material.AIR);
        b.set(57, deck + 1, z1 - 3, Material.AIR);
        b.set(57, deck, z0 + 1, Material.AIR);
        b.set(57, deck, z0 + 2, Material.AIR);
        b.set(57, deck, z1 - 2, Material.AIR);
        b.set(57, deck, z1 - 1, Material.AIR);
        // The control booth at the west end, up on the catwalk, behind a keycard door.
        int bx1 = 25;
        for (int x = x0 + 1; x <= bx1; x++) {
            for (int z = 80; z <= 94; z++) {
                b.set(x, deck, z, Material.SMOOTH_STONE);
                b.set(x, deck + 5, z, Material.SMOOTH_STONE);
            }
        }
        for (int y = deck + 1; y <= deck + 4; y++) {
            for (int z = 80; z <= 94; z++) {
                b.set(bx1, y, z, y == deck + 1 || y == deck + 4 || z == 80 || z == 94 ? "gray_concrete" : "light_gray_stained_glass_pane");
            }
            for (int x = x0 + 1; x <= bx1; x++) {
                b.set(x, y, 80, Material.GRAY_CONCRETE);
                b.set(x, y, 94, Material.GRAY_CONCRETE);
            }
        }
        // The spur from the north catwalk to its door, through a gap in the catwalk's rail.
        for (int z = z0 + 3; z <= 79; z++) {
            b.slab(21, deck, z, "smooth_stone_slab", Builder.Half.TOP);
            b.slab(22, deck, z, "smooth_stone_slab", Builder.Half.TOP);
            b.set(20, deck + 1, z, "iron_bars");
            b.set(23, deck + 1, z, "iron_bars");
        }
        b.set(21, deck + 1, z0 + 3, Material.AIR);
        b.set(22, deck + 1, z0 + 3, Material.AIR);
        b.ironDoor(21, deck + 1, 80, BlockFace.NORTH);
        bp.doors.add(new MapDef.DoorDef("cy_turbine", new Pos(21.5, deck + 1, 80.5, 0)));
        for (int z = 83; z <= 91; z += 2) {
            b.slab(bx1 - 1, deck + 1, z, "polished_deepslate_slab", Builder.Half.TOP);
        }
        b.lantern(21, deck + 4, 87, true);
        bp.container("weapon_case", 20, deck + 1, 92, 0f, 2);
        bp.container("computer", 23, deck + 1, 82, 180f, 1);
        bp.container("safe", 19, deck + 1, 87, 90f, 2);
        // The store under the booth, open to the hall.
        for (int z = 81; z <= 93; z += 4) {
            bp.container(b.pick(new String[]{"crate", "toolbox", "crate", "ammo_box"}), 19, G + 1, z, 90f, 0);
        }
        for (int y = G + 1; y < deck; y++) {
            b.set(bx1, y, 80, Material.POLISHED_BLACKSTONE);
            b.set(bx1, y, 94, Material.POLISHED_BLACKSTONE);
        }
        // An overhead crane on rails along the long walls.
        for (int x = x0 + 1; x < x1; x++) {
            b.set(x, G + h - 1, z0 + 1, Material.POLISHED_BLACKSTONE);
            b.set(x, G + h - 1, z1 - 1, Material.POLISHED_BLACKSTONE);
        }
        for (int z = z0 + 1; z <= z1 - 1; z++) {
            b.set(44, G + h - 1, z, Material.YELLOW_CONCRETE);
        }
        for (int y = G + h - 4; y < G + h - 1; y++) {
            b.set(44, y, 90, "iron_chain[axis=y]");
        }
        b.set(44, G + h - 5, 90, Material.IRON_BLOCK);
        // Doors: a roll-up opening east to the plaza, one north to the bank road, a door south.
        b.clear(x1, G + 1, 84, x1, G + 5, 90);
        for (int z = 84; z <= 90; z++) {
            b.set(x1, G + 6, z, Math.floorMod(z, 2) == 0 ? "yellow_concrete" : "black_concrete");
        }
        b.clear(36, G + 1, z0, 40, G + 5, z0);
        b.clear(42, G + 1, z1, 42, G + 2, z1);
        b.door(42, G + 1, z1, BlockFace.NORTH, "spruce");
        for (int x = x0 + 6; x < x1; x += 8) {
            b.hangingLantern(x, G + h - 3, 82, 3, false);
            b.hangingLantern(x, G + h - 3, 92, 3, false);
        }
        bp.container("toolbox", 55, G + 1, 75, 270f, 0);
        bp.container("toolbox", 55, G + 1, 99, 270f, 1);
        bp.container("ammo_box", 30, G + 1, 74, 0f, 1);
        bp.container("crate", 30, G + 1, 100, 180f, 0);
        bp.container("crate", 53, G + 1, 83, 270f, 0);
        bp.ai(40, G + 1, 83, 2, 12, "patrol");
        bp.ai(30, deck + 1, 73.5, 1, 4, "guard");
        bp.ai(22, deck + 1, 87, 1, 3, "guard");
    }

    /** The turbine hall's wall: a stone base, ribs every third block, high windows, a dark top band. */
    private static String hallWall(int along, int y) {
        int level = y - G;
        if (level <= 2) {
            return "stone_bricks";
        }
        if (level >= 13) {
            return "gray_concrete";
        }
        boolean rib = Math.floorMod(along, 3) == 0;
        if (level >= 9 && level <= 11 && !rib) {
            return "gray_stained_glass_pane";
        }
        return rib ? "gray_concrete" : "light_gray_concrete";
    }

    // ------------------------------------------------------------------ south: pump house

    private void pumpHouse() {
        // The settling basin: still water a block under the walkways, a curb around it.
        int x0 = 128;
        int z0 = 74;
        int x1 = 146;
        int z1 = 94;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                boolean rim = x == x0 || x == x1 || z == z0 || z == z1;
                boolean walk = !rim && (z == 84 || z == 85 || x == 137 || x == 138);
                b.set(x, G - 3, z, Material.SMOOTH_STONE);
                if (rim) {
                    b.fill(x, G - 2, z, x, G, z, Material.STONE_BRICKS);
                    if (!(x == x0 && (z == 84 || z == 85)) && !(z == z1 && (x == 137 || x == 138))) {
                        b.set(x, G + 1, z, "stone_brick_wall");
                    }
                } else if (walk) {
                    b.set(x, G - 2, z, Material.STONE_BRICKS);
                    b.set(x, G - 1, z, Material.STONE_BRICKS);
                    b.set(x, G, z, Material.SMOOTH_STONE);
                } else {
                    b.water(x, G - 2, z);
                    b.water(x, G - 1, z);
                    b.set(x, G, z, Material.AIR);
                }
            }
        }
        for (int x = x0 + 1; x < x1; x++) {
            if (x != 137 && x != 138) {
                b.set(x, G + 1, 83, "iron_bars");
                b.set(x, G + 1, 86, "iron_bars");
            }
        }
        for (int z = z0 + 1; z < z1; z++) {
            if (z != 84 && z != 85) {
                b.set(136, G + 1, z, "iron_bars");
                b.set(139, G + 1, z, "iron_bars");
            }
        }
        // Lilies of scum and an outfall pipe.
        b.cylinderX(x1 + 1, 150, G + 1, 78, 1.2, "light_gray_concrete", false);
        // The pump room.
        int px0 = 150;
        int pz0 = 72;
        int px1 = 164;
        int pz1 = 88;
        b.clear(px0, G + 1, pz0, px1, G + 9, pz1);
        b.fill(px0, G, pz0, px1, G, pz1, Material.SMOOTH_STONE);
        for (int y = G + 1; y <= G + 7; y++) {
            for (int x = px0; x <= px1; x++) {
                b.set(x, y, pz0, hutWall(x - px0, y));
                b.set(x, y, pz1, hutWall(x - px0, y));
            }
            for (int z = pz0; z <= pz1; z++) {
                b.set(px0, y, z, hutWall(z - pz0, y));
                b.set(px1, y, z, hutWall(z - pz0, y));
            }
        }
        b.fill(px0, G + 8, pz0, px1, G + 8, pz1, Material.SMOOTH_STONE);
        b.walls(px0, pz0, px1, pz1, G + 9, G + 9, Material.ANDESITE_WALL);
        for (int[] p : new int[][]{{154, 76}, {154, 84}, {160, 76}, {160, 84}}) {
            b.cylinder(p[0], p[1], G + 1, G + 3, 1.5, "iron_block", false);
            b.cylinder(p[0], p[1], G + 4, G + 4, 1.0, "light_blue_terracotta", false);
            b.fill(p[0], G + 5, p[1], p[0], G + 6, p[1], "light_gray_concrete");
        }
        b.fill(151, G + 6, 76, 163, G + 6, 76, "light_gray_concrete");
        b.fill(151, G + 6, 84, 163, G + 6, 84, "light_gray_concrete");
        b.clear(px0, G + 1, 80, px0, G + 2, 80);
        b.door(px0, G + 1, 80, BlockFace.EAST, "spruce");
        b.clear(157, G + 1, pz1, 157, G + 2, pz1);
        b.door(157, G + 1, pz1, BlockFace.NORTH, "spruce");
        b.lantern(157, G + 7, 80, true);
        bp.container("toolbox", 151, G + 1, 87, 0f, 0);
        bp.container("crate", 163, G + 1, 73, 180f, 0);
        bp.container("med_box", 163, G + 1, 87, 0f, 1);
        bp.container("ammo_box", 151, G + 1, 73, 180f, 1);
        // A water tower on legs, full.
        int tx = 155;
        int tz = 96;
        for (int[] leg : new int[][]{{-2, -2}, {2, -2}, {-2, 2}, {2, 2}}) {
            b.fill(tx + leg[0], G + 1, tz + leg[1], tx + leg[0], G + 6, tz + leg[1], "polished_blackstone_wall");
        }
        b.cylinder(tx, tz, G + 7, G + 7, 3.5, "light_gray_concrete", false);
        b.cylinder(tx, tz, G + 8, G + 12, 3.5, "light_gray_concrete", true);
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                if (dx * dx + dz * dz < 6.25) {
                    b.water(tx + dx, G + 8, tz + dz);
                    b.water(tx + dx, G + 9, tz + dz);
                    b.water(tx + dx, G + 10, tz + dz);
                    b.water(tx + dx, G + 11, tz + dz);
                }
            }
        }
        b.cylinder(tx, tz, G + 13, G + 13, 3.5, "smooth_stone_slab[type=bottom]", false);
        b.ladder(tx + 4, G + 1, G + 12, tz, BlockFace.EAST);
        b.fill(tx + 3, G + 1, tz, tx + 3, G + 6, tz, "polished_blackstone");
        bp.ai(137, G + 1, 84, 2, 8, "patrol");
        bp.ai(156, G + 1, 80, 1, 4, "guard");
        bp.container("crate", 132, G + 1, 96, 0f, 0);
    }

    /** A plain service building's wall: base, wall, a window band, a top band. */
    private static String hutWall(int along, int y) {
        int level = y - G;
        if (level == 1) {
            return "polished_andesite";
        }
        if (level >= 7) {
            return "gray_concrete";
        }
        boolean pier = Math.floorMod(along, 4) == 0;
        if ((level == 3 || level == 4) && !pier) {
            return "glass_pane";
        }
        return pier ? "gray_concrete" : "light_gray_concrete";
    }

    // ------------------------------------------------------------------ south: substation

    private void substation() {
        int x0 = 142;
        int z0 = 101;
        int x1 = 172;
        int z1 = 119;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                b.set(x, G, z, b.chance(0.7) ? Material.GRAVEL : Material.ANDESITE);
            }
        }
        // The control hut with the lever for the drain (built first: a house clears around itself).
        house("hut", 160, 112, 170, 117, 1, HUT, new String[]{"filing_cabinet", "computer", "toolbox"}, 1, false);
        b.set(168, G + 1, 115, Material.POLISHED_ANDESITE);
        b.set(168, G + 2, 115, "lever[face=floor,facing=north,powered=false]");
        bp.switches.add(new MapDef.SwitchDef("substation", "变电站电闸", new Pos(168.5, G + 2, 115.5, 0), 360));
        // The fence, with a gate on the west.
        for (int x = x0; x <= x1; x++) {
            fence(x, z0);
            fence(x, z1);
        }
        for (int z = z0; z <= z1; z++) {
            if (z < 108 || z > 112) {
                fence(x0, z);
            }
            fence(x1, z);
        }
        // Transformers: a cabinet with fins, insulators and rods on top.
        for (int[] t : new int[][]{{145, 103}, {151, 103}, {157, 103}, {145, 113}}) {
            b.fill(t[0], G + 1, t[1], t[0] + 2, G + 3, t[1] + 2, Material.GRAY_CONCRETE);
            for (int y = G + 1; y <= G + 3; y++) {
                b.set(t[0] - 1, y, t[1] + 1, "iron_bars");
                b.set(t[0] + 3, y, t[1] + 1, "iron_bars");
            }
            for (int dx = 0; dx <= 2; dx += 2) {
                b.set(t[0] + dx, G + 4, t[1] + 1, "lightning_rod[facing=up]");
            }
            b.set(t[0] + 1, G + 4, t[1] + 1, "end_rod[facing=up]");
        }
        // A gantry over the yard carrying the lines, a ladder up one leg, a sniper on its beam.
        for (int x : new int[]{147, 166}) {
            for (int z : new int[]{107, 109}) {
                b.fill(x, G + 1, z, x, G + 9, z, "polished_blackstone_wall");
            }
        }
        b.fill(147, G + 10, 107, 166, G + 10, 109, Material.POLISHED_BLACKSTONE);
        b.fill(148, G + 11, 107, 165, G + 11, 107, "iron_bars");
        b.fill(148, G + 11, 109, 165, G + 11, 109, "iron_bars");
        b.fill(147, G + 1, 108, 147, G + 9, 108, Material.POLISHED_BLACKSTONE);
        b.ladder(148, G + 1, G + 10, 108, BlockFace.EAST);
        for (int x = 150; x <= 164; x += 7) {
            b.line(x, G + 9, 106, x, G + 9, 103, "iron_chain[axis=z]");
            b.fill(x, G + 1, 102, x, G + 8, 102, "polished_blackstone_wall");
            b.set(x, G + 9, 102, "lightning_rod[facing=up]");
        }
        bp.ai(153, G + 1, 112, 2, 6, "guard");
        bp.ai(156, G + 11, 108, 1, 3, "sniper");
        bp.container("toolbox", 144, G + 1, 110, 90f, 1);
    }

    private void fence(int x, int z) {
        boolean post = Math.floorMod(x + z, 4) == 0;
        b.set(x, G + 1, z, post ? "polished_blackstone_wall" : "iron_bars");
        b.set(x, G + 2, z, post ? "polished_blackstone_wall" : "iron_bars");
    }

    // ------------------------------------------------------------------ south: logistics depot

    private void logistics() {
        int x0 = 22;
        int z0 = 132;
        int x1 = 56;
        int z1 = 152;
        int h = 8;
        b.clear(x0, G + 1, z0, x1, G + h + 8, z1);
        b.fill(x0, G, z0, x1, G, z1, Material.SMOOTH_STONE);
        for (int y = G + 1; y <= G + h; y++) {
            for (int x = x0; x <= x1; x++) {
                b.set(x, y, z0, warehouseWall(x - x0, y));
                b.set(x, y, z1, warehouseWall(x - x0, y));
            }
            for (int z = z0; z <= z1; z++) {
                b.set(x0, y, z, warehouseWall(z - z0, y));
                b.set(x1, y, z, warehouseWall(z - z0, y));
            }
        }
        slabRoof(x0, z0, x1, z1, G + h + 1, "waxed_weathered_cut_copper_slab", "red_terracotta");
        // Loading doors on the south (none into the office), a side door west, shelving inside.
        for (int dx : new int[]{4, 13}) {
            b.clear(x0 + dx, G + 1, z1, x0 + dx + 3, G + 4, z1);
            for (int x = x0 + dx; x <= x0 + dx + 3; x++) {
                b.set(x, G + 5, z1, Math.floorMod(x, 2) == 0 ? "yellow_concrete" : "black_concrete");
            }
        }
        b.clear(x0, G + 1, 140, x0, G + 2, 140);
        b.door(x0, G + 1, 140, BlockFace.EAST, "spruce");
        for (int z = z0 + 4; z <= z1 - 5; z += 4) {
            for (int x = x0 + 3; x <= x1 - 12; x++) {
                if (x >= 38 && x <= 40) {
                    continue;
                }
                boolean post = Math.floorMod(x - x0, 4) == 3;
                b.set(x, G + 1, z, post ? "stripped_spruce_log" : "barrel[facing=up]");
                b.set(x, G + 2, z, post ? "stripped_spruce_log" : "spruce_slab[type=top]");
                b.set(x, G + 3, z, post ? "stripped_spruce_log" : b.chance(0.5) ? "barrel[facing=up]" : "air");
                b.set(x, G + 4, z, "spruce_slab[type=bottom]");
            }
            bp.container(b.pick(new String[]{"crate", "ammo_box", "parcel", "toolbox"}), x0 + 2, G + 1, z, 90f, 0);
            bp.container(b.pick(new String[]{"crate", "weapon_case", "parcel"}), 39, G + 1, z + 1, 0f, b.chance(0.3) ? 1 : 0);
        }
        // The dispatch office in the east end, behind a keycard door, with a window to the floor.
        int ox = x1 - 9;
        b.fill(ox, G + 1, z0 + 1, ox, G + 4, z1 - 1, Material.WHITE_CONCRETE);
        b.fill(ox, G + 5, z0 + 1, x1 - 1, G + 5, z1 - 1, Material.SMOOTH_STONE);
        for (int z = z0 + 3; z <= z1 - 3; z += 2) {
            b.pane(ox, G + 3, z, "glass_pane");
        }
        b.clear(ox, G + 1, 142, ox, G + 2, 142);
        b.ironDoor(ox, G + 1, 142, BlockFace.WEST);
        bp.doors.add(new MapDef.DoorDef("cy_depot", new Pos(ox + 0.5, G + 1, 142.5, 0)));
        bp.container("safe", ox + 2, G + 1, z0 + 2, 0f, 1);
        bp.container("computer", x1 - 2, G + 1, z0 + 2, 0f, 1);
        bp.container("weapon_case", x1 - 2, G + 1, z1 - 2, 180f, 1);
        bp.container("filing_cabinet", ox + 2, G + 1, z1 - 2, 180f, 1);
        // Lamps on chains from the slab roof (four blocks up to it there).
        for (int x = x0 + 5; x < x1 - 9; x += 8) {
            b.hangingLantern(x, G + h - 1, 137, 4, false);
            b.hangingLantern(x, G + h - 1, 147, 4, false);
        }
        // The truck yard: two trucks, stacked containers, the cargo pod's pad.
        truck(26, 157, "white_concrete");
        truck(50, 160, "orange_concrete");
        for (int x = 58; x <= 64; x += 6) {
            shippingContainer(x, G + 1, 156, b.chance(0.5) ? "blue_concrete" : "green_terracotta", true);
            shippingContainer(x, G + 4, 156, "red_terracotta", false);
        }
        bp.container("crate", 61, G + 1, 157, 0f, 0);
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                boolean ring = Math.abs(dx) == 3 || Math.abs(dz) == 3;
                b.set(38 + dx, G, 166 + dz, ring ? Material.YELLOW_CONCRETE : Material.GRAY_CONCRETE);
            }
        }
        b.set(38, G, 166, Material.BLACK_CONCRETE);
        bp.extract("cargo_pod", "货运吊舱", 38, G + 1, 166, 3, ExtractType.PAID, 8, 30_000, 0, 0, "", 0, 1.0);
        bp.ai(36, G + 1, 142, 2, 12, "patrol");
        bp.ai(44, G + 1, 137, 1, 4, "guard");
        bp.ai(48, G + 1, 160, 1, 10, "patrol");
    }

    private static String warehouseWall(int along, int y) {
        int level = y - G;
        if (level <= 2) {
            return "stone_bricks";
        }
        boolean pier = Math.floorMod(along, 5) == 0;
        if (level == 6 && !pier) {
            return "gray_stained_glass_pane";
        }
        return pier ? "brown_terracotta" : "red_terracotta";
    }

    /**
     * A shallow roof of slabs over x0..x1, z0..z1 with its ridge along x: half a block up for each
     * block in from the long walls, starting at {@code y} over them, the gable ends filled.
     */
    private void slabRoof(int x0, int z0, int x1, int z1, int y, String slab, String gable) {
        for (int k = 0; z0 - 1 + k <= z1 + 1 - k; k++) {
            // In half blocks: an even step is a lower slab at y + k / 2, an odd one an upper slab there.
            int by = y + k / 2;
            Builder.Half half = k % 2 == 0 ? Builder.Half.BOTTOM : Builder.Half.TOP;
            for (int z : new int[]{z0 - 1 + k, z1 + 1 - k}) {
                for (int x = x0 - 1; x <= x1 + 1; x++) {
                    b.slab(x, by, z, slab, half);
                }
                if (z >= z0 && z <= z1) {
                    for (int yy = y; yy < by; yy++) {
                        b.set(x0, yy, z, gable);
                        b.set(x1, yy, z, gable);
                    }
                }
            }
        }
    }

    private void truck(int x, int z, String paint) {
        b.fill(x, G + 1, z, x + 2, G + 1, z + 7, Material.BLACK_CONCRETE);
        b.fill(x, G + 2, z, x + 2, G + 3, z + 1, paint);
        b.fill(x, G + 3, z, x + 2, G + 3, z, "glass");
        b.fill(x, G + 2, z + 2, x + 2, G + 4, z + 7, "light_gray_concrete");
        b.slab(x + 1, G + 4, z, "smooth_stone_slab", Builder.Half.BOTTOM);
    }

    /** Paint and the darker shade of its ribs, for shipping containers. */
    private static final String[][] CONTAINER_PAINT = {{"red_terracotta", "brown_terracotta"}, {"blue_concrete", "blue_terracotta"},
            {"green_terracotta", "green_concrete"}, {"orange_concrete", "orange_terracotta"}, {"white_concrete", "light_gray_concrete"}};

    /**
     * A shipping container five wide, three high and nine long: corrugated sides (a darker rib every
     * other block), corner posts, and the doors at the south end, open or barred shut.
     */
    private void shippingContainer(int x, int y, int z, String paint, boolean open) {
        String rib = paint;
        for (String[] p : CONTAINER_PAINT) {
            if (p[0].equals(paint)) {
                rib = p[1];
            }
        }
        for (int dx = 0; dx <= 4; dx++) {
            for (int dz = 0; dz <= 8; dz++) {
                for (int dy = 0; dy <= 2; dy++) {
                    boolean end = dz == 0 || dz == 8;
                    boolean side = dx == 0 || dx == 4;
                    String m = end || side && dz % 2 == 1 ? rib : paint;
                    b.set(x + dx, y + dy, z + dz, m);
                }
            }
        }
        b.clear(x + 1, y, z + 1, x + 3, y + 1, z + 7);
        if (open) {
            b.clear(x + 1, y, z + 8, x + 3, y + 1, z + 8);
        } else {
            // The locking bars down the shut doors.
            b.fill(x + 1, y, z + 8, x + 1, y + 1, z + 8, "polished_blackstone");
            b.fill(x + 3, y, z + 8, x + 3, y + 1, z + 8, "polished_blackstone");
        }
    }

    // ------------------------------------------------------------------ south: slag yard

    private void slagYard() {
        heap(118, 152, 9, 6);
        heap(142, 162, 8, 5);
        heap(154, 142, 6, 4);
        heap(128, 170, 6, 4);
        // A conveyor on trestles from the road out over the big heap.
        int y = G + 7;
        for (int x = 100; x <= 122; x++) {
            b.set(x, y, 133, Material.BLACK_CONCRETE);
            b.set(x, y, 134, Material.BLACK_CONCRETE);
            b.slab(x, y, 132, "polished_blackstone_slab", Builder.Half.TOP);
            b.slab(x, y, 135, "polished_blackstone_slab", Builder.Half.TOP);
            b.set(x, y + 1, 132, "iron_bars");
            b.set(x, y + 1, 135, "iron_bars");
            if (Math.floorMod(x, 6) == 4) {
                for (int yy = G + 1; yy < y; yy++) {
                    b.set(x, yy, 132, "polished_blackstone_wall");
                    b.set(x, yy, 135, "polished_blackstone_wall");
                }
            }
        }
        for (int z = 136; z <= 144; z++) {
            b.set(120, y - (z - 136) / 3, z, "polished_blackstone_slab[type=top]");
            b.set(121, y - (z - 136) / 3, z, "polished_blackstone_slab[type=top]");
        }
        b.ladder(101, G + 1, y - 1, 131, BlockFace.NORTH);
        b.fill(101, G + 1, 132, 101, y - 1, 132, Material.POLISHED_BLACKSTONE);
        b.set(101, y + 1, 132, "air");
        // A gantry crane over the east of the yard.
        for (int[] leg : new int[][]{{132, 136}, {132, 146}, {150, 136}, {150, 146}}) {
            b.fill(leg[0], G + 1, leg[1], leg[0], G + 12, leg[1], Material.YELLOW_CONCRETE);
        }
        b.fill(132, G + 13, 136, 150, G + 13, 136, Material.YELLOW_CONCRETE);
        b.fill(132, G + 13, 146, 150, G + 13, 146, Material.YELLOW_CONCRETE);
        b.fill(141, G + 13, 137, 141, G + 13, 145, Material.ORANGE_CONCRETE);
        for (int yy = G + 8; yy <= G + 12; yy++) {
            b.set(141, yy, 141, "iron_chain[axis=y]");
        }
        b.set(141, G + 7, 141, Material.IRON_BLOCK);
        // The supply drop between the heaps, sandbagged.
        bp.container("airdrop", 132, G + 1, 154, 0f, 2);
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz : new int[]{-3, 3}) {
                if (Math.abs(dx) > 1) {
                    b.set(132 + dx, G + 1, 154 + dz, Material.PACKED_MUD);
                    b.slab(132 + dx, G + 2, 154 + dz, "mud_brick_slab", Builder.Half.BOTTOM);
                }
            }
        }
        bp.ai(132, G + 1, 151, 2, 5, "guard");
        bp.ai(120, G + 1, 162, 2, 14, "patrol");
        bp.ai(110, y + 1, 133.5, 1, 3, "sniper");
        String[] yard = {"crate", "toolbox", "crate", "ammo_box", "parcel"};
        for (int[] c : new int[][]{{106, 146}, {146, 152}, {112, 168}, {160, 158}, {138, 132}}) {
            bp.container(b.pick(yard), c[0], G + 1, c[1], 0f, 0);
        }
    }

    /** A cone of slag, its steps softened with stairs climbing towards the top. */
    private void heap(int cx, int cz, int r, int h) {
        Material[] slag = {Material.BLACKSTONE, Material.BASALT, Material.BLACKSTONE, Material.MAGMA_BLOCK, Material.TUFF};
        for (int k = 0; k < h; k++) {
            double rk = r * (1 - k / (double) h);
            int reach = (int) Math.ceil(rk);
            for (int dx = -reach; dx <= reach; dx++) {
                for (int dz = -reach; dz <= reach; dz++) {
                    double d = Math.sqrt(dx * dx + dz * dz);
                    if (d > rk) {
                        continue;
                    }
                    int x = cx + dx;
                    int z = cz + dz;
                    if (d > rk - 1) {
                        BlockFace up = Math.abs(dx) > Math.abs(dz) ? (dx > 0 ? BlockFace.WEST : BlockFace.EAST)
                                : (dz > 0 ? BlockFace.NORTH : BlockFace.SOUTH);
                        b.stairs(x, G + 1 + k, z, b.chance(0.5) ? "blackstone_stairs" : "cobbled_deepslate_stairs", up, false);
                    } else {
                        b.set(x, G + 1 + k, z, slag[b.random().nextInt(slag.length)]);
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ exits

    private void exits() {
        northTunnel();
        slagGate();
        cableCar();
        drain();
        ventShaft();
    }

    /** The rail tunnel through the north cliff: lined, lit, an arched portal of stairs. */
    private void northTunnel() {
        int x0 = 20;
        int x1 = 30;
        // A headland of rock over the tunnel, so it is bored into the cliff rather than standing on the slope.
        Material[] rock = {Material.BASALT, Material.TUFF, Material.BLACKSTONE, Material.SMOOTH_BASALT};
        for (int x = 16; x <= 34; x++) {
            for (int z = -12; z <= 9; z++) {
                int rise = Math.max(cliff(x, z), 10 - Math.max(0, Math.abs(x - 25) - 7) - Math.max(0, z - 6) * 2);
                for (int y = G + 1; y <= G + rise; y++) {
                    if (b.type(x, y, z) == Material.AIR) {
                        b.set(x, y, z, rock[Math.floorMod(x * 5 + y * 3 + z, rock.length)]);
                    }
                }
            }
        }
        for (int z = -12; z <= 9; z++) {
            for (int x = x0; x <= x1; x++) {
                int dx = Math.abs(x - 25);
                int roof = dx <= 3 ? 6 : dx == 4 ? 5 : 4;
                for (int y = G + 1; y <= G + 8; y++) {
                    boolean inside = x > x0 && x < x1 && y <= G + roof;
                    if (inside) {
                        b.set(x, y, z, Material.AIR);
                    } else if (y <= G + roof + 1) {
                        b.set(x, y, z, Math.floorMod(z, 4) == 0 ? Material.POLISHED_DEEPSLATE : Material.DEEPSLATE_BRICKS);
                    }
                }
            }
            if (Math.floorMod(z, 6) == 0) {
                b.lantern(21, G + 4, z, false);
                b.set(21, G + 3, z, "deepslate_brick_wall");
                b.set(21, G + 2, z, "deepslate_brick_wall");
                b.set(21, G + 1, z, "deepslate_brick_wall");
            }
            // The tracks run on into the dark.
            b.set(23, G + 1, z, "rail[shape=north_south]");
            b.set(27, G + 1, z, "rail[shape=north_south]");
        }
        // The map's invisible wall closes the tunnel again where the bore cut through it (z -1): the
        // tunnel is seen running on, but nobody walks past the extract into it.
        for (int x = x0 + 1; x < x1; x++) {
            for (int y = G + 1; y <= G + 8; y++) {
                Material m = b.type(x, y, -1);
                if (m == Material.AIR || m == Material.RAIL) {
                    b.set(x, y, -1, m == Material.RAIL ? "rail[shape=north_south]" : "barrier");
                    if (m == Material.RAIL) {
                        b.set(x, y + 1, -1, Material.BARRIER);
                    }
                }
            }
        }
        // The portal: an arch of upside-down stairs on piers, the name over it.
        int z = 10;
        for (int y = G + 1; y <= G + 9; y++) {
            b.set(19, y, z, Material.STONE_BRICKS);
            b.set(31, y, z, Material.STONE_BRICKS);
            b.set(19, y, z - 1, Material.STONE_BRICKS);
            b.set(31, y, z - 1, Material.STONE_BRICKS);
        }
        for (int x = 20; x <= 30; x++) {
            int dx = Math.abs(x - 25);
            int under = dx <= 3 ? 7 : dx == 4 ? 6 : 5;
            b.stairs(x, G + under, z, "stone_brick_stairs", x < 25 ? BlockFace.WEST : x > 25 ? BlockFace.EAST : BlockFace.SOUTH, true);
            for (int y = G + under + 1; y <= G + 9; y++) {
                b.set(x, y, z, Material.STONE_BRICKS);
            }
            b.slab(x, G + 10, z, "stone_brick_slab", Builder.Half.BOTTOM);
        }
        for (int x = 22; x <= 28; x++) {
            b.set(x, G + 9, z + 1, Math.floorMod(x, 2) == 0 ? "yellow_terracotta" : "black_terracotta");
        }
        bp.extract("north_tunnel", "北段铁路隧道", 25, G + 1, 4, 4, ExtractType.ALWAYS, 8, 0, 0, 0, "", 0, 1.0);
    }

    /** The gate in the south cliff out of the slag yard. */
    private void slagGate() {
        for (int z = S - 1 - EDGE - 1; z < S; z++) {
            for (int x = 85; x <= 98; x++) {
                b.set(x, G, z, x == 85 || x == 98 ? Material.STONE_BRICKS : Material.GRAY_CONCRETE);
                if (x == 85 || x == 98) {
                    b.fill(x, G + 1, z, x, G + 4, z, Material.STONE_BRICKS);
                    b.set(x, G + 5, z, "stone_brick_wall");
                }
            }
        }
        int z = S - 8;
        for (int x : new int[]{86, 97}) {
            for (int y = G + 1; y <= G + 9; y++) {
                b.set(x, y, z, Math.floorMod(y, 2) == 0 ? Material.YELLOW_CONCRETE : Material.BLACK_CONCRETE);
            }
        }
        b.fill(86, G + 10, z, 97, G + 10, z, Material.YELLOW_CONCRETE);
        for (int x = 92; x <= 96; x++) {
            b.fill(x, G + 1, z + 1, x, G + 4, z + 1, "iron_bars");
        }
        b.lantern(91, G + 9, z, true);
        bp.extract("slag_gate", "渣场南闸", 90, G + 1, S - 5, 3.5, ExtractType.ALWAYS, 8, 0, 0, 0, "", 0, 0.5);
    }

    /** The cable car station at the foot of the west cliff, cables up over it. */
    private void cableCar() {
        int x0 = 9;
        int z0 = 103;
        int x1 = 17;
        int z1 = 115;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                b.set(x, G, z, Material.POLISHED_ANDESITE);
                b.clear(x, G + 1, z, x, G + 10, z);
            }
        }
        for (int[] p : new int[][]{{x0, z0}, {x1, z0}, {x0, z1}, {x1, z1}}) {
            b.fill(p[0], G + 1, p[1], p[0], G + 5, p[1], "polished_deepslate_wall");
        }
        gableRoof(x0, z0, x1, z1, G + 6, "deepslate_tile_stairs", "deepslate_tile_slab", "light_gray_concrete");
        // The cabin waiting at the platform, the bull wheel and the cables.
        b.fill(11, G + 1, 107, 14, G + 4, 111, Material.RED_CONCRETE);
        b.clear(12, G + 1, 108, 13, G + 3, 110);
        b.fill(11, G + 2, 108, 11, G + 3, 110, "glass");
        b.fill(14, G + 2, 108, 14, G + 3, 110, "glass");
        b.clear(14, G + 1, 109, 14, G + 2, 109);
        b.set(12, G + 5, 109, "iron_chain[axis=y]");
        b.cylinder(12, 109, G + 6, G + 6, 1.0, "iron_block", false);
        for (int x = -12; x <= 12; x++) {
            b.set(x, G + 6 + Math.max(0, (12 - x)) / 2, 107, "iron_chain[axis=x]");
            b.set(x, G + 6 + Math.max(0, (12 - x)) / 2, 111, "iron_chain[axis=x]");
        }
        bp.extract("cable_car", "西崖索道", 13, G + 1, 109, 3, ExtractType.TIMED, 8, 0, 480, 1200, "", 0, 0.7);
    }

    /** The drain culvert in the east cliff: a round concrete pipe, a grate and a puddle. */
    private void drain() {
        int cz = 148;
        b.cylinderX(S - 1 - EDGE - 1, S + 4, G + 2, cz, 3.0, "smooth_stone", false);
        b.cylinderX(S - 1 - EDGE - 1, S + 4, G + 2, cz, 2.2, "air", false);
        for (int x = S - 1 - EDGE - 1; x <= S + 4; x++) {
            for (int z = cz - 1; z <= cz + 1; z++) {
                b.set(x, G, z, Material.SMOOTH_STONE);
                b.set(x, G + 1, z, "smooth_stone_slab[type=bottom,waterlogged=true]");
            }
        }
        for (int z = cz - 2; z <= cz + 2; z++) {
            for (int y = G + 1; y <= G + 4; y++) {
                if (b.type(S - 3, y, z) == Material.AIR || b.type(S - 3, y, z) == Material.SMOOTH_STONE_SLAB) {
                    b.set(S - 3, y, z, y == G + 1 ? "smooth_stone_slab[type=bottom,waterlogged=true]" : "iron_bars");
                }
            }
        }
        bp.extract("drain", "排渣涵洞", S - 6, G + 1, cz, 2.5, ExtractType.SWITCH, 8, 0, 0, 0, "substation", 0, 1.0);
    }

    /** The vent shaft out through the east cliff: a fan housing, a crawl-sized grate. */
    private void ventShaft() {
        int z0 = 93;
        int z1 = 99;
        for (int x = S - 1 - EDGE - 1; x < S; x++) {
            for (int z = z0; z <= z1; z++) {
                boolean side = z == z0 || z == z1;
                b.set(x, G, z, Material.SMOOTH_STONE);
                for (int y = G + 1; y <= G + 6; y++) {
                    b.set(x, y, z, side || y == G + 6 ? Material.GRAY_CONCRETE : Material.AIR);
                }
            }
        }
        // The fan at the back, behind bars.
        int fx = S - 2;
        for (int z = z0 + 1; z < z1; z++) {
            for (int y = G + 1; y <= G + 5; y++) {
                b.set(fx, y, z, (y + z) % 2 == 0 ? Material.IRON_BLOCK : Material.POLISHED_DEEPSLATE);
            }
        }
        b.set(fx, G + 3, 96, Material.SEA_LANTERN);
        for (int z = z0 + 1; z < z1; z++) {
            b.set(S - 5, G + 4, z, "iron_bars");
            b.set(S - 5, G + 5, z, "iron_bars");
        }
        b.lantern(S - 7, G + 5, 96, true);
        bp.extract("vent", "通风竖井", S - 4, G + 1, 96, 2.5, ExtractType.NO_BACKPACK, 8, 0, 0, 0, "", 0, 0.6);
    }

    // ------------------------------------------------------------------ props and spawns

    private void props() {
        // Jersey barriers and sandbags as cover in the open.
        int placed = 0;
        for (int i = 0; i < 90 && placed < 45; i++) {
            int x = b.between(14, S - 15);
            int z = b.between(14, S - 15);
            if (b.type(x, G + 1, z) != Material.AIR || b.type(x, G + 3, z) != Material.AIR || cliff(x, z) > 0
                    || Math.abs(z - riftCenter(x)) - riftHalf(x) < 3 || inside(x, z)) {
                continue;
            }
            boolean alongX = b.chance(0.5);
            int len = b.between(3, 5);
            for (int k = 0; k < len; k++) {
                int px = alongX ? x + k : x;
                int pz = alongX ? z : z + k;
                if (b.type(px, G + 1, pz) != Material.AIR || inside(px, pz)) {
                    break;
                }
                if (placed % 2 == 0) {
                    b.set(px, G + 1, pz, Material.SMOOTH_STONE);
                    b.slab(px, G + 2, pz, "smooth_stone_slab", Builder.Half.BOTTOM);
                } else {
                    b.set(px, G + 1, pz, Material.PACKED_MUD);
                    b.slab(px, G + 2, pz, "mud_brick_slab", Builder.Half.BOTTOM);
                }
            }
            placed++;
        }
        int[][] crates = {{70, 46}, {110, 46}, {58, 108}, {112, 100}, {74, 130}, {150, 130}, {18, 60}, {166, 44}, {100, 62},
                {40, 62}, {136, 63}, {66, 112}, {124, 104}, {84, 120}, {104, 120}};
        for (int[] c : crates) {
            if (b.type(c[0], G + 1, c[1]) == Material.AIR) {
                bp.container(b.chance(0.5) ? "crate" : "parcel", c[0], G + 1, c[1], 0f, 0);
            }
        }
        // Bridge guards on the south banks.
        bp.ai(91.5, G + 1, 66, 2, 4, "guard");
        bp.ai(30.5, G + 1, 66, 1, 4, "guard");
        bp.ai(127, G + 1, 66, 1, 4, "guard");
    }

    /** Whether (x, z) is under one of the buildings (props keep out). */
    private static boolean inside(int x, int z) {
        int[][] boxes = {{18, 72, 58, 102}, {72, 76, 111, 115}, {128, 74, 146, 94}, {150, 72, 164, 100}, {142, 104, 172, 120},
                {22, 132, 56, 152}, {20, 154, 70, 170}, {37, 12, 59, 29}, {63, 13, 120, 36}, {20, 5, 36, 36},
                {127, 13, 175, 46}, {100, 130, 160, 175}, {8, 102, 18, 116}};
        for (int[] box : boxes) {
            if (x >= box[0] - 1 && x <= box[2] + 1 && z >= box[1] - 1 && z <= box[3] + 1) {
                return true;
            }
        }
        return false;
    }

    private void spawns() {
        // Six squads' landing points around the edge, every one at least 30 blocks from a soldier's post.
        int[][] groups = {{13, 14}, {170, 14}, {12, 120}, {172, 140}, {13, 171}, {170, 171}};
        for (int g = 0; g < groups.length; g++) {
            int[] s = groups[g];
            float yaw = (float) Math.toDegrees(Math.atan2(-(92 - s[0]), 92 - s[1]));
            for (int k = 0; k < 3; k++) {
                bp.spawn(g + 1, s[0] + (k - 1) * 2, G + 1, s[1] + (k % 2), yaw);
            }
        }
    }
}
