package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.coordinate.Pos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ExitViewTest {
    private static final Pos CENTER = new Pos(-5.5, 65, 8.5);

    @Test void onlyTheApproachingViewerLosesEyeLevelDust() {
        assertEquals(0, ExitView.hiddenLayers(CENTER, CENTER.add(8.01, 0, 0), 1.62));
        assertEquals(0, ExitView.hiddenLayers(CENTER, CENTER.add(-6, 0, 6), 1.62));
        assertEquals(2, ExitView.hiddenLayers(CENTER, CENTER.add(0, 0, -8), 1.62));
        assertEquals(2, ExitView.hiddenLayers(CENTER, CENTER, 1.62));
        assertEquals(2, ExitView.hiddenLayers(CENTER, CENTER, 1.27));
    }

    @Test void stanceAndVerticalPositionSelectTheLayers() {
        assertEquals(3, ExitView.hiddenLayers(CENTER, CENTER, .4));
        assertEquals(6, ExitView.hiddenLayers(CENTER, CENTER.add(0, .5, 0), 1.62));
        assertEquals(1 << 4, ExitView.hiddenLayers(CENTER, CENTER.add(0, 4.5, 0), 1.62));
        assertEquals(1 << 7, ExitView.hiddenLayers(CENTER, CENTER.add(0, 9, 0), 1.62));
        assertEquals(0, ExitView.hiddenLayers(CENTER, CENTER.add(0, 15, 0), 1.62));
        assertEquals(0, ExitView.hiddenLayers(CENTER, CENTER.add(0, -5, 0), 1.62));
    }
}
