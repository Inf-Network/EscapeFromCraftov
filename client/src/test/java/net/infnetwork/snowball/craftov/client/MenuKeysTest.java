package net.infnetwork.snowball.craftov.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.infnetwork.snowball.craftov.client.MenuKeys.EditorInput;
import net.minecraft.client.KeyMapping;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.function.Supplier;

import static net.infnetwork.snowball.craftov.client.InfSession.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

final class MenuKeysTest {
    private static final EditorInput TAP = new EditorInput(true, false), PRESS = new EditorInput(true, true);
    private final MenuKeys keys = new MenuKeys();

    private String command(InfSession.Phase phase, boolean available, boolean menu, boolean cargo, boolean down) {
        var action = keys.poll(phase, available, menu, cargo, EditorInput.NONE, false, down);
        if (action == null) return null;
        assertNotNull(action.command);
        return action.command;
    }

    @Test void aNewBackendDrainsOnlyCraftovClicksAndDoesNotRearmAHeldShortcut() {
        var menu = new KeyMapping("test.switch.menu", GLFW.GLFW_KEY_M, KeyMapping.Category.MISC);
        var cargo = new KeyMapping("test.switch.cargo", GLFW.GLFW_KEY_B, KeyMapping.Category.MISC);
        var editor = new KeyMapping("test.switch.editor", GLFW.GLFW_KEY_K, KeyMapping.Category.MISC);
        var other = new KeyMapping("test.switch.other", GLFW.GLFW_KEY_M, KeyMapping.Category.MISC);
        var bindings = List.of(menu, cargo, editor);
        KeyMapping.resetMapping();
        assertEquals("cv menu", command(LOBBY, true, true, false, true));
        for (var mapping : bindings) {
            KeyMapping.click(mapping.getDefaultKey());
            KeyMapping.click(mapping.getDefaultKey());
        }
        MenuKeys.discard(bindings);
        for (var mapping : bindings) assertFalse(mapping.consumeClick());
        assertTrue(other.consumeClick());
        assertTrue(other.consumeClick());
        assertNull(command(null, true, false, false, true));
        assertNull(command(RAID, true, true, false, true));
        assertNull(command(RAID, true, false, false, false));
        assertEquals("cv menu", command(RAID, true, true, false, true));
    }

    @Test void localEditorRequiresBothHandshakesAndIgnoresConflictsAndRepeats() {
        assertNull(keys.poll(null, true, false, false, TAP, true, false));
        assertNull(keys.poll(RAID, true, false, false, PRESS, false, false));
        assertNull(keys.poll(RAID, true, false, false, TAP, true, false));
        assertNull(keys.poll(RAID, false, false, false, TAP, true, false));
        assertNull(keys.poll(RAID, true, true, false, TAP, true, false));
        assertNull(keys.poll(RAID, true, false, true, TAP, true, false));
        for (var phase : InfSession.Phase.values()) {
            var action = keys.poll(phase, true, false, false, PRESS, true, false);
            assertSame(MenuKeys.Action.SETTINGS, action);
            assertNull(action.command);
            assertNull(keys.poll(phase, true, false, false, TAP, true, false));
        }
    }

    @Test void holdingForwardWithAConflictingEditorKeyLeavesBothMenusUsable() {
        var forward = new KeyMapping("test.forward", GLFW.GLFW_KEY_W, KeyMapping.Category.MOVEMENT);
        var editor = new KeyMapping("test.hud.forward", GLFW.GLFW_KEY_K, KeyMapping.Category.MISC);
        var bindings = new KeyMapping[]{forward, editor};
        editor.setKey(forward.getDefaultKey());
        KeyMapping.resetMapping();
        KeyMapping.set(forward.getDefaultKey(), true);
        try {
            KeyMapping.click(forward.getDefaultKey());
            assertTrue(editor.isDown());
            var initial = EditorInput.read(editor, bindings, editor.consumeClick(), editor.isDown());
            assertNull(keys.poll(RAID, true, false, false, initial, true, false));
            assertTrue(forward.consumeClick());
            var walking = EditorInput.read(editor, bindings, editor.consumeClick(), editor.isDown());
            assertSame(MenuKeys.Action.TERMINAL, keys.poll(RAID, true, true, false, walking, true, true));
            assertNull(keys.poll(RAID, true, true, false, walking, true, true));
            assertNull(keys.poll(RAID, false, false, false, walking, true, false));
            KeyMapping.click(forward.getDefaultKey());
            var repeat = EditorInput.read(editor, bindings, editor.consumeClick(), editor.isDown());
            assertSame(MenuKeys.Action.BAG, keys.poll(RAID, true, false, true, repeat, true, false));
            assertSame(MenuKeys.Action.STASH, keys.poll(LOBBY, true, false, true, walking, true, false));
            assertTrue(forward.isDown());
            assertTrue(forward.consumeClick());
        } finally {
            KeyMapping.set(forward.getDefaultKey(), false);
        }
    }

    @Test void rebindingTheEditorNeverConsumesOrDuplicatesAVanillaAction() {
        var editor = new KeyMapping("test.hud", GLFW.GLFW_KEY_K, KeyMapping.Category.MISC);
        var swap = new KeyMapping("test.swap", GLFW.GLFW_KEY_F, KeyMapping.Category.INVENTORY);
        var use = new KeyMapping("test.use", InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_RIGHT,
                KeyMapping.Category.GAMEPLAY);
        var bindings = new KeyMapping[]{editor, swap, use};
        Supplier<MenuKeys.Action> tap = () -> keys.poll(RAID, true, false, false,
                EditorInput.read(editor, bindings, true, false), true, false);
        assertSame(MenuKeys.Action.SETTINGS, tap.get());
        for (var vanilla : new KeyMapping[]{swap, use}) {
            editor.setKey(vanilla.getDefaultKey());
            KeyMapping.resetMapping();
            KeyMapping.click(vanilla.getDefaultKey());
            assertTrue(editor.consumeClick());
            assertNull(tap.get());
            assertTrue(vanilla.consumeClick());
            assertFalse(vanilla.consumeClick());
        }
        editor.setKey(swap.getDefaultKey());
        swap.setKey(editor.getDefaultKey());
        assertSame(MenuKeys.Action.SETTINGS, tap.get());
        editor.setKey(editor.getDefaultKey());
        assertNull(tap.get());
        editor.setKey(InputConstants.UNKNOWN);
        assertNull(tap.get());
    }

    @Test void anOldServerOrAStoppedStreamNeverOpensTheEditor() {
        var session = new InfSession();
        var hud = new HudMotion();
        assertFalse(hud.offer(1, 0));
        session.hello(1);
        session.state(0);
        hud.phase(session.phase(), 1);
        assertNull(keys.poll(session.phase(), true, false, false, TAP, hud.enabled(), false));
        assertTrue(hud.offer(1, 2));
        assertSame(MenuKeys.Action.SETTINGS, keys.poll(session.phase(), true, false, false, TAP, hud.enabled(), false));
        assertFalse(hud.offer(0, 3));
        assertNull(keys.poll(session.phase(), true, false, false, TAP, hud.enabled(), false));
        assertEquals("cv menu", command(session.phase(), true, true, false, false));
        assertTrue(hud.offer(1, 4));
        hud.reset();
        session.reset();
        assertFalse(hud.enabled());
        assertNull(keys.poll(session.phase(), true, false, false, TAP, hud.enabled(), false));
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
