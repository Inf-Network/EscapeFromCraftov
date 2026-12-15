package net.infnetwork.snowball.craftov.client;

import net.infnetwork.snowball.craftov.client.HudEditor.Box;
import net.infnetwork.snowball.craftov.client.HudEditor.Control;
import net.infnetwork.snowball.craftov.client.HudEditor.Layout;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Non-pausing local preview with native focus, narration and button activation. */
final class HudSettingsScreen extends Screen {
    private static final int GOLD = 0xFFFFC758, GREEN = 0xFF6FE3B7, INK = 0xFFF4F7F6, MUTED = 0xFFB6C7CE;
    private final HudEditor editor;
    private final HudMotion motion;
    private final Path file;
    private final BooleanSupplier current;
    private final Consumer<HudSettings> apply;
    private final @Nullable Screen parent;
    private final List<Tile> tiles = new ArrayList<>();
    private Layout layout;

    HudSettingsScreen(HudSettings saved, HudMotion motion, Path file, BooleanSupplier current, Consumer<HudSettings> apply) {
        this(saved, motion, file, current, apply, null);
    }

    HudSettingsScreen(HudSettings saved, HudMotion motion, Path file, BooleanSupplier current,
                      Consumer<HudSettings> apply, @Nullable Screen parent) {
        super(Component.literal(HudEditor.TITLE));
        this.parent = parent;
        this.editor = new HudEditor(saved);
        this.motion = motion;
        this.file = file;
        this.current = current;
        this.apply = apply;
    }

    @Override public void onClose() {
        if (minecraft.screen != this) return;
        if (parent != null && current.getAsBoolean()) minecraft.setScreen(parent);
        else super.onClose();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        if (!HomeLayout.usable(width, height)) return;
        layout = Layout.fit(width, height);
        tiles.clear();
        for (Control control : Control.values()) tiles.add(addRenderableWidget(new Tile(control, layout.button(control))));
    }

    @Override public void tick() {
        if (minecraft.screen == this && (!HomeLayout.usable(width, height) || !current.getAsBoolean())) onClose();
    }

    private void activate(Control control) {
        if (minecraft.screen != this || !current.getAsBoolean()) return;
        switch (control) {
            case CANCEL -> onClose();
            case SAVE -> {
                if (editor.save(file)) {
                    apply.accept(editor.draft());
                    onClose();
                }
            }
            default -> {
                editor.edit(control);
                for (var tile : tiles) tile.setMessage(message(tile.control));
            }
        }
    }

    private Component message(Control control) {
        String value = editor.value(control);
        return Component.literal(value.isEmpty() ? control.label : control.label + " · " + value);
    }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
        g.fill(0, 0, width, height, 0xA0081119);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        if (!HomeLayout.usable(width, height) || !current.getAsBoolean()) return;
        var live = motion.current(System.nanoTime());
        Box f = layout.frame(), p = layout.preview();
        g.fill(f.x() - 1, f.y() - 1, f.right() + 1, f.bottom() + 1, 0xFF45616A);
        g.fill(f.x(), f.y(), f.right(), f.bottom(), 0xFA101923);
        for (int i = 0; i < 3; i++) {
            int x = f.x() + 9 + i * 4;
            g.fill(x, f.y() + 14 - 3 * i, x + 3, f.y() + 18, GOLD);
        }
        g.drawString(font, title, f.x() + 26, f.y() + 9, INK, false);
        var status = editor.status(live);
        g.drawString(font, status, f.right() - 9 - font.width(status), f.y() + 9, editor.failed() ? 0xFFFF786C : GREEN, false);
        if (p.h() > 0) {
            g.enableScissor(p.x(), p.y(), p.right(), p.bottom());
            g.pose().pushMatrix();
            try {
                g.pose().translate(p.x(), p.y());
                harbor(g, p.w(), p.h());
                float scale = layout.previewScale();
                g.pose().scale(scale, scale);
                var canvas = new RaidOverlay.Screen(g, font, layout.canvasWidth(), layout.canvasHeight());
                RaidOverlay.preview(canvas, live == null ? HudEditor.EXAMPLE : live, editor.draft());
            } finally {
                g.pose().popMatrix();
                g.disableScissor();
            }
        }
        super.render(g, mouseX, mouseY, delta);
    }

    // A layered port at dusk makes the opacity steps visible even over a dark in-game background.
    static void harbor(GuiGraphics g, int w, int h) {
        int horizon = h * 2 / 3, sun = w * 3 / 5;
        g.fillGradient(0, 0, w, horizon, 0xFF294758, 0xFFE8995D);
        g.fill(sun - 8, horizon - 25, sun + 8, horizon - 9, 0xFFFFD890);
        g.fill(sun - 11, horizon - 22, sun + 11, horizon - 12, 0xFFFFD890);
        g.fillGradient(0, horizon, w, h, 0xFF486475, 0xFF1A313C);
        for (int i = 0; i < 6; i++) {
            int dx = 11 - i + (i % 2) * 5;
            g.fill(sun - dx, horizon + 3 + i * 4, sun + dx, horizon + 4 + i * 4, 0x98FFC758);
        }
        for (int x = 0; x < w; x += 19) {
            int top = horizon - 6 - (x / 19 * 7 % 13) - (x / 19 * 11 % 16);
            if (Math.abs(x - sun) < 35) continue;
            g.fill(x, top, x + 18, horizon, 0xFF314856);
            g.fill(x + 3, top + 3, x + 8, top + 5, 0xFFFFC758);
        }
        int dock = w * 3 / 4;
        g.fill(dock, horizon - 38, dock + 5, horizon, 0xFF182B37);
        g.fill(dock - 39, horizon - 33, dock + 16, horizon - 29, 0xFF182B37);
        g.fill(dock - 31, horizon - 29, dock - 30, horizon - 14, 0xFF182B37);
        g.fill(dock - 37, horizon - 15, dock - 24, horizon - 8, 0xFF633D32);
        g.fill(dock - 13, horizon - 7, w, horizon + 4, 0xFF182B37);
    }

    private final class Tile extends Button {
        private final Control control;

        Tile(Control control, Box box) {
            super(box.x(), box.y(), box.w(), box.h(), message(control), b -> activate(control), DEFAULT_NARRATION);
            this.control = control;
        }

        @Override protected void renderContents(GuiGraphics g, int mouseX, int mouseY, float delta) {
            int x = getX(), y = getY(), right = getRight(), bottom = getBottom();
            boolean focus = isHoveredOrFocused();
            boolean save = control == Control.SAVE;
            int accent = save ? GREEN : GOLD;
            g.fill(x, y, right, bottom, focus ? accent : 0xFF354951);
            g.fill(x + 1, y + 1, right - 1, bottom - 1, save ? (focus ? 0xFFA0F6D6 : GREEN)
                    : focus ? 0xFF2E424F : 0xFF1D2B37);
            int center = y + getHeight() / 2;
            String value = editor.value(control);
            if (value.isEmpty()) {
                g.drawString(font, control.label, x + (getWidth() - font.width(control.label)) / 2, center - 4,
                        save ? 0xFF10262A : INK, false);
            } else {
                g.drawString(font, control.label, x + 8, center - 11, MUTED, false);
                g.drawString(font, value, x + 8, center + 2, INK, false);
                g.drawString(font, "›", right - 14, center + 2, GOLD, false);
            }
        }
    }
}
