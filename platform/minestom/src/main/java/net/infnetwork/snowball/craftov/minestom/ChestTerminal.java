package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.inventory.click.Click;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static net.kyori.adventure.text.format.NamedTextColor.*;

/** Chest rendering of the same terminal actions, with Paper's multi-cell buttons and slot numbers. */
final class ChestTerminal {
    private static final int MAPS_PER_PAGE = 7;
    private static final Map<String, Integer> MAIN = Map.ofEntries(
            Map.entry("stash", 11), Map.entry("trader", 12), Map.entry("market", 13), Map.entry("operator", 14),
            Map.entry("hideout", 15), Map.entry("escort", 16), Map.entry("party", 17), Map.entry("secure", 20),
            Map.entry("preset", 21), Map.entry("mail", 22), Map.entry("collection", 23), Map.entry("season", 24),
            Map.entry("bounty", 25), Map.entry("skins", 26), Map.entry("repair", 29), Map.entry("freekit", 30),
            Map.entry("report", 31), Map.entry("rank", 32), Map.entry("tasks", 33), Map.entry("mailbox", 36),
            Map.entry("range", 37), Map.entry("help", 45), Map.entry("briefing", 46));
    private static final Map<String, Integer> DEPLOY = Map.of("NORMAL", 20, "CONFIDENTIAL", 22, "SECRET", 24,
            "solo", 29, "trio", 30, "ranked", 32, "fill", 33, "insure", 34, "info", 42);
    private static final JsonObject SCREENS = screens();
    private record Control(String id, String label, String variant, String hint, @Nullable Runnable action) {}
    private final Map<Integer, Control> controls = new HashMap<>();
    private final List<Control> maps = new ArrayList<>();
    private final String screen;
    private final boolean painted;
    private final TerminalLayout layout;
    private final Consumer<TerminalLayout> switchLayout;
    private final int layoutSlot;

    private final int offset;
    private final @Nullable IntConsumer navigate;

    ChestTerminal(String screen, boolean painted, TerminalLayout layout, Consumer<TerminalLayout> switchLayout,
                  int offset, @Nullable IntConsumer navigate) {
        this.screen = screen;
        this.painted = painted;
        this.layout = layout;
        this.switchLayout = switchLayout;
        boolean main = screen.equals("main");
        this.layoutSlot = layout == TerminalLayout.COMPACT ? CompactChest.slot(main, "layout") : main ? 35 : 26;
        this.offset = offset;
        this.navigate = navigate;
    }

    static void install() {
        var events = MinecraftServer.getGlobalEventHandler();
        // The pre-click event no longer carries the client state ID. Reject an old
        // generation before routing the slot and undo any client-side prediction.
        events.addListener(PlayerPacketEvent.class, event -> {
            if (!(event.getPacket() instanceof ClientClickWindowPacket packet)) return;
            Player player = event.getPlayer();
            if (!(player.getOpenInventory() instanceof Window page) || packet.windowId() != page.getWindowId()
                    || packet.stateId() == page.revision) return;
            event.setCancelled(true);
            Server.next(() -> {
                if (player.isOnline() && player.getOpenInventory() == page) page.update(player);
            });
        });
        events.addListener(InventoryPreClickEvent.class, event -> {
            Player player = event.getPlayer();
            if (!(player.getOpenInventory() instanceof Window page)) return;
            // CargoMenu checks the wire window ID. Cancel predictions for both halves here.
            event.setCancelled(true);
            if (event.getInventory() != page || !(event.getClick() instanceof Click.Left || event.getClick() instanceof Click.Right)
                    || !player.getInventory().getCursorItem().isAir()) return;
            int slot = event.getClick().slot();
            boolean right = event.getClick() instanceof Click.Right;
            Server.next(() -> page.select(player, slot, right));
        });
    }

    static void close(Player player) {
        if (player.getOpenInventory() instanceof Window) player.closeInventory();
    }

    void tile(String id, String label, String variant, String hint, @Nullable Runnable action) {
        var control = new Control(id, label, variant, hint, action);
        if (id.equals("training")) {
            if (action != null) maps.add(control);
        } else if (id.startsWith("map/")) maps.add(control);
        else if (layout == TerminalLayout.COMPACT) controls.put(CompactChest.slot(screen.equals("main"), id), control);
        else if (id.equals("deploy")) {
            for (int slot : new int[]{9, 10, 18, 19, 27, 28}) controls.put(slot, control);
        } else if (id.equals("start")) {
            for (int slot = 39; slot <= 41; slot++) controls.put(slot, control);
        } else {
            var slot = (screen.equals("main") ? MAIN : DEPLOY).get(id);
            controls.put(Objects.requireNonNull(slot, "Unmapped terminal tile " + id), control);
        }
    }

    void open(Player player, TerminalDialog page, String exit, Runnable back, BooleanSupplier valid) {
        int first = 0;
        for (int i = 0; i < maps.size(); i++) {
            if (maps.get(i).variant.equals("next")) first = i / MAPS_PER_PAGE * MAPS_PER_PAGE;
        }
        // A refreshed permission may have removed the last page while the window was open.
        open(player, page, exit, back, valid, offset >= 0 && offset < maps.size() ? offset : first);
    }

    private void open(Player player, TerminalDialog page, String exit, Runnable back, BooleanSupplier valid, int first) {
        boolean main = screen.equals("main");
        boolean compact = layout == TerminalLayout.COMPACT;
        // The packed title glyphs contain a fixed five- or six-row background.
        var type = compact ? InventoryType.CHEST_3_ROW : main ? InventoryType.CHEST_6_ROW : InventoryType.CHEST_5_ROW;
        var heading = compact ? (main ? Component.text("战术终端 · 三行") : page.title()).color(painted ? GOLD : DARK_BLUE)
                : painted ? title(screen, page.title()) : page.title();
        var window = new Window(player, type, heading, valid);
        controls.forEach((slot, control) -> window.put(slot, control, control.id.equals("info") ? page.quote() : List.of()));
        window.put(layoutSlot,
                new Control("layout", compact ? "切换普通箱式" : "切换三行模式", "normal",
                        (compact ? "恢复六行终端与五行部署" : "适合短屏，终端与部署均为三行")
                                + (main ? "\n右键返回对话框" : "\n对话框 /cv deploy dialog"),
                        () -> switchLayout.accept(layout.toggleRows())), List.of());
        if (main) {
            window.put(compact ? CompactChest.slot(true, "profile") : 49, new Control("profile", "个人档案", "normal", "", null),
                    page.roster() == null ? List.of(page.title()) : List.of(page.title(), page.roster()));
        } else {
            window.put(compact ? CompactChest.slot(false, "party") : 38, new Control("party", "小队成员", "normal", "", null),
                    page.roster() == null ? List.of(Component.text("当前仅你一人")) : List.of(page.roster()));
            // Rebuild from the live map catalog and queue. Reopening this snapshot could
            // show a restricted map on page two after the viewer's permission expired.
            IntConsumer turn = Objects.requireNonNull(navigate);
            int row = compact ? 0 : 9;
            for (int i = first; i < Math.min(first + MAPS_PER_PAGE, maps.size()); i++) {
                window.put(row + 1 + i - first, maps.get(i), List.of());
            }
            if (first > 0) window.put(row, new Control("back", "上一页地图", "normal", "",
                    () -> turn.accept(first - MAPS_PER_PAGE)), List.of());
            if (first + MAPS_PER_PAGE < maps.size()) window.put(row + 8, new Control("next", "下一页地图", "normal", "",
                    () -> turn.accept(first + MAPS_PER_PAGE)), List.of());
        }
        // Keep the red X exclusive to cancelling matchmaking in the compact queue.
        boolean keepQueue = compact && screen.equals("deploy_queued");
        window.put(compact ? CompactChest.slot(main, "exit") : main ? 53 : 36,
                new Control(exit.equals("关闭") && !keepQueue ? "cancel" : "back", exit, "normal",
                        keepQueue ? "仅关闭页面，继续匹配" : "", back), List.of());
        player.openInventory(window);
    }

    private final class Window extends PersonalMenu {
        // A menu only changes by opening a new Window. All resyncs of this one use the same revision.
        private final int revision;
        private final Player owner;
        private final Instance source;
        private final BooleanSupplier valid;
        private final Map<Integer, Runnable> actions = new HashMap<>();
        private boolean used;

        Window(Player player, InventoryType type, Component title, BooleanSupplier valid) {
            super(type, title);
            revision = WindowRevisions.issue(player, getWindowId(), false);
            owner = player;
            source = player.getInstance();
            this.valid = valid;
        }

        void put(int slot, Control control, List<Component> lines) {
            boolean compact = layout == TerminalLayout.COMPACT;
            var lore = new ArrayList<>(lines);
            if (lines.isEmpty()) control.hint.lines().forEach(line -> lore.add(Component.text(line, GRAY)));
            boolean selected = control.variant.equals("next");
            boolean cancel = control.variant.equals("cancel") || control.id.equals("cancel");
            boolean dim = control.variant.equals("dim");
            var label = Component.text((selected ? "✔ " : "") + control.label,
                    cancel ? RED : dim ? DARK_GRAY : selected ? GREEN : GOLD).decoration(TextDecoration.ITALIC, false);
            Material base = material(control.id, dim, cancel);
            if (compact && !painted && !dim && !cancel) base = CompactChest.icon(control.id, base);
            var item = ItemStack.builder(base).customName(label).lore(compact ? CompactChest.wrap(slot, lore) : lore);
            // The vanilla ranking icon must not advertise an armor bonus on the eligibility tooltip.
            if (base == Material.GOLDEN_HELMET) item.remove(DataComponents.ATTRIBUTE_MODIFIERS);
            if (painted) {
                String icon = compact && control.id.equals("start") ? (cancel ? "icon_cancel" : "icon_start")
                        : compact && control.id.equals("deploy") ? "icon_deploy" : model(control.id);
                item.set(DataComponents.ITEM_MODEL, "craftov:ui/" + icon);
            }
            if (selected && (!painted || !control.id.equals("deploy"))) item.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
            setItemStack(slot, item.build());
            if (control.action != null) actions.put(slot, control.action);
        }

        void select(Player player, int slot, boolean right) {
            if (used || player != owner || !player.isOnline() || player.getOpenInventory() != this
                    || !player.getInventory().getCursorItem().isAir()) return;
            Runnable action = actions.get(slot);
            if (action == null) return;
            used = true;
            player.closeInventory();
            if (player.getInstance() != source || !valid.getAsBoolean()) return;
            if (right && slot == layoutSlot && screen.equals("main")) switchLayout.accept(TerminalLayout.DIALOG);
            else action.run();
        }

        @Override public void update(Player player) { CargoMenu.syncWindow(this, player, revision); }

        @Override public void sendSlotRefresh(int slot, ItemStack item) {
            sendPacketToViewers(new SetSlotPacket(getWindowId(), revision, (short) slot, item));
        }
    }

    private static Material material(String id, boolean dim, boolean cancel) {
        if (dim) return Material.GRAY_DYE;
        if (cancel) return Material.BARRIER;
        if (id.startsWith("map/")) return Material.MAP;
        return switch (id) {
            case "deploy", "start", "training" -> Material.EMERALD;
            case "NORMAL" -> Material.IRON_INGOT;
            case "CONFIDENTIAL" -> Material.GOLD_INGOT;
            case "SECRET" -> Material.DIAMOND;
            case "back", "next" -> Material.ARROW;
            case "layout" -> Material.COMPARATOR;
            case "party", "trio", "solo", "profile" -> Material.PLAYER_HEAD;
            case "stash", "mailbox", "secure" -> Material.CHEST;
            case "rank", "ranked", "season" -> Material.GOLDEN_HELMET;
            case "market", "trader", "info" -> Material.GOLD_NUGGET;
            case "repair" -> Material.ANVIL;
            case "guide", "briefing", "tasks", "help", "report" -> Material.BOOK;
            case "insure" -> Material.SHIELD;
            default -> Material.PAPER;
        };
    }

    private static String model(String id) {
        return switch (id) {
            case "deploy", "start" -> "blank";
            case "map/rustport", "map/proving", "map/chiyuan" -> "map_" + id.substring(4);
            case "NORMAL", "CONFIDENTIAL", "SECRET" -> "tier_" + id.toLowerCase(java.util.Locale.ROOT);
            case "training" -> "map_training";
            case "back" -> "arrow_left";
            case "next" -> "arrow_right";
            case "layout" -> "icon_mode";
            case "info" -> "icon_value";
            case "range" -> "icon_target";
            case "briefing" -> "icon_tasks";
            case "mailbox" -> "icon_mail";
            case "trio" -> "icon_party";
            case "insure" -> "icon_secure";
            case "ranked", "report" -> "icon_rank";
            default -> id.startsWith("map/") ? "icon_map" : "icon_" + id;
        };
    }

    private static JsonObject screens() {
        try (var input = Objects.requireNonNull(ChestTerminal.class.getResourceAsStream("/content/ui/screens.json"))) {
            return JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException error) { throw new UncheckedIOException(error); }
    }

    // The background and its translated labels share the title's pen, eight pixels from the left edge.
    static Component title(String screen, Component title) {
        var glyph = SCREENS.getAsJsonObject(screen);
        int left = glyph.get("left").getAsInt();
        int pen = glyph.get("advance").getAsInt() - left;
        var out = Component.text().font(Key.key("craftov:ui"))
                .append(Component.text(shift(-8 - left) + glyph.get("char").getAsString(), WHITE));
        for (var element : glyph.getAsJsonArray("labels")) {
            var label = element.getAsJsonObject();
            int x = label.get("x").getAsInt();
            out.append(Component.text(shift(x - pen))).append(Component.text(label.get("text").getAsString(),
                    TextColor.fromHexString(label.get("color").getAsString())).font(Key.key(label.get("font").getAsString())));
            pen = x + label.get("width").getAsInt();
        }
        return out.append(Component.text(shift(10 - pen))).append(title).build();
    }

    private static String shift(int pixels) {
        var text = new StringBuilder();
        for (int bit = 9; bit >= 0; bit--) {
            if ((Math.abs(pixels) & (1 << bit)) != 0) text.append((char) ((pixels < 0 ? 0xf800 : 0xf810) + bit));
        }
        return text.toString();
    }
}
