package net.infnetwork.snowball.craftov.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.concurrent.atomic.AtomicInteger;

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

    @Test void rebindingTheEditorNeverConsumesOrDuplicatesAVanillaAction() {
        var editor = new KeyMapping("test.hud", GLFW.GLFW_KEY_K, KeyMapping.Category.MISC);
        var swap = new KeyMapping("test.swap", GLFW.GLFW_KEY_F, KeyMapping.Category.INVENTORY);
        var use = new KeyMapping("test.use", InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_RIGHT,
                KeyMapping.Category.GAMEPLAY);
        var bindings = new KeyMapping[]{editor, swap, use};
        var opens = new AtomicInteger();
        Runnable attempt = () -> MenuKeys.openIfUnclaimed(editor, bindings, opens::incrementAndGet);
        attempt.run();
        assertEquals(1, opens.get());
        for (var vanilla : new KeyMapping[]{swap, use}) {
            editor.setKey(vanilla.getDefaultKey());
            KeyMapping.resetMapping();
            KeyMapping.click(vanilla.getDefaultKey());
            assertTrue(editor.consumeClick());
            attempt.run();
            assertEquals(1, opens.get());
            assertTrue(vanilla.consumeClick());
            assertFalse(vanilla.consumeClick());
        }
        editor.setKey(swap.getDefaultKey());
        swap.setKey(editor.getDefaultKey());
        attempt.run();
        assertEquals(2, opens.get());
        editor.setKey(editor.getDefaultKey());
        attempt.run();
        assertEquals(2, opens.get());
        editor.setKey(InputConstants.UNKNOWN);
        attempt.run();
        assertEquals(2, opens.get());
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
