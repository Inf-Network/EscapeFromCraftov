package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise the authoritative countdown, independent of wall time and connection changes. */
final class RaidAlertsTest {
    private static final class Listener implements Audience {
        final List<Sound> sounds = new ArrayList<>();
        final List<String> messages = new ArrayList<>();

        @Override public void sendMessage(Component message) {
            messages.add(PlainTextComponentSerializer.plainText().serialize(message));
        }
        @Override public void playSound(Sound sound) { sounds.add(sound); }
        @Override public void sendActionBar(Component message) { fail("Overwrote personal HUD"); }
    }

    @Test void oneCuePerDisplayedSecondAcrossEveryTickAndDuplicatePolls() {
        var clock = new RaidAlerts();
        var packed = new Listener();
        var vanilla = new Listener();
        var fired = new ArrayList<Integer>();
        for (int left = 301 * 20; left >= -20; left--) {
            var cue = clock.poll(left);
            assertNull(clock.poll(left));
            if (cue == null) continue;
            fired.add(left);
            cue.send(packed, true, false);
            cue.send(vanilla, false, false);
        }
        assertEquals(List.of(6000, 1200, 200, 180, 160, 140, 120, 100, 80, 60, 40, 20), fired);
        assertEquals(List.of("行动剩余 5 分钟，请尽快撤离。", "行动剩余 60 秒 · 超时未撤离将视为失踪。"), packed.messages);
        assertEquals(packed.messages, vanilla.messages);
        assertEquals(12, packed.sounds.size());
        assertEquals(12, vanilla.sounds.size());
        for (int i = 0; i < 12; i++) {
            var custom = packed.sounds.get(i);
            var standard = vanilla.sounds.get(i);
            assertEquals(i < 2 ? "craftov:raid.warning" : "craftov:extract.final", custom.name().asString());
            assertEquals(i < 2 ? "minecraft:block.note_block.bell" : "minecraft:block.note_block.pling", standard.name().asString());
            assertEquals(i < 2 ? 1f : .9f + (i - 2) * .03f, custom.pitch(), .0001f);
            assertEquals(custom.pitch(), standard.pitch());
        }
    }

    @Test void holdsTakePriorityForOneListenerOnlyAndDoNotQueueMissedAudio() {
        var clock = new RaidAlerts();
        var inside = new Listener();
        var outside = new Listener();
        for (int left : new int[]{1200, 200, 180, 160}) {
            var cue = clock.poll(left);
            assertNotNull(cue);
            cue.send(inside, true, left != 160);
            cue.send(outside, true, false);
        }
        assertEquals(1, inside.messages.size());
        assertEquals(outside.messages, inside.messages);
        assertEquals(4, outside.sounds.size());
        assertEquals(List.of(outside.sounds.getLast()), inside.sounds);
    }

    @Test void aReconnectedListenerOnlyGetsTheNextBeatAndOtherRaidsKeepTheirOwnClock() {
        var first = new RaidAlerts();
        var second = new RaidAlerts();
        assertNotNull(first.poll(5997));
        assertNull(first.poll(5992));
        assertNotNull(second.poll(5992));
        assertNull(first.poll(1201));
        assertNull(first.poll(1179)); // No audience at the one-minute threshold.
        assertNotNull(first.poll(197));
        assertNull(first.poll(181));
        assertNull(first.poll(200));
        var returned = new Listener();
        var next = first.poll(175);
        assertNotNull(next);
        next.send(returned, false, false);
        assertEquals(1, returned.sounds.size());
        assertEquals(.93f, returned.sounds.getFirst().pitch(), .0001f);
        assertTrue(returned.messages.isEmpty());
        assertNull(first.poll(0));
        assertNull(first.poll(20));
        assertNotNull(second.poll(20));
        assertNotNull(new RaidAlerts().poll(20));
    }
}
