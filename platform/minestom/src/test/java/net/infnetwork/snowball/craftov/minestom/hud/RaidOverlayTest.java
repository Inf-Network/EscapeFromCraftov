package net.infnetwork.snowball.craftov.minestom.hud;

import net.infnetwork.snowball.craftov.core.hud.HandFrame;
import net.infnetwork.snowball.craftov.core.hud.HudFrame;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class RaidOverlayTest {
    private static final LootCatalog CATALOG = new LootCatalog();

    private static String plain(Component value) { return PlainTextComponentSerializer.plainText().serialize(value); }

    @Test void downAdviceLeavesRoomForTheTimerInTheActualAtlas() {
        for (String label : List.of("倒地 · 等待队友救援", "倒地 · 求援或自救 /cv revive", "倒地 · 自救 /cv revive",
                "倒地 · 自救时间不足，请呼救", "倒地 · 自救时间不足", "倒地 · 暂无救援")) {
            var clock = ActionClock.capture(null, new Vitals.Progress(label, 1200, 1200, true));
            var title = RaidOverlay.countdown(clock).render(null);
            assertTrue(plain(title).contains(label + " · 60.0秒"), label);
        }
    }

    private static Cargo equipped() {
        var profile = new Profile();
        profile.loadout.put(Cargo.HEAD, CATALOG.create("helmet_2", 1));
        profile.loadout.put(Cargo.ARMOR, CATALOG.create("armor_3", 1));
        var bag = new Cargo(CATALOG, profile, true);
        bag.at(Cargo.ARMOR).dura = 26.0;
        return bag;
    }

    private static RaidOverlay frame(int health, boolean focused, List<Vitals.Injury> injuries) {
        var vitals = new Vitals.Condition(health, 0, 0, 0, 1, 0, injuries);
        return new RaidOverlay(health, 52, true, health < 0 ? null : RaidOverlay.condition(CATALOG, equipped(), vitals),
                "测试", 29, 60, "物资", "全自动", 30, false, focused ? Reticle.FOCUSED : Reticle.nearest(8), HandProgress.IDLE, "", null);
    }

    private static String hint(int remaining, int reserve, Reticle reticle, HandProgress progress) {
        return plain(new RaidOverlay(-1, 100, false, null, "测试", remaining,
                reserve, "物资", "全自动", 30, false, reticle, progress, "", null).render(null));
    }

    @Test void conditionReadsTheCurrentSlotsAndOnlyTheActivePainkiller() {
        var clear = new Vitals.Condition(100, 0, 0, 0, 0, 30, List.of());
        var empty = new Cargo(CATALOG, new Profile(), true);
        assertEquals(new HudFrame.Condition(-1, -1, 0, 0, 0, 0, 0, false), RaidOverlay.condition(CATALOG, empty, clear));
        var bag = equipped();
        var before = RaidOverlay.capture(CATALOG, bag, 0, clear, 100, 0, Reticle.HIDDEN, HandProgress.IDLE, "", null);
        assertEquals(new HudFrame.Condition(100, 33, 2, 3, 0, 0, 0, false), before.condition());
        bag.at(Cargo.HEAD).dura = 0.0;
        bag.at(Cargo.ARMOR).dura = 999.0;
        var treated = new Vitals.Condition(50, 1, 15, 0, 1, 0, List.of(new Vitals.Injury("左臂", true, false, true),
                new Vitals.Injury("右腿", false, true, true), new Vitals.Injury("未知", true, true, true)));
        assertEquals(new HudFrame.Condition(0, 100, 2, 3, 8, 64, 72, true), RaidOverlay.condition(CATALOG, bag, treated));
        assertNull(RaidOverlay.handOnly(CATALOG, bag, 0, Reticle.HIDDEN, HandProgress.IDLE).condition());
    }

    @Test void theVisibleHintFollowsTheActualInteractionState() {
        assertTrue(hint(10, 1, Reticle.FOCUSED, HandProgress.IDLE).contains("瞄准中"));
        assertFalse(hint(10, 1, Reticle.HIDDEN, HandProgress.IDLE).contains("瞄准中"));
        assertTrue(hint(9, 1, Reticle.FOCUSED, HandProgress.IDLE).contains("弹药不足 [Q] 换弹"));
        assertTrue(hint(0, 1, Reticle.FOCUSED, HandProgress.IDLE).contains("弹匣空 [Q] 换弹"));
        assertTrue(hint(0, 0, Reticle.FOCUSED, HandProgress.IDLE).contains("无弹药"));
        assertFalse(hint(1, 0, Reticle.nearest(8), HandProgress.IDLE).contains("[Q]"));
        var busy = hint(0, 1, Reticle.FOCUSED, HandProgress.restore(5, 63, 62));
        assertTrue(busy.contains("换弹中 0.1秒"));
        assertFalse(busy.contains("弹匣空") || busy.contains("瞄准中"));
    }

    @Test void nativePanelUsesTheSamePrioritiesAndLeavesAllOtherLayersInPlace() {
        assertSame(HandFrame.EMPTY, RaidOverlay.EMPTY.handFrame(HandFrame.EMPTY));
        var progress = HandProgress.restore(5, 63, 62);
        var state = new RaidOverlay(-1, 100, false, null, "测试", 0, 20, "物资", "全自动", 30, false,
                Reticle.nearest(8), progress, "操作提示", null);
        var frame = state.handFrame(HandFrame.EMPTY);
        assertEquals(new HandFrame("测试", 0, 20, "全自动", "换弹中 0.1秒", HandFrame.GOLD, 32), frame);
        assertSame(frame, state.handFrame(frame));
        var title = state.render(null, HitMarker.DOWN, 0, null, true);
        assertTrue(plain(title).contains("操作提示"));
        assertTrue(title.toString().contains("hud_craftov_crosshair_image"));
        assertTrue(title.toString().contains("popup_craftov_hit_knock_image"));
        assertFalse(plain(title).contains("测试") || plain(title).contains("换弹中") || plain(title).contains("全自动"));
        assertTrue(plain(state.render(null)).contains(frame.hint()));
        for (int remaining : List.of(0, 9, 10)) {
            for (int reserve : List.of(0, 5)) {
                for (Reticle reticle : List.of(Reticle.FOCUSED, Reticle.DOT)) {
                    var idle = new RaidOverlay(-1, 100, false, null, "测试", remaining, reserve, "物资", "全自动",
                            30, false, reticle, HandProgress.IDLE, "", null);
                    var panel = idle.handFrame(frame);
                    assertTrue(plain(idle.render(null)).contains(panel.hint()));
                    assertEquals(0, panel.progress());
                    assertEquals(remaining == 0 ? HandFrame.RED : remaining <= 9 && reserve > 0 ? HandFrame.GOLD
                            : reticle == Reticle.FOCUSED ? HandFrame.GREEN : HandFrame.MUTED, panel.tone());
                }
            }
        }
    }

    @Test void emptyPracticeLoanStillShowsTheSupportedAction() {
        var profile = new Profile();
        var sample = CATALOG.create("k47", 1);
        sample.ammo = 0;
        sample.test = true;
        var bag = new Cargo(CATALOG, profile, true);
        assertTrue(bag.accept(sample, -1));
        assertNotNull(bag.at(0));
        var trial = RaidOverlay.handOnly(CATALOG, bag, 0, Reticle.nearest(8), HandProgress.IDLE, true);
        assertEquals(0, trial.reserve());
        assertTrue(plain(trial.render(null)).contains("弹匣空 [Q] 换弹"));
        var ordinary = RaidOverlay.handOnly(CATALOG, bag, 0, Reticle.nearest(8), HandProgress.IDLE);
        assertTrue(plain(ordinary.render(null)).contains("无弹药"));
    }

    @Test void changingTheHandDoesNotLeaveTheReticleOrDuplicateEnhancedVitals() {
        String normal = plain(frame(100, false, List.of()).render(null));
        assertTrue(normal.contains("盔2") && normal.contains("甲3") && normal.contains("❤ 100"));
        assertTrue(normal.contains("29") && normal.contains("／60"));
        assertFalse(plain(frame(-1, false, List.of()).render(null)).contains("❤"));
        var focused = frame(-1, true, List.of()).render(null);
        assertFalse(focused.toString().contains("hud_craftov_crosshair_image"));
        assertTrue(frame(-1, false, List.of()).render(null).toString().contains("hud_craftov_crosshair_image"));
    }

    @Test void originalInjuryStatesAndEveryBarFrameResolve() {
        var clean = frame(100, false, List.of()).render(null);
        int bit = 1;
        for (var part : List.of("头部", "胸部", "腹部", "左臂", "右臂", "左腿", "右腿")) {
            for (int i = 1; i <= 4; i++) {
                var wound = new Vitals.Injury(part, i == 1, i == 2 || i == 4, i >= 3);
                var sample = frame(100, false, List.of(wound));
                assertNotEquals(clean, sample.render(null));
                assertEquals(wound.lightBleed() ? bit : 0, sample.condition().bleeding());
                assertEquals(wound.heavyBleed() ? bit : 0, sample.condition().heavyBleeding());
                assertEquals(wound.fracture() ? bit : 0, sample.condition().fractures());
            }
            bit <<= 1;
        }
        var atlas = new OverlayAtlas();
        for (var bar : List.of("hp_bar", "helmet_bar", "armor_bar", "stamina_bar", "stamina_bar_heavy")) {
            for (int pct = 0; pct <= 100; pct++) atlas.bar(0, bar, pct);
        }
        assertFalse(plain(atlas.build()).isBlank());
    }

    @Test void exitGoalUsesTheFirstFreeSquadRowAndKeepsTheDistance() {
        var status = new RaidHud.Status(100, 100, 0, "掠步", 0, true);
        var pos = new Pos(0, 64, 0);
        var team = List.of(new RaidHud.Mate("同伴一", pos), new RaidHud.Mate("同伴二", null));
        for (int count = 0; count <= 2; count++) {
            var target = new RaidHud.Target("常驻撤离点", pos.add(0, 0, 102.4));
            var view = new RaidHud.View("试验场", pos, 2000, 3000, target, 1, team.subList(0, count));
            var board = OverlayBoard.capture(view, status, "常规", "掠影", 1);
            var title = frame(100, false, List.of()).render(board);
            String text = plain(title);
            assertTrue(text.contains("目标 前往撤离点 · 103m"));
            assertEquals(count >= 1, text.contains("同伴一"));
            assertEquals(count >= 2, text.contains("同伴二 断线"));
            assertTrue(text.lastIndexOf("同伴") < text.indexOf("目标"));
            for (int index = 0; index <= 2; index++) {
                var icon = new OverlayAtlas();
                icon.icon(0, "panel_raid_goal_" + index);
                int glyph = plain(icon.build()).codePointAt(0);
                assertEquals(index == count ? 1L : 0L, text.codePoints().filter(c -> c == glyph).count());
            }
        }
    }

    @Test void exitGoalOnlyAnnouncesAnAccessibleExitForAnEligiblePlayer() {
        var here = new Pos(0, 64, 0);
        var guide = new RaidHud.Status(100, 100, 0, "", 0, true);
        var silent = new RaidHud.Status(100, 100, 0, "", 0);
        for (var point : List.of(new RaidHud.Target("门口", here.add(3, 0, 0)),
                new RaidHud.Target("站台", here.add(8, 0, 0), 50, 100))) {
            var view = new RaidHud.View("试验场", here, 500, 36000, point, 1, List.of());
            assertEquals(point.holdLeft() > 0 ? "到了" : "3m",
                    OverlayBoard.capture(view, guide, "常规", "", 0).objective());
            assertTrue(OverlayBoard.capture(view, silent, "常规", "", 0).objective().isEmpty());
        }
        var blocked = new RaidHud.Target("收费", here, 0, 0, "余额不足", true);
        for (var point : new RaidHud.Target[]{blocked, null}) {
            var view = new RaidHud.View("试验场", here, 500, 36000, point, 1, List.of());
            var board = OverlayBoard.capture(view, guide, "常规", "", 0);
            assertTrue(board.objective().isEmpty());
            String title = plain(frame(100, false, List.of()).render(board));
            assertFalse(title.contains("前往撤离点"));
            assertTrue(title.contains(point == null ? "暂无可用撤离点" : "余额不足"));
        }
    }

    @Test void personalRestrictionsAndTheLastSecondStayReadable() {
        var status = new RaidHud.Status(100, 80, 0, "掠步", 7);
        var here = new Pos(0, 64, 0);
        for (boolean blocked : List.of(true, false)) {
            var target = new RaidHud.Target("东区常驻撤离点", here, 1, 100, blocked ? "余额不足 ◈30000" : "", blocked);
            var view = new RaidHud.View("试验场", here, 1199, 36000, target, 1, List.of());
            var info = OverlayBoard.capture(view, status, "常规", "掠影", 53606);
            String title = plain(frame(65, false, List.of()).render(info));
            assertTrue(title.contains("01:00") && title.contains("5.36万"));
            assertEquals(!blocked, title.contains("撤离中 1秒"));
            assertEquals(blocked, title.contains("余额不足 ◈30000"));
        }
    }

    @Test void longExitLabelsNeverDisplaceDistanceCountdownOrEitherTeammate() {
        var status = new RaidHud.Status(100, 90, 0, "掠步", 0);
        var here = new Pos(5, 64, 0);
        var exit = here.add(0, 0, 103);
        var team = List.of(new RaidHud.Mate("Teammate1", exit, 89, false), new RaidHud.Mate("Teammate2", exit, 0, true));
        for (int remaining : List.of(0, 240)) {
            var point = new RaidHud.Target("限员撤离点很长的地名", exit, remaining, 300, "余 2/2 人", false);
            var view = new RaidHud.View("试验场", here, 500, 36000, point, 3, team);
            String text = plain(frame(100, false, List.of()).render(OverlayBoard.capture(view, status, "常规", "掠影", 1)));
            assertTrue(text.contains(remaining == 0 ? "103m" : "撤离中 12秒"));
            assertTrue(text.contains("小队 3  5  64  0"));
            assertTrue(text.contains("89% 103m") && text.contains("倒地") && text.contains("余 2/2 人"));
        }
    }
}
