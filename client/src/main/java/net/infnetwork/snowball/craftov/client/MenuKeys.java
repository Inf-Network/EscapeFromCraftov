package net.infnetwork.snowball.craftov.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/** Choose at most one menu per physical press. The HUD editor is entirely client-side. */
final class MenuKeys {
    private boolean held;

    static void register(InfSession session, HudMotion hud, Runnable openSettings) {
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
            boolean available = connection != null && game.player != null && game.screen == null
                    && game.getOverlay() == null && !game.isPaused() && !game.hasControlDown() && !game.hasAltDown()
                    && !InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_SUPER)
                    && !InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_SUPER);
            var action = keys.poll(session.phase(), available, menuClick, cargoClick, settingsClick, hud.enabled(),
                    pressed(window, terminal) || pressed(window, cargo) || pressed(window, settings));
            if (action == null || connection == null) return;
            if (action.command != null) connection.sendCommand(action.command);
            else openIfUnclaimed(settings, game.options.keyMappings, openSettings);
        });
    }

    static void openIfUnclaimed(KeyMapping settings, KeyMapping[] mappings, Runnable openSettings) {
        // Minecraft queues a click on every matching binding. Leave the other actions untouched.
        if (settings.isUnbound()) return;
        for (var other : mappings) if (other != settings && settings.same(other)) return;
        openSettings.run();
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

    enum Action {
        TERMINAL("cv menu"), STASH("cv stash"), BAG("cv bag"), SETTINGS(null);
        final @Nullable String command;
        Action(@Nullable String command) { this.command = command; }
    }

    @Nullable Action poll(InfSession.@Nullable Phase phase, boolean available, boolean terminal, boolean cargo,
                          boolean settings, boolean hudEnabled, boolean down) {
        boolean repeat = held;
        held = down;
        if (phase == null || !available || repeat) return null;
        if (settings) return !terminal && !cargo && hudEnabled ? Action.SETTINGS : null;
        if (terminal == cargo) return null;
        if (terminal) return Action.TERMINAL;
        return switch (phase) {
            case LOBBY -> Action.STASH;
            case QUEUE -> null;
            case RAID, EXTRACTING -> Action.BAG;
        };
    }
}
