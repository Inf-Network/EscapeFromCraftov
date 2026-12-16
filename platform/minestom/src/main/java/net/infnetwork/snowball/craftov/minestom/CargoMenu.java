package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.encounter.movement.LoadSummary;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.GroundHandoff;
import net.infnetwork.snowball.craftov.minestom.loot.GroundPack;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.market.MarketPreview;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryOpenEvent;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.item.ItemDropEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.event.player.PlayerSwapItemEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.inventory.click.Click;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.item.component.Equippable;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.client.play.ClientCloseWindowPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerActionPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import net.minestom.server.tag.Tag;
import net.minestom.server.timer.TaskSchedule;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import static net.minestom.server.utils.inventory.PlayerInventoryUtils.*;

/** Vanilla inventory projection. A selection is a slot reference, never a stack on the cursor. */
final class CargoMenu {
    enum View { STASH, BAG, SECURE, MAIL }
    // Include transient legacy extensions at every depth, just like the stash sale check.
    private static final Gson RECORD_SNAPSHOT = new GsonBuilder().excludeFieldsWithModifiers(Modifier.STATIC).create();
    // Minestom retains the same ItemStack when a replacement has an identical icon.
    private record CarryView(CargoMenu owner, int revision, boolean raid, @Nullable CarrySnapshot carriers,
                             @Nullable GroundPack pack) {}
    private static final Tag<CarryView> CARRY_VIEW = Tag.Transient("craftov:carry_view");
    private static final String[] WORN = {"头部", "护甲", "胸挂", "背包"};
    private static final int[] KEYS = {16, 17, 25, 26, 34, 35, 43, 44};
    private static final int TIDY = 45; // Previous page occupies this cell everywhere except page one.
    private static final String[] TABS = {"all", "weapon", "ammo", "armor", "carry", "medical", "loot", "key", "attachment"};
    private static final String[] LABELS = {"全部", "主装备", "弹药", "防具", "携行", "医疗", "物资 · 收藏", "钥匙 · 特殊", "配件 · 投掷物"};
    private final LootCatalog catalog;
    private final Function<Player, @Nullable Cargo> current;
    private final BiConsumer<Player, Cargo> save;
    private final Predicate<Player> hasPack;
    private Consumer<Player> appearance = ignored -> {};

    private Function<Instance, @Nullable GroundHandoff> ground = ignored -> null;
    void ground(Function<Instance, @Nullable GroundHandoff> lookup) { ground = lookup; }

    void appearance(Consumer<Player> open) { appearance = open; }
    private final Map<Player, Integer> selected = new HashMap<>();
    private final Map<String, String> backgrounds = new HashMap<>();
    private @Nullable TradeMenu trades;
    private @Nullable HideoutMenu hideout;
    private final Trader prices;
    private Function<Player, @Nullable Profile> editor = ignored -> null;
    private TradeMenu.@Nullable Submit submit;
    @FunctionalInterface interface Pricing { void open(Player p, StashListing source, Runnable back); }
    private @Nullable Pricing pricing;

    void pricing(Pricing pricing) { this.pricing = pricing; }

    CargoMenu(LootCatalog catalog, Function<Player, @Nullable Cargo> current, BiConsumer<Player, Cargo> save,
              Predicate<Player> hasPack) {
        this.catalog = catalog;
        this.prices = new Trader(catalog);
        this.current = current;
        this.save = save;
        this.hasPack = hasPack;
        try (var in = CargoMenu.class.getResourceAsStream("/content/ui/screens.json")) {
            if (in == null) throw new IllegalStateException("Missing ui/screens.json");
            Map<String, Map<String, Object>> screens = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
            screens.forEach((name, screen) -> {
                if (!name.startsWith("stash_") && !name.equals("trader")) return;
                int left = (int) screen.get("left");
                backgrounds.put(name, shift(-8 - left) + screen.get("char") + shift(10 + left - (int) screen.get("advance")));
            });
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static String shift(int pixels) {
        var result = new StringBuilder();
        for (int i = 9; i >= 0; i--) {
            if ((Math.abs(pixels) & (1 << i)) != 0) result.append((char) ((pixels < 0 ? 0xf800 : 0xf810) + i));
        }
        return result.toString();
    }

    void connect(TradeMenu trades, HideoutMenu hideout) {
        this.trades = trades;
        this.hideout = hideout;
    }

    void stash(Function<Player, @Nullable Profile> editor, TradeMenu.Submit submit) {
        this.editor = editor;
        this.submit = submit;
    }

    private Runnable returnToStash(Player p, int tab, int anchor, StashActions stash) {
        // A successful listing replaces the lobby bag. Keep the view preferences, not the old panel.
        return () -> {
            Cargo updated = current.apply(p);
            if (updated == null || updated.inRaid() || editor.apply(p) == null) return;
            stash.changed(updated.stash());
            p.openInventory(new Panel(p, updated, View.STASH, tab, anchor, stash));
        };
    }

    void capacity(Player p) {
        if (hideout != null) hideout.capacity(p);
    }

    Component background(Player p, String name, Component title) {
        if (!hasPack.test(p) || !backgrounds.containsKey(name)) return title;
        return Component.text(backgrounds.get(name), NamedTextColor.WHITE).font(Key.key("craftov:ui")).append(title);
    }

    void install() {
        var events = MinecraftServer.getGlobalEventHandler();
        events.addListener(ItemDropEvent.class, event -> event.setCancelled(true));
        events.addListener(PlayerSwapItemEvent.class, event -> event.setCancelled(true));
        events.addListener(InventoryOpenEvent.class, event -> {
            if (event.getInventory() instanceof Inventory window) WindowRevisions.opened(event.getPlayer(), window.getWindowId());
        });
        events.addListener(PlayerPacketEvent.class, event -> {
            Player p = event.getPlayer();
            var open = p.getOpenInventory();
            var view = p.getTag(CARRY_VIEW);
            if (open == null && view != null && view.owner() != this) return;
            // Keep the original Q action for the first two slots. Vanilla icon drops stay cancelled.
            if (open == null && event.getPacket() instanceof ClientPlayerActionPacket action) {
                switch (action.status()) {
                    case DROP_ITEM, DROP_ITEM_STACK -> drop(p, p.getHeldSlot(),
                            action.status() == ClientPlayerActionPacket.Status.DROP_ITEM_STACK, null);
                    default -> { }
                }
            }
            if (event.getPacket() instanceof ClientClickWindowPacket packet) {
                if (packet.windowId() != (open == null ? 0 : open.getWindowId())) event.setCancelled(true);
                else if (open == null && view != null && !view.raid() && packet.stateId() != view.revision()) {
                    // A late window-zero click can arrive after the same icon has acquired a
                    // different owner. Only the packet still carries the displayed revision.
                    event.setCancelled(true);
                    Server.next(() -> {
                        if (p.isOnline() && p.getOpenInventory() == null) p.getInventory().update(p);
                    });
                } else if (open == null && packet.clickType() == ClientClickWindowPacket.ClickType.THROW) {
                    // Only the packet still identifies the client view. Pre-click cancellation
                    // below keeps vanilla from removing the icon and resyncs even stale throws.
                    if (packet.slot() >= 8 && packet.slot() < 45 && (packet.button() == 0 || packet.button() == 1)) {
                        drop(p, convertWindow0SlotToMinestomSlot(packet.slot()), packet.button() == 1, packet.stateId());
                    }
                } else if (open instanceof Panel page && page.owner == this && packet.stateId() != page.revision) {
                    // InventoryPreClickEvent has already lost the wire revision. Reject both
                    // inventory halves here and restore the client's predicted slot changes.
                    event.setCancelled(true);
                    Server.next(() -> {
                        if (p.isOnline() && p.getOpenInventory() == page && !page.retired) page.update(p);
                    });
                }
            }
            if (event.getPacket() instanceof ClientCloseWindowPacket) Server.next(() -> selected.remove(p));
        });
        events.addListener(InventoryPreClickEvent.class, event -> {
            Player player = event.getPlayer();
            var open = player.getOpenInventory();
            // The search menu has its own guarded click handler, including its lower half.
            if (open != null && !(open instanceof Panel)) return;
            if (open instanceof Panel page && page.owner != this) return;
            var shown = player.getTag(CARRY_VIEW);
            if (open == null && shown != null && shown.owner() != this) return;
            event.setCancelled(true);
            Click click = event.getClick();
            if (!(click instanceof Click.Left || click instanceof Click.Right || click instanceof Click.LeftShift
                    || click instanceof Click.RightShift || click instanceof Click.HotbarSwap
                    || click instanceof Click.OffhandSwap && open instanceof Panel && event.getInventory() == open)) return;
            boolean bottom = event.getInventory() == player.getInventory();
            Server.next(() -> {
                Cargo cargo = current.apply(player);
                if (cargo == null || open != player.getOpenInventory() || !player.getInventory().getCursorItem().isAir()) return;
                if (open instanceof Panel panel && panel.cargo == cargo) panel.click(player, click, bottom);
                else if (open == null && bottom && shown == player.getTag(CARRY_VIEW)) {
                    inventory(player, cargo, click, shown == null ? null : shown.carriers());
                }
            });
        });
    }

    // Minestom sends zero for full resyncs and crafting slot changes. A cancelled
    // click or pack refresh must not reset the revision last published by render().
    static SendablePacket stampCarry(Player player, SendablePacket packet) {
        if (packet instanceof WindowItemsPacket window && window.windowId() == 0) {
            var view = player.getTag(CARRY_VIEW);
            if (view != null) return new WindowItemsPacket(0, view.revision(), window.items(), window.carriedItem());
        } else if (packet instanceof SetSlotPacket slot && slot.windowId() == 0) {
            var view = player.getTag(CARRY_VIEW);
            if (view != null && slot.stateId() != view.revision()) {
                return new SetSlotPacket(0, view.revision(), slot.slot(), slot.itemStack());
            }
        }
        return packet;
    }

    private void drop(Player player, int slot, boolean all, @Nullable Integer revision) {
        boolean worn = slot == BOOTS_SLOT && revision != null;
        if (!worn && (slot <= Cargo.KNIFE || slot == Cargo.TERMINAL || slot >= Cargo.PACK)) return;
        var world = player.getInstance();
        var icon = player.getInventory().getItemStack(slot);
        var view = player.getTag(CARRY_VIEW);
        if (view == null || !view.raid() || world == null || icon.isAir() || !player.getInventory().getCursorItem().isAir()
                || revision != null && revision != view.revision()) return;
        Server.next(() -> {
            if (player.getInstance() != world || player.getTag(CARRY_VIEW) != view || revision == null && player.getHeldSlot() != slot
                    || player.getInventory().getItemStack(slot) != icon) return;
            var drops = ground.apply(world);
            if (drops == null) return;
            if (!worn) drops.drop(player, slot, all);
            else if (view.pack() != null) drops.dropPack(player, view.pack());
        });
    }

    void close(Player player) {
        selected.remove(player);
        if (player.getOpenInventory() instanceof Panel || trades != null && trades.owns(player)) player.closeInventory();
    }

    void open(Player player, View view) {
        Cargo c = current.apply(player);
        if (c == null) return;
        selected.remove(player);
        if (c.inRaid() && (view == View.STASH || view == View.MAIL)) view = View.BAG;
        player.openInventory(new Panel(player, c, view, 0, 0));
    }

    private static int paper(int slot) {
        return switch (slot) {
            case HELMET_SLOT -> Cargo.HEAD;
            case CHESTPLATE_SLOT -> Cargo.ARMOR;
            case LEGGINGS_SLOT -> Cargo.RIG;
            case BOOTS_SLOT -> Cargo.PACK;
            default -> slot >= 0 && slot < 36 ? slot : -1;
        };
    }

    // Taking a packed item off or wearing it from window zero uses the same save barrier.
    private void packed(Player player, Cargo cargo, @Nullable CarrySnapshot shown, int from, int to) {
        var profile = editor.apply(player);
        if (profile == null || !profile.uuid.equals(player.getUuid()) || submit == null || shown == null) return;
        var exchange = new CarrierExchange(profile, catalog, List.of(), List.of());
        if (!exchange.matches(profile, cargo, shown, -1)) return;
        var order = to < 0 ? exchange.order(-1, from, false) : exchange.move(from, to);
        if (order.result().changed()) submit.save(player, order, () -> {});
        else player.sendMessage(order.result().message());
    }

    private void inventory(Player p, Cargo cargo, Click click, @Nullable CarrySnapshot shown) {
        int slot = paper(click.slot());
        if (slot == Cargo.KNIFE && !cargo.inRaid() && (click instanceof Click.Left || click instanceof Click.Right)) {
            selected.remove(p);
            appearance.accept(p);
            return;
        }
        if (slot == Cargo.TERMINAL) {
            open(p, View.STASH);
            return;
        }
        Integer previous = selected.remove(p);
        if (!cargo.unlocked(slot)) return;
        if (click instanceof Click.HotbarSwap swap) {
            int key = swap.hotbarSlot();
            if (key < 0 || key >= 9) return;
            changed(p, cargo, cargo.at(slot) != null ? cargo.move(slot, key) : cargo.move(key, slot));
        } else if (!cargo.inRaid() && (click instanceof Click.LeftShift || click instanceof Click.RightShift)) {
            if (cargo.packed(slot)) packed(p, cargo, shown, slot, -1);
            else changed(p, cargo, cargo.deposit(slot));
        } else if (previous != null) {
            if (previous == slot) return;
            if (!cargo.inRaid() && (slot == Cargo.PACK || slot == Cargo.RIG || previous == Cargo.PACK || previous == Cargo.RIG)
                    && (cargo.packed(slot) || cargo.packed(previous) || cargo.at(slot) != null && cargo.at(slot).hasContents()
                    || cargo.at(previous) != null && cargo.at(previous).hasContents())) {
                packed(p, cargo, shown, previous, slot);
            } else changed(p, cargo, cargo.move(previous, slot));
        } else if (cargo.at(slot) != null) {
            selected.put(p, slot);
            p.sendMessage("已选中「" + catalog.name(cargo.at(slot).id) + "」，点击目标格移动，再点原格取消。");
        }
    }

    private void changed(Player p, Cargo cargo, boolean ok) {
        if (!ok) {
            p.sendMessage("无法移动，请检查格位类型和剩余容量。");
            return;
        }
        render(p, cargo);
        if (!cargo.inRaid()) save.accept(p, cargo);
    }

    void render(Player player, Cargo cargo) {
        selected.remove(player);
        var inv = player.getInventory();
        inv.setCursorItem(ItemStack.AIR);
        var pack = cargo.wornPack();
        for (int slot = 0; slot <= Cargo.HEAD; slot++) {
            int actual = slot < 36 ? slot : HELMET_SLOT + Cargo.HEAD - slot;
            var icon = cell(cargo, slot);
            if (slot == Cargo.PACK && pack != null) {
                var lore = new ArrayList<>(icon.get(DataComponents.LORE, List.of()));
                lore.add(text("Q 整包卸下 · 空背包位潜行拾取"));
                lore.add(text("留在地上的物资不会随你撤离"));
                lore.add(text(pack.shared() ? "同局其他玩家也可拾取" : "受保护 · 仅本人可取回"));
                icon = icon.withLore(lore);
            }
            inv.setItemStack(actual, icon);
        }
        inv.setItemStack(OFFHAND_SLOT, ItemStack.AIR);
        // Always advance window zero, including transitions to an empty lobby loadout.
        // Cancelled clicks and pack reloads keep this revision through stampCarry().
        var snapshot = !cargo.inRaid() && (cargo.packed(Cargo.PACK) || cargo.packed(Cargo.RIG))
                ? new CarrySnapshot(cargo) : null;
        var view = new CarryView(this, WindowRevisions.issue(player, 0, false), cargo.inRaid(), snapshot, pack);
        player.setTag(CARRY_VIEW, view);
        player.sendPacket(new SetSlotPacket(0, view.revision(), (short) convertMinestomSlotToWindowSlot(Cargo.TERMINAL),
                inv.getItemStack(Cargo.TERMINAL)));
    }

    private ItemStack cell(Cargo c, int slot) {
        if (slot == Cargo.KNIFE) return ItemStack.of(Material.PAPER)
                .with(DataComponents.ITEM_MODEL, c.look().model()).withCustomName(text(c.look().title()))
                .with(DataComponents.USE_COOLDOWN, LookInspection.MARKER)
                .withLore(List.of(text("档案外观 · 固定格位 · F 检视")));
        if (slot == Cargo.TERMINAL) return button("terminal", "战术终端 · 右键打开");
        if (!c.unlocked(slot)) return slot < 18 ? button("locked_rig", "胸挂未解锁") : button("locked_pack", "背包未解锁");
        ItemRecord item = c.at(slot);
        if (item == null) return ItemStack.AIR;
        ItemStack stack = carriedIcon(c, item, c.inRaid() ? "物品栏内点击移位 · 行动背包内点击存入安全箱" : "点击移位 · Shift 点击入库");
        if (c.inRaid() && GroundHandoff.transferable(c, slot)) {
            var lore = new ArrayList<>(stack.get(DataComponents.LORE, List.of()));
            lore.add(text("可转交 · Q 丢下一个 · Ctrl+Q 丢下整叠"));
            stack = stack.withLore(lore);
        }
        if (slot >= Cargo.PACK) {
            EquipmentSlot worn = switch (slot) {
                case Cargo.HEAD -> EquipmentSlot.HELMET;
                case Cargo.ARMOR -> EquipmentSlot.CHESTPLATE;
                case Cargo.RIG -> EquipmentSlot.LEGGINGS;
                default -> EquipmentSlot.BOOTS;
            };
            stack = stack.with(DataComponents.EQUIPPABLE, new Equippable(worn, Equippable.DEFAULT_EQUIP_SOUND,
                    catalog.equipment(item.id), null, null, false, false, false, false, false, Equippable.DEFAULT_SHEARING_SOUND));
        }
        return stack;
    }

    private static Component text(String label) {
        return Component.text(label, NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false);
    }

    private static ItemStack button(String model, String label) {
        return ItemStack.of(Material.PAPER).with(DataComponents.ITEM_MODEL, "craftov:ui/" + model).withCustomName(text(label));
    }

    private ItemStack carriedIcon(Cargo cargo, ItemRecord item, String action) {
        var stack = icon(item, action);
        if (!cargo.insured(item)) return stack;
        var lore = new ArrayList<>(stack.get(DataComponents.LORE, List.of()));
        // Keep the action or read-only warning as the final line.
        lore.add(1, Component.text("✔ 本局已投保", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false));
        return stack.withLore(lore);
    }

    private ItemStack icon(ItemRecord item, String action) {
        int max = catalog.stack(item.id);
        String name = (item.isTest() ? "[试用] " : "") + catalog.name(item.id);
        if (item.hasContents()) name += " · 内含 " + item.contents.size() + " 组";
        return ItemStack.builder(Material.PAPER).maxStackSize(max).amount(Math.clamp(item.amount, 1, max))
                .set(DataComponents.ITEM_MODEL, catalog.model(item.id)).customName(text(name))
                .lore(List.of(text("数量 " + item.amount + "  ·  单价 ◈" + (item.isTest() || item.isKit() ? 0 : catalog.value(item.id))), text(action))).build();
    }

    /** Legacy secure records can span several screens. Never allocate a record to the control row. */
    record SecurePage(int index, int pages, int size, int used) {
        static SecurePage of(int count, int used, int requested, boolean compact) {
            int size = compact ? 18 : 45;
            int pages = Math.max(1, Math.ceilDiv(count, size));
            return new SecurePage(Math.clamp(requested, 0, pages - 1), pages, size, used);
        }
    }

    private Component title(Player p, Cargo c, View view, int tab, String stashValue, StashPage slice,
                            boolean categories, SecurePage secure) {
        return switch (view) {
            case STASH -> {
                if (categories) yield Component.text("仓库分类 · " + LABELS[tab], NamedTextColor.DARK_GRAY);
                if (slice.compact()) {
                    String label = LABELS[tab].split(" · ", 2)[0];
                    yield Component.text("仓库 · " + label + " " + (slice.page() + 1) + "/" + slice.pages()
                            + " · " + stashValue, NamedTextColor.DARK_GRAY);
                }
                Component title = text("仓库 " + c.stashUsed() + "/" + c.stashLimit() + " · " + stashValue);
                yield background(p, "stash_" + tab, title);
            }
            case MAIL -> slice.compact() ? Component.text("暂存箱 " + (slice.page() + 1) + "/" + slice.pages()
                    + " · 点击入库", NamedTextColor.DARK_GRAY) : text("暂存箱 · 点击入库");
            case SECURE -> {
                int used = secure.used();
                if (slice.compact()) {
                    String pages = secure.pages() == 1 ? "" : " · " + (secure.index() + 1) + "/" + secure.pages();
                    String over = used > c.secureLimit() ? " · 超容" : "";
                    // The exact count stays on the secure button even for oversized legacy stacks.
                    String cells = used > 9999 ? "9999+" : Integer.toString(used);
                    yield Component.text("安全箱 " + cells + "/" + c.secureLimit() + over + pages, NamedTextColor.DARK_GRAY);
                }
                yield text("安全箱 " + used + "/" + c.secureLimit() + (used > c.secureLimit() ? " · 已超容量，请先取出" : ""));
            }
            case BAG -> {
                String label = "行动背包 " + c.used() + "/" + c.capacity();
                yield slice.compact() ? Component.text(label + " · 点下方存入安全箱", NamedTextColor.DARK_GRAY) : text(label);
            }
        };
    }

    private int tab(ItemRecord item) {
        return switch (catalog.category(item.id)) {
            case WEAPON, MELEE -> 1;
            case AMMO -> 2;
            case HELMET, ARMOR -> 3;
            case BACKPACK, RIG -> 4;
            case MEDICAL -> 5;
            case VALUABLE, COLLECTIBLE -> 6;
            case KEY, SPECIAL -> 7;
            case ATTACHMENT, THROWABLE -> 8;
        };
    }

    // Include the bottom inventory: a purchase or carrier change also redraws carry cells.
    static void syncWindow(Inventory window, Player player) {
        syncWindow(window, player, 0);
    }

    static void syncWindow(Inventory window, Player player, int stateId) {
        var rows = new ArrayList<>(List.of(window.getItemStacks()));
        var inventory = player.getInventory();
        for (int i = 0; i < 36; i++) rows.add(inventory.getItemStack((i + 9) % 36));
        player.sendPacket(new WindowItemsPacket(window.getWindowId(), stateId, rows, inventory.getCursorItem()));
    }

    static String claimHint(List<Profile.Claim> claims, long now) {
        if (claims.isEmpty()) return "";
        long earliest = Long.MAX_VALUE;
        int waiting = 0;
        for (var claim : claims) {
            // While the original raid is open, readyAt is a crash fallback, not an ETA.
            if (claim.waitingFor != null) waiting++;
            else earliest = Math.min(earliest, claim.readyAt);
        }
        String status = "理赔途中 " + claims.size() + " 件";
        if (waiting == claims.size()) return status + " · 等待原对局结束";
        status += earliest <= now ? " · 已到期，等待投递"
                : " · 最早约 " + Math.ceilDiv(earliest - now, 60_000L) + " 分钟后到账";
        return waiting == 0 ? status : status + " · 其中 " + waiting + " 件等待原对局结束";
    }

    private record StackSource(ItemRecord original, JsonElement data) {
        boolean matches(ItemRecord shown, ItemRecord current) {
            return current == original && data.equals(RECORD_SNAPSHOT.toJsonTree(current))
                    && data.equals(RECORD_SNAPSHOT.toJsonTree(shown));
        }
    }

    private final class Panel extends PersonalMenu {
        private final CargoMenu owner = CargoMenu.this;
        private final int revision;
        private final Cargo cargo;
        private final View view;
        private final int tab;
        private final StashPage slice;
        private final boolean categories;
        private final boolean plainCompact;
        private final int bar;
        private final int position;
        private final Map<Integer, Integer> entries = new HashMap<>();
        private final Map<Integer, StackSource> stacks = new HashMap<>();
        private final Map<Integer, StashListing> listings = new HashMap<>();
        private final Map<Integer, Integer> carried = new HashMap<>();
        private final List<ItemRecord> shownSecure;
        private final @Nullable StashActions stash;
        private final List<ItemRecord> displayed;
        private final @Nullable CarrySnapshot carry;
        private final @Nullable CarrierExchange carriers;
        private boolean retired;

        Panel(Player p, Cargo cargo, View view, int tab, int requested) {
            this(p, cargo, view, tab, requested, view == View.STASH ? new StashActions(catalog, prices) : null);
        }

        Panel(Player p, Cargo cargo, View view, int tab, int requested, @Nullable StashActions stash) {
            this(p, cargo, view, tab, requested, stash, false);
        }

        Panel(Player p, Cargo cargo, View view, int tab, int requested, @Nullable StashActions stash, boolean categories) {
            var records = view == View.MAIL ? cargo.mailbox() : stash == null ? List.<ItemRecord>of() : cargo.stash();
            var value = stash == null ? null : stash.appraise(records);
            List<Integer> filtered = new ArrayList<>();
            for (int i = 0; i < records.size(); i++) {
                if (tab == 0 || CargoMenu.this.tab(records.get(i)) == tab) filtered.add(i);
            }
            var range = StashPage.of(StashPage.compact(p), filtered.size(), requested);
            var protectedItems = view == View.SECURE ? cargo.secure() : List.<ItemRecord>of();
            var secure = SecurePage.of(protectedItems.size(), view == View.SECURE ? cargo.secureUsed() : 0,
                    requested, range.compact());
            super(range.compact() ? InventoryType.SHULKER_BOX : InventoryType.CHEST_6_ROW,
                    CargoMenu.this.title(p, cargo, view, tab, value == null ? "" : value.compact(), range, categories, secure));
            slice = range;
            this.categories = categories;
            plainCompact = slice.compact() && !hasPack.test(p);
            bar = getSize() - 9;
            revision = WindowRevisions.issue(p, getWindowId(), !slice.compact());
            this.cargo = cargo;
            this.view = view;
            this.tab = tab;
            carry = view == View.SECURE ? null : new CarrySnapshot(cargo);
            shownSecure = protectedItems;
            this.stash = stash;
            displayed = records;
            position = view == View.SECURE ? secure.index() : slice.anchor();
            if (view == View.SECURE) drawSecure(secure);
            if (categories) {
                carriers = null;
                for (int i = 0; i < TABS.length; i++) {
                    setItemStack(i, control("tab_" + TABS[i], LABELS[i]).with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, i == tab));
                }
                setItemStack(StashPage.CATEGORIES, button("arrow_left", "返回原仓库页"));
                return;
            }
            if (view == View.STASH || view == View.MAIL) {
                if (stash != null) stash.sort(filtered, records);
                if (view == View.STASH && !slice.compact()) {
                    for (int i = 0; i < TABS.length; i++) setItemStack(i, button("tab_" + TABS[i], LABELS[i]));
                }
                for (int i = 0; i < slice.size() && slice.first() + i < filtered.size(); i++) {
                    int index = filtered.get(slice.first() + i);
                    int cell = slice.cell(i);
                    entries.put(cell, index);
                    var item = records.get(index);
                    setItemStack(cell, stash == null ? icon(item, catalog.known(item.id)
                            ? "点击入库" : "未知旧物品 · 点击整件入库") : stored(item));
                }
                if (slice.page() > 0) setItemStack(bar, button("arrow_left", "上一页"));
                if (slice.page() + 1 < slice.pages()) setItemStack(bar + 8, button("arrow_right", "下一页"));
                for (int i = 0; i < WORN.length; i++) {
                    int slot = Cargo.HEAD - i;
                    if (slice.compact() && cargo.at(slot) == null) {
                        setItemStack(slice.gear(i), ItemStack.of(Material.GRAY_STAINED_GLASS_PANE)
                                .withCustomName(text(WORN[i] + " · 未穿戴")));
                    } else show(slice.gear(i), slot);
                }
                if (!slice.compact()) {
                    // The fixed cosmetic is still visible on the actual hotbar. Its duplicate
                    // in the stash has no cargo record and makes room for a visible switch.
                    for (int i = 0; i < KEYS.length; i++) if (stash == null || i != Cargo.KNIFE) show(KEYS[i], i);
                }
            } else if (view == View.BAG) {
                if (slice.compact()) compactBag();
                else for (int i = 0; i <= Cargo.HEAD; i++) show(i, i);
            }
            // Only visible stash entries can be clicked. Bind the projection and the live
            // source separately because a successful save can replace either item tree.
            var profile = view == View.STASH ? editor.apply(p) : null;
            if (profile != null) {
                for (int index : entries.values()) {
                    var item = displayed.get(index);
                    if (index >= profile.stash.size()) continue;
                    if (pricing != null) listings.put(index, new StashListing(profile, index, item));
                    if (cargo.canSplitStash(item)) {
                        stacks.put(index, new StackSource(profile.stash.get(index), RECORD_SNAPSHOT.toJsonTree(item)));
                    }
                }
            }
            // The mailbox mirrors worn gear too. Its entries address mail, never the stash.
            carriers = switch (view) {
                case STASH -> new CarrierExchange(profile, catalog, displayed, entries.values());
                case MAIL -> new CarrierExchange(editor.apply(p), catalog, List.of(), List.of());
                default -> null;
            };
            if ((view == View.STASH || view == View.BAG) && slice.page() == 0 && getItemStack(bar).isAir()) {
                setItemStack(bar, control("info_tidy", "一键整理").withLore(List.of(
                        text("合并胸挂与背包中的半叠"), text("快捷栏和穿戴位置不变"))));
            }
            if (value != null) stashButtons(value.exact());
            else if (view == View.BAG) setItemStack(bar + 4, button("icon_stash", "行动背包"));
            else if (slice.compact()) setItemStack(bar + 4, button("icon_stash", cargo.inRaid() ? "返回行动背包" : "返回仓库"));
            else setItemStack(bar + 4, button("icon_stash", cargo.inRaid() ? "行动背包" : "仓库 · 点击下方物资入库"));
            if (!cargo.inRaid()) setItemStack(bar + 5, button("icon_mail", "暂存箱 · " + cargo.mailbox().size()));
            if (!cargo.inRaid()) setItemStack(bar + 7, button("icon_upgrade", "仓库与安全箱扩容 · 查看价格"));
            if (view == View.SECURE && slice.compact()) {
                boolean over = secure.used() > cargo.secureLimit();
                setItemStack(bar + 6, button("icon_secure", "安全箱 · " + secure.used() + "/" + cargo.secureLimit() + " 格")
                        .withLore(List.of(text(over ? "已超容量，请先取出" : "点击下方物资存入"), text("点击上方物品或占用格取回"))));
            } else setItemStack(bar + 6, button("icon_secure", "安全箱 · 点击下方物资存入"));
            if (view == View.MAIL || view == View.STASH) mailboxButtons(p);
            if (view == View.STASH || view == View.BAG) {
                var overview = getItemStack(bar + 4);
                var lore = new ArrayList<>(LoadSummary.lore(cargo, catalog));
                lore.addAll(overview.get(DataComponents.LORE, List.of()));
                setItemStack(bar + 4, overview.withLore(lore));
            }
        }

        private ItemStack stored(ItemRecord item) {
            boolean picked = stash.picked(item);
            if (catalog.hasUnknownContents(item)) {
                return icon(item, "内含未知物品，原件保留在仓库，暂时无法穿戴")
                        .with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, picked);
            }
            long price = stash.price(item);
            var stack = icon(item, (stash.selecting() ? "左键选择" : "左键取出") + " · 右键穿戴 · Shift 选择");
            var lore = new ArrayList<>(stack.get(DataComponents.LORE));
            for (String line : MarketPreview.condition(catalog, item)) lore.add(text(line));
            if (pricing != null) {
                lore.add(Component.text("交易行定价 · 按 ", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false)
                        .append(Component.keybind("key.swapOffhand")).append(Component.text("（交换副手）")));
            }
            lore.add(text(price > 0 ? "商人收购价 " + Trader.money(price) : "无法出售"));
            if (picked) lore.add(text("✔ 已选中"));
            return stack.withLore(lore).with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, picked);
        }

        // Give the otherwise identical paper controls distinct icons without touching other menus.
        private ItemStack control(String model, String label) {
            var stack = button(model, label);
            if (!plainCompact) return stack;
            String icon = switch (model) {
                case "info_tidy" -> "crafting_table";
                case "icon_sort", "icon_fill" -> "hopper";
                case "locked_secure" -> "black_stained_glass_pane";
                case "secure_used" -> "gray_stained_glass_pane";
                case "collection_unknown" -> "barrier";
                case "info_select" -> "name_tag";
                case "icon_sell" -> "sunflower";
                case "info_sell_confirm" -> "lime_dye";
                case "tab_weapon" -> "iron_pickaxe";
                case "tab_ammo" -> "flint";
                case "tab_attachment" -> "spyglass";
                default -> null;
            };
            return icon == null ? stack : stack.with(DataComponents.ITEM_MODEL, "minecraft:" + icon);
        }

        private void stashButtons(String exactValue) {
            boolean compact = slice.compact();
            setItemStack(slice.switchSlot(), ItemStack.builder(Material.CHEST).amount(compact ? 6 : 3)
                    .customName(Component.text(compact ? "切换为六行 · 标准" : "切换为三行 · 紧凑", NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false))
                    .lore(List.of(text("本次连接内记住选择"), text("保留多选 · 取消出售确认"))).build());
            if (compact) {
                setItemStack(StashPage.CATEGORIES, ItemStack.of(Material.COMPASS).withCustomName(text("分类 · " + LABELS[tab]))
                        .withLore(List.of(text("点击选择分类"), text("仓库 " + cargo.stashUsed() + "/" + cargo.stashLimit() + " 格"))));
            }
            setItemStack(bar + 1, control("icon_sort", "排序 · " + stash.label()).withLore(List.of(text("价值 → 品质 → 类别 → 最新"))));
            setItemStack(bar + 2, control("info_select", "多选 · " + (stash.selecting() ? "开" : "关") + " · 已选 " + stash.count())
                    .withLore(List.of(text("左键切换 · 右键清空已选"), text("Shift 点击也能选择")))
                    .with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, stash.selecting()));
            var offer = stash.armed();
            long total = offer == null ? stash.total() : offer.total();
            String quote = stash.count() == 0 ? "请先选择物品" : total > 0 ? "商人出价 " + Trader.money(total) : "所选物品中有无法出售的物品";
            setItemStack(bar + 3, control(offer == null ? "icon_sell" : "info_sell_confirm",
                    (offer == null ? "出售所选" : "再点一次确认出售") + " · " + stash.count() + " 件")
                    .withLore(List.of(text(quote), text("包含容器内全部物品"),
                            text(offer == null ? "需要点两次才会成交" : Math.round(StashActions.CONFIRM_TICKS / 20.0) + " 秒内不点则取消")))
                    .with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, offer != null));
            var instructions = new ArrayList<Component>();
            instructions.add(text("点击下方入库 · Shift 存同类"));
            if (trades != null) instructions.add(text("右键打开商人"));
            // A separate value line would push the last shortcut below a 180-high screen.
            setItemStack(bar + 4, button("icon_stash", "仓库总价值 " + exactValue).withLore(instructions));
        }

        private void mailboxButtons(Player player) {
            List<Component> lore = new ArrayList<>();
            if (view == View.MAIL) {
                setItemStack(bar + 3, control("icon_fill", "全部领取 · " + displayed.size() + " 件")
                        .withLore(List.of(text("从最早一件开始，整件放不下时停止"),
                                text("仓库 " + cargo.stashUsed() + "/" + cargo.stashLimit() + " 格"))));
                lore.add(text("点击刷新暂存箱"));
            } else {
                lore.add(text("左键打开暂存箱"));
                if (trades != null) lore.add(text("右键打开系统邮件"));
            }
            Profile profile = editor.apply(player);
            if (profile != null && !profile.claims.isEmpty()) {
                lore.add(text(claimHint(profile.claims, System.currentTimeMillis())));
            }
            setItemStack(bar + 5, getItemStack(bar + 5).withLore(lore));
        }

        private boolean matchesMail(List<ItemRecord> records, @Nullable Integer index) {
            if (records.size() != displayed.size()) return false;
            int first = index == null ? 0 : index;
            int end = index == null ? records.size() : first + 1;
            for (int i = first; i < end; i++) {
                if (records.get(i) != displayed.get(i) && !RECORD_SNAPSHOT.toJsonTree(records.get(i))
                        .equals(RECORD_SNAPSHOT.toJsonTree(displayed.get(i)))) return false;
            }
            return true;
        }

        private void claim(Player player, @Nullable Integer index) {
            Profile profile = editor.apply(player);
            if (profile == null || submit == null || cargo.inRaid() || !player.getUuid().equals(profile.uuid)) return;
            if (!displayed.equals(cargo.mailbox()) || !matchesMail(profile.mailbox, index)) {
                player.sendMessage("暂存箱已变化，请重新查看。");
                redraw(player);
                return;
            }
            if (displayed.isEmpty()) {
                player.sendMessage("暂存箱为空。");
                return;
            }
            Trade order = new Trade(profile, draft -> {
                var result = cargo.claimMailbox(draft, index);
                String reason = switch (result.stop()) {
                    case NONE -> "";
                    case FULL -> "仓库空间不足，未领取的物品仍在暂存箱。";
                    case INVALID -> "物品记录异常，无法移动，已保留在暂存箱。";
                };
                if (result.claimed() == 0) return new Trader.Result(false, reason);
                String message = "已领取 " + result.claimed() + " 件物品 · 暂存箱剩余 " + result.remaining() + " 件";
                return new Trader.Result(true, reason.isEmpty() ? message : message + " · " + reason);
            });
            if (!order.result().changed()) {
                player.sendMessage(order.result().message());
                return;
            }
            retired = true;
            submit.save(player, order, () -> {
                if (player.getOpenInventory() != this || editor.apply(player) != profile) return;
                Cargo updated = current.apply(player);
                if (updated != null && !updated.inRaid()) player.openInventory(new Panel(player, updated, view, tab, position));
            });
        }

        private void redraw(Player p) {
            p.openInventory(new Panel(p, cargo, view, tab, position, stash));
        }

        private void sell(Player p) {
            var owner = editor.apply(p);
            if (owner == null || submit == null || !owner.uuid.equals(p.getUuid())) {
                p.sendMessage("当前无法出售，请在大厅重新打开仓库。");
                return;
            }
            if (stash.count() == 0) {
                p.sendMessage("请先 Shift 点击选中要出售的物品。");
                return;
            }
            if (stash.armed() == null) {
                var quote = stash.arm(owner, displayed);
                if (quote == null) {
                    p.sendMessage("无法核对所选物品的报价，物品均已保留。");
                    return;
                }
                redraw(p);
                MinecraftServer.getSchedulerManager().buildTask(() -> {
                    if (stash.armed() != quote) return;
                    stash.cancel();
                    if (p.getOpenInventory() instanceof Panel panel && panel.stash == stash && !panel.retired
                            && current.apply(p) == cargo) panel.redraw(p);
                }).delay(TaskSchedule.tick(StashActions.CONFIRM_TICKS)).schedule();
                return;
            }
            Trade order;
            try {
                order = stash.confirm(owner, displayed);
            } catch (ArithmeticException invalid) {
                p.sendMessage("金额超出范围，操作已取消。");
                redraw(p);
                return;
            }
            if (order == null) {
                p.sendMessage("仓库或报价已变化，请重新确认。");
                redraw(p);
                return;
            }
            // Retire before submission. The success callback runs after Game replaces the lobby cargo.
            retired = true;
            submit.save(p, order, () -> {
                if (p.getOpenInventory() != this || editor.apply(p) != owner) return;
                var updated = current.apply(p);
                if (updated == null || updated.inRaid()) return;
                stash.mode(true);
                p.openInventory(new Panel(p, updated, view, tab, position, stash));
            });
        }

        @Override public void update(Player player) { syncWindow(this, player, revision); }

        @Override public void sendSlotRefresh(int slot, ItemStack item) {
            sendPacketToViewers(new SetSlotPacket(getWindowId(), revision, (short) slot, item));
        }

        private void drawSecure(SecurePage page) {
            // Collapse oversized saves to one icon per record, independent of the layout preference.
            boolean overflow = page.used() > 9;
            int cell = 0;
            for (int i = page.index() * page.size(); i < shownSecure.size() && cell < bar; i++) {
                ItemRecord item = shownSecure.get(i);
                entries.put(cell, i);
                if (cargo.secureToMailbox(item)) {
                    String label = (catalog.known(item.id) ? "异常物品 " : "未知物品 ")
                            + (item.id == null || item.id.isBlank() ? "（缺少编号）" : item.id);
                    setItemStack(cell++, control("collection_unknown", label).withLore(List.of(
                            text("原数量 " + item.amount), text(cargo.inRaid() ? "点击后于结算时移入暂存箱" : "点击整件移入暂存箱"))));
                } else {
                    setItemStack(cell++, icon(item, "点击取回 · 空间不足时只取能放下的部分"));
                }
                int cells = overflow ? 1 : catalog.secureCells(item);
                for (int j = 1; j < cells; j++) {
                    entries.put(cell, i);
                    setItemStack(cell++, control("secure_used", "占用 · 点击取回"));
                }
            }
            for (int i = Math.max(cell, cargo.secureLimit()); i < 9; i++) setItemStack(i, control("locked_secure", "未解锁"));
            if (page.index() > 0) setItemStack(bar, button("arrow_left", "上一页"));
            if (page.index() + 1 < page.pages()) setItemStack(bar + 8, button("arrow_right", "下一页"));
        }

        // No compact bag preview is registered in carried or entries. The window's lower
        // inventory already exposes every usable carry cell, including the hotbar.
        private void compactBag() {
            for (int i = 0; i < WORN.length; i++) {
                var item = cargo.at(Cargo.HEAD - i);
                int cell = 1 + i * 2;
                if (item == null) {
                    setItemStack(cell, ItemStack.of(Material.GRAY_STAINED_GLASS_PANE)
                            .withCustomName(text(WORN[i] + " · 未穿戴")));
                } else {
                    var preview = carriedIcon(cargo, item, WORN[i] + " · 已穿戴 · 仅展示");
                    var lore = new ArrayList<>(preview.get(DataComponents.LORE));
                    for (String line : MarketPreview.condition(catalog, item)) lore.add(text(line));
                    setItemStack(cell, preview.withLore(lore));
                }
            }
            capacityHint(10, Material.NAME_TAG, "快捷栏", occupied(0, 9), 7);
            capacityHint(12, Material.BUNDLE, "胸挂", occupied(9, 18), cargo.capacity(Cargo.RIG));
            capacityHint(14, Material.CHEST, "背包", occupied(18, Cargo.PACK), cargo.capacity(Cargo.PACK));
            capacityHint(16, Material.ENDER_CHEST, "安全箱", cargo.secureUsed(), cargo.secureLimit());
        }

        private int occupied(int start, int end) {
            int used = 0;
            for (int i = start; i < end; i++) if (cargo.at(i) != null) used++;
            return used;
        }

        private void capacityHint(int cell, Material icon, String label, int used, int limit) {
            setItemStack(cell, ItemStack.of(icon).withCustomName(text(label + " · " + used + "/" + limit + " 格"))
                    .withLore(List.of(text("仅展示 · 点击下方物资存入安全箱"))));
        }

        private void show(int cell, int slot) {
            carried.put(cell, slot);
            var stack = CargoMenu.this.cell(cargo, slot);
            if (slice.compact()) {
                // The compact layout only mirrors worn gear. Its hotbar is the real lower row.
                stack = stack.withLore(List.of(text("已穿戴 · " + WORN[Cargo.HEAD - slot]),
                        text(cargo.packed(slot) ? "点击连同内容一起入库" : "点击入库")));
            }
            setItemStack(cell, stack);
        }

        private boolean carrier(Player p, int index, int slot, boolean equip) {
            if (slot != Cargo.PACK && slot != Cargo.RIG) return false;
            var profile = editor.apply(p);
            if (profile == null || !profile.uuid.equals(p.getUuid()) || submit == null || carriers == null
                    || carry == null || !carriers.matches(profile, cargo, carry, index)) {
                p.sendMessage("容器或配装已变化，请重新打开仓库。");
                return true;
            }
            // Empty carriers with no replacement have no dependent cells to exchange.
            if (index >= 0 && cargo.at(slot) == null && !displayed.get(index).hasContents()) return false;
            if (index < 0 && !cargo.packed(slot)) return false;
            commit(p, profile, carriers.order(index, slot, equip), index, false);
            return true;
        }

        private boolean withdrawStack(Player p, int index) {
            var source = stacks.get(index);
            var shown = displayed.get(index);
            if (source == null && !cargo.canSplitStash(shown)) return false;
            var profile = editor.apply(p);
            // The same equipment snapshot guards the destination cells as for carrier edits.
            if (source == null || profile == null || !profile.uuid.equals(p.getUuid()) || submit == null
                    || carriers == null || carry == null || !carriers.matches(profile, cargo, carry, -1)
                    || !source.matches(shown, profile.stash.get(index))) {
                p.sendMessage("仓库或随身物资已变化，请重新打开仓库。");
                return true;
            }
            var order = new Trade(profile, draft -> {
                int moved = cargo.withdrawStack(draft, index);
                if (moved == 0) return new Trader.Result(false, "携行空间不足，物资仍在仓库。");
                int left = shown.amount - moved;
                return new Trader.Result(true, "已取出 " + moved + " 件" + (left == 0 ? "。" : "，原叠剩余 " + left + " 件。"));
            });
            commit(p, profile, order, index, true);
            return true;
        }

        private void commit(Player p, Profile profile, Trade order, int index, boolean stack) {
            if (!order.result().changed()) {
                p.sendMessage(order.result().message());
                return;
            }
            retired = true;
            if (stash != null) stash.cancel();
            submit.save(p, order, () -> {
                if (p.getOpenInventory() != this || editor.apply(p) != profile) return;
                var updated = current.apply(p);
                if (updated == null || updated.inRaid()) return;
                if (stash != null) {
                    var records = updated.stash();
                    int removed = stack && records.size() == displayed.size() ? -1 : index;
                    stash.rebind(displayed, records, removed);
                }
                p.openInventory(new Panel(p, updated, view, tab, position, stash));
            });
        }

        private void reorder(Player p, int slot, boolean matching) {
            if (carry == null) return;
            retired = true;
            if (stash != null) stash.cancel();
            if (!carry.matches(cargo)) {
                p.sendMessage("随身物资已变化，请重新选择。");
            } else if (slot == TIDY) {
                int freed = cargo.tidy();
                if (freed < 0) p.sendMessage("无法整理，物资已保留在原位。");
                else {
                    if (!carry.matches(cargo)) changed(p, cargo, true);
                    p.sendMessage("已整理胸挂与背包" + (freed == 0 ? "。" : "，合并后空出 " + freed + " 格。"));
                }
            } else {
                var result = cargo.depositCarry(slot, matching);
                if (result.moved() > 0) {
                    changed(p, cargo, true);
                    p.sendMessage("已入库 " + result.moved() + " 件" + (result.remaining() == 0 ? "。"
                            : "，仓库空间不足，剩余 " + result.remaining() + " 件仍在原位。"));
                } else p.sendMessage(result.remaining() == 0 ? "物品记录异常，无法入库。" : "仓库空间不足，物资仍在原位。");
            }
            if (stash != null) stash.changed(cargo.stash());
            redraw(p);
        }

        void click(Player p, Click click, boolean bottom) {
            if (retired || click instanceof Click.HotbarSwap) return;
            if (stash != null && !displayed.equals(cargo.stash())) {
                stash.changed(cargo.stash());
                redraw(p);
                return;
            }
            int slot = click.slot();
            if (view == View.BAG && slice.compact()) {
                if (!bottom && slot != bar && slot != bar + 4 && slot != bar + 6) return;
                if (bottom) {
                    if (slot < 0 || slot >= Cargo.PACK || !cargo.unlocked(slot)) return;
                    // A carry cell may have changed between the packet and this tick.
                    if (carry == null || !carry.matches(cargo)) {
                        redraw(p);
                        return;
                    }
                }
            }
            if (categories) {
                // A picker never exposes storage or carry actions, even on the lower half.
                if (bottom || !(click instanceof Click.Left || click instanceof Click.Right)) return;
                if (slot >= 0 && slot < TABS.length) p.openInventory(new Panel(p, cargo, view, slot, 0, stash));
                else if (slot == StashPage.CATEGORIES) redraw(p);
                return;
            }
            if (click instanceof Click.OffhandSwap) {
                if (bottom || stash == null || pricing == null || !entries.containsKey(slot)) return;
                int index = entries.get(slot);
                var source = listings.get(index);
                if (source == null || !source.matches(editor.apply(p), displayed.get(index))) {
                    p.sendMessage("仓库物品已变化，请重新打开仓库。");
                    return;
                }
                boolean wasArmed = stash.armed() != null;
                stash.cancel();
                pricing.open(p, source, returnToStash(p, tab, position, stash));
                // A rejected listing leaves this window open, including the old sale label.
                if (wasArmed && p.getOpenInventory() == this && current.apply(p) == cargo) redraw(p);
                return;
            }
            boolean shift = click instanceof Click.LeftShift || click instanceof Click.RightShift;
            if (bottom) {
                slot = paper(slot);
                if (slot < 0) return;
            } else {
                if (stash != null && entries.containsKey(slot) && (shift || stash.selecting() && click instanceof Click.Left)) {
                    stash.toggle(displayed.get(entries.get(slot)));
                    redraw(p);
                    return;
                }
                if (stash != null && shift && carried.containsKey(slot)) {
                    int from = carried.get(slot);
                    if (from < Cargo.PACK && cargo.at(from) != null) reorder(p, from, true);
                    return;
                }
                if (!(click instanceof Click.Left || click instanceof Click.Right)) return;
                if (stash != null && slot == slice.switchSlot()) {
                    stash.cancel();
                    slice.toggle(p);
                    redraw(p);
                    return;
                }
                if (stash != null && slice.compact() && slot == StashPage.CATEGORIES) {
                    stash.cancel();
                    p.openInventory(new Panel(p, cargo, view, tab, position, stash, true));
                    return;
                }
                if (slot == bar && slice.page() == 0 && (view == View.STASH || view == View.BAG)) {
                    reorder(p, TIDY, false);
                    return;
                }
                if (view == View.MAIL && (slot == bar + 3 || entries.containsKey(slot))) {
                    claim(p, entries.get(slot));
                    return;
                }
                if (stash != null) {
                    if (slot == bar + 1) {
                        stash.cycle();
                        p.openInventory(new Panel(p, cargo, view, tab, 0, stash));
                        return;
                    }
                    if (slot == bar + 2) { stash.mode(click instanceof Click.Right); redraw(p); return; }
                    if (slot == bar + 3) { sell(p); return; }
                    if (trades != null && click instanceof Click.Right && (slot == bar + 4 || slot == bar + 5)) {
                        trades.command(p, slot == bar + 4 ? "trader" : "mail");
                        return;
                    }
                }
                if (slot == bar + 4) { open(p, View.STASH); return; }
                if (slot == bar + 5 && !cargo.inRaid()) { open(p, View.MAIL); return; }
                if (slot == bar + 7 && !cargo.inRaid()) { capacity(p); return; }
                if (slot == bar + 6) { open(p, View.SECURE); return; }
                if (view == View.STASH && !slice.compact() && slot >= 0 && slot < 9) {
                    p.openInventory(new Panel(p, cargo, view, slot, 0, stash));
                    return;
                }
                if ((slot == bar || slot == bar + 8) && !getItemStack(slot).isAir()) {
                    int step = slot == bar ? -1 : 1;
                    int next = view == View.SECURE ? position + step : slice.first() + step * slice.size();
                    p.openInventory(new Panel(p, cargo, view, tab, next, stash));
                    return;
                }
            }
            boolean success;
            if (!bottom && entries.containsKey(slot)) {
                int index = entries.get(slot);
                if (stash != null && withdrawStack(p, index)) return;
                if (stash != null && carriers != null && carrier(p, index, carriers.slot(index, displayed.get(index)), click instanceof Click.Right)) return;
                success = switch (view) {
                    case STASH -> cargo.withdraw(index, click instanceof Click.Right);
                    case SECURE -> cargo.unprotect(index, shownSecure.get(index));
                    default -> false;
                };
            } else {
                int from = bottom ? slot : carried.getOrDefault(slot, -1);
                if (from < 0 || cargo.at(from) == null) return;
                if (carriers != null && carrier(p, -1, from, false)) return;
                if (stash != null && from < Cargo.PACK) {
                    reorder(p, from, shift);
                    return;
                }
                success = view == View.SECURE || view == View.BAG && cargo.inRaid() ? cargo.protect(from) : cargo.deposit(from);
            }
            if (!success && view == View.SECURE) {
                p.sendMessage(!bottom ? "携行空间不足，物品仍在安全箱中。"
                        : cargo.secureUsed() > cargo.secureLimit() ? "安全箱已超出容量，请先取出物品。" : "安全箱空间不足或无法存入此物品。");
                return;
            }
            changed(p, cargo, success);
            if (success) {
                if (stash != null) stash.changed(cargo.stash());
                redraw(p);
            }
        }
    }
}
