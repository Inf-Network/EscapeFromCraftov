package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.minestom.server.component.DataComponents;
import net.minestom.server.item.ItemStack;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.SetCursorItemPacket;
import net.minestom.server.network.packet.server.play.SetPlayerInventorySlotPacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Project inventory models for one viewer without changing the shared stacks or click targets. */
final class InventoryIcons {
    private static final Map<String, String> INF_MODELS = Stream.of(
            "ui/search_active", "ui/search_hidden", "ui/info_take_all", "tape", "screws", "quantum_cpu")
            .collect(Collectors.toUnmodifiableMap(path -> "craftov:" + path, path -> "craftov_enhancement:" + path));
    // Freeze each capability's paths. A future catalog entry must not be projected onto an older JAR.
    private static final Map<String, String> INF_LOOT = Stream.of(
            "battery", "lighter", "canned_food", "copper_coil", "water_tabs", "circuit", "toolset",
            "cigarettes", "coffee", "energy_drink", "multimeter", "ration", "ssd", "radio", "reagent",
            "battery_pack", "nv_module", "terminal", "laptop", "sat_phone", "sample_case", "gpu", "drone",
            "optics", "gold_bar", "server_drive", "dossier", "reactor_cell", "pocket_watch", "gilded_teaset",
            "star_crystal", "gold_crown", "meteor_knife", "lion_statue", "gramophone", "pearl_necklace",
            "master_chip", "seawater_filter", "urine_purifier", "eel_generator")
            .collect(Collectors.toUnmodifiableMap(path -> "craftov:" + path, path -> "craftov_enhancement:" + path));

    private final Map<String, String> icons;

    InventoryIcons(LootCatalog catalog) {
        var models = new HashMap<String, String>();
        catalog.forEachModel((model, category) -> models.put(model, switch (category) {
            case HELMET -> "iron_helmet";
            case ARMOR -> "iron_chestplate";
            case RIG -> "leather_chestplate";
            case BACKPACK -> "bundle";
            case MEDICAL -> "red_dye";
            case KEY -> "tripwire_hook";
            case VALUABLE -> "copper_ingot";
            case COLLECTIBLE -> "amethyst_shard";
            case SPECIAL -> "nether_star";
            default -> "paper";
        }));
        icons = Map.copyOf(models);
    }

    private String fallback(String model) {
        return switch (model) {
            case "craftov:ui/locked_rig" -> "gray_stained_glass_pane";
            case "craftov:ui/locked_pack" -> "black_stained_glass_pane";
            case "craftov:gold_bar" -> "gold_ingot";
            case "craftov:screws" -> "iron_nugget";
            case "craftov:tape" -> "string";
            case "craftov:ui/terminal" -> "compass";
            case "craftov:ui/icon_stash", "craftov:ui/tab_all" -> "chest";
            case "craftov:ui/icon_mail" -> "book";
            case "craftov:ui/icon_upgrade" -> "emerald";
            case "craftov:ui/icon_secure" -> "ender_chest";
            case "craftov:ui/tab_carry" -> "bundle";
            case "craftov:ui/tab_medical" -> "red_dye";
            case "craftov:ui/tab_armor" -> "iron_chestplate";
            case "craftov:ui/tab_loot", "craftov:ui/icon_value" -> "gold_ingot";
            case "craftov:ui/tab_key" -> "tripwire_hook";
            case "craftov:ui/arrow_left", "craftov:ui/arrow_right" -> "arrow";
            case "craftov:ui/info_take_all" -> "hopper";
            case "craftov:ui/search_active" -> "clock";
            case "craftov:ui/search_hidden" -> "gray_stained_glass_pane";
            default -> icons.getOrDefault(model, "paper");
        };
    }

    // Ground displays build a shared vanilla fallback before they have a specific viewer.
    ItemStack project(ItemStack item) {
        return project(item, false, 0);
    }

    private ItemStack project(ItemStack item, boolean packed, int inf) {
        if (item.isAir()) return item;
        var model = item.get(DataComponents.ITEM_MODEL);
        if (model == null || !model.startsWith("craftov:")) return item;
        if (inf > 0) {
            var bundled = INF_MODELS.get(model);
            if (bundled == null && inf == 2) bundled = INF_LOOT.get(model);
            if (bundled != null) return item.with(DataComponents.ITEM_MODEL, bundled);
        }
        if (packed) return item;
        // Keep the real material, count, lore and components so client-side click prediction stays valid.
        return item.with(DataComponents.ITEM_MODEL, "minecraft:" + fallback(model));
    }

    SendablePacket project(SendablePacket packet, boolean packed, int inf) {
        if (packed && inf == 0) return packet;
        if (packet instanceof WindowItemsPacket window) {
            var source = window.items();
            ArrayList<ItemStack> items = null;
            for (int i = 0; i < source.size(); i++) {
                var before = source.get(i);
                var icon = project(before, packed, inf);
                if (icon == before) continue;
                if (items == null) items = new ArrayList<>(source);
                items.set(i, icon);
            }
            var cursor = project(window.carriedItem(), packed, inf);
            if (items != null || cursor != window.carriedItem()) {
                return new WindowItemsPacket(window.windowId(), window.stateId(), items == null ? source : items, cursor);
            }
        } else if (packet instanceof SetSlotPacket slot) {
            var icon = project(slot.itemStack(), packed, inf);
            if (icon != slot.itemStack()) return new SetSlotPacket(slot.windowId(), slot.stateId(), slot.slot(), icon);
        } else if (packet instanceof SetPlayerInventorySlotPacket slot) {
            var icon = project(slot.itemStack(), packed, inf);
            if (icon != slot.itemStack()) return new SetPlayerInventorySlotPacket(slot.slot(), icon);
        } else if (packet instanceof SetCursorItemPacket cursor) {
            var icon = project(cursor.itemStack(), packed, inf);
            if (icon != cursor.itemStack()) return new SetCursorItemPacket(icon);
        }
        return packet;
    }
}
