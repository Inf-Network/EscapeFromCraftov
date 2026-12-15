package net.infnetwork.snowball.craftov.minestom;

import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.inventory.PlayerInventory;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;

/** Project raid flags at the viewer boundary, before Minestom can buffer a shared packet. */
final class SquadPlayer extends Player {
    private volatile @Nullable SquadView view;

    private final InventoryIcons icons;
    private volatile boolean packed;
    private volatile boolean infIcons;

    SquadPlayer(PlayerConnection connection, GameProfile profile, InventoryIcons icons) {
        super(connection, profile);
        this.icons = icons;
        // Minestom attaches the first inventory viewer later, during play initialization.
        inventory = new PersonalInventory();
    }

    private static final class PersonalInventory extends PlayerInventory {
        @Override public void sendPacketToViewers(SendablePacket packet) {
            for (var viewer : getViewers()) viewer.sendPacket(packet);
        }
    }

    boolean packLoaded(boolean loaded) {
        if (packed == loaded || !isOnline() || isRemoved()) return false;
        packed = loaded;
        refreshIcons();
        return true;
    }

    void enableInfIcons() {
        if (infIcons || !isOnline() || isRemoved()) return;
        infIcons = true;
        refreshIcons();
    }

    private void refreshIcons() {
        // Resend the existing views, preserving any active selection, search or confirmation.
        getInventory().update(this);
        var window = getOpenInventory();
        if (window != null) window.update(this);
    }

    void view(@Nullable SquadView next) {
        var previous = view;
        view = next;
        if (previous != null) previous.clear();
    }

    @Nullable SquadView squadView() { return view; }

    @Override public CompletableFuture<Void> setInstance(Instance instance, Pos spawn) {
        var old = view;
        var transfer = super.setInstance(instance, spawn);
        if (old != null && !old.belongsTo(instance)) transfer.thenRun(() -> {
            if (view == old) view(null);
        });
        return transfer;
    }

    @Override public void updateNewViewer(Player viewer) {
        var projection = viewer instanceof SquadPlayer p ? p.view : null;
        if (projection != null) projection.show(this);
        super.updateNewViewer(viewer);
        // The default flags byte can be absent from spawn metadata.
        if (projection != null) projection.initialFlags(this, metadata.get(MetadataDef.ENTITY_FLAGS));
    }

    @Override public void updateOldViewer(Player viewer) {
        super.updateOldViewer(viewer);
        if (viewer instanceof SquadPlayer p) {
            var projection = p.view;
            if (projection != null) projection.hide(getEntityId());
        }
    }

    @Override protected void showPlayer(PlayerConnection connection) {
        // Skin refreshes use the connection directly and bypass updateNewViewer.
        super.showPlayer(connection);
        if (connection.getPlayer() instanceof SquadPlayer p) {
            var projection = p.view;
            if (projection != null && projection.belongsTo(getInstance())) {
                projection.initialFlags(this, metadata.get(MetadataDef.ENTITY_FLAGS));
            }
        }
    }

    @Override public void sendPacket(SendablePacket packet) {
        var projection = view;
        if (projection != null && projection.belongsTo(getInstance())) {
            if (packet instanceof SpawnEntityPacket spawn && spawn.type() == EntityType.MANNEQUIN) {
                projection.mannequin(spawn.entityId());
            } else if (packet instanceof EntityMetaDataPacket data) packet = projection.project(data);
        }
        packet = CargoMenu.stampCarry(this, packet);
        if (icons != null) packet = icons.project(packet, packed, infIcons);
        super.sendPacket(packet);
    }

    @Override public void sendPacketToViewersAndSelf(SendablePacket packet) {
        var projection = view;
        if (projection != null && projection.belongsTo(getInstance()) && packet instanceof EntityMetaDataPacket data
                && data.entries().containsKey(MetadataDef.ENTITY_FLAGS.index())) {
            sendPacket(packet);
            for (var viewer : getViewers()) if (viewer.getInstance() == getInstance()) viewer.sendPacket(packet);
        } else super.sendPacketToViewersAndSelf(packet);
    }
}
