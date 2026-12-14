package net.infnetwork.snowball.craftov.client;

import org.junit.jupiter.api.Test;

import static net.infnetwork.snowball.craftov.client.InfSession.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

final class MenuKeysTest {
    private final MenuKeys keys = new MenuKeys();

    private String command(InfSession.Phase phase, boolean available, boolean menu, boolean cargo, boolean down) {
        var action = keys.poll(phase, available, menu, cargo, false, false, down);
        if (action == null) return null;
        assertNotNull(action.command);
        return action.command;
    }

    @Test void localEditorRequiresBothHandshakesAndIgnoresConflictsAndRepeats() {
        assertNull(keys.poll(null, true, false, false, true, true, false));
        assertNull(keys.poll(RAID, true, false, false, true, false, true));
        assertNull(keys.poll(RAID, true, false, false, true, true, false));
        assertNull(keys.poll(RAID, false, false, false, true, true, false));
        assertNull(keys.poll(RAID, true, true, false, true, true, false));
        assertNull(keys.poll(RAID, true, false, true, true, true, false));
        for (var phase : InfSession.Phase.values()) {
            var action = keys.poll(phase, true, false, false, true, true, true);
            assertSame(MenuKeys.Action.SETTINGS, action);
            assertNull(action.command);
            assertNull(keys.poll(phase, true, false, false, true, true, false));
        }
    }

    @Test void anOldServerOrAStoppedStreamNeverOpensTheEditor() {
        var session = new InfSession();
        var hud = new HudMotion();
        assertFalse(hud.offer(1, 0));
        session.hello(1);
        session.state(0);
        hud.phase(session.phase(), 1);
        assertNull(keys.poll(session.phase(), true, false, false, true, hud.enabled(), false));
        assertTrue(hud.offer(1, 2));
        assertSame(MenuKeys.Action.SETTINGS, keys.poll(session.phase(), true, false, false, true, hud.enabled(), false));
        assertFalse(hud.offer(0, 3));
        assertNull(keys.poll(session.phase(), true, false, false, true, hud.enabled(), false));
        assertEquals("cv menu", command(session.phase(), true, true, false, false));
        assertTrue(hud.offer(1, 4));
        hud.reset();
        session.reset();
        assertFalse(hud.enabled());
        assertNull(keys.poll(session.phase(), true, false, false, true, hud.enabled(), false));
    }

    @Test void cargoFollowsOnlyConfirmedPhases() {
        var session = new InfSession();
        session.state(0);
        assertNull(command(session.phase(), true, true, false, false));
        session.hello(1);
        assertNull(command(session.phase(), true, false, true, false));
        session.state(0);
        assertEquals("cv stash", command(session.phase(), true, false, true, false));
        assertNull(command(QUEUE, true, false, true, false));
        assertEquals("cv bag", command(RAID, true, false, true, false));
        assertEquals("cv bag", command(EXTRACTING, true, false, true, false));
        for (var phase : InfSession.Phase.values()) {
            assertEquals("cv menu", command(phase, true, true, false, false));
        }
        session.reset();
        assertNull(command(session.phase(), true, false, true, false));
    }

    @Test void holdingThroughAWindowDoesNotReopenItOnKeyboardRepeat() {
        assertEquals("cv stash", command(LOBBY, true, false, true, true));
        assertNull(command(LOBBY, false, false, false, true));
        assertNull(command(LOBBY, true, false, true, true));
        assertNull(command(LOBBY, true, false, false, false));
        assertEquals("cv stash", command(LOBBY, true, false, true, false));
    }

    @Test void discardHeldAndOverlappingInputAcrossScreensAndConnections() {
        assertNull(command(LOBBY, false, true, false, true));
        assertNull(command(LOBBY, true, true, false, true));
        assertNull(command(LOBBY, true, false, false, false));
        assertNull(command(LOBBY, true, true, true, false));
        assertEquals("cv menu", command(QUEUE, true, true, false, true));
        assertNull(command(null, false, false, false, true));
        assertNull(command(RAID, true, true, false, true));
        assertNull(command(RAID, true, false, false, false));
        assertEquals("cv bag", command(RAID, true, false, true, false));
    }
}
