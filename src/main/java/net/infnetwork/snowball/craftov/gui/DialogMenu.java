package net.infnetwork.snowball.craftov.gui;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.infnetwork.snowball.craftov.util.Text;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * A menu shown as a vanilla dialog (1.21.6+, no mod needed) instead of a chest: for screens that are
 * about choosing and reading (the operator, the raid terminal, rankings, tasks), where a chest's
 * grid of item icons with their text hidden in tooltips read badly (owner, #221). Screens that move
 * items about (stash, trader, backpack) stay chests.
 *
 * <p>Every button runs {@code /cv ui <token>}, like the briefing: a command reaches the server
 * through any proxy, where a custom click packet did not behind Velocity. The tokens are random and
 * only the last dialog shown to a player holds any, so an old dialog's button or a typed command
 * does nothing. The server closes the dialog on a click and the action opens what comes next, if
 * anything (another dialog, a chest).
 */
final class DialogMenu {

    private static final Map<UUID, Map<String, Runnable>> ACTIONS = new HashMap<>();

    private final Player viewer;
    private final String title;
    private final List<DialogBody> body = new ArrayList<>();
    private final List<ActionButton> buttons = new ArrayList<>();
    private final Map<String, Runnable> actions = new HashMap<>();
    private int columns = 2;
    private @Nullable ActionButton exit;

    DialogMenu(Player viewer, String title) {
        this.viewer = viewer;
        this.title = title;
    }

    /** A paragraph of MiniMessage text, wrapped by the client at {@code width} pixels. */
    DialogMenu text(String mm, int width) {
        body.add(DialogBody.plainMessage(Text.mm(mm), width));
        return this;
    }

    /** A body of ready-made text (a drawn panel, PanelLayout), {@code width} GUI px wide. */
    DialogMenu component(net.kyori.adventure.text.Component text, int width) {
        body.add(DialogBody.plainMessage(text, Math.min(1024, width)));
        return this;
    }

    /** A click that runs {@code action}, for text in the body (a panel's tiles). */
    ClickEvent click(Runnable action) {
        String token = Long.toString(ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE, 36);
        actions.put(token, action);
        return ClickEvent.runCommand("/cv ui " + token);
    }

    /** A panel tile: its glyph variant, what it shows on hover, and what a click on it does (null: nothing). */
    PanelLayout.Tile tile(String variant, String hover, @Nullable Runnable action) {
        return new PanelLayout.Tile(variant, action == null ? null : click(action), hover.isEmpty() ? null : Text.mm(hover));
    }

    /** A drawn panel as the body (PanelLayout), with room to spare: a line as wide as the widget wraps. */
    DialogMenu panel(PanelLayout layout, java.util.Map<String, PanelLayout.Tile> tiles,
                     java.util.Map<String, List<net.kyori.adventure.text.Component>> slots) {
        return component(layout.render(tiles, slots), layout.width() + 60);
    }

    static List<net.kyori.adventure.text.Component> rows(String... mm) {
        List<net.kyori.adventure.text.Component> out = new ArrayList<>();
        for (String line : mm) {
            out.add(Text.mm(line));
        }
        return out;
    }

    DialogMenu text(String mm) {
        return text(mm, 300);
    }

    /** A row: a small icon (a craftov:ui model or an item model) and text beside it. */
    DialogMenu row(String model, String mm) {
        body.add(DialogBody.item(UiItems.button(model, "", List.of(), "dialog"))
                .description(DialogBody.plainMessage(Text.mm(mm), 280))
                .showDecorations(false).showTooltip(false).width(20).height(20).build());
        return this;
    }

    DialogMenu columns(int columns) {
        this.columns = Math.max(1, columns);
        return this;
    }

    DialogMenu button(String label, @Nullable String tooltip, int width, Runnable action) {
        buttons.add(action(label, tooltip, width, action));
        return this;
    }

    /** The button at the bottom, also what Esc does (by default: just close). */
    DialogMenu exit(String label, Runnable action) {
        exit = action(label, null, 200, action);
        return this;
    }

    private ActionButton action(String label, @Nullable String tooltip, int width, Runnable action) {
        String token = Long.toString(ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE, 36);
        actions.put(token, action);
        ActionButton.Builder b = ActionButton.builder(Text.mm(label)).width(width)
                .action(DialogAction.staticAction(ClickEvent.runCommand("/cv ui " + token)));
        if (tooltip != null) {
            b.tooltip(Text.mm("<muted>" + tooltip));
        }
        return b.build();
    }

    void open() {
        if (exit == null) {
            exit("<muted>关闭", () -> { });
        }
        DialogBase base = DialogBase.builder(Text.mm("<heavy>" + title)) // titles in Craftov's own heavy face
                .canCloseWithEscape(true)
                .pause(false) // required with NONE: a dialog that stays open may not pause the game
                .afterAction(DialogBase.DialogAfterAction.NONE)
                .body(body)
                .build();
        List<ActionButton> list = List.copyOf(buttons);
        ActionButton exitButton = exit;
        // A multi-action dialog needs at least one button; with none, the exit button alone (a notice).
        Dialog dialog = Dialog.create(f -> f.empty().base(base).type(list.isEmpty() ? DialogType.notice(exitButton)
                : DialogType.multiAction(list).columns(Math.min(columns, list.size())).exitAction(exitButton).build()));
        ACTIONS.put(viewer.getUniqueId(), Map.copyOf(actions));
        viewer.closeInventory();
        viewer.showDialog(dialog);
        UiSound.OPEN.play(viewer);
    }

    /** {@code /cv ui <token>}: closes the dialog and runs the button, which may open the next screen. */
    static void click(Player player, String token) {
        Map<String, Runnable> mine = ACTIONS.get(player.getUniqueId());
        Runnable action = mine == null ? null : mine.get(token);
        if (action == null) {
            player.closeDialog();
            return;
        }
        ACTIONS.remove(player.getUniqueId());
        UiSound.CLICK.play(player);
        player.closeDialog();
        action.run();
    }
}
