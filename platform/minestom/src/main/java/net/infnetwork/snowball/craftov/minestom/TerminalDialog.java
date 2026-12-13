package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogAction;
import net.minestom.server.dialog.DialogActionButton;
import net.minestom.server.dialog.DialogAfterAction;
import net.minestom.server.dialog.DialogBody;
import net.minestom.server.dialog.DialogMetadata;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The same actions drive the original artwork and the vanilla buttons used without the pack. */
final class TerminalDialog {
    private final @Nullable PanelLayout panel;
    private final Component title;
    private final Map<String, PanelLayout.Tile> tiles = new HashMap<>();
    private final List<DialogActionButton> buttons = new ArrayList<>();
    private final Map<String, Runnable> actions = new HashMap<>();
    private List<Component> info = List.of();
    private @Nullable Component roster;

    TerminalDialog(@Nullable PanelLayout panel, String title) {
        this.panel = panel;
        this.title = Component.text(title, NamedTextColor.GOLD);
    }

    void lines(List<Component> lines) { info = List.copyOf(lines); }

    void roster(String names, boolean changed) {
        roster = Component.text(names, changed ? NamedTextColor.GOLD : NamedTextColor.WHITE);
    }

    void info(List<Component> lines, String hint, @Nullable Runnable details) {
        info = lines;
        tile("info", "查看报价", "normal", hint, details);
    }

    void tile(String id, String label, String variant, String hint, @Nullable Runnable action) {
        if (panel == null) {
            if (action != null) button((variant.equals("next") ? "✔ " : "") + label, hint, action);
            return;
        }
        tiles.put(id, new PanelLayout.Tile(variant, action == null ? null : ClickEvent.runCommand(bind(action)),
                hint.isEmpty() ? null : Component.text(hint)));
    }

    void button(String label, String hint, Runnable action) {
        buttons.add(new DialogActionButton(Component.text(label), hint.isEmpty() ? null : Component.text(hint),
                100, new DialogAction.RunCommand(bind(action))));
    }

    private String bind(Runnable action) {
        String token = UUID.randomUUID().toString();
        actions.put(token, action);
        return "/cv ui " + token;
    }

    @Nullable Runnable action(String token) { return actions.get(token); }

    Dialog build(String exitLabel, Runnable exit) {
        List<DialogBody> body = new ArrayList<>();
        if (panel != null) {
            body.add(new DialogBody.PlainMessage(panel.render(tiles, Map.of("info", info)), panel.width() + 60));
        } else {
            for (Component line : info) body.add(new DialogBody.PlainMessage(line, 300));
        }
        if (roster != null) body.add(new DialogBody.PlainMessage(roster, 360));
        var metadata = new DialogMetadata(title, null, true, false, DialogAfterAction.NONE, body, List.of());
        var back = new DialogActionButton(Component.text(exitLabel), null, 150, new DialogAction.RunCommand(bind(exit)));
        return buttons.isEmpty() ? new Dialog.Notice(metadata, back)
                : new Dialog.MultiAction(metadata, List.copyOf(buttons), back, Math.min(3, buttons.size()));
    }
}
