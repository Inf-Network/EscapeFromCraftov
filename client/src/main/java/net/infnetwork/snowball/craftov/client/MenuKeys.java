package net.infnetwork.snowball.craftov.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/** Choose at most one menu per physical press. The HUD editor is entirely client-side. */
final class MenuKeys {
    private boolean held;

    static List<KeyMapping> register(InfSession session, HudMotion hud, Runnable openSettings) {
        var category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("inf_client", "menus"));
        var terminal = bind("terminal", GLFW.GLFW_KEY_M, category);
        var cargo = bind("cargo", GLFW.GLFW_KEY_B, category);
        var settings = bind("hud", GLFW.GLFW_KEY_K, category);
        var keys = new MenuKeys();
        ClientTickEvents.END_CLIENT_TICK.register(game -> {
            // Drain all mappings even in chat or before negotiation, never queue a command for later.
            boolean menuClick = drain(terminal), cargoClick = drain(cargo), settingsClick = drain(settings);
            if (!menuClick && !cargoClick && !settingsClick && !keys.held) return;
            var window = game.getWindow();
            var connection = game.getConnection();
            boolean available = InfClient.connected(connection) && game.player != null && game.screen == null
                    && game.getOverlay() == null && !game.isPaused() && !game.hasControlDown() && !game.hasAltDown()
                    && !InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SUPER)
                    && !InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SUPER);
            var editor = EditorInput.read(settings, game.options.keyMappings, settingsClick, pressed(window, settings));
            var action = keys.poll(session.phase(), available, menuClick, cargoClick, editor, hud.enabled(),
                    pressed(window, terminal) || pressed(window, cargo));
            if (action == null || connection == null) return;
            if (action.command != null) connection.sendCommand(action.command);
            else openSettings.run();
        });
        return List.of(terminal, cargo, settings);
    }

    record EditorInput(boolean clicked, boolean down) {
        static final EditorInput NONE = new EditorInput(false, false);

        static EditorInput read(KeyMapping settings, KeyMapping[] mappings, boolean clicked, boolean down) {
            // A shared key queues clicks on both bindings. Ignore both the editor click and its
            // physical hold before combining inputs, without consuming the vanilla action.
            if ((!clicked && !down) || settings.isUnbound()) return NONE;
            for (var other : mappings) if (other != settings && settings.same(other)) return NONE;
            return new EditorInput(clicked, down);
        }
    }

    private static KeyMapping bind(String name, int key, KeyMapping.Category category) {
        return KeyBindingHelper.registerKeyBinding(new KeyMapping("key.inf_client." + name, key, category));
    }

    private static boolean pressed(Window window, KeyMapping mapping) {
        // Opening a screen clears KeyMapping's logical state before the physical key is released.
        var key = KeyBindingHelper.getBoundKeyOf(mapping);
        return key.getType() == InputConstants.Type.KEYSYM && !mapping.isUnbound()
                ? InputConstants.isKeyDown(window, key.getValue()) : mapping.isDown();
    }

    // Drop clicks queued before a backend handshake without releasing any held key or vanilla binding.
    static void discard(List<KeyMapping> bindings) {
        bindings.forEach(MenuKeys::drain);
    }

    private static boolean drain(KeyMapping key) {
        boolean pressed = false;
        while (key.consumeClick()) pressed = true;
        return pressed;
    }

    enum Action {
        TERMINAL("cv menu"), STASH("cv stash"), BAG("cv bag"), SETTINGS(null);
        final @Nullable String command;
        Action(@Nullable String command) { this.command = command; }
    }

    @Nullable Action poll(InfSession.@Nullable Phase phase, boolean available, boolean terminal, boolean cargo,
                          EditorInput editor, boolean hudEnabled, boolean menuDown) {
        boolean repeat = held;
        held = menuDown || editor.down;
        if (phase == null || !available || repeat) return null;
        if (editor.clicked) return !terminal && !cargo && hudEnabled ? Action.SETTINGS : null;
        if (terminal == cargo) return null;
        if (terminal) return Action.TERMINAL;
        return switch (phase) {
            case LOBBY -> Action.STASH;
            case QUEUE -> null;
            case RAID, EXTRACTING -> Action.BAG;
        };
    }
}
