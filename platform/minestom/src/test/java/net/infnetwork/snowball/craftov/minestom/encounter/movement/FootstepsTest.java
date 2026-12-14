package net.infnetwork.snowball.craftov.minestom.encounter.movement;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.block.Block;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static net.infnetwork.snowball.craftov.minestom.encounter.movement.Footsteps.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

final class FootstepsTest {
    @BeforeAll static void init() { if (MinecraftServer.process() == null) MinecraftServer.init(); }

    @Test void eightFamiliesFollowTheOriginalBlockTags() {
        assertEquals("stone", Footsteps.surface(Block.STONE));
        assertEquals("metal", Footsteps.surface(Block.IRON_BLOCK));
        assertEquals("wood", Footsteps.surface(Block.OAK_STAIRS));
        assertEquals("wood", Footsteps.surface(Block.OAK_LOG));
        assertEquals("gravel", Footsteps.surface(Block.GRAVEL));
        assertEquals("grass", Footsteps.surface(Block.DIRT));
        assertEquals("sand", Footsteps.surface(Block.RED_SAND));
        assertEquals("snow", Footsteps.surface(Block.SNOW));
        assertEquals("cloth", Footsteps.surface(Block.RED_WOOL));
        assertEquals("cloth", Footsteps.surface(Block.BLUE_CARPET));
    }

    @Test void jumpOwesOneStepAndADeepLandingReplacesIt() {
        var steps = new Footsteps();
        assertNull(steps.step(Pos.ZERO, true, false, false));
        assertNull(steps.step(new Pos(1, 0, 0), true, false, false));
        assertEquals(WALK, steps.step(new Pos(1.6, 0, 0), true, false, false));
        assertNull(steps.step(new Pos(3.5, 1, 0), false, false, true));
        assertEquals(RUN, steps.step(new Pos(4, 0, 0), true, false, true));
        assertNull(steps.step(new Pos(6, 2, 0), false, false, false));
        assertEquals(LAND, steps.step(new Pos(7, 0, 0), true, false, false));
        assertNull(steps.step(new Pos(8, 0, 0), true, false, false));
        assertNull(steps.step(new Pos(10, 0, 0), true, true, true));
        assertNull(steps.step(new Pos(20, 0, 0), true, false, true));
    }

    @Test void disabledStepsAndZeroRangesDoNotProduceAudibleCues() {
        var disabled = new MovementRules.Steps(java.util.Map.of("enabled", false));
        for (var kind : Footsteps.Kind.values()) assertEquals(0, Footsteps.range(disabled, kind, false));
        var muted = new MovementRules.Steps(java.util.Map.of("sprint-range", 0, "land-range", 0, "slide-range", 0));
        for (var kind : new Footsteps.Kind[]{RUN, LAND, SLIDE}) assertEquals(0, Footsteps.range(muted, kind, false));
        var cue = new Footsteps.Cue(Pos.ZERO, WALK, 16, 1);
        assertTrue(cue.audibleGain(null, new Pos(5, 0, 0)) > 0);
        assertEquals(0, cue.audibleGain(null, new Pos(15.99, 0, 0)));
    }

    @Test void rangesWallAndSilentWalk() {
        assertEquals(0, Footsteps.range(WALK, true));
        assertEquals(16, Footsteps.range(WALK, false));
        assertEquals(32, Footsteps.range(RUN, false));
        assertEquals(24, Footsteps.range(SLIDE, true));
        assertEquals(24, Footsteps.range(LAND, true));
        assertEquals(0, Footsteps.gain(RUN, 32, 17, true));
        assertEquals(0, Footsteps.gain(WALK, 16, 17, false));
        assertTrue(Footsteps.gain(RUN, 32, 17, false) > .01);
        assertEquals(Footsteps.gain(SLIDE, 24, 8, false), Footsteps.gain(SLIDE, 24, 4, true));
    }
}
