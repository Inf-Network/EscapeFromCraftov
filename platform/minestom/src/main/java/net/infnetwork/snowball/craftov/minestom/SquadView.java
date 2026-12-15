package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Metadata;
import net.minestom.server.entity.MetadataDef;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.TeamsPacket;
import net.minestom.server.network.packet.server.play.TeamsPacket.NameTagVisibility;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;

/** Client-only teams and entity flags for one connection in one physical raid instance. */
final class SquadView {
    private static final NamedTextColor[] COLORS = {NamedTextColor.AQUA, NamedTextColor.GOLD,
            NamedTextColor.LIGHT_PURPLE, NamedTextColor.GREEN, NamedTextColor.YELLOW, NamedTextColor.RED,
            NamedTextColor.BLUE, NamedTextColor.WHITE};
    private static final int FLAGS = MetadataDef.ENTITY_FLAGS.index();
    private static final int NAME = MetadataDef.CUSTOM_NAME.index();
    private static final int SHOW = MetadataDef.CUSTOM_NAME_VISIBLE.index();
    private static final byte GLOW = 0x40;
    private final Player viewer;
    private final Instance world;
    private final int squad;
    private final Set<UUID> members;
    private final boolean glow, tags;
    private final Map<Integer, Boolean> tracked = new ConcurrentHashMap<>();
    private final Map<Integer, SquadPlayer> peers = new ConcurrentHashMap<>();
    private final Set<Integer> avatars = ConcurrentHashMap.newKeySet();
    private boolean closed;

    SquadView(Player viewer, Instance world, int squad, List<UUID> members, boolean glow, boolean tags) {
        this.viewer = viewer;
        this.world = world;
        this.squad = squad;
        this.members = Set.copyOf(members);
        this.glow = glow;
        this.tags = tags;
    }

    boolean belongsTo(Instance instance) { return instance == world; }

    private static String team(int id) { return "cvsv" + Integer.toUnsignedString(id, 36); }

    /** Install visibility before the client receives the player spawn, even on tracking re-entry. */
    synchronized void show(Player target) {
        if (closed || target == viewer || target.getInstance() != world || viewer.getInstance() != world) return;
        if (target instanceof SquadPlayer p) peers.put(target.getEntityId(), p);
        boolean friend = members.contains(target.getUuid()) && target.getGameMode() != GameMode.SPECTATOR;
        mark(target.getEntityId(), target.getUsername(), friend);
    }

    private synchronized void mark(int id, String entry, boolean friend) {
        if (closed) return;
        var old = tracked.put(id, friend);
        if (old != null && old == friend) return;
        if (old != null) removeTeam(id);
        var color = friend ? COLORS[Math.floorMod(squad - 1, COLORS.length)] : NamedTextColor.WHITE;
        var visibility = friend && tags ? NameTagVisibility.ALWAYS : NameTagVisibility.NEVER;
        viewer.sendPacket(new TeamsPacket(team(id), new TeamsPacket.CreateTeamAction(Component.empty(), (byte) 0,
                visibility, TeamsPacket.CollisionRule.ALWAYS, color, Component.empty(), Component.empty(), List.of(entry))));
    }

    synchronized void hide(int id) {
        peers.remove(id);
        avatars.remove(id);
        if (tracked.remove(id) != null) removeTeam(id);
    }

    private void removeTeam(int id) {
        viewer.sendPacket(new TeamsPacket(team(id), new TeamsPacket.RemoveTeamAction()));
    }

    synchronized void clear() {
        closed = true;
        tracked.keySet().forEach(this::removeTeam);
        tracked.clear();
        peers.clear();
        avatars.clear();
    }

    @Nullable SquadPlayer peer(int id) {
        var actor = peers.get(id);
        if (actor == null || actor.isRemoved() || viewer.getInstance() != world || actor.getInstance() != world
                || actor.getGameMode() == GameMode.SPECTATOR) return null;
        var own = actor.squadView();
        return own != null && own.belongsTo(world) ? actor : null;
    }

    void refreshEquipment() {
        for (var actor : peers.values()) {
            if (peer(actor.getEntityId()) == actor) viewer.sendPacket(actor.getEquipmentsPacket());
        }
    }

    boolean hasAvatars() { return !avatars.isEmpty(); }

    synchronized void mannequin(int id) {
        if (closed) return;
        // The entity can leave and re-enter tracking range between two five-tick scans.
        if (tracked.remove(id) != null) removeTeam(id);
        avatars.add(id);
    }

    /** Never expose the name of a newly spawned shell before its seat has been identified. */
    EntityMetaDataPacket project(EntityMetaDataPacket packet) {
        if (viewer.getInstance() != world) return packet;
        int id = packet.entityId();
        var fields = packet.entries();
        boolean friend = Boolean.TRUE.equals(tracked.get(id));
        boolean hide = avatars.contains(id) && (!friend || !tags) && (fields.containsKey(NAME) || fields.containsKey(SHOW));
        boolean highlight = glow && friend && fields.containsKey(FLAGS);
        if (!hide && !highlight) return packet;
        var copy = new HashMap<>(fields);
        if (hide) {
            copy.put(NAME, Metadata.OptComponent(null));
            copy.put(SHOW, Metadata.Boolean(false));
        }
        if (highlight) copy.put(FLAGS, Metadata.Byte((byte) ((byte) fields.get(FLAGS).value() | GLOW)));
        return new EntityMetaDataPacket(id, copy);
    }

    void initialFlags(Player target, byte flags) {
        if (glow && viewer.getInstance() == world && target.getInstance() == world
                && Boolean.TRUE.equals(tracked.get(target.getEntityId()))) {
            viewer.sendPacket(new EntityMetaDataPacket(target.getEntityId(), Map.of(FLAGS, Metadata.Byte((byte) (flags | GLOW)))));
        }
    }

    /** Resolve only visible disconnect models on the game tick. Private replay rooms never have a view. */
    void refreshAvatars(ToIntFunction<Entity> resolve) {
        if (avatars.isEmpty() || viewer.getInstance() != world) return;
        for (int id : avatars) {
            Entity target = world.getEntityById(id);
            if (target == null || target.isRemoved() || target.getInstance() != world
                    || target.getEntityType() != EntityType.MANNEQUIN || !target.isViewer(viewer)) {
                hide(id);
                continue;
            }
            boolean friend = resolve.applyAsInt(target) == squad;
            if (Boolean.valueOf(friend).equals(tracked.get(id))) continue;
            mark(id, target.getUuid().toString(), friend);
            var fields = target.getMetadataPacket().entries();
            viewer.sendPacket(new EntityMetaDataPacket(id, Map.of(
                    FLAGS, fields.getOrDefault(FLAGS, Metadata.Byte((byte) 0)),
                    NAME, Metadata.OptComponent(friend && tags ? target.getCustomName() : null),
                    SHOW, Metadata.Boolean(friend && tags))));
        }
    }
}
