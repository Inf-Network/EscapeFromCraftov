package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.item.component.Equippable;
import net.minestom.server.item.component.TooltipDisplay;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.EntityEquipmentPacket;
import net.minestom.server.network.packet.server.play.SetPlayerInventorySlotPacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Set;

import static net.minestom.server.component.DataComponents.*;
import static net.minestom.server.entity.EquipmentSlot.HELMET;
import static net.minestom.server.utils.inventory.PlayerInventoryUtils.*;

/** Project the camera texture on the wearer's outgoing copy, including later inventory resyncs. */
final class VitalsOverlay {
    static final int HEAD = convertMinestomSlotToPlayerInventorySlot(HELMET_SLOT);
    private static final int WINDOW_HEAD = convertMinestomSlotToWindowSlot(HELMET_SLOT);
    private static final ItemStack BLANK = ItemStack.of(Material.PAPER).with(ITEM_MODEL, "craftov:ui/blank")
            .with(TOOLTIP_DISPLAY, new TooltipDisplay(true, Set.of()))
            .with(EQUIPPABLE, new Equippable(HELMET, Equippable.DEFAULT_EQUIP_SOUND, null, null, null,
                    false, false, false, false, false, Equippable.DEFAULT_SHEARING_SOUND));

    private VitalsOverlay() {}

    private static ItemStack dress(ItemStack real, String texture) {
        ItemStack base = real.isAir() ? BLANK : real;
        var worn = base.get(EQUIPPABLE);
        // Unknown items and other camera effects keep their own appearance.
        if (worn == null || worn.slot() != HELMET || worn.cameraOverlay() != null) return real;
        return base.with(EQUIPPABLE, worn.withCameraOverlay(texture));
    }

    static SendablePacket project(SendablePacket packet, int self, String texture) {
        if (packet instanceof SetPlayerInventorySlotPacket slot && slot.slot() == HEAD) {
            return new SetPlayerInventorySlotPacket(HEAD, dress(slot.itemStack(), texture));
        }
        if (packet instanceof SetSlotPacket slot && slot.windowId() == 0 && slot.slot() == WINDOW_HEAD) {
            return new SetSlotPacket(0, slot.stateId(), slot.slot(), dress(slot.itemStack(), texture));
        }
        if (packet instanceof WindowItemsPacket window && window.windowId() == 0 && window.items().size() > WINDOW_HEAD) {
            var items = new ArrayList<>(window.items());
            items.set(WINDOW_HEAD, dress(items.get(WINDOW_HEAD), texture));
            return new WindowItemsPacket(0, window.stateId(), items, window.carriedItem());
        }
        if (packet instanceof EntityEquipmentPacket equipment && equipment.entityId() == self
                && equipment.equipments().containsKey(HELMET)) {
            var items = new EnumMap<EquipmentSlot, ItemStack>(equipment.equipments());
            items.put(HELMET, dress(items.get(HELMET), texture));
            return new EntityEquipmentPacket(self, items);
        }
        return packet;
    }
}
