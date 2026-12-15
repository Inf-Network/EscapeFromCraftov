package net.infnetwork.snowball.craftov.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

/** A search clock must have been visible on this page before its server replacement can flash. */
public final class CrateReveal {
    public interface Window {
        CrateReveal infClient$reveals(int size, long generation);
    }

    private static final Identifier ACTIVE = Identifier.fromNamespaceAndPath("craftov_enhancement", "ui/search_active");
    private static final Identifier ALL = Identifier.fromNamespaceAndPath("craftov_enhancement", "ui/info_take_all");
    private static final long FADE = 700_000_000L;
    private record Mark(Identifier model, long start) {}

    private final long generation;
    private final Mark[] marks;
    private int button = -1;
    private int active = -1;
    private int seen = -1;

    public CrateReveal(int size, long generation) {
        this.generation = generation;
        marks = new Mark[size];
    }

    public static @Nullable CrateReveal current(ClientPacketListener listener, int id) {
        var game = Minecraft.getInstance();
        if (id <= 0 || game.player == null || !(game.screen instanceof AbstractContainerScreen<?> screen)
                || !(screen instanceof Window window)) return null;
        var menu = screen.getMenu();
        if (menu != game.player.containerMenu || menu.containerId != id) return null;
        int size = menu instanceof ChestMenu chest ? chest.getRowCount() * 9 : menu instanceof ShulkerBoxMenu ? 27 : 0;
        if (size == 0) return null;
        long generation = InfClient.confirmedGeneration(listener);
        if (generation < 0) return null;
        var reveal = window.infClient$reveals(size, generation);
        return reveal.generation == generation ? reveal : null;
    }

    public void receive(int slot, ItemStack item, long now) {
        if (slot < 0 || slot >= marks.length) return;
        // Both pack modes keep CrateMenu's paper, custom name and pickup lore. Only the model
        // changes (including vanilla fallback icons). Never inspect the text or hidden stacks.
        receive(slot, model(item), pickup(item), now);
    }

    private static boolean pickup(ItemStack stack) {
        if (!stack.is(Items.PAPER) || !stack.has(DataComponents.CUSTOM_NAME)) return false;
        var lore = stack.get(DataComponents.LORE);
        return lore != null && !lore.lines().isEmpty();
    }

    private static @Nullable Identifier model(ItemStack stack) {
        return stack.isEmpty() ? null : stack.get(DataComponents.ITEM_MODEL);
    }

    void receive(int slot, @Nullable Identifier model, boolean pickup, long now) {
        if (slot < 0 || slot >= marks.length) return;
        if (slot == button && !ALL.equals(model)) {
            button = -1;
            seen = -1;
            Arrays.fill(marks, null);
        }
        if (ALL.equals(model) && (slot == marks.length - 1 || slot == marks.length - 5)) button = slot;
        // The next clock and the previous reveal can arrive in either order between frames.
        if (ACTIVE.equals(model)) {
            active = slot;
            marks[slot] = null;
            return;
        }
        if (active == slot) active = -1;
        boolean loot = pickup && model != null && !model.getPath().startsWith("ui/");
        if (marks[slot] != null && (!loot || !marks[slot].model.equals(model))) marks[slot] = null;
        if (seen == slot) {
            if (loot) marks[slot] = new Mark(model, now);
            seen = -1;
        }
    }

    public void draw(AbstractContainerScreen<?> screen, GuiGraphics graphics) {
        var game = Minecraft.getInstance();
        var menu = screen.getMenu();
        if (game.screen != screen || game.player == null || game.player.containerMenu != menu || button < 0) return;
        if (!visible(InfClient.confirmedGeneration(game.getConnection()), model(menu.getSlot(button).getItem()),
                active < 0 ? null : model(menu.getSlot(active).getItem()))) return;
        long now = System.nanoTime();
        for (int i = 0; i < limit(); i++) {
            if (marks[i] == null) continue;
            var slot = menu.getSlot(i);
            var stack = slot.getItem();
            int color = color(i, pickup(stack) ? model(stack) : null, now);
            if (color != 0) corners(graphics::fill, slot.x, slot.y, color);
        }
    }

    // Paged menus reserve the entire bottom row, with the button in the middle.
    private int limit() { return button == marks.length - 5 ? marks.length - 9 : button; }

    boolean visible(long current, @Nullable Identifier control, @Nullable Identifier clock) {
        boolean valid = generation == current && button >= 0 && ALL.equals(control);
        seen = valid && active >= 0 && active < limit() && ACTIVE.equals(clock) ? active : -1;
        return valid;
    }

    int color(int slot, @Nullable Identifier model, long now) {
        var mark = marks[slot];
        if (mark == null) return 0;
        long age = now - mark.start;
        if (age < 0 || age >= FADE || !mark.model.equals(model)) {
            marks[slot] = null;
            return 0;
        }
        int alpha = (int) Math.ceil(255.0 * (FADE - age) / FADE);
        return alpha << 24 | 0x39F5FF;
    }

    @FunctionalInterface interface Fill { void rect(int x1, int y1, int x2, int y2, int color); }

    // Slot-local GUI pixels. Avoid painting the elbow twice: it would fade more slowly.
    static void corners(Fill fill, int x, int y, int color) {
        for (int dx = -1; dx <= 16; dx += 17) {
            for (int dy = -1; dy <= 16; dy += 17) {
                int left = x + (dx < 0 ? -1 : 13);
                int top = y + (dy < 0 ? 0 : 13);
                fill.rect(left, y + dy, left + 4, y + dy + 1, color);
                fill.rect(x + dx, top, x + dx + 1, top + 3, color);
            }
        }
    }
}
