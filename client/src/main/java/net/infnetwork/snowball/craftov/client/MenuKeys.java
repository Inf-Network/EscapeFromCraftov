package net.infnetwork.snowball.craftov.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/** Open existing server menus without changing the selected slot or granting local inventory access. */
final class MenuKeys {
    private boolean held;

    static void register(InfSession session) {
        var category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("inf_client", "menus"));
        var terminal = bind("terminal", GLFW.GLFW_KEY_M, category);
        var cargo = bind("cargo", GLFW.GLFW_KEY_B, category);
        var keys = new MenuKeys();
        ClientTickEvents.END_CLIENT_TICK.register(game -> {
            // Drain both mappings even in chat or before negotiation, never queue a command for later.
            boolean menuClick = drain(terminal), cargoClick = drain(cargo);
            if (!menuClick && !cargoClick && !keys.held) return;
            var window = game.getWindow();
            var connection = game.getConnection();
            boolean available = connection != null && game.player != null && game.screen == null
                    && game.getOverlay() == null && !game.isPaused() && !game.hasControlDown() && !game.hasAltDown()
                    && !InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SUPER)
                    && !InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SUPER);
            String command = keys.poll(session.phase(), available, menuClick, cargoClick,
                    pressed(window, terminal) || pressed(window, cargo));
            if (command != null && connection != null) connection.sendCommand(command);
        });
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

    private static boolean drain(KeyMapping key) {
        boolean pressed = false;
        while (key.consumeClick()) pressed = true;
        return pressed;
    }

    @Nullable String poll(InfSession.@Nullable Phase phase, boolean available, boolean terminal,
                          boolean cargo, boolean down) {
        boolean repeat = held;
        held = down;
        if (phase == null || !available || repeat || terminal == cargo) return null;
        if (terminal) return "cv menu";
        return switch (phase) {
            case LOBBY -> "cv stash";
            case QUEUE -> null;
            case RAID, EXTRACTING -> "cv bag";
        };
    }
}
