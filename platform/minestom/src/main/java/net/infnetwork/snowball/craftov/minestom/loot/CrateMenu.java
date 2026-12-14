package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.inventory.click.Click;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** A private chest preview. Only the raid's take callback can grant a real item. */
public final class CrateMenu {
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
            if (event.getPacket() instanceof ClientClickWindowPacket packet
                    && event.getPlayer().getOpenInventory() instanceof Page page && page.owner == this
                    && packet.windowId() != page.getWindowId()) event.setCancelled(true);
        });
        events.addListener(InventoryPreClickEvent.class, event -> {
            Player player = event.getPlayer();
            if (!(player.getOpenInventory() instanceof Page page) || page.owner != this) return;
            // Even clicks in the player's bottom inventory can move stacks across the boundary.
            // Cancelling here also lets Minestom resync both inventories and the predicted cursor.
            event.setCancelled(true);
            Click click = event.getClick();
            if (event.getInventory() != page || !(click instanceof Click.Left || click instanceof Click.Right)
                    || !player.getInventory().getCursorItem().isAir()) return;
            int slot = click.slot();
            if (slot < 0 || slot >= page.getSize() || page.getItemStack(slot).isAir()) return;
            if (page.snapshot.take == null && !page.navigation(slot)) return;
            MinecraftServer.getSchedulerManager().scheduleNextTick(() -> page.select(player, slot));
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
        ItemStack[] items = records.stream().map(record -> icon(record, take != null)).toArray(ItemStack[]::new);
        var page = new Page(new Snapshot(title, items, source, accessible, take), 0);
        return p.openInventory(page) && p.getOpenInventory() == page;
    }

    void recheck(Player p, Entity source) {
        if (p.getOpenInventory() instanceof Page page && page.owner == this && page.snapshot.source == source
                && !page.snapshot.accessible.getAsBoolean()) p.closeInventory();
    }

    public void close(Player p) {
        if (p.getOpenInventory() instanceof Page page && page.owner == this) p.closeInventory();
    }

    private ItemStack icon(@Nullable ItemRecord record, boolean canTake) {
        if (record == null || record.id == null || record.amount <= 0) return ItemStack.AIR;
        String id = record.id;
        int limit = Math.clamp(catalog.stack(id), 1, 99);
        Component info = label(String.format(Locale.ROOT, "数量 %d  ·  单价 ◈%,d", record.amount, record.isTest() ? 0 : catalog.value(id)),
                NamedTextColor.GOLD);
        return ItemStack.builder(Material.PAPER)
                .set(DataComponents.ITEM_MODEL, catalog.model(id))
                .maxStackSize(limit).amount(Math.min(record.amount, limit))
                .customName(label((record.isTest() ? "[试用] " : "") + catalog.name(id), NamedTextColor.WHITE))
                .lore(canTake ? List.of(info, label("点击取走", NamedTextColor.GRAY)) : List.of(info))
                .build();
    }

    private static Component label(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private record Snapshot(String title, ItemStack[] items, @Nullable Entity source, BooleanSupplier accessible,
                            @Nullable IntConsumer take) {
        boolean paged() { return items.length > 54; }
    }

    private final class Page extends Inventory {
        private final CrateMenu owner = CrateMenu.this;
        private final Snapshot snapshot;
        private final int offset;

        Page(Snapshot snapshot, int offset) {
            super(CHESTS[Math.clamp((snapshot.items.length - 1) / 9, 0, 5)], label(snapshot.title, NamedTextColor.GOLD));
            this.snapshot = snapshot;
            this.offset = offset;
            int count = snapshot.paged() ? PAGE_SIZE : getSize();
            for (int slot = 0; slot < count && offset + slot < snapshot.items.length; slot++) {
                setItemStack(slot, snapshot.items[offset + slot]);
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

        void select(Player player, int slot) {
            // A close, another page or a fresh show() invalidates all outstanding clicks.
            if (!player.isOnline() || player.getOpenInventory() != this || getItemStack(slot).isAir()) return;
            if (!snapshot.accessible.getAsBoolean()) {
                player.closeInventory();
                return;
            }
            if (navigation(slot)) {
                player.openInventory(new Page(snapshot, offset + (slot == NEXT ? PAGE_SIZE : -PAGE_SIZE)));
                return;
            }
            if (snapshot.take == null) return;
            int index = offset + slot;
            // Consume the selection before invoking user code, even if it reopens the menu.
            snapshot.items[index] = ItemStack.AIR;
            setItemStack(slot, ItemStack.AIR);
            snapshot.take.accept(index);
        }
    }
}
