package net.infnetwork.snowball.craftov.client;

import io.netty.buffer.Unpooled;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import org.junit.jupiter.api.Test;

import java.util.List;

import static net.infnetwork.snowball.craftov.client.InfSession.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

final class HudMotionTest {
    private static final long MS = 1_000_000L;
    private final HudMotion hud = new HudMotion();

    private static byte[] sample(int health, int stamina, int left) {
        return new HudFrame(500, health, stamina, 0, left, left == 0 ? 0 : 100,
                1, 65, 2, 1, "试验场", "常驻撤离点", "", "", "", List.of()).encode();
    }

    @Test void optInAndExpiryAreConnectionLocal() {
        byte[] data = sample(80, 60, 0);
        assertFalse(hud.offer(1, 0));
        hud.phase(LOBBY, 0);
        assertFalse(hud.offer(2, 0));
        assertTrue(hud.offer(1, 0));
        assertEquals(-1, hud.receive(data, 1));
        assertNull(hud.current(1));
        hud.phase(RAID, 20 * MS);
        assertEquals(1, hud.receive(data, 1100 * MS));
        assertEquals(-1, hud.receive(data, 1200 * MS));
        assertNotNull(hud.current(1250 * MS));
        assertNull(hud.current(3200 * MS));
        hud.reset();
        hud.phase(RAID, 3300 * MS);
        assertEquals(-1, hud.receive(data, 3400 * MS));
        assertNull(hud.current(3400 * MS));
    }

    @Test void metersOnlyInterpolateBetweenConfirmedValues() {
        hud.phase(RAID, 0);
        hud.offer(1, 0);
        hud.receive(sample(100, 100, 0), 1);
        hud.receive(sample(50, 40, 0), 250 * MS);
        assertEquals(100, hud.health(250 * MS));
        assertEquals(75, hud.health(370 * MS));
        assertEquals(70, hud.stamina(370 * MS));
        assertEquals(40, hud.stamina(800 * MS));
        assertEquals(50, hud.health(800 * MS));
        hud.phase(EXTRACTING, 850 * MS);
        hud.receive(sample(50, 40, 100), 850 * MS);
        hud.receive(sample(50, 40, 50), 1100 * MS);
        assertEquals(.25f, hud.progress(1220 * MS));
        assertEquals(.5f, hud.progress(1800 * MS));
        hud.phase(RAID, 2000 * MS);
        assertNull(hud.current(2000 * MS));
        assertEquals(-1, hud.receive(sample(50, 40, 2), 2100 * MS));
        hud.receive(sample(50, 70, 0), 2200 * MS);
        assertEquals(0, hud.progress(2200 * MS));
        hud.phase(LOBBY, 2300 * MS);
        assertNull(hud.current(2300 * MS));
    }

    @Test void invalidFramesDisableTheStreamWithoutAllocatingThePayload() {
        var bytes = Unpooled.buffer();
        try {
            bytes.writeZero(HudFrame.MAX_BYTES + 1);
            var payload = InfPayloads.Display.CODEC.decode(bytes);
            assertFalse(bytes.isReadable());
            assertEquals(0, payload.bytes().length);
            hud.phase(RAID, 0);
            hud.offer(1, 0);
            assertEquals(0, hud.receive(payload.bytes(), 1));
            assertEquals(-1, hud.receive(sample(100, 80, 0), 1000 * MS));
            assertNull(hud.current(1000 * MS));
        } finally {
            bytes.release();
        }
    }
}
