package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.encounter.ActionCues;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.VitalsFeedback;
import net.minestom.server.ServerFlag;
import net.minestom.server.coordinate.ChunkRange;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.EntityPose;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.Player;
import net.minestom.server.event.EventDispatcher;
import net.minestom.server.event.player.PlayerChunkUnloadEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.SharedInstance;
import net.minestom.server.inventory.PlayerInventory;
import net.minestom.server.item.ItemStack;
import net.minestom.server.network.packet.server.LazyPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.network.packet.server.play.EntityEquipmentPacket;
import net.minestom.server.network.packet.server.play.EntityHeadLookPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.RespawnPacket;
import net.minestom.server.network.packet.server.play.SetPlayerInventorySlotPacket;
import net.minestom.server.network.packet.server.play.SpawnEntityPacket;
import net.minestom.server.network.packet.server.play.UnloadChunkPacket;
import net.minestom.server.network.packet.server.play.UpdateViewPositionPacket;
import net.minestom.server.network.player.ClientSettings;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.PlayerConnection;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** Project raid flags at the viewer boundary, before Minestom can buffer a shared packet. */
final class SquadPlayer extends Player implements ActionCues.PeerAnimation, VitalsFeedback.Viewer {
    private volatile @Nullable String vitalsTexture;
    private volatile @Nullable SquadView view;
    private volatile long lastPrimary = -1;
    private PeerHand.Pose lastPose = PeerHand.Pose.NONE;
    private boolean lastCrouch;

    private final PendingChunks pendingChunks = new PendingChunks(this);
    private volatile Pos chunkCenter = Pos.ZERO;
    private volatile ClientSettings requested = ClientSettings.DEFAULT;
    private volatile ClientSettings applied = bounded(ClientSettings.DEFAULT, ServerFlag.CHUNK_VIEW_DISTANCE);
    private final InventoryIcons icons;
    private volatile boolean packed;
    private volatile int infIcons;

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

    @Override public void vitalsOverlay(@Nullable String texture) {
        if (Objects.equals(vitalsTexture, texture)) return;
        vitalsTexture = texture;
        if (isOnline() && !isRemoved()) {
            // Read the current helmet on removal too. It may have changed while the rim was up.
            sendPacket(new SetPlayerInventorySlotPacket(VitalsOverlay.HEAD, getHelmet()));
        }
    }

    boolean packLoaded(boolean loaded) {
        if (packed == loaded || !isOnline() || isRemoved()) return false;
        packed = loaded;
        if (!loaded) vitalsOverlay(null);
        refreshIcons();
        var projection = view;
        if (projection != null) projection.refreshEquipment();
        else if (getInstance() != null) {
            for (var other : getInstance().getPlayers()) {
                if (other != this && other.isViewer(this) && other.getInstance() == getInstance()) {
                    sendPacket(other.getEquipmentsPacket());
                }
            }
        }
        return true;
    }

    void enableInfIcons(int version) {
        // Current clients send v2 first and v1 for older servers. Refresh at most once per upgrade.
        if (version <= infIcons || version > 2 || !isOnline() || isRemoved()) return;
        infIcons = version;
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
        lastPrimary = -1;
        lastPose = PeerHand.Pose.NONE;
        view = next;
        if (previous != null) previous.clear();
    }

    @Nullable SquadView squadView() { return view; }

    @Override public void showPrimaryPose() {
        var projection = view;
        if (projection != null && projection.belongsTo(getInstance())) lastPrimary = getAliveTicks();
    }

    @Override public void refreshHeldSlot(byte slot) {
        if (slot != getHeldSlot()) lastPrimary = -1;
        super.refreshHeldSlot(slot);
    }

    private PeerHand.Pose pose(ItemStack item) {
        long last = lastPrimary;
        boolean recent = last >= 0 && getAliveTicks() - last <= (isSprinting() ? 10 : 30);
        return PeerHand.pose(item, getPose() == EntityPose.SWIMMING, recent);
    }

    private byte livingFlags() { return metadata.get(MetadataDef.LivingEntity.LIVING_ENTITY_FLAGS); }

    @Override public void update(long time) {
        super.update(time);
        var projection = view;
        if (projection == null || !projection.belongsTo(getInstance()) || isRemoved()) return;
        var item = getItemInMainHand();
        var pose = pose(item);
        if (pose == PeerHand.Pose.NONE || pose == PeerHand.Pose.EMPTY) lastPrimary = -1;
        if (pose != lastPose || pose != PeerHand.Pose.NONE && lastCrouch != isSneaking()) {
            lastPose = pose;
            lastCrouch = isSneaking();
            syncEquipment(EquipmentSlot.MAIN_HAND, item);
        } else if (pose == PeerHand.Pose.LOW && getAliveTicks() % 2 == 0) {
            // Vanilla raises the support arm over time. Restart only the low carry, as on Paper.
            byte flags = (byte) (livingFlags() & ~3);
            var stop = PeerHand.flags(getEntityId(), flags);
            var start = PeerHand.flags(getEntityId(), (byte) (flags | 1));
            for (var viewer : getViewers()) {
                if (viewer instanceof SquadPlayer other && other.packed && other.tracks(this)) {
                    other.sendPose(stop);
                    other.sendPose(start);
                }
            }
        }
    }

    // Send the already projected use bits without reapplying the stance to the stop packet.
    private void sendPose(EntityMetaDataPacket packet) { super.sendPacket(packet); }

    private boolean tracks(SquadPlayer actor) {
        var projection = view;
        return projection != null && projection.peer(actor.getEntityId()) == actor;
    }

    @Override public ClientSettings getSettings() {
        // The superclass may invoke this during construction, before our field initializers.
        return applied == null ? super.getSettings() : applied;
    }

    @Override public void refreshSettings(ClientSettings settings) {
        var world = getInstance();
        int before = effectiveViewDistance();
        requested = settings;
        applied = bounded(settings, world == null ? ServerFlag.CHUNK_VIEW_DISTANCE : world.viewDistance());
        // Minestom 1.21.11 diffs raw distances without the instance limit or prefetch ring.
        // Keep its internal distance constant while it handles every other setting, then use
        // the same effective radii as movement and spawning for our own incremental updates.
        super.refreshSettings(copySettings(settings, settings.locale(), super.getSettings().viewDistance()));
        int after = effectiveViewDistance();
        if (world == null || before == after) return;
        var center = chunkCenter;
        if (after < before) pendingChunks.retainInView(center, after);
        int inner = Math.min(before, after);
        ChunkRange.chunksInRange(center, Math.max(before, after), (x, z) -> {
            if (Math.abs(x - center.chunkX()) <= inner && Math.abs(z - center.chunkZ()) <= inner) return;
            if (after < before) {
                sendPacket(new UnloadChunkPacket(x, z));
                EventDispatcher.call(new PlayerChunkUnloadEvent(this, x, z));
            } else {
                pendingChunks.expand(world, x, z);
            }
        });
    }

    @Override public void sendChunk(Chunk chunk) {
        // Native movement and spawn loads can also finish after the view shrinks.
        if (chunk == null) return;
        pendingChunks.lock.lock();
        try {
            var world = getInstance();
            int x = chunk.getChunkX(), z = chunk.getChunkZ();
            if (world != null && isOnline() && PendingChunks.inside(chunkCenter, effectiveViewDistance(), x, z)
                    && world.getChunk(x, z) == chunk && chunk.isLoaded() && pendingChunks.offer(x, z)) {
                super.sendChunk(chunk);
            }
        } finally {
            pendingChunks.lock.unlock();
        }
    }

    @Override public void setLocale(Locale locale) {
        // The parent rebuilds its settings using the temporarily capped distance.
        refreshSettings(copySettings(requested, locale, requested.viewDistance()));
    }

    static ClientSettings bounded(ClientSettings settings, int distance) {
        if (settings.viewDistance() <= distance) return settings;
        return copySettings(settings, settings.locale(), (byte) distance);
    }

    private static ClientSettings copySettings(ClientSettings source, Locale locale, byte distance) {
        return new ClientSettings(locale, distance, source.chatMessageType(), source.chatColors(),
                source.displayedSkinParts(), source.mainHand(), source.enableTextFiltering(),
                source.allowServerListings(), source.particleSetting());
    }

    @Override public int effectiveViewDistance() {
        var world = getInstance();
        // Minestom switches the instance before the first destination batch, but refreshes
        // settings later. Use the destination limit immediately, including the prefetch ring.
        return world == null ? getSettings().viewDistance() + 1
                : Math.min(requested.viewDistance(), world.viewDistance()) + 1;
    }

    private void applyViewLimit(Instance world) {
        applied = bounded(requested, world.viewDistance());
    }

    @Override public CompletableFuture<Void> setInstance(Instance instance, Pos spawn) {
        var old = view;
        // During login even the initial chunk queue must respect the competition waiting room.
        var current = getInstance();
        if (current != null && current != instance) vitalsOverlay(null);
        if (current == null) applyViewLimit(instance);
        // Minestom only keeps the existing chunk queue for linked, same-chunk transfers.
        if (!SharedInstance.areLinked(current, instance) || !spawn.sameChunk(getPosition())) pendingChunks.reset();
        var transfer = super.setInstance(instance, spawn);
        transfer.thenRun(() -> {
            if (old != null && !old.belongsTo(instance) && view == old) view(null);
            // A smaller holding instance must not permanently reduce the player's preference.
            if (getInstance() == instance && isOnline()) applyViewLimit(instance);
        });
        // Minestom overrides join on cold transfers to drive the tick scheduler.
        return transfer;
    }

    @Override public void updateNewViewer(Player viewer) {
        if (viewer == this || viewer.getInstance() != getInstance()) return;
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
        if (connection.getPlayer() instanceof SquadPlayer p && p != this) {
            if (getInstance() == null || p.getInstance() != getInstance()) return;
            var projection = p.view;
            if (projection != null && projection.peer(getEntityId()) != this) return;
            p.sendPacket(getSpawnPacket());
            p.sendPacket(getVelocityPacket());
            p.sendPacket(getMetadataPacket());
            p.sendPacket(getEquipmentsPacket());
            if (hasPassenger()) p.sendPacket(getPassengersPacket());
            p.sendPacket(new EntityHeadLookPacket(getEntityId(), getHeadRotation()));
            if (projection != null) projection.initialFlags(this, metadata.get(MetadataDef.ENTITY_FLAGS));
        } else {
            super.showPlayer(connection);
        }
    }

    @Override public void sendPacket(SendablePacket packet) {
        // On a quick reversal Minestom may keep the previous client center for several ticks.
        if (packet instanceof UpdateViewPositionPacket center) {
            chunkCenter = new Pos(center.chunkX() << 4, 0, center.chunkZ() << 4);
            // Prune once before Minestom unloads the outgoing edge. A stalled batch may
            // otherwise keep those coordinates until after the player turns back.
            pendingChunks.retainInView(chunkCenter, effectiveViewDistance());
        } else if (packet instanceof UnloadChunkPacket unload) {
            pendingChunks.unload(unload.chunkX(), unload.chunkZ());
        } else if (packet instanceof RespawnPacket) {
            pendingChunks.reset();
        }
        var projection = view;
        // LivingEntity.updateNewViewer defers its initial equipment until network flush.
        if (packet instanceof LazyPacket lazy && lazy.packet() instanceof EntityEquipmentPacket equipment) {
            packet = equipment;
        }
        if (packet instanceof EntityEquipmentPacket equipment && equipment.entityId() != getEntityId()) {
            var actor = projection == null ? null : projection.peer(equipment.entityId());
            if (actor != null) {
                var hand = equipment.equipments().get(EquipmentSlot.MAIN_HAND);
                var pose = hand == null ? PeerHand.Pose.NONE : actor.pose(hand);
                boolean loaded = packed;
                super.sendPacket(PeerHand.equipment(equipment, pose, actor.isSneaking(), loaded, icons));
                if (hand != null) {
                    byte flags = actor.livingFlags();
                    sendPose(PeerHand.flags(equipment.entityId(), loaded ? pose.flags(flags) : flags));
                }
                return;
            }
            var world = getInstance();
            // A delayed equipment update can outlive both tracking and instance registration.
            // Only a known, live non-player may bypass the player appearance whitelist.
            var owner = world == null ? null : world.getEntityById(equipment.entityId());
            if (owner == null || owner.isRemoved() || owner.getInstance() != world || getInstance() != world) return;
            if (owner instanceof Player) {
                packet = PeerHand.equipment(equipment, PeerHand.Pose.NONE, false, packed, icons);
            }
        }
        if (projection != null && projection.belongsTo(getInstance())) {
            if (packet instanceof SpawnEntityPacket spawn) {
                if (spawn.type() == EntityType.MANNEQUIN) projection.mannequin(spawn.entityId());
                if (packed && spawn.type() == EntityType.PLAYER) {
                    var actor = projection.peer(spawn.entityId());
                    if (actor != null && actor.getHeldSlot() < 2 && actor.getUuid().equals(spawn.uuid())) {
                        var hand = actor.getItemInMainHand();
                        packet = PeerHand.spawn(spawn, actor.getSettings().mainHand(), actor.pose(hand), hand);
                    }
                }
            } else if (packet instanceof EntityMetaDataPacket data) {
                data = projection.project(data);
                if (packed && data.entries().containsKey(PeerHand.LIVING)) {
                    var actor = projection.peer(data.entityId());
                    if (actor != null) data = PeerHand.flags(data, actor.pose(actor.getItemInMainHand()));
                }
                packet = data;
            }
        }
        packet = CargoMenu.stampCarry(this, packet);
        if (icons != null) packet = icons.project(packet, packed, infIcons);
        var texture = vitalsTexture;
        if (texture != null) packet = VitalsOverlay.project(packet, getEntityId(), texture);
        super.sendPacket(packet);
    }

    @Override public void sendPacketToViewers(SendablePacket packet) {
        if (packet instanceof EntityEquipmentPacket equipment && equipment.entityId() == getEntityId()) {
            for (var viewer : getViewers()) {
                if (viewer.getInstance() != getInstance()) continue;
                if (view != null && viewer instanceof SquadPlayer other && !other.tracks(this)) continue;
                viewer.sendPacket(packet);
            }
        } else super.sendPacketToViewers(packet);
    }

    @Override public void sendPacketToViewersAndSelf(SendablePacket packet) {
        var projection = view;
        if (projection != null && projection.belongsTo(getInstance()) && packet instanceof EntityMetaDataPacket data
                && (data.entries().containsKey(MetadataDef.ENTITY_FLAGS.index()) || data.entries().containsKey(PeerHand.LIVING))) {
            sendPacket(packet);
            for (var viewer : getViewers()) if (viewer.getInstance() == getInstance()) viewer.sendPacket(packet);
        } else super.sendPacketToViewersAndSelf(packet);
    }
}
