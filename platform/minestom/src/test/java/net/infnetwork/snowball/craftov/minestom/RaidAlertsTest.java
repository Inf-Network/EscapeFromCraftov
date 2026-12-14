package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Exit;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Lever;
import net.infnetwork.snowball.craftov.minestom.world.ExitLayout.Type;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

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

    private static final Pos HOME = new Pos(0, 65, 0);
    private static final Pos CAR = HOME.add(10, 0, 0);
    private static final Lever LEVER = new Lever("s", "电闸", new BlockVec(9, 65, 0));
    private static final RaidExits.Access FREE = new RaidExits.Access(0, false);

    private static RaidExits exits() {
        var home = new Exit("home", "常驻", HOME, 2, Type.ALWAYS, 12, 0, 0, 0, "", 0, 1);
        var car = new Exit("car", "电闸", CAR, 2, Type.SWITCH, 1, 0, 0, 0, LEVER.id(), 0, 1);
        return new RaidExits(new ExitLayout(List.of(home, car), Map.of(LEVER.block(), LEVER)), 0, new Random(7));
    }

    @Test void vanillaBeatsFollowThePersonalClockAndOnlySuppressAnActualCollision() {
        var raid = exits();
        var hold = new RaidExits.Hold();
        var personal = new RaidAlerts.Personal();
        var listener = new Listener();
        var clock = new RaidAlerts();
        // Start five ticks after the raid's second boundary. One beat must not mute the next tick.
        for (long now = 5; now <= 45; now += 5) {
            var step = raid.advance(hold, HOME, now, FREE).step();
            personal.play(listener, false, step);
            assertEquals(now % 20 == 5, personal.playedAt(now));
            var cue = clock.poll(220 - now);
            if (cue != null) cue.send(listener, false, personal.playedAt(now));
        }
        assertEquals(List.of("xylophone", "pling", "harp", "pling", "pling").stream()
                        .map(name -> "minecraft:block.note_block." + name).toList(),
                listener.sounds.stream().map(sound -> sound.name().asString()).toList());
        assertEquals(List.of(1f, .9f, 1f, .9f + .03f, 1f), listener.sounds.stream().map(Sound::pitch).toList());
        personal.play(listener, true, raid.advance(hold, HOME, 65, FREE).step());
        assertEquals("craftov:extract.final", listener.sounds.getLast().name().asString());
    }

    @Test void switchStartYieldsToGlobalBeatsThroughoutTheSharedWait() {
        var raid = exits();
        var hold = new RaidExits.Hold();
        var personal = new RaidAlerts.Personal();
        var listener = new Listener();
        var clock = new RaidAlerts();
        personal.play(listener, false, raid.advance(hold, CAR, 0, FREE).step());
        assertFalse(personal.playedAt(0));
        assertTrue(raid.pull(LEVER, 20, 30));
        for (long now = 20; now <= 200; now += 20) {
            personal.play(listener, false, raid.advance(hold, CAR, now, FREE).step());
            assertTrue(hold.active());
            assertEquals(now == 20, personal.playedAt(now));
            var cue = clock.poll(220 - now);
            assertNotNull(cue);
            cue.send(listener, false, personal.playedAt(now));
        }
        assertEquals(10, listener.sounds.size());
        assertEquals("minecraft:block.note_block.xylophone", listener.sounds.getFirst().name().asString());
        for (int i = 1; i < 10; i++) {
            assertEquals("minecraft:block.note_block.pling", listener.sounds.get(i).name().asString());
            assertEquals(.9f + .03f * i, listener.sounds.get(i).pitch(), .0001f);
        }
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
