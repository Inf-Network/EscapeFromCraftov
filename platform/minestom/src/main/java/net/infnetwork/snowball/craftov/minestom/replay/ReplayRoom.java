package net.infnetwork.snowball.craftov.minestom.replay;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.world.RaidBlocks;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityPose;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.avatar.MannequinMeta;
import net.minestom.server.event.player.PlayerMoveEvent;
import net.minestom.server.instance.Instance;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;

/** A private instance shares immutable terrain only. All actors have new entity ids and empty equipment. */
final class ReplayRoom {
    private final Instance room;
    private final Player viewer;
    private final Entity camera = dummy();
    private final Map<UUID, Entity> copies = new HashMap<>();
    private final boolean invisible, floating;
    private @Nullable Entity victim;
    private boolean attached, following;
    private final BossBar bar = BossBar.bossBar(Component.text("阵亡"), 0, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);

    ReplayRoom(Worlds worlds, String map, Player viewer) {
        this.viewer = viewer;
        invisible = viewer.isInvisible();
        floating = viewer.hasNoGravity();
        room = worlds.open(map);
    }

    void enter(@Nullable RaidBlocks previous) {
        room.eventNode().addListener(PlayerMoveEvent.class, event -> event.setCancelled(true));
        Pos feet = viewer.getPosition();
        // The mirror is linked to the current immutable template and uses the same chunk.
        var move = viewer.setInstance(room, feet);
        if (!move.isDone()) throw new IllegalStateException("Unprepared replay room");
        move.join();
        // Minestom keeps the client's chunks on this linked, same-chunk transfer.
        if (previous != null) previous.restoreTemplate(viewer);
        viewer.setNoGravity(true);
        viewer.setInvisible(true);
        viewer.getInventory().clear();
        viewer.sendActionBar(Component.empty());
        camera.setInvisible(true);
        camera.setInstance(room, feet).join();
        view(feet);
        viewer.showBossBar(bar);
    }

    boolean present() { return viewer.getInstance() == room && viewer.isOnline() && !viewer.isRemoved(); }

    private static Entity dummy() {
        Entity model = new Entity(EntityType.MANNEQUIN);
        model.setNoGravity(true);
        model.setSilent(true);
        ((MannequinMeta) model.getEntityMeta()).setDescription(null);
        return model;
    }

    void caption(String hint, BossBar.Color color, float progress) {
        bar.name(Component.text(hint)).color(color).progress(progress);
    }

    /** Mirror the original switch cue without tagging any of the nearby mannequins. */
    void following(SpectatorLabels.Target target) {
        following = true;
        caption(target.hint(), BossBar.Color.BLUE, 1);
        viewer.sendActionBar(Component.text(target.label(), NamedTextColor.AQUA));
    }

    private void view(Pos position) {
        if (viewer.getPosition().distanceSquared(position) > 4) viewer.teleport(position);
        camera.refreshPosition(position);
        if (!attached || viewer.getAliveTicks() % 10 == 0) {
            viewer.spectate(camera);
            attached = true;
        }
    }

    void play(Pos eye, Pos body, EntityPose pose, boolean impact, boolean fall) {
        view(eye);
        if (victim == null) {
            victim = dummy();
            victim.setCustomName(Component.text("你"));
            victim.setInstance(room, body).join();
        }
        victim.refreshPosition(body);
        victim.setPose(fall ? EntityPose.DYING : pose);
        if (impact) victim.triggerStatus((byte) (fall ? 3 : 2));
    }

    void clearActors() {
        if (victim != null) victim.remove();
        victim = null;
        copies.values().forEach(Entity::remove);
        copies.clear();
    }

    /** Project only visible players in front of the actual teammate, never their metadata. */
    void follow(RaidAccess access, Player mate) {
        var position = mate.getPosition();
        camera.setPose(mate.getPose());
        view(position);
        var seen = new HashSet<UUID>();
        for (Player other : access.players()) {
            if (other == mate || !access.active(other) || other.isInvisible() || !other.isViewer(mate)) continue;
            var delta = other.getPosition().sub(position).asVec();
            if (delta.lengthSquared() > 48 * 48 || delta.dot(position.direction()) < .6 * delta.length()
                    || !access.clear(mate, other) || access.blocked(mate, other)) continue;
            seen.add(other.getUuid());
            var copy = copies.computeIfAbsent(other.getUuid(), ignored -> {
                var model = dummy();
                model.setInstance(room, other.getPosition()).join();
                return model;
            });
            copy.setPose(other.getPose());
            copy.refreshPosition(other.getPosition());
            if (seen.size() >= 12) break;
        }
        copies.entrySet().removeIf(entry -> {
            if (seen.contains(entry.getKey())) return false;
            entry.getValue().remove();
            return true;
        });
    }

    void close(Worlds worlds) {
        try {
            if (viewer.isOnline() && !viewer.isRemoved()) {
                if (following && present()) viewer.sendActionBar(Component.empty());
                viewer.stopSpectating();
                viewer.setNoGravity(floating);
                viewer.setInvisible(invisible);
            }
        } finally {
            try {
                // A disconnected viewer may already be gone from the bar's audience.
                MinecraftServer.getBossBarManager().destroyBossBar(bar);
            } finally {
                worlds.close(room);
            }
        }
    }
}
