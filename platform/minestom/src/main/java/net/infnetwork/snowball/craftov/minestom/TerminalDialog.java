package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.component.DataComponents;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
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
    private final @Nullable ChestTerminal chest;
    private final Map<String, PanelLayout.Tile> tiles = new HashMap<>();
    private final List<DialogBody> previews = new ArrayList<>();
    private final List<DialogActionButton> buttons = new ArrayList<>();
    private final List<Component> shortcuts = new ArrayList<>();
    private final Map<String, Runnable> actions = new HashMap<>();
    private final Map<String, List<Component>> rows = new java.util.LinkedHashMap<>();
    private @Nullable Component deploymentHeader;
    private @Nullable Component roster;
    private boolean fourColumns;

    TerminalDialog(@Nullable PanelLayout panel, String title) {
        this(panel, title, null);
    }

    TerminalDialog(@Nullable PanelLayout panel, String title, @Nullable ChestTerminal chest) {
        this.chest = chest;
        this.panel = panel;
        this.title = Component.text(title, NamedTextColor.GOLD);
    }

    void roster(String names, boolean changed) {
        roster = Component.text(names, changed ? NamedTextColor.GOLD : NamedTextColor.WHITE);
    }

    void info(List<Component> lines, String hint, @Nullable Runnable details) {
        rows.put("info", lines);
        tile("info", "查看报价", "normal", hint, details);
    }

    // Mirror both controls without creating another signup or quote token. The header replaces
    // the backdrop line in the painted dialog so even the last row of mode switches stays put.
    void deployment(List<Component> lines, String quoteHint, @Nullable Runnable details,
                    String startHint, Runnable start, boolean changed) {
        boolean queued = details == null;
        String label = queued ? "取消匹配" : "开始匹配";
        String variant = queued ? "cancel" : "normal";
        if (chest != null) {
            info(lines, quoteHint, details);
            tile("start", label, variant, startHint, start);
            return;
        }
        rows.put("info", lines);
        var header = Component.text();
        if (changed && !queued) {
            var warning = Component.text("小队已变化，请确认  ", NamedTextColor.YELLOW);
            header.append(roster == null ? warning : warning.hoverEvent(roster));
        }
        if (details != null) {
            header.append(deployLink("info", "查看报价", "normal", quoteHint, details));
            header.append(Component.text("    "));
        } else {
            tile("info", "查看报价", "normal", quoteHint, null);
        }
        header.append(deployLink("start", label, variant, startHint, start));
        deploymentHeader = header.build();
    }

    private Component deployLink(String id, String label, String variant, String hint, Runnable action) {
        if (panel == null) return linkButton(label, hint, action);
        var click = ClickEvent.runCommand(bind(action));
        var hover = Component.text(hint);
        tiles.put(id, new PanelLayout.Tile(variant, click, hover));
        return Component.text("【" + label + "】", NamedTextColor.GOLD).clickEvent(click).hoverEvent(hover);
    }

    void rows(String id, List<String> lines) {
        rows.put(id, lines.stream().<Component>map(Component::text).toList());
        tiles.put(id, new PanelLayout.Tile("normal", null, null));
    }

    // The entire painted card shares the button's one-use token. Plain dialogs only need the button.
    void linkedCard(String id, List<String> lines, String button, String label, String hint, Runnable open) {
        rows(id, lines);
        tile(button, label, "normal", hint, open);
        if (panel != null) tiles.put(id, tiles.get(button));
    }

    void card(String id, String variant, String hint, Component... lines) {
        card(id, variant, hint, null, lines);
    }

    void card(String id, String variant, String hint, @Nullable Runnable action, Component... lines) {
        rows.put(id, List.of(lines));
        tile(id, "", variant, hint, action);
    }

    void tile(String id, String label, String variant, String hint, @Nullable Runnable action) {
        if (chest != null) {
            chest.tile(id, label, variant, hint, action);
            return;
        }
        if (panel == null) {
            if (action != null) button((variant.equals("next") ? "✔ " : "") + label, hint, action);
            return;
        }
        tiles.put(id, new PanelLayout.Tile(variant, action == null ? null : ClickEvent.runCommand(bind(action)),
                hint.isEmpty() ? null : Component.text(hint)));
    }

    /** A client-only model in the dialog cannot enter the player's inventory. */
    void preview(String model, String title, String lore) {
        var icon = ItemStack.of(Material.PAPER).with(DataComponents.ITEM_MODEL, model).withCustomName(Component.text(title));
        var label = new DialogBody.PlainMessage(Component.text(title + "\n" + lore), 220);
        previews.add(new DialogBody.Item(icon, label, false, false, 38, 38));
    }

    void shortcut(String id, String label, String hint, Runnable action) {
        if (chest != null) {
            chest.tile(id, label, "normal", hint, action);
            return;
        }
        shortcuts.add(linkButton(label, hint, action));
    }

    // Keep the same action above long preview lists and in the native action grid.
    void headerButton(String label, String hint, Runnable action) {
        rows.put("header", List.of(linkButton(label, hint, action)));
    }

    private Component linkButton(String label, String hint, Runnable action) {
        String command = bind(action);
        addButton(label, hint, command);
        Component shortcut = Component.text("【" + label + "】", NamedTextColor.GOLD)
                .clickEvent(ClickEvent.runCommand(command));
        if (!hint.isEmpty()) shortcut = shortcut.hoverEvent(Component.text(hint));
        return shortcut;
    }

    @Nullable ChestTerminal chest() { return chest; }
    Component title() { return title; }
    @Nullable Component roster() { return roster; }
    List<Component> quote() { return rows.getOrDefault("info", List.of()); }

    void button(String label, String hint, Runnable action) {
        addButton(label, hint, bind(action));
    }

    void fourColumns() { fourColumns = true; }

    private void addButton(String label, String hint, String command) {
        buttons.add(new DialogActionButton(Component.text(label), hint.isEmpty() ? null : Component.text(hint),
                92, new DialogAction.RunCommand(command)));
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
            // The vanilla widget consumes 4 px on each side. Reserve another 4 for fractional
            // advances but keep the whole body inside 320 px, even with a scrollbar.
            // A separate nine-pixel header clips the task row on a 320x180 Unicode screen.
            var strip = shortcuts.isEmpty() ? null : Component.join(JoinConfiguration.separator(Component.text("   ")), shortcuts);
            Component art = panel.render(tiles, rows, deploymentHeader != null ? deploymentHeader : strip);
            body.add(new DialogBody.PlainMessage(art, panel.width() + 12));
        } else {
            for (var lines : rows.values()) {
                for (Component line : lines) {
                    if (body.isEmpty() && deploymentHeader != null) {
                        line = deploymentHeader.appendNewline().append(line);
                    }
                    body.add(new DialogBody.PlainMessage(line, 288));
                }
            }
        }
        body.addAll(previews);
        if (roster != null) body.add(new DialogBody.PlainMessage(roster, 288));
        var metadata = new DialogMetadata(title, null, true, false, DialogAfterAction.NONE, body, List.of());
        var back = new DialogActionButton(Component.text(exitLabel), null, 150, new DialogAction.RunCommand(bind(exit)));
        if (fourColumns || !shortcuts.isEmpty()) {
            // Keep four short labels on one row even at a logical width of 320.
            var grid = buttons.stream().map(b -> new DialogActionButton(b.label(), b.tooltip(), 66, b.action())).toList();
            return new Dialog.MultiAction(metadata, grid, back, 4);
        }
        return buttons.isEmpty() ? new Dialog.Notice(metadata, back)
                : new Dialog.MultiAction(metadata, List.copyOf(buttons), back, Math.min(3, buttons.size()));
    }
}
