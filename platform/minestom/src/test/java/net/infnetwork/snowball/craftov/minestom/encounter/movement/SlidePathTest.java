package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static net.infnetwork.snowball.craftov.minestom.encounter.movement.SlidePath.Result.*;
import static org.junit.jupiter.api.Assertions.*;

final class SlidePathTest {
    private static final Pos START = new Pos(.5, 65, .5);
    private static final Block.Getter FLAT = (x, y, z, c) -> y == 64 ? Block.STONE : Block.AIR;

    @BeforeAll static void init() { if (MinecraftServer.process() == null) MinecraftServer.init(); }

    @Test void tapsUseRealTimeAndRequireSprintForwardAndRelease() {
        for (int ms : new int[]{299, 300, 301}) {
            var track = new SlideTrack();
            track.sprint(1);
            track.sneak(true, false, true, 150_000_001);
            track.sneak(false, false, true, 350_000_001);
            track.sneak(true, false, true, 150_000_001 + ms * 1_000_000L);
            assertEquals(ms <= 300, track.requested());
            assertFalse(track.requested());
        }
        for (int reject = 0; reject < 4; reject++) {
            var track = new SlideTrack();
            track.sprint(1);
            track.sneak(true, reject != 0, true, 151_000_000);
            if (reject != 1) track.sneak(false, false, true, reject == 2 ? 352_000_000 : 250_000_000);
            track.sneak(true, false, reject != 3, 399_000_000);
            assertFalse(track.requested());
        }
    }

    @Test void motionBeatsViewAndCooldownAlsoNeedsAnotherRun() {
        var track = new SlideTrack();
        for (int i = 1; i <= 8; i++) track.sample(START.add(i * .28, 0, 0), true, .15, i, i);
        assertTrue(track.moving());
        assertEquals(-90, track.heading(), .001);
        assertEquals(.15 * 2.1585, track.pace(18), .0001);
        assertEquals(.286, track.pace(19));
        track.ended(20);
        for (int i = 0; i < 9; i++) track.sample(START, true, .13, 21 + i, i);
        assertFalse(track.cooled(50));
        track.sample(START, true, .13, 30, 10);
        assertFalse(track.cooled(49));
        assertTrue(track.cooled(50));
        assertFalse(track.moving());
    }

    @Test void exactFlatPaceSteeringAndJumpCarry() {
        var slide = new SlidePath(START, 0, .286);
        for (int i = 0; i < 16; i++) assertEquals(MOVED, slide.advance(FLAT, pos -> true, false, false, false));
        assertEquals(STOP, slide.advance(FLAT, pos -> true, false, false, false));
        assertEquals(17, slide.ticks());
        assertEquals(.286 * 1.4 * (1 - Math.pow(.93, 17)) / .07, slide.feet().z() - .5, 1e-6);
        var turn = new SlidePath(START, 0, .5);
        turn.advance(FLAT, pos -> true, true, false, false);
        assertEquals(-1.5f, turn.feet().yaw());
        assertEquals(.45, turn.feet().distance(START), 1e-6);
        turn.advance(FLAT, pos -> true, false, true, false);
        assertEquals(0, turn.feet().yaw());
        assertEquals(JUMP, turn.advance(FLAT, pos -> true, false, false, true));
        assertEquals(.45 * .93 * .93 * .546 * 20, turn.momentum(JUMP).z(), 1e-6);
    }

    @Test void currentDoorAndCoverControlMovementAndStoneBlocksSound() {
        var manager = MinecraftServer.getInstanceManager();
        var world = manager.createInstanceContainer();
        try {
            world.setGenerator(unit -> unit.modifier().fillHeight(64, 65, Block.STONE));
            world.loadChunk(0, 0).join();
            var lower = new BlockVec(3, 65, 3);
            world.setBlock(lower, Block.IRON_DOOR.withProperty("half", "lower"));
            world.setBlock(lower.add(0, 1, 0), Block.IRON_DOOR.withProperty("half", "upper"));
            var blocks = new RaidBlocks(world, Map.of(lower, "dorm_201"), Set.of());
            var start = new Pos(3.5, 65, 1.5);
            assertEquals(SlidePath.Result.WALL, travel(start, blocks));
            var catalog = new LootCatalog();
            var owner = new Profile();
            owner.loadout.put(3, catalog.create("key_dorm", 1));
            assertTrue(blocks.door(lower, new Cargo(catalog, owner, true), catalog).contains("已解锁"));
            assertEquals(SlidePath.Result.STOP, travel(start, blocks));
            var cover = new BlockVec(3, 65, 4);
            blocks.cover(cover, true);
            assertEquals(SlidePath.Result.WALL, travel(start, blocks));
            blocks.cover(cover, false);
            assertEquals(SlidePath.Result.STOP, travel(start, blocks));
            var ear = new Pos(6.5, 66.62, 1.5);
            var feet = new Pos(6.5, 65.1, 13.5);
            assertFalse(Footsteps.occluded(blocks, ear, feet));
            world.setBlock(6, 65, 8, Block.STONE);
            assertTrue(Footsteps.occluded(blocks, ear, feet));
            world.setBlock(6, 65, 8, Block.GLASS);
            assertFalse(Footsteps.occluded(blocks, ear, feet));
        } finally { manager.unregisterInstance(world); }
    }

    private static SlidePath.Result travel(Pos start, Block.Getter terrain) {
        var slide = new SlidePath(start, 0, .286);
        for (int i = 0; i < 20; i++) {
            var result = slide.advance(terrain, p -> true, false, false, false);
            if (result != MOVED) return result;
        }
        throw new AssertionError("slide exceeded its deadline");
    }

    @Test void followsSlabsAndOneBlockDropsButStopsAtWallsLedgesAndBounds() {
        Block.Getter stairs = (x, y, z, c) -> z == 1 && y == 65 ? Block.STONE_SLAB : FLAT.getBlock(x, y, z);
        var slide = new SlidePath(START, 0, .286);
        assertEquals(MOVED, slide.advance(stairs, p -> true, false, false, false));
        assertEquals(65.5, slide.feet().y());
        var before = slide.feet();
        slide.advance(stairs, p -> true, false, false, false);
        assertEquals(.286 * 1.4 * .85, slide.feet().z() - before.z(), 1e-6);
        var edge = new Pos(.5, 65, 1.29);
        Block.Getter drop = (x, y, z, c) -> y == (z < 1 ? 64 : 63) ? Block.STONE : Block.AIR;
        slide = new SlidePath(edge, 0, .286);
        assertEquals(MOVED, slide.advance(drop, p -> true, false, false, false));
        assertEquals(64, slide.feet().y());
        assertEquals(LEDGE, slide.advance((x,y,z,c) -> Block.AIR, p -> true, false, false, false));
        assertEquals(.286 * 1.4 * .965 * 20, slide.momentum(LEDGE).z(), 1e-6);
        for (int obstacle : new int[]{65, 66}) {
            Block.Getter wall = (x,y,z,c) -> y == obstacle && z == 1 ? Block.STONE : FLAT.getBlock(x,y,z);
            slide = new SlidePath(START, 0, .286);
            assertEquals(WALL, slide.advance(wall, p -> true, false, false, false));
            assertEquals(START, slide.feet());
        }
        assertEquals(WALL, slide.advance(FLAT, p -> false, false, false, false));
    }
}
