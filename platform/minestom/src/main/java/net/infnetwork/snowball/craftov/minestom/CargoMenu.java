package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.item.ItemDropEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.event.player.PlayerSwapItemEvent;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.inventory.click.Click;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.item.component.Equippable;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.client.play.ClientCloseWindowPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.UncheckedIOException;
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
    private static final int[] GEAR = {15, 24, 33, 42};
    private static final int[] KEYS = {16, 17, 25, 26, 34, 35, 43, 44};
    private static final String[] TABS = {"all", "weapon", "ammo", "armor", "carry", "medical", "loot", "key", "attachment"};
    private static final String[] LABELS = {"全部", "主装备", "弹药", "防具", "携行", "医疗", "物资 · 收藏", "钥匙 · 特殊", "配件 · 投掷物"};
    private final LootCatalog catalog;
    private final Function<Player, @Nullable Cargo> current;
    private final BiConsumer<Player, Cargo> save;
    private final Predicate<Player> hasPack;
    private Consumer<Player> appearance = ignored -> {};

    void appearance(Consumer<Player> open) { appearance = open; }
    private final Map<Player, Integer> selected = new HashMap<>();
    private final Map<String, String> backgrounds = new HashMap<>();
    private @Nullable TradeMenu trades;
    private @Nullable HideoutMenu hideout;

    CargoMenu(LootCatalog catalog, Function<Player, @Nullable Cargo> current, BiConsumer<Player, Cargo> save,
              Predicate<Player> hasPack) {
        this.catalog = catalog;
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
        events.addListener(PlayerPacketEvent.class, event -> {
            Player p = event.getPlayer();
            var open = p.getOpenInventory();
            if (event.getPacket() instanceof ClientClickWindowPacket packet
                    && packet.windowId() != (open == null ? 0 : open.getWindowId())) event.setCancelled(true);
            if (event.getPacket() instanceof ClientCloseWindowPacket) Server.next(() -> selected.remove(p));
        });
        events.addListener(InventoryPreClickEvent.class, event -> {
            Player player = event.getPlayer();
            var open = player.getOpenInventory();
            // The search menu has its own guarded click handler, including its lower half.
            if (open != null && !(open instanceof Panel)) return;
            event.setCancelled(true);
            Click click = event.getClick();
            if (!(click instanceof Click.Left || click instanceof Click.Right || click instanceof Click.LeftShift
                    || click instanceof Click.RightShift || click instanceof Click.HotbarSwap)) return;
            boolean bottom = event.getInventory() == player.getInventory();
            Server.next(() -> {
                Cargo cargo = current.apply(player);
                if (cargo == null || open != player.getOpenInventory() || !player.getInventory().getCursorItem().isAir()) return;
                if (open instanceof Panel panel && panel.cargo == cargo) panel.click(player, click, bottom);
                else if (open == null && bottom) inventory(player, cargo, click);
            });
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

    private void inventory(Player p, Cargo cargo, Click click) {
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
            changed(p, cargo, cargo.deposit(slot));
        } else if (previous != null) {
            if (previous != slot) changed(p, cargo, cargo.move(previous, slot));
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
        for (int slot = 0; slot <= Cargo.HEAD; slot++) {
            int actual = slot < 36 ? slot : HELMET_SLOT + Cargo.HEAD - slot;
            inv.setItemStack(actual, cell(cargo, slot));
        }
        inv.setItemStack(OFFHAND_SLOT, ItemStack.AIR);
    }

    private ItemStack cell(Cargo c, int slot) {
        if (slot == Cargo.KNIFE) return ItemStack.of(Material.PAPER)
                .with(DataComponents.ITEM_MODEL, c.look().model()).withCustomName(text(c.look().title()))
                .withLore(List.of(text("档案外观 · 固定格位")));
        if (slot == Cargo.TERMINAL) return button("terminal", "战术终端 · 右键打开");
        if (!c.unlocked(slot)) return slot < 18 ? button("locked_rig", "胸挂未解锁") : button("locked_pack", "背包未解锁");
        ItemRecord item = c.at(slot);
        if (item == null) return ItemStack.AIR;
        ItemStack stack = icon(item, c.inRaid() ? "物品栏内点击移位 · 行动背包内点击存入安全箱" : "点击移位 · Shift 点击入库");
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

    private ItemStack icon(ItemRecord item, String action) {
        int max = catalog.stack(item.id);
        String name = (item.isTest() ? "[试用] " : "") + catalog.name(item.id);
        if (item.hasContents()) name += " · 内含 " + item.contents.size() + " 组";
        return ItemStack.builder(Material.PAPER).maxStackSize(max).amount(Math.clamp(item.amount, 1, max))
                .set(DataComponents.ITEM_MODEL, catalog.model(item.id)).customName(text(name))
                .lore(List.of(text("数量 " + item.amount + "  ·  单价 ◈" + (item.isTest() || item.isKit() ? 0 : catalog.value(item.id))), text(action))).build();
    }

    private Component title(Player p, Cargo c, View view, int tab) {
        return switch (view) {
            case STASH -> {
                Component title = text("仓库 " + c.stashUsed() + "/" + c.stashLimit());
                yield background(p, "stash_" + tab, title);
            }
            case MAIL -> text("暂存箱 · 点击入库");
            case SECURE -> {
                int used = c.secureUsed();
                yield text("安全箱 " + used + "/" + c.secureLimit() + (used > c.secureLimit() ? " · 已超容量，请先取出" : ""));
            }
            case BAG -> text("行动背包 " + c.used() + "/" + c.capacity());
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
        var rows = new ArrayList<>(List.of(window.getItemStacks()));
        var inventory = player.getInventory();
        for (int i = 0; i < 36; i++) rows.add(inventory.getItemStack((i + 9) % 36));
        player.sendPacket(new WindowItemsPacket(window.getWindowId(), 0, rows, inventory.getCursorItem()));
    }

    private final class Panel extends Inventory {
        private final Cargo cargo;
        private final View view;
        private final int tab;
        private final int page;
        private final Map<Integer, Integer> entries = new HashMap<>();
        private final Map<Integer, Integer> carried = new HashMap<>();
        private final List<ItemRecord> shownSecure;

        Panel(Player p, Cargo cargo, View view, int tab, int requested) {
            super(InventoryType.CHEST_6_ROW, CargoMenu.this.title(p, cargo, view, tab));
            this.cargo = cargo;
            this.view = view;
            this.tab = tab;
            shownSecure = view == View.SECURE ? cargo.secure() : List.of();
            if (view == View.STASH || view == View.MAIL) {
                var records = view == View.STASH ? cargo.stash() : cargo.mailbox();
                List<Integer> filtered = new ArrayList<>();
                for (int i = 0; i < records.size(); i++) {
                    if (tab == 0 || tab(records.get(i)) == tab) filtered.add(i);
                }
                int pages = Math.max(1, Math.ceilDiv(filtered.size(), 24));
                page = Math.clamp(requested, 0, pages - 1);
                if (view == View.STASH) {
                    for (int i = 0; i < TABS.length; i++) setItemStack(i, button("tab_" + TABS[i], LABELS[i]));
                }
                for (int i = 0; i < 24 && page * 24 + i < filtered.size(); i++) {
                    int index = filtered.get(page * 24 + i);
                    int cell = 9 + i / 6 * 9 + i % 6;
                    entries.put(cell, index);
                    setItemStack(cell, icon(records.get(index), view == View.MAIL ? "点击入库" : "左键取出 · 右键穿戴"));
                }
                if (page > 0) setItemStack(45, button("arrow_left", "上一页"));
                if (page + 1 < pages) setItemStack(53, button("arrow_right", "下一页"));
                for (int i = 0; i < GEAR.length; i++) show(GEAR[i], Cargo.HEAD - i);
                for (int i = 0; i < KEYS.length; i++) show(KEYS[i], i);
            } else {
                if (view == View.BAG) {
                    page = 0;
                    for (int i = 0; i <= Cargo.HEAD; i++) show(i, i);
                } else page = drawSecure(requested);
            }
            if (view == View.STASH && trades != null) {
                setItemStack(46, button("icon_trader", "商人 · 军需处"));
                setItemStack(47, button("icon_mail", "系统邮件"));
            }
            setItemStack(49, button("icon_stash", cargo.inRaid() ? "行动背包" : "仓库 · 点击下方物资入库"));
            if (!cargo.inRaid()) setItemStack(50, button("icon_mail", "暂存箱 · " + cargo.mailbox().size()));
            if (!cargo.inRaid()) setItemStack(52, button("icon_upgrade", "仓库与安全箱扩容 · 查看价格"));
            setItemStack(51, button("icon_secure", "安全箱 · 点击下方物资存入"));
        }

        @Override public void update(Player player) { syncWindow(this, player); }

        private int drawSecure(int requested) {
            // Paper compacts legacy overflows to one icon per record. Page unusually long saves too.
            boolean compact = cargo.secureUsed() > 9;
            int last = Math.max(0, (shownSecure.size() - 1) / 45);
            int current = Math.clamp(requested, 0, last);
            int cell = 0;
            for (int i = current * 45; i < shownSecure.size() && cell < 45; i++) {
                ItemRecord item = shownSecure.get(i);
                entries.put(cell, i);
                if (cargo.secureToMailbox(item)) {
                    String label = (catalog.known(item.id) ? "异常物品 " : "未知物品 ")
                            + (item.id == null || item.id.isBlank() ? "（缺少编号）" : item.id);
                    setItemStack(cell++, button("collection_unknown", label).withLore(List.of(
                            text("原数量 " + item.amount), text(cargo.inRaid() ? "点击后于结算时移入暂存箱" : "点击整件移入暂存箱"))));
                } else {
                    setItemStack(cell++, icon(item, "点击取回 · 空间不足时只取能放下的部分"));
                }
                int cells = compact ? 1 : catalog.secureCells(item);
                for (int j = 1; j < cells; j++) {
                    entries.put(cell, i);
                    setItemStack(cell++, button("secure_used", "占用 · 点击取回"));
                }
            }
            for (int i = Math.max(cell, cargo.secureLimit()); i < 9; i++) setItemStack(i, button("locked_secure", "未解锁"));
            if (current > 0) setItemStack(45, button("arrow_left", "上一页"));
            if (current < last) setItemStack(53, button("arrow_right", "下一页"));
            return current;
        }

        private void show(int cell, int slot) {
            carried.put(cell, slot);
            setItemStack(cell, CargoMenu.this.cell(cargo, slot));
        }

        void click(Player p, Click click, boolean bottom) {
            if (click instanceof Click.HotbarSwap) return;
            int slot = click.slot();
            if (bottom) {
                slot = paper(slot);
                if (slot < 0) return;
            } else {
                if (!(click instanceof Click.Left || click instanceof Click.Right)) return;
                if (view == View.STASH && trades != null && (slot == 46 || slot == 47)) {
                    trades.command(p, slot == 46 ? "trader" : "mail");
                    return;
                }
                if (slot == 49) { open(p, View.STASH); return; }
                if (slot == 50 && !cargo.inRaid()) { open(p, View.MAIL); return; }
                if (slot == 52 && !cargo.inRaid()) { capacity(p); return; }
                if (slot == 51) { open(p, View.SECURE); return; }
                if (view == View.STASH && slot >= 0 && slot < 9) {
                    p.openInventory(new Panel(p, cargo, view, slot, 0));
                    return;
                }
                if ((slot == 45 || slot == 53) && !getItemStack(slot).isAir()) {
                    p.openInventory(new Panel(p, cargo, view, tab, page + (slot == 45 ? -1 : 1)));
                    return;
                }
            }
            boolean success;
            if (!bottom && entries.containsKey(slot)) {
                int index = entries.get(slot);
                success = switch (view) {
                    case STASH -> cargo.withdraw(index, click instanceof Click.Right);
                    case MAIL -> cargo.claim(index);
                    case SECURE -> cargo.unprotect(index, shownSecure.get(index));
                    default -> false;
                };
            } else {
                int from = bottom ? slot : carried.getOrDefault(slot, -1);
                if (from < 0 || cargo.at(from) == null) return;
                success = view == View.SECURE || view == View.BAG && cargo.inRaid() ? cargo.protect(from) : cargo.deposit(from);
            }
            if (!success && view == View.SECURE) {
                p.sendMessage(!bottom ? "携行空间不足，物品仍在安全箱中。"
                        : cargo.secureUsed() > cargo.secureLimit() ? "安全箱已超出容量，请先取出物品。" : "安全箱空间不足或无法存入此物品。");
                return;
            }
            changed(p, cargo, success);
            if (success) p.openInventory(new Panel(p, cargo, view, tab, page));
        }
    }
}
