package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.ExitLayout;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

final class RaidAdmissionTest {
    private static final class Viewer implements Audience {
        final List<Title> titles = new ArrayList<>();
        final List<String> sounds = new ArrayList<>();
        final List<String> lines = new ArrayList<>();
        int clears;
        @Override public void showTitle(Title title) { titles.add(title); }
        @Override public void clearTitle() { clears++; }
        @Override public void playSound(Sound sound) { sounds.add(sound.name().asString()); }
        @Override public void sendMessage(Component message) {
            lines.add(PlainTextComponentSerializer.plainText().serialize(message));
        }
    }

    private final RaidAdmission admission = new RaidAdmission();
    private final Viewer player = new Viewer();
    private final RaidExits exits = new RaidExits(new ExitLayout(List.of(
            new ExitLayout.Exit("a", "常驻", Pos.ZERO, 2, ExitLayout.Type.ALWAYS, 2, 0, 0, 0, "", 0, 1),
            new ExitLayout.Exit("b", "未抽中", Pos.ZERO, 2, ExitLayout.Type.TIMED, 2, 0, 3, 6, "", 0, 0),
            new ExitLayout.Exit("c", "晚开", Pos.ZERO, 2, ExitLayout.Type.TIMED, 2, 0, 3, 6, "", 0, 1)),
            Map.of()), 0, new Random(17));

    @Test void exitDirectionsShareTheOriginalNavigationMessageOnlyOnFirstLanding() {
        for (boolean compact : List.of(false, true)) {
            var seat = new RaidAdmission();
            var viewer = new Viewer();
            assertTrue(seat.landed(viewer, false, "试验场", "NORMAL", 1, 1, 10, 200, exits, compact));
            seat.clear(viewer, 11);
            assertFalse(seat.landed(viewer, false, "试验场", "NORMAL", 1, 1, 12, 200, exits, compact));
            assertEquals(1, viewer.lines.size());
            assertEquals(1, viewer.titles.size());
            assertEquals(1, viewer.sounds.size());
        }
        assertFalse(admission.landed(player, false, "试验场", "NORMAL", 1, 1, 200, 200, exits, false));
        assertEquals("/cv exits 查看全部撤离点", RaidAdmission.directions(false));
        String hint = RaidAdmission.directions(true);
        assertEquals(1, hint.lines().count());
        assertEquals(hint.indexOf("/cv exits"), hint.lastIndexOf("/cv exits"));
        assertTrue(hint.startsWith("新手指引 · /cv exits 查看撤离点，导航箭头指向最近可用点。"));
        assertTrue(hint.endsWith("进入常驻撤离区等待读秒，离开该区会重置读秒。"));
    }

    @Test void countsRolledExitsAndUsesTheActualRemainingTime() {
        admission.landed(player, true, "锈港", "CONFIDENTIAL", 7, 3, 40, 1241, exits);
        assertEquals(List.of("行动简报 · 锈港 · 机密 · 3人小队 · 剩余 1分1秒 · 本局抽中 2 个撤离点"), player.lines);
        assertEquals(List.of("craftov:ui.deploy"), player.sounds);
        assertEquals(1, player.titles.size());
        assertEquals("锈港 · 机密 · 小队 7", PlainTextComponentSerializer.plainText().serialize(player.titles.getFirst().subtitle()));
        admission.clear(player, 69);
        admission.clear(player, 69);
        assertEquals(1, player.clears);
        admission.landed(player, true, "锈港", "CONFIDENTIAL", 7, 3, 84, 1241, exits);
        assertEquals(1, player.titles.size());
        assertEquals(1, player.lines.size());
        assertEquals(1, player.sounds.size());
    }

    @Test void preserveTheFullMapInChatWhileKeepingTheSubtitleCompact() {
        admission.landed(player, false, "南方联合物流中心", "SECRET", 32, 3, 10, 40, exits);
        assertTrue(player.lines.getFirst().contains("南方联合物流中心"));
        assertEquals("南方联合… · 绝密 · 小队 32",
                PlainTextComponentSerializer.plainText().serialize(player.titles.getFirst().subtitle()));
    }

    @Test void presentationFailureDoesNotEscapeOrRepeat() {
        var closed = new Audience() {
            @Override public void showTitle(Title title) { throw new IllegalStateException("offline"); }
            @Override public void clearTitle() { throw new IllegalStateException("offline"); }
        };
        admission.landed(closed, false, "试验场", "NORMAL", 1, 1, 40, 60, exits);
        admission.clear(closed, 41);
        admission.clear(player, 42);
        admission.landed(player, false, "试验场", "NORMAL", 1, 1, 43, 60, exits);
        assertTrue(player.titles.isEmpty());
        assertEquals(0, player.clears);
    }

    @Test void noLateClearAfterTheTitleHasFadedAndNoAnnouncementAfterDeadline() {
        admission.landed(player, false, "试验场", "NORMAL", 1, 1, 33, 33, exits);
        assertTrue(player.titles.isEmpty());
        admission.landed(player, false, "试验场", "NORMAL", 1, 1, 40, 60, exits);
        assertEquals(List.of("minecraft:block.note_block.chime"), player.sounds);
        admission.clear(player, 70);
        assertEquals(0, player.clears);
    }

    @Test void aShortSubtitleKeepsTheDetailedHudClearWithoutLosingMapOrDifficulty() {
        admission.landed(player, true, "赤渊地热站", "SECRET", 3, 3, 40, 1241, exits, true);
        assertEquals("小队 3", PlainTextComponentSerializer.plainText().serialize(player.titles.getFirst().subtitle()));
        assertTrue(player.lines.getFirst().contains("赤渊地热站 · 绝密"));
    }
}
