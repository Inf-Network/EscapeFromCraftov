package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.PersonalMenu;
import net.infnetwork.snowball.craftov.minestom.StashPage;
import net.infnetwork.snowball.craftov.minestom.WindowRevisions;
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
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** A private chest preview. Only the raid's take callback can grant a real item. */
public final class CrateMenu {
    enum Pickup { CARRY, SECURE, ALL }
    @FunctionalInterface interface Transfer { void select(int index, Pickup mode); }
    @FunctionalInterface interface NumberKey { void select(int slot, int key, boolean bottom); }
    record CursorActions(CrateCursor cursor, CrateCursor.@Nullable Choice resume,
                         Consumer<CrateCursor.Placement> complete) {}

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
            // Never pass a staged drag to Minestom. Its preprocessor owns a connection-wide
            // cache and its resync would clear the client-only cursor between packets.
            boolean quick = packet.clickType() == ClientClickWindowPacket.ClickType.QUICK_CRAFT;
            int revision = page.revision;
            boolean current = packet.windowId() == page.getWindowId() && packet.stateId() == revision;
            if (current && !quick) return;
            event.setCancelled(true);
            var selected = page.choice;
            int button = packet.button(), slot = packet.slot();
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                if (!player.isOnline() || player.getOpenInventory() != page) return;
                if (current && page.revision == revision && page.choice == selected
                        && player.getInventory().getCursorItem().isAir() && page.snapshot.accessible.getAsBoolean()) {
                    page.quickCraft(player, button, slot);
                } else {
                    page.drag = null;
                    page.update(player);
                }
            });
        });
        events.addListener(InventoryPreClickEvent.class, event -> {
            Player player = event.getPlayer();
            if (!(player.getOpenInventory() instanceof Page page) || page.owner != this) return;
            // Even clicks in the player's bottom inventory can move stacks across the boundary.
            // Cancelling here also lets Minestom resync both inventories and the predicted cursor.
            event.setCancelled(true);
            if (!player.getInventory().getCursorItem().isAir()) return;
            boolean bottom = event.getInventory() == player.getInventory();
            if (!bottom && event.getInventory() != page) return;
            var clicked = page.snapshot;
            int revision = page.revision;
            Click click = event.getClick();
            // The window may stay open while another item is revealed or a selection changes.
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                if (player.isOnline() && player.getOpenInventory() == page && page.snapshot == clicked
                        && page.revision == revision && player.getInventory().getCursorItem().isAir()) {
                    page.drag = null;
                    page.click(player, click, bottom);
                    // An ignored click may still have cleared the predicted cursor.
                    if (player.getOpenInventory() == page && page.revision == revision && page.choice != null) {
                        page.update(player);
                    }
                }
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
        var snapshot = new Snapshot(title, items, source, accessible, take == null ? null : (i, mode) -> take.accept(i),
                items.length, null, null, null, null);
        var page = new Page(p, snapshot, snapshot.layout(p, 0));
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
        return loot(player, title, view, source, accessible, take, reveal, deposit, keys, null);
    }

    boolean loot(Player player, String title, Crate.View view, Entity source, BooleanSupplier accessible,
                 Transfer take, boolean reveal, @Nullable IntConsumer deposit, @Nullable NumberKey keys,
                 @Nullable CursorActions cursor) {
        int visible = view.items().size();
        var items = new ItemStack[visible + view.hidden()];
        for (int i = 0; i < visible; i++) items[i] = icon(view.items().get(i), true, true);
        if (view.hidden() > 0) {
            items[visible] = action(Material.CLOCK, "search_active", "搜索中…保持窗口打开");
            Arrays.fill(items, visible + 1, items.length, action(Material.GRAY_STAINED_GLASS_PANE, "search_hidden", "未搜索"));
        }
        var next = new Snapshot(title, items, source, accessible, take, visible, view, deposit, keys, cursor);
        Page page = player.getOpenInventory() instanceof Page old && old.owner == this
                && old.snapshot.source == source && old.snapshot.view != null ? old : null;
        var layout = next.layout(player, page == null ? 0 : page.layout.anchor());
        if (page != null) {
            boolean same = page.layout.equals(layout);
            // Only the actor gets a continuation, synchronously after one committed split.
            // Other viewers of the stale crate must get a fresh, unselected window.
            if (same && cursor != null && cursor.resume != null && cursor.cursor.valid(cursor.resume)) {
                page.choice = cursor.resume;
                page.draw(player, next);
                page.update(player);
                return true;
            }
            boolean appended = view.hidden() == 0 && page.snapshot.view.hidden() > 0 && page.layout.allowsAppend(layout);
            if (reveal && !page.snapshot.view.stale() && (same || appended)) {
                page.layout = layout;
                boolean selected = page.choice != null;
                page.draw(player, next);
                // Reveals on another page may leave all visible icons unchanged.
                if (layout.compact() || layout.paged() || selected) page.update(player);
                return true;
            }
        }
        page = new Page(player, next, layout);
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
        if (secure) lore.add(label("Shift + 右键选中，再点击下方目标格", NamedTextColor.AQUA));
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
                            @Nullable NumberKey keys, @Nullable CursorActions cursor) {
        CrateLayout layout(Player player, int anchor) {
            return new CrateLayout(StashPage.compact(player), items.length, view != null, anchor);
        }
    }

    private record Drag(CrateCursor.Choice source, int revision, int base, List<Integer> targets) {}

    private final class Page extends PersonalMenu {
        private final CrateMenu owner = CrateMenu.this;
        private Snapshot snapshot;
        private CrateLayout layout;
        private final int readyRevision;
        private volatile int revision;
        private volatile CrateCursor.@Nullable Choice choice;
        private volatile List<Integer> partials = List.of();
        private @Nullable Drag drag;

        Page(Player player, Snapshot snapshot, CrateLayout layout) {
            super(layout.type(), label(layout.title(snapshot.title),
                    layout.type() == InventoryType.SHULKER_BOX ? NamedTextColor.DARK_GRAY : NamedTextColor.GOLD));
            this.layout = layout;
            // Keep the initial zero revision for the original full-size protocol only.
            readyRevision = layout.compact() ? -1 : WindowRevisions.issue(player, getWindowId(), true);
            draw(player, snapshot);
        }

        @Override public void update(Player player) {
            var items = new ArrayList<>(List.of(getItemStacks()));
            var inventory = player.getInventory();
            for (int i = 0; i < 36; i++) items.add(inventory.getItemStack((i + 9) % 36));
            // Only this window projects the cursor. Close/drop handling always sees the real
            // empty cursor, and the entire selected quantity still belongs to its source.
            var carried = inventory.getCursorItem();
            var selected = choice;
            if (selected != null) {
                int index = selected.bottom() ? getSize() + (selected.index() + 27) % 36 : selected.index() - layout.first();
                var icon = items.get(index);
                if (selected.draggable() && carried.isAir() && !icon.isAir()) {
                    // Vanilla compares components, including the slot-specific quantity in the lore.
                    // Normalize matching stacks in this packet only. Retain their actual counts.
                    carried = icon.withAmount(selected.amount()).withLore(List.of());
                    for (int slot : partials) {
                        int target = getSize() + (slot + 27) % 36;
                        var existing = items.get(target);
                        if (!existing.isAir() && Objects.equals(existing.get(DataComponents.ITEM_MODEL),
                                icon.get(DataComponents.ITEM_MODEL))) {
                            items.set(target, carried.withAmount(existing.amount()));
                        }
                    }
                }
                items.set(index, icon.with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true));
                items.set(layout.all(), items.get(layout.all()).withLore(List.of(
                        label("已选中「" + selected.name() + "」×" + selected.amount(), NamedTextColor.GOLD),
                        label(selected.draggable() ? "下方拖动 · 左键均分 · 右键每格一件"
                                : "下方逐格右键分放 · 左键放余量 · 点原格取消", NamedTextColor.AQUA))));
            }
            player.sendPacket(new WindowItemsPacket(getWindowId(), revision, items, carried));
        }

        @Override public void sendSlotRefresh(int slot, ItemStack item) {
            sendPacketToViewers(new SetSlotPacket(getWindowId(), revision, (short) slot, item));
        }

        private void draw(Player player, Snapshot snapshot) {
            drag = null;
            // A key pressed over a hidden cell must never select its later contents.
            revision = layout.compact() || choice != null || snapshot.view != null && snapshot.view.hidden() > 0
                    ? WindowRevisions.issue(player, getWindowId(), false) : readyRevision;
            this.snapshot = snapshot;
            if (choice != null && (!choice.bottom() && !layout.contains(choice.index())
                    || snapshot.cursor == null || !snapshot.cursor.cursor.valid(choice))) choice = null;
            partials = choice == null ? List.of() : snapshot.cursor.cursor.partials(choice);
            int first = layout.first();
            for (int slot = 0; slot < layout.slots() && first + slot < snapshot.items.length; slot++) {
                setItemStack(slot, snapshot.items[first + slot]);
            }
            if (snapshot.view != null) {
                var all = action(Material.HOPPER, "info_take_all", "全部拾取 · 仅已发现的物资");
                var hints = new ArrayList<Component>();
                if (snapshot.deposit != null) hints.add(label("Shift + 左键点击下方物资，可将本局新物资放入共享箱。", NamedTextColor.AQUA));
                if (snapshot.cursor != null) hints.add(label("下方左键选整叠，右键选半叠，再点目标格放置", NamedTextColor.AQUA));
                if (!hints.isEmpty()) all = all.withLore(hints);
                setItemStack(layout.all(), all);
            }
            if (layout.hasPrevious()) setItemStack(layout.previous(), arrow("上一页"));
            if (layout.hasNext()) setItemStack(layout.next(), arrow("下一页"));
        }

        private ItemStack arrow(String text) {
            return ItemStack.of(Material.ARROW).withCustomName(label(text, NamedTextColor.GOLD));
        }

        private void quickCraft(Player player, int button, int slot) {
            var actions = snapshot.cursor;
            var selected = choice;
            var pending = drag;
            drag = null;
            if (actions != null && selected != null && selected.draggable()) {
                if (pending == null && slot == -999 && (button == 0 || button == 4) && actions.cursor.canDrag(selected)) {
                    drag = new Drag(selected, revision, button, new ArrayList<>());
                    return;
                }
                if (pending == null || pending.source != selected || pending.revision != revision) {
                    update(player);
                    return;
                }
                if (button == pending.base + 1 && slot >= getSize() && slot < getSize() + Cargo.PACK) {
                    int target = (slot - getSize() + 9) % Cargo.PACK;
                    if (pending.targets.size() < selected.amount() && !pending.targets.contains(target)) {
                        pending.targets.add(target);
                        drag = pending;
                        return;
                    }
                }
                if (slot == -999 && button == pending.base + 2) {
                    // Spend the gesture before refreshing viewers or invoking any callback.
                    choice = null;
                    revision = WindowRevisions.issue(player, getWindowId(), false);
                    actions.complete.accept(actions.cursor.drag(selected, pending.targets, pending.base == 4));
                    if (player.getOpenInventory() == this && choice == null) update(player);
                    return;
                }
            }
            update(player);
        }

        private void click(Player player, Click click, boolean bottom) {
            int slot = click.slot();
            if (slot < 0 || slot >= (bottom ? Cargo.PACK : getSize())) return;
            if (!snapshot.accessible.getAsBoolean()) {
                if (!bottom && !(click instanceof Click.HotbarSwap)) player.closeInventory();
                return;
            }
            int index = bottom ? slot : layout.first() + slot;
            boolean control = !bottom && slot >= layout.slots();
            if (click instanceof Click.HotbarSwap swap) {
                int key = swap.hotbarSlot();
                if (snapshot.keys == null || key < 0 || key > 8 || key == Cargo.KNIFE || key == Cargo.TERMINAL
                        || control || !bottom && (index >= snapshot.visible || getItemStack(slot).isAir())) return;
                snapshot.keys.select(index, key, bottom);
                return;
            }
            if (bottom && click instanceof Click.LeftShift) {
                if (snapshot.deposit != null) snapshot.deposit.accept(slot);
                return;
            }
            boolean plain = click instanceof Click.Left || click instanceof Click.Right;
            if (snapshot.cursor != null && !control && (plain && (bottom || choice != null)
                    || !bottom && click instanceof Click.RightShift)) {
                cursor(player, bottom, index, click);
                return;
            }
            boolean secure = click instanceof Click.LeftShift && snapshot.view != null;
            if (!bottom && (plain || secure) && !getItemStack(slot).isAir()) select(player, slot, secure);
        }

        private void cursor(Player player, boolean bottom, int index, Click click) {
            var actions = snapshot.cursor;
            if (actions == null || snapshot.view == null || snapshot.view.stale()) return;
            if (!bottom && index >= snapshot.visible && index < snapshot.items.length) return;
            var selected = choice;
            if (selected != null && selected.bottom() == bottom && selected.index() == index) {
                choice = null;
                player.sendMessage("已取消选择。");
            } else if (selected != null && (click instanceof Click.Left || click instanceof Click.Right)) {
                choice = null;
                actions.complete.accept(actions.cursor.commit(selected, bottom, index, click instanceof Click.Right));
                return;
            } else {
                // Shift+right always selects a source, even with a transferable carry stack selected.
                var next = actions.cursor.select(bottom, index, click instanceof Click.Right);
                if (next == null) return;
                partials = actions.cursor.partials(next);
                choice = next;
                player.sendMessage("已选中「" + next.name() + "」×" + next.amount()
                        + (next.draggable() ? "，在下方按住左键拖动均分，右键拖动每格一件。也可逐格点放，点原格取消。"
                        : "，可逐格右键分放到下方，左键放置，再点原格取消。"));
            }
            // Reject both queued double clicks and late packets for the previous selection.
            revision = WindowRevisions.issue(player, getWindowId(), false);
            update(player);
        }

        private void select(Player player, int slot, boolean secure) {
            if (slot >= layout.slots()) {
                if (secure) return;
                if ((slot == layout.previous() && layout.hasPrevious()) || (slot == layout.next() && layout.hasNext())) {
                    // Changing the page also drops the previous window's virtual cursor and pending drag.
                    int first = layout.first() + (slot == layout.next() ? layout.slots() : -layout.slots());
                    player.openInventory(new Page(player, snapshot, snapshot.layout(player, first)));
                } else if (snapshot.view != null && snapshot.take != null && slot == layout.all()) {
                    setItemStack(slot, ItemStack.AIR);
                    snapshot.take.select(0, Pickup.ALL);
                }
                return;
            }
            if (snapshot.take == null) return;
            int index = layout.first() + slot;
            if (index >= snapshot.visible) return;
            // Consume the selection before invoking user code, even if it reopens the menu.
            snapshot.items[index] = ItemStack.AIR;
            setItemStack(slot, ItemStack.AIR);
            snapshot.take.select(index, secure ? Pickup.SECURE : Pickup.CARRY);
        }
    }
}
