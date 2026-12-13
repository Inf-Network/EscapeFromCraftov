package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.minestom.hud.RaidHud.Mate;
import net.infnetwork.snowball.craftov.minestom.hud.RaidHud.Target;
import net.infnetwork.snowball.craftov.minestom.hud.RaidHud.View;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class RaidHudTest {
    private static final Pos HERE = new Pos(-0.2, 65, 13.5);
    private static final Target EXIT = new Target("北门", HERE.add(0, 0, -5));

    @Test void eightSectorsAreRelativeToTheViewer() {
        List<String> labels = List.of("↑ 前方", "↗ 右前", "→ 右侧", "↘ 右后", "↓ 后方", "↙ 左后", "← 左侧", "↖ 左前");
        for (int i = 0; i < 8; i++) {
            assertEquals(labels.get(i), RaidHud.direction(HERE.withYaw(180 - i * 45), EXIT.center(), true));
        }
        assertEquals("前方", RaidHud.direction(HERE.withYaw(-540), EXIT.center(), false));
        assertEquals("左侧", RaidHud.direction(HERE, HERE.add(5, 0, 0), false));
        assertEquals("右侧", RaidHud.direction(HERE, HERE.add(-5, 0, 0), false));
        assertEquals("上方", RaidHud.direction(HERE, HERE.add(0, 3, 0), false));
        assertEquals("下方", RaidHud.direction(HERE, HERE.add(0, -3, 0), true));
        assertEquals("此处", RaidHud.direction(HERE, HERE, true));
    }

    @Test void vanillaKeepsDirectionsCoordinatesAndBothSquadStates() {
        var mates = List.of(new Mate("abcdefghijk", HERE.add(3, 4, 0)), new Mate("离线队友", null));
        var view = new View("试验场", HERE, 1201, 36000, EXIT, 2, mates);
        var frame = RaidHud.render(view, false);
        assertVanilla(frame.title());
        assertVanilla(frame.strip());
        assertEquals("试验场  ·  01:01  ·  北门  后方  5米", plain(frame.title()));
        assertEquals("X -1  Y 65  Z 13  ·  小队 2  abcdef… 5m  离线队友 断线", plain(frame.strip()));
        var loaded = RaidHud.render(view, true);
        assertEquals(Key.key("craftov:text"), loaded.title().font());
        assertTrue(loaded.title().children().stream().anyMatch(c -> Key.key("betterhud:default").equals(c.font())));
        assertTrue(plain(loaded.title()).contains("↓ 后方"));
    }

    @Test void holdingReplacesNavigationAndLeavingRestoresTheRaidClock() {
        var hold = new Target("北门", HERE, 15, 60);
        var extracting = RaidHud.render(new View("试验场", HERE, 1000, 2000, hold, 1, List.of()), true);
        assertTrue(plain(extracting.title()).contains("00:50  ·  北门  撤离中 1秒"));
        assertEquals(BossBar.Color.GREEN, extracting.color());
        assertEquals(0.75f, extracting.progress());
        var moving = RaidHud.render(new View("试验场", HERE, 900, 2000, EXIT, 1, List.of()), true);
        assertEquals(BossBar.Color.RED, moving.color());
        assertEquals(0.45f, moving.progress());
        assertTrue(plain(moving.title()).contains("00:45  ·  北门  ↓ 后方"));
        assertTrue(plain(moving.strip()).endsWith("单人"));
    }

    @Test void unavailableExitAndExpiredClockStillRender() {
        var frame = RaidHud.render(new View("锈港", HERE, -2, 0, null, 1, List.of()), false);
        assertEquals("锈港  ·  00:00  ·  暂无可用撤离点", plain(frame.title()));
        assertEquals(0f, frame.progress());
    }

    private static void assertVanilla(Component value) {
        assertNull(value.font());
        value.children().forEach(RaidHudTest::assertVanilla);
    }

    private static String plain(Component component) {
        var out = new StringBuilder(((TextComponent) component).content());
        component.children().forEach(child -> out.append(plain(child)));
        return out.toString();
    }
}
