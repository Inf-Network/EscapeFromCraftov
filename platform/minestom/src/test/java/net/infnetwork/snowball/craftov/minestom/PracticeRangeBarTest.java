package net.infnetwork.snowball.craftov.minestom;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class PracticeRangeBarTest {
    @Test void confirmationWinsTheRefreshTickAndRestoresTheCurrentGuide() {
        var objective = new AtomicReference<>("检查 FOV 特效");
        var bar = new Practice.RangeBar(objective::get);
        assertNull(bar.poll(19));
        assertEquals("检查 FOV 特效", bar.poll(20));
        bar.hit("复位靶", 4);
        assertEquals("命中复位靶 · 共 4 次", bar.poll(40));
        objective.set("在靶场试装配件");
        for (int tick = 41; tick < 70; tick++) assertNull(bar.poll(tick));
        assertEquals("在靶场试装配件", bar.poll(70));
        assertNull(bar.poll(80));
        assertEquals("在靶场试装配件", bar.poll(90));
    }

    @Test void onlyTheLatestCountIsSentAndEachHitExtendsTheHold() {
        var bar = new Practice.RangeBar(() -> "命中 3 次");
        bar.hit("固定靶", 1);
        assertEquals("命中固定靶 · 共 1 次", bar.poll(10));
        bar.hit("移动靶", 2);
        bar.hit("复位靶", 3);
        assertEquals("命中复位靶 · 共 3 次", bar.poll(39));
        assertNull(bar.poll(40));
        assertNull(bar.poll(68));
        assertEquals("命中 3 次", bar.poll(71));
    }

    @Test void anExplicitHintPostponesTheObjectiveButNeverAConfirmation() {
        var bar = new Practice.RangeBar(() -> "个人靶场");
        bar.hit("移动靶", 1);
        bar.itemHintSent();
        assertEquals("命中移动靶 · 共 1 次", bar.poll(20));
        bar.itemHintSent();
        assertNull(bar.poll(50));
        assertNull(bar.poll(79));
        assertEquals("个人靶场", bar.poll(80));
    }

    @Test void itemHintsWinTheFirstRefreshAndRestartTheHoldWithoutBeingReplayed() {
        var bar = new Practice.RangeBar(() -> "练习目标");
        assertNull(bar.poll(19));
        bar.itemHintSent();
        assertNull(bar.poll(20));
        assertNull(bar.poll(40));
        bar.itemHintSent();
        assertNull(bar.poll(49));
        assertNull(bar.poll(50));
        assertNull(bar.poll(78));
        assertEquals("练习目标", bar.poll(79));
        assertEquals("练习目标", bar.poll(99));
    }
}
