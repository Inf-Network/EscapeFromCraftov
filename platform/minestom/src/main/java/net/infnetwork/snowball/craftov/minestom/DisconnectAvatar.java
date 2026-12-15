package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityPose;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.PlayerSkin;
import net.minestom.server.entity.metadata.avatar.MannequinMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.player.GameProfile;
import net.minestom.server.network.player.ResolvableProfile;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One raid seat's disconnected presence. It owns no inventory, account or player connection. */
final class DisconnectAvatar {
    private static final Logger LOG = LoggerFactory.getLogger(DisconnectAvatar.class);
    static final long COMBAT_TICKS = combatTicks(ContentTables.CONFIG);

    private static long combatTicks(Map<String, Object> config) {
        var raid = (Map<?, ?>) config.get("raid");
        var seconds = raid.get("combat-logout-seconds");
        return seconds instanceof Number n ? Math.max(0, n.intValue()) * 20L : 300;
    }

    record Loss(String reason, @Nullable UUID credit) {}
    private record Appearance(UUID owner, String name, EntityPose pose, @Nullable PlayerSkin skin) {}

    /** Keep the owner on the server. A public entity UUID must never reveal a masked identity. */
    private static final class Model extends Entity {
        private final UUID owner;

        Model(UUID owner) {
            super(EntityType.MANNEQUIN);
            this.owner = owner;
        }
    }

    static @Nullable UUID owner(Entity entity) {
        return entity instanceof Model shell ? shell.owner : null;
    }

    boolean represents(Entity entity) {
        return model == entity && detached() && !entity.isRemoved();
    }

    private long lastContact = -1;
    private long lastReceived = -1;
    private @Nullable UUID opponent;
    private @Nullable Appearance appearance;
    private @Nullable Entity model;

    void engaged(long tick) { lastContact = tick; }

    void received(long tick, @Nullable UUID source) {
        engaged(tick);
        lastReceived = tick;
        opponent = source;
    }

    @Nullable Loss loss(long now, long window, boolean downed, @Nullable UUID downedBy) {
        if (downed) return new Loss("倒地后断线", downedBy);
        if (lastContact < 0 || window <= 0 || now - lastContact >= window) return null;
        // An outgoing contact can extend the logout window, but never an old opponent's credit.
        return new Loss("交战中断线", lastReceived >= 0 && now - lastReceived < window ? opponent : null);
    }

    boolean detached() { return appearance != null; }

    // A fresh model has a fresh identity even for the same seat and account.
    @Nullable UUID partyTicket() {
        return model != null && represents(model) ? model.getUuid() : null;
    }

    void detach(Player player, String name) {
        if (detached()) return;
        // A masked player must not reveal the original skin or login name through metadata.
        appearance = new Appearance(player.getUuid(), name, player.isSneaking() ? EntityPose.SNEAKING : EntityPose.STANDING,
                name.equals(player.getUsername()) ? player.getSkin() : null);
    }

    void show(Instance world, Pos at) {
        var ticket = appearance;
        if (ticket == null || model != null || !world.isRegistered()) return;
        try {
            if (world.isChunkLoaded(at)) spawn(world, at, ticket);
            else world.loadChunk(at).whenComplete((chunk, error) -> Server.next(() -> {
                if (appearance != ticket || model != null || !world.isRegistered()) return;
                if (error != null) LOG.warn("Cannot load disconnect position", error);
                else spawn(world, at, ticket);
            }));
        } catch (RuntimeException error) {
            LOG.warn("Cannot prepare disconnected player model", error);
        }
    }

    private void spawn(Instance world, Pos at, Appearance ticket) {
        try {
            Entity entity = new Model(ticket.owner());
            entity.setNoGravity(true);
            entity.setSilent(true);
            entity.setPose(ticket.pose());
            entity.setCustomName(Component.text(ticket.name()));
            entity.setCustomNameVisible(true);
            var meta = (MannequinMeta) entity.getEntityMeta();
            meta.setImmovable(true);
            meta.setDescription(null);
            if (ticket.skin() != null) {
                var skin = new GameProfile.Property("textures", ticket.skin().textures(), ticket.skin().signature());
                meta.setProfile(new ResolvableProfile(new GameProfile(entity.getUuid(), "Craftov", List.of(skin))));
            }
            // Do not remove a pending registration: the tracker can still add it afterwards.
            // A superseded ticket instead discards the entity when registration completes.
            var added = entity.setInstance(world, at);
            if (added == null) throw new IllegalStateException("Cancelled mannequin spawn");
            if (added.isDone()) {
                model = entity;
                added.getNow(null);
            } else added.whenComplete((unused, error) -> Server.next(() -> {
                if (appearance == ticket && model == null && error == null && world.isRegistered()) model = entity;
                else entity.remove();
            }));
        } catch (RuntimeException error) {
            removeModel();
            LOG.warn("Cannot display disconnected player", error);
        }
    }

    void clear() {
        appearance = null;
        removeModel();
    }

    private void removeModel() {
        Entity old = model;
        model = null;
        if (old == null) return;
        try { old.remove(); }
        catch (RuntimeException error) { LOG.warn("Cannot remove disconnected player", error); }
    }
}
