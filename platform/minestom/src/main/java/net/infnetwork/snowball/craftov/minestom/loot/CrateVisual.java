package net.infnetwork.snowball.craftov.minestom.loot;

import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.function.Predicate;

/** One physical display per crate. Only the receiving connection selects the item model. */
final class CrateVisual extends Crates.Marker {
    private static final ItemStack PLAIN = ItemStack.of(Material.CHEST);
    private final @Nullable ItemStack custom;
    private final Predicate<Player> loaded;

    CrateVisual(@Nullable String model, double scale, Predicate<Player> loaded) {
        super(EntityType.ITEM_DISPLAY);
        this.loaded = loaded;
        custom = model == null ? null : PLAIN.with(DataComponents.ITEM_MODEL, model);
        var display = (ItemDisplayMeta) getEntityMeta();
        // Keep every shared spawn and metadata resend safe for clients without the pack.
        display.setItemStack(PLAIN);
        display.setDisplayContext(ItemDisplayMeta.DisplayContext.FIXED);
        display.setScale(new Vec(scale));
        display.setViewRange(1.2f);
    }

    @Override public void updateNewViewer(Player viewer) {
        super.updateNewViewer(viewer);
        // Tracking can start again after a chunk boundary, transfer or reconnect.
        if (custom != null && loaded.test(viewer)) show(viewer, custom);
    }

    void refresh(Player viewer) {
        if (custom == null || isRemoved() || viewer.getInstance() != getInstance() || !isViewer(viewer)) return;
        show(viewer, loaded.test(viewer) ? custom : PLAIN);
    }

    private void show(Player viewer, ItemStack item) {
        viewer.sendPacket(new EntityMetaDataPacket(getEntityId(),
                Map.of(MetadataDef.ItemDisplay.DISPLAYED_ITEM.index(), Metadata.ItemStack(item))));
    }
}
