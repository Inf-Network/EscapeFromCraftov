package net.infnetwork.snowball.craftov.client;

import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.infnetwork.snowball.craftov.client.HudEditor.Box;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.Consumer;

/** An opt-in local entry point for the INF client, available even before joining a server. */
final class InfHomeScreen extends Screen {
    private static final int GOLD = 0xFFFFC758, INK = 0xFFF4F7F6, SOFT = 0xFFB6C7CE, MINT = 0xFF6FE3B7;
    private static final String[] LABELS = {"战术终端", "仓库与背包", "行动 HUD"};
    private final TitleScreen parent;
    private final List<KeyMapping> bindings;
    private final Consumer<Screen> edit;
    private final String version;
    private HomeLayout layout;

    static void install(List<KeyMapping> bindings, Consumer<Screen> edit) {
        var loader = FabricLoader.getInstance();
        String version = loader.getModContainer("inf_client").orElseThrow().getMetadata().getVersion().getFriendlyString();
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (!(screen instanceof TitleScreen title)) return;
            var buttons = Screens.getButtons(title);
            if (buttons.stream().anyMatch(Entry.class::isInstance)) return;
            Box slot = HomeLayout.shortcut(width, height, buttons.stream().filter(b -> b.visible)
                    .map(b -> new Box(b.getX(), b.getY(), b.getWidth(), b.getHeight())).toList());
            if (slot != null) buttons.add(new Entry(slot, title.getFont(), () -> {
                if (client.screen == title && local(client)) {
                    client.setScreen(new InfHomeScreen(title, bindings, edit, version));
                }
            }));
        });
    }

    static boolean local(Minecraft game) { return game.level == null && game.getConnection() == null; }

    private InfHomeScreen(TitleScreen parent, List<KeyMapping> bindings, Consumer<Screen> edit, String version) {
        super(Component.literal("INF Network 增强整合包"));
        this.parent = parent;
        this.bindings = bindings;
        this.edit = edit;
        this.version = version;
    }

    @Override protected void init() {
        if (!HomeLayout.usable(width, height)) return;
        layout = HomeLayout.fit(width, height);
        var actions = layout.actions();
        addRenderableWidget(new Action(actions.get(0), "返回", false, this::onClose));
        addRenderableWidget(new Action(actions.get(1), "修改按键", false,
                () -> minecraft.setScreen(new KeyBindsScreen(this, minecraft.options))));
        addRenderableWidget(new Action(actions.get(2), "HUD 设置", true, () -> edit.accept(this)));
    }

    @Override public void tick() {
        if (!HomeLayout.usable(width, height)) onClose();
    }

    @Override public void onClose() {
        if (minecraft.screen == this) minecraft.setScreen(local(minecraft) ? parent : null);
    }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {
        renderPanorama(g, delta);
        g.fill(0, 0, width, height, 0xB2081119);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        if (!HomeLayout.usable(width, height)) return;
        Box f = layout.frame(), scene = layout.scene();
        g.fill(f.x() - 1, f.y() - 1, f.right() + 1, f.bottom() + 1, 0xFF465966);
        g.fill(f.x(), f.y(), f.right(), f.bottom(), 0xFF101923);
        if (scene.h() > 0) drawHeader(g, scene);
        int y = layout.statusY();
        String size = width + " × " + height;
        String hint = InfSession.needsCompact(height) ? "自动布局 · 三行" : "自动布局 · 标准";
        g.drawString(font, scene.h() == 0 ? "INF  ·  Craftov" : "Craftov  ·  " + size, f.x() + 9, y, SOFT, false);
        g.drawString(font, hint, f.right() - 9 - font.width(hint), y, MINT, false);
        for (int i = 0; i < bindings.size(); i++) {
            var key = bindings.get(i);
            var box = layout.keys().get(i);
            g.fill(box.x(), box.y(), box.right(), box.bottom(), 0xFF1D2B37);
            int center = box.y() + box.h() / 2;
            g.drawString(font, LABELS[i], box.x() + 7, center - 11, SOFT, false);
            String name = key.isUnbound() ? "未绑定" : key.getTranslatedKeyMessage().getString();
            String shown = font.plainSubstrByWidth(name, box.w() - 14);
            g.drawString(font, shown, box.x() + 7, center + 3, key.isUnbound() ? GOLD : INK, false);
            if (!shown.equals(name) && box.x() <= mouseX && mouseX < box.right() && box.y() <= mouseY && mouseY < box.bottom()) {
                g.setTooltipForNextFrame(font, Component.literal(name), mouseX, mouseY);
            }
        }
        super.render(g, mouseX, mouseY, delta);
    }

    private void drawHeader(GuiGraphics g, Box scene) {
        g.enableScissor(scene.x(), scene.y(), scene.right(), scene.bottom());
        g.pose().pushMatrix();
        try {
            g.pose().translate(scene.x(), scene.y());
            HudSettingsScreen.harbor(g, scene.w(), scene.h());
            g.fill(0, 0, 104, scene.h(), 0xCF0D1822);
            int top = (scene.h() - 30) / 2;
            g.pose().pushMatrix();
            g.pose().translate(10, top);
            g.pose().scale(2f, 2f);
            g.drawString(font, "INF", 0, 0, GOLD, false);
            g.pose().popMatrix();
            g.drawString(font, "Network", 48, top + 6, INK, false);
            g.drawString(font, "v" + version, 11, top + 21, SOFT, false);
        } finally {
            g.pose().popMatrix();
            g.disableScissor();
        }
    }

    private static final class Entry extends Button {
        private final Font font;
        Entry(Box box, Font font, Runnable action) {
            super(box.x(), box.y(), box.w(), box.h(), Component.literal("INF 设置"), b -> action.run(), DEFAULT_NARRATION);
            this.font = font;
        }
        @Override protected void renderContents(GuiGraphics g, int mouseX, int mouseY, float delta) {
            boolean focus = isHoveredOrFocused();
            g.fill(getX(), getY(), getRight(), getBottom(), focus ? GOLD : 0xEF101923);
            g.fill(getX(), getY(), getX() + 2, getBottom(), GOLD);
            g.drawString(font, getMessage(), getX() + (getWidth() - font.width(getMessage())) / 2 + 1,
                    getY() + 5, focus ? 0xFF101923 : INK, false);
        }
    }

    private final class Action extends Button {
        private final boolean primary;
        Action(Box box, String label, boolean primary, Runnable action) {
            super(box.x(), box.y(), box.w(), box.h(), Component.literal(label), b -> {
                if (InfHomeScreen.this.minecraft.screen == InfHomeScreen.this && local(InfHomeScreen.this.minecraft)) action.run();
            }, DEFAULT_NARRATION);
            this.primary = primary;
        }
        @Override protected void renderContents(GuiGraphics g, int mouseX, int mouseY, float delta) {
            boolean focus = isHoveredOrFocused();
            g.fill(getX(), getY(), getRight(), getBottom(), focus ? GOLD : 0xFF435966);
            g.fill(getX() + 1, getY() + 1, getRight() - 1, getBottom() - 1,
                    primary ? (focus ? 0xFFA0F6D6 : MINT) : (focus ? 0xFF2E424F : 0xFF1D2B37));
            g.drawString(font, getMessage(), getX() + (getWidth() - font.width(getMessage())) / 2,
                    getY() + getHeight() / 2 - 4, primary ? 0xFF10262A : INK, false);
        }
    }
}
