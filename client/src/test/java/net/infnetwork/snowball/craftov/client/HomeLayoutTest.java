package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.client.HudEditor.Box;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

final class HomeLayoutTest {
    @Test void titleEntryStaysClearOfExistingButtonsAndHidesIfNeitherCornerFits() {
        var left = new Box(6, 6, 52, 18);
        var right = new Box(262, 6, 52, 18);
        assertEquals(left, HomeLayout.shortcut(320, 180, List.of(new Box(60, 94, 200, 20))));
        assertEquals(right, HomeLayout.shortcut(320, 180, List.of(left)));
        assertNull(HomeLayout.shortcut(320, 180, List.of(left, right)));
        assertNull(HomeLayout.shortcut(210, 165, List.of()));
        assertNull(HomeLayout.shortcut(320, 107, List.of()));
    }

    @Test void nativeFooterAndKeyLabelsDoNotOverlapOrOverflow() {
        for (int width : new int[]{224, 240, 300, 320, 321, 428, 471, 472, 540, 640, 1024}) {
            for (int height = 158; height <= 360; height++) {
                var layout = HomeLayout.fit(width, height);
                var f = layout.frame();
                assertTrue(f.x() >= 8 && f.y() >= 8 && f.right() <= width - 8 && f.bottom() <= height - 8);
                assertTrue(layout.scene().h() >= 30);
                var boxes = new ArrayList<>(layout.actions());
                boxes.addAll(layout.keys());
                boxes.add(layout.scene());
                boxes.add(new Box(f.x() + 8, layout.statusY(), f.w() - 16, 9));
                for (int i = 0; i < boxes.size(); i++) {
                    var box = boxes.get(i);
                    assertTrue(box.x() > f.x() && box.y() > f.y() && box.right() < f.right() && box.bottom() < f.bottom());
                    assertTrue(box.w() >= 60);
                    for (int j = 0; j < i; j++) assertFalse(HomeLayout.intersects(box, boxes.get(j)));
                }
            }
        }
    }

    @Test void shrinkingAndRestoringTheScreenKeepsTheActionRowsAvailable() {
        var original = HomeLayout.fit(320, 180);
        for (int height = 108; height < 158; height++) {
            var small = HomeLayout.fit(320, height);
            assertEquals(0, small.scene().h());
            assertTrue(small.statusY() + 9 < small.keys().getFirst().y());
            for (int i = 0; i < 3; i++) {
                assertTrue(small.actions().get(i).bottom() < height);
                assertTrue(small.keys().get(i).bottom() < small.actions().get(i).y());
            }
            var editor = HudEditor.Layout.fit(320, height);
            assertTrue(editor.preview().h() >= 0);
            for (var control : editor.buttons()) {
                assertTrue(control.y() >= 26 && control.bottom() < height && control.h() >= 22);
                for (var other : editor.buttons()) {
                    if (control != other) assertFalse(HomeLayout.intersects(control, other));
                }
            }
        }
        assertEquals(original, HomeLayout.fit(320, 180));
    }

    @Test void headerAndServerHintAgreeAtTheSixRowBoundary() {
        var session = new InfSession();
        session.hello(1);
        session.state(0);
        session.offerLayout(1);
        for (int h : new int[]{180, 240, 221, 222}) {
            assertEquals(InfSession.needsCompact(h) ? 1 : 0, session.layoutHint(h));
            assertEquals(-1, session.layoutHint(h));
        }
    }
}
