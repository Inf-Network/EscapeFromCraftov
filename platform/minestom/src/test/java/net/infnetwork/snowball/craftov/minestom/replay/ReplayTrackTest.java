package net.infnetwork.snowball.craftov.minestom.replay;

import net.infnetwork.snowball.craftov.core.replay.ReplayTiming;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.EntityPose;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class ReplayTrackTest {
    private final UUID source = UUID.randomUUID();
    private final UUID victim = UUID.randomUUID();
    private final ReplayTrack.Actor actor = new ReplayTrack.Actor(Pos.ZERO, EntityPose.STANDING);
    private final ReplayTrack track = new ReplayTrack();

    @Test void boundedAndEndsAtTheLastHit() {
        for (int i = 0; i <= 4000; i += 2) {
            track.sample(i, Map.of(source, actor, victim, actor));
            for (int n = 0; n < 5; n++) track.hit(i, source, victim, null);
        }
        assertEquals(101, track.frames());
        assertEquals(256, track.hits());
        track.sample(4002, Map.of(source, actor, victim, actor));
        var clip = track.cut(4002, source, victim, actor, "");
        assertNotNull(clip);
        assertEquals(3882, clip.start());
        assertEquals(4000, clip.end());
        assertTrue(clip.shots().getLast().impact());
        assertNull(track.cut(4121, source, victim, actor, ""));
        assertNull(track.cut(4002, victim, victim, actor, ""));
        assertNull(track.cut(4002, source, UUID.randomUUID(), actor, ""));
    }

    @Test void noStitchingAcrossMissingActorsOrOtherRaids() {
        for (int i = 0; i <= 12; i += 2) {
            track.sample(i, i == 6 ? Map.of(victim, actor) : Map.of(source, actor, victim, actor));
        }
        track.hit(13, source, victim, "守卫");
        assertEquals(8, track.cut(13, null, victim, actor, "守卫").start());
        assertNull(track.cut(13, null, victim, actor, "坠落"));
        assertNull(new ReplayTrack().cut(13, source, victim, actor, "守卫"));
    }

    @Test void slowMotionAndShortestTurn() {
        assertEquals(100, ReplayTiming.next(99, 120));
        assertEquals(100.5, ReplayTiming.next(100, 120));
        assertEquals(180, ReplayTrack.mix(Pos.ZERO.withYaw(179), Pos.ZERO.withYaw(-179), .5).yaw());
    }
}
