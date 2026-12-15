package net.infnetwork.snowball.craftov.client;

import net.minecraft.client.GuiMessage;
import net.minecraft.util.FormattedCharSequence;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ChatSpaceTest {
    private static GuiMessage.Line line(int tick) {
        return new GuiMessage.Line(tick, FormattedCharSequence.EMPTY, null, false);
    }

    @Test void wrappedLinesKeepTheirOriginalRowsUntilVanillaFinishesFading() {
        var lines = List.of(line(80), line(80), line(30), line(10));
        assertEquals(0, ChatSpace.visibleRows(List.of(), 0, 10, 100));
        assertEquals(4, ChatSpace.visibleRows(lines, 0, 10, 209));
        assertEquals(3, ChatSpace.visibleRows(lines, 0, 10, 210));
        assertEquals(2, ChatSpace.visibleRows(lines, 0, 10, 279));
        assertEquals(0, ChatSpace.visibleRows(lines, 0, 10, 280));
        assertEquals(1, ChatSpace.visibleRows(lines, 1, 10, 279));
        assertEquals(0, ChatSpace.visibleRows(lines, 2, 10, 279));
        assertEquals(2, ChatSpace.visibleRows(lines, 0, 2, 100));
        assertEquals(3, ChatSpace.visibleRows(List.of(line(80), line(5), line(80)), 0, 10, 279));
    }

    @Test void baselineIsRoundedBeforeApplyingChatScaleAndLineSpacing() {
        assertEquals(300, ChatSpace.top(300, 0, 9, 1));
        assertEquals(251, ChatSpace.top(300, 1, 9, 1));
        assertEquals(170, ChatSpace.top(300, 10, 9, 1));
        assertEquals(50, ChatSpace.top(180, 10, 9, 1));
        assertEquals(232, ChatSpace.top(300, 3, 12, .75f));
        assertEquals(0, ChatSpace.top(180, 10, 18, 1));
    }
}
