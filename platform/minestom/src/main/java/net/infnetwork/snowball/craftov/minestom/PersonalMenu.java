package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryType;
import net.minestom.server.network.packet.server.SendablePacket;

/** A private screen projects individual slot changes before the protocol can cache a shared packet. */
public abstract class PersonalMenu extends Inventory {
    protected PersonalMenu(InventoryType type, Component title) {
        super(type, title);
    }

    @Override public final void sendPacketToViewers(SendablePacket packet) {
        for (var viewer : getViewers()) viewer.sendPacket(packet);
    }
}
