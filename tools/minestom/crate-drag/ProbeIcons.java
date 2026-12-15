package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;

/** Use the production no-pack projection for both the slots and the virtual cursor. */
public final class ProbeIcons {
    public static void install(LootCatalog catalog) {
        new SquadTab().install(new InventoryIcons(catalog));
    }
}
