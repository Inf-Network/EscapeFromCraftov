package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.PersonalMenu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.inventory.click.Click;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import net.minestom.server.tag.Tag;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** A private chest preview. Only the raid's take callback can grant a real item. */
public final class CrateMenu {
    enum Pickup { CARRY, SECURE, ALL }
    @FunctionalInterface interface Transfer { void select(int index, Pickup mode); }
    @FunctionalInterface interface NumberKey { void select(int slot, int key, boolean bottom); }
    // Same per-connection counter as WindowRevisions. This package also advances it on
    // in-place reveals: a key pressed on a hidden cell must never select its later contents.
    private static final Tag<int[]> NEXT_REVISION = Tag.Transient("craftov:window_revisions");
    private static final int PAGE_SIZE = 45;
    private static final int PREVIOUS = 45, NEXT = 53;
    private static final InventoryType[] CHESTS = {
            InventoryType.CHEST_1_ROW, InventoryType.CHEST_2_ROW, InventoryType.CHEST_3_ROW,
            InventoryType.CHEST_4_ROW, InventoryType.CHEST_5_ROW, InventoryType.CHEST_6_ROW
    };

    private final LootCatalog catalog;
    private boolean installed;

    public CrateMenu(LootCatalog catalog) {
        this.catalog = catalog;
    }

    public void install() {
        if (installed) return;
        installed = true;
        var events = MinecraftServer.getGlobalEventHandler();
        // WindowListener routes every nonzero window id to the current inventory. Discard
        // delayed clicks from a previous view before they can select a different record.
        events.addListener(PlayerPacketEvent.class, event -> {
            Player player = event.getPlayer();
            if (!(event.getPacket() instanceof ClientClickWindowPacket packet)
                    || !(player.getOpenInventory() instanceof Page page) || page.owner != this) return;
            if (packet.windowId() != page.getWindowId() || packet.stateId() != page.revision) {
                event.setCancelled(true);
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                    if (player.isOnline() && player.getOpenInventory() == page) page.update(player);
                });
            }
        });
        events.addListener(InventoryPreClickEvent.class, event -> {
            Player player = event.getPlayer();
            if (!(player.getOpenInventory() instanceof Page page) || page.owner != this) return;
            // Even clicks in the player's bottom inventory can move stacks across the boundary.
            // Cancelling here also lets Minestom resync both inventories and the predicted cursor.
            event.setCancelled(true);
            Click click = event.getClick();
            if (click instanceof Click.HotbarSwap swap) {
                var clicked = page.snapshot;
                int key = swap.hotbarSlot(), slot = swap.slot();
                boolean bottom = event.getInventory() == player.getInventory();
                if (clicked.keys == null || key < 0 || key > 8 || key == Cargo.KNIFE || key == Cargo.TERMINAL
                        || slot < 0 || !player.getInventory().getCursorItem().isAir()) return;
                if (bottom) {
                    if (slot >= Cargo.PACK) return;
                } else if (event.getInventory() != page || slot >= page.getSize() || page.navigation(slot)
                        || slot == page.allSlot() || page.offset + slot >= clicked.visible || page.getItemStack(slot).isAir()) return;
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                    if (player.isOnline() && player.getOpenInventory() == page && page.snapshot == clicked
                            && player.getInventory().getCursorItem().isAir() && clicked.accessible.getAsBoolean()) {
                        clicked.keys.select(bottom ? slot : page.offset + slot, key, bottom);
                    }
                });
                return;
            }
            if (event.getInventory() == player.getInventory() && click instanceof Click.LeftShift) {
                var clicked = page.snapshot;
                int from = click.slot();
                if (clicked.deposit == null || from < 0 || from >= Cargo.PACK
                        || !player.getInventory().getCursorItem().isAir()) return;
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                    if (player.isOnline() && player.getOpenInventory() == page && page.snapshot == clicked
                            && player.getInventory().getCursorItem().isAir() && clicked.accessible.getAsBoolean()) {
                        clicked.deposit.accept(from);
                    }
                });
                return;
            }
            boolean secure = click instanceof Click.LeftShift && page.snapshot.view != null;
            if (event.getInventory() != page || !(secure || click instanceof Click.Left || click instanceof Click.Right)
                    || !player.getInventory().getCursorItem().isAir()) return;
            int slot = click.slot();
            if (slot < 0 || slot >= page.getSize() || page.getItemStack(slot).isAir()) return;
            if (page.snapshot.take == null && !page.navigation(slot)) return;
            // A reveal can redraw the same window before this click runs. The queued
            // action may only use the exact cells that were selectable at receipt.
            var clicked = page.snapshot;
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                if (page.snapshot == clicked) page.select(player, slot, secure);
            });
        });
    }

    public boolean show(Player p, String title, List<ItemRecord> records, IntConsumer take) {
        return show(p, title, records, null, () -> true, take);
    }

    public void preview(Player p, String title, List<ItemRecord> records) {
        show(p, title, records, null, () -> true, null);
    }

    boolean show(Player p, String title, List<ItemRecord> records, @Nullable Entity source,
                 BooleanSupplier accessible, @Nullable IntConsumer take) {
        // Render now, including the later pages. ItemRecord and the source list are mutable.
        ItemStack[] items = records.stream().map(record -> icon(record, take != null, false)).toArray(ItemStack[]::new);
        var page = new Page(p, new Snapshot(title, items, source, accessible, take == null ? null : (i, mode) -> take.accept(i), items.length, null, null, null), 0);
        return p.openInventory(page) && p.getOpenInventory() == page;
    }

    boolean viewing(Player player, Entity source) {
        return player.getOpenInventory() instanceof Page page && page.owner == this && page.snapshot.source == source;
    }

    boolean loot(Player player, String title, Crate.View view, Entity source, BooleanSupplier accessible,
                 Transfer take, boolean reveal, @Nullable IntConsumer deposit) {
        return loot(player, title, view, source, accessible, take, reveal, deposit, null);
    }

    boolean loot(Player player, String title, Crate.View view, Entity source, BooleanSupplier accessible,
                 Transfer take, boolean reveal, @Nullable IntConsumer deposit, @Nullable NumberKey keys) {
        int visible = view.items().size();
        var items = new ItemStack[visible + view.hidden()];
        for (int i = 0; i < visible; i++) items[i] = icon(view.items().get(i), true, true);
        if (view.hidden() > 0) {
            items[visible] = action(Material.CLOCK, "search_active", "搜索中…保持窗口打开");
            Arrays.fill(items, visible + 1, items.length, action(Material.GRAY_STAINED_GLASS_PANE, "search_hidden", "未搜索"));
        }
        var next = new Snapshot(title, items, source, accessible, take, visible, view, deposit, keys);
        if (reveal && player.getOpenInventory() instanceof Page page && page.owner == this
                && page.snapshot.source == source && page.snapshot.items.length == items.length
                && page.snapshot.view != null && !page.snapshot.view.stale()) {
            // A newly visible slot does not change the indices. Keep the pointer and page
            // steady. A removal or transfer always creates a new window instead.
            page.draw(player, next);
            // Reveals on another page may leave all visible icons unchanged. Still send the
            // current state so a client never needs a rejected click to learn it.
            if (next.paged()) page.update(player);
            return true;
        }
        var page = new Page(player, next, 0);
        return player.openInventory(page) && player.getOpenInventory() == page;
    }

    private static ItemStack action(Material material, String model, String text) {
        return ItemStack.of(material).with(DataComponents.ITEM_MODEL, "craftov:ui/" + model)
                .withCustomName(label(text, NamedTextColor.GOLD));
    }

    void recheck(Player p, Entity source) {
        if (p.getOpenInventory() instanceof Page page && page.owner == this && page.snapshot.source == source
                && !page.snapshot.accessible.getAsBoolean()) p.closeInventory();
    }

    public void close(Player p) {
        if (p.getOpenInventory() instanceof Page page && page.owner == this) p.closeInventory();
    }

    private ItemStack icon(@Nullable ItemRecord record, boolean canTake, boolean secure) {
        if (record == null || record.id == null || record.amount <= 0) return ItemStack.AIR;
        String id = record.id;
        int limit = Math.clamp(catalog.stack(id), 1, 99);
        Component info = label(String.format(Locale.ROOT, "数量 %d  ·  单价 ◈%,d", record.amount, record.isTest() ? 0 : catalog.value(id)),
                NamedTextColor.GOLD);
        var lore = new java.util.ArrayList<Component>(3);
        lore.add(info);
        if (canTake) lore.add(label("点击取走", NamedTextColor.GRAY));
        if (secure) lore.add(label("Shift + 左键 · 直接存入安全箱", NamedTextColor.AQUA));
        if (secure) lore.add(label("数字键 · 放入对应快捷栏或换位", NamedTextColor.GRAY));
        return ItemStack.builder(Material.PAPER)
                .set(DataComponents.ITEM_MODEL, catalog.model(id))
                .maxStackSize(limit).amount(Math.min(record.amount, limit))
                .customName(label((record.isTest() ? "[试用] " : "") + catalog.name(id), NamedTextColor.WHITE))
                .lore(lore)
                .build();
    }

    private static Component label(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private record Snapshot(String title, ItemStack[] items, @Nullable Entity source, BooleanSupplier accessible,
                            @Nullable Transfer take, int visible, @Nullable Crate.View view, @Nullable IntConsumer deposit,
                            @Nullable NumberKey keys) {
        int cells() { return items.length + (view == null ? 0 : 1); }
        boolean paged() { return cells() > 54; }
    }

    private final class Page extends PersonalMenu {
        private final CrateMenu owner = CrateMenu.this;
        private Snapshot snapshot;
        private final int offset;
        private final int readyRevision;
        private int revision;

        Page(Player player, Snapshot snapshot, int offset) {
            super(CHESTS[Math.clamp((snapshot.cells() - 1) / 9, 0, 5)], label(snapshot.title, NamedTextColor.GOLD));
            this.offset = offset;
            // Reserve the first version for the completed page, including zero on first use.
            readyRevision = issue(player);
            draw(player, snapshot);
        }

        private int issue(Player player) {
            var next = player.getTag(NEXT_REVISION);
            if (next == null) {
                next = new int[128];
                player.setTag(NEXT_REVISION, next);
            }
            int id = getWindowId();
            int state = next[id];
            next[id] = state == 32767 ? 1 : state + 1;
            return state;
        }

        @Override public void update(Player player) {
            var items = new ArrayList<>(List.of(getItemStacks()));
            var inventory = player.getInventory();
            for (int i = 0; i < 36; i++) items.add(inventory.getItemStack((i + 9) % 36));
            player.sendPacket(new WindowItemsPacket(getWindowId(), revision, items, inventory.getCursorItem()));
        }

        @Override public void sendSlotRefresh(int slot, ItemStack item) {
            sendPacketToViewers(new SetSlotPacket(getWindowId(), revision, (short) slot, item));
        }

        private int allSlot() { return snapshot.paged() ? 49 : getSize() - 1; }

        private void draw(Player player, Snapshot snapshot) {
            revision = snapshot.view != null && snapshot.view.hidden() > 0 ? issue(player) : readyRevision;
            this.snapshot = snapshot;
            int count = snapshot.paged() ? PAGE_SIZE : getSize();
            for (int slot = 0; slot < count && offset + slot < snapshot.items.length; slot++) {
                setItemStack(slot, snapshot.items[offset + slot]);
            }
            if (snapshot.view != null) {
                var all = action(Material.HOPPER, "info_take_all", "全部拾取 · 仅已发现的物资");
                if (snapshot.deposit != null) all = all.withLore(List.of(
                        label("Shift + 左键点击下方物资，可将本局新物资放入共享箱。", NamedTextColor.AQUA)));
                setItemStack(allSlot(), all);
            }
            if (snapshot.paged()) {
                if (offset > 0) setItemStack(PREVIOUS, arrow("上一页"));
                if (offset + PAGE_SIZE < snapshot.items.length) setItemStack(NEXT, arrow("下一页"));
            }
        }

        private ItemStack arrow(String text) {
            return ItemStack.of(Material.ARROW).withCustomName(label(text, NamedTextColor.GOLD));
        }

        private boolean navigation(int slot) {
            return snapshot.paged() && (slot == PREVIOUS || slot == NEXT);
        }

        void select(Player player, int slot, boolean secure) {
            // A close, another page or a fresh show() invalidates all outstanding clicks.
            if (!player.isOnline() || player.getOpenInventory() != this || getItemStack(slot).isAir()) return;
            if (!snapshot.accessible.getAsBoolean()) {
                player.closeInventory();
                return;
            }
            if (secure && (navigation(slot) || slot == allSlot())) return;
            if (navigation(slot)) {
                player.openInventory(new Page(player, snapshot, offset + (slot == NEXT ? PAGE_SIZE : -PAGE_SIZE)));
                return;
            }
            if (snapshot.take == null) return;
            if (snapshot.view != null && slot == allSlot()) {
                setItemStack(slot, ItemStack.AIR);
                snapshot.take.select(0, Pickup.ALL);
                return;
            }
            int index = offset + slot;
            if (index >= snapshot.visible) return;
            // Consume the selection before invoking user code, even if it reopens the menu.
            snapshot.items[index] = ItemStack.AIR;
            setItemStack(slot, ItemStack.AIR);
            snapshot.take.select(index, secure ? Pickup.SECURE : Pickup.CARRY);
        }
    }
}
