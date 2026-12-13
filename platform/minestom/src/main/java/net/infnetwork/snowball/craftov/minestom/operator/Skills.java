package net.infnetwork.snowball.craftov.minestom.operator;

import net.infnetwork.snowball.craftov.minestom.encounter.RaidAccess;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta.BillboardConstraints;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** The effects of a single raid, advanced by its host on the game tick only. */
public final class Skills {
    private record Mark(Entity target, Entity icon, long end) {}
    private final RaidAccess access;
    private final Cooldowns cooldowns;
    private final Vitals vitals;
    private final Predicate<Entity> guard;
    private final Cover cover;
    private final List<Mark> marks = new ArrayList<>();
    private final Map<UUID, Long> sprint = new HashMap<>();
    private boolean closed;

    public Skills(RaidAccess access, Cooldowns cooldowns, Vitals vitals, Predicate<Entity> guard) {
        this.access = access;
        this.cooldowns = cooldowns;
        this.vitals = vitals;
        this.guard = guard;
        cover = new Cover(access.world(), access.blocks());
    }

    private boolean present(Player p) { return !closed && p.getInstance() == access.world() && access.active(p); }

    public void use(Player user, long now) {
        UUID id = user.getUuid();
        Operator op = access.operator(id);
        if (!present(user) || user.getOpenInventory() != null || access.downed(id) || op == null) return;
        int left = cooldowns.activate(id, op, now);
        if (left > 0) {
            user.sendMessage("技能冷却中 " + left + "s");
            return;
        }
        Pos pos = user.getPosition();
        switch (op) {
            case VANGUARD -> {
                sprint.put(id, now + 160);
                particles(Particle.CLOUD, pos, new Vec(.3, .1, .3), .05f, 12);
            }
            case MEDIC -> pulse(user);
            case RECON -> scan(user, now);
            case ENGINEER -> {
                if (!cover.deploy(pos, now)) user.sendMessage("前方空间不足。");
            }
        }
        float volume = op == Operator.VANGUARD ? 1 : op == Operator.RECON ? 1.5f : 1.2f;
        access.world().playSound(Sound.sound(Key.key(op.sound), Sound.Source.PLAYER, volume, 1), pos.x(), pos.y(), pos.z());
        user.sendMessage("技能 · " + op.skill);
    }

    private void particles(Particle particle, Pos pos, Vec spread, float speed, int count) {
        var packet = new ParticlePacket(particle, false, false, pos, spread, speed, count);
        for (Player p : access.players()) if (present(p) && pos.distanceSquared(p.getPosition()) <= 32 * 32) p.sendPacket(packet);
    }

    private void pulse(Player user) {
        Pos center = user.getPosition();
        for (Player p : access.players()) {
            if (!present(p) || !access.allies(user.getUuid(), p.getUuid()) || center.distanceSquared(p.getPosition()) > 64
                    || !vitals.pulse(p)) continue;
            particles(Particle.HAPPY_VILLAGER, p.getPosition().add(0, 1, 0), new Vec(.4, .5, .4), 0, 14);
            if (p != user) p.sendMessage(access.name(user) + " 的急救脉冲 +30");
        }
        var dust = Particle.DUST.withProperties(TextColor.color(90, 220, 120), 1.4f);
        for (int i = 0; i < 40; i++) {
            double angle = i * Math.PI / 20;
            particles(dust, center.add(8 * Math.cos(angle), .3, 8 * Math.sin(angle)), Vec.ZERO, 0, 1);
        }
    }

    private static Pos above(Entity target) {
        return target.getPosition().add(0, target.getBoundingBox().height() + .6, 0);
    }

    private void scan(Player user, long now) {
        var viewers = access.players().stream().filter(p -> present(p) && access.allies(user.getUuid(), p.getUuid())).toList();
        int count = 0;
        for (Entity target : access.world().getNearbyEntities(user.getPosition(), 45)) {
            if (target instanceof Player p ? !present(p) || access.allies(user.getUuid(), p.getUuid()) : !guard.test(target)) continue;
            var icon = new Entity(EntityType.TEXT_DISPLAY);
            // Disable automatic tracking before spawning: never send even one frame to another squad.
            icon.setAutoViewable(false);
            icon.setNoGravity(true);
            var meta = (TextDisplayMeta) icon.getEntityMeta();
            meta.setText(Component.text("◆", NamedTextColor.RED));
            meta.setBillboardRenderConstraints(BillboardConstraints.CENTER);
            meta.setSeeThrough(true);
            meta.setBackgroundColor(0);
            meta.setBrightness(15, 15);
            icon.setInstance(access.world(), above(target));
            for (Player viewer : viewers) icon.addViewer(viewer);
            marks.add(new Mark(target, icon, now + 120));
            count++;
        }
        user.sendMessage("声纹扫描：标记了 " + count + " 个目标");
    }

    public boolean sprinting(UUID id, long now) { return sprint.getOrDefault(id, 0L) > now; }
    public boolean blocked(Entity from, Entity to) { return cover.blocks(from, to); }

    public void tick(long now) {
        sprint.values().removeIf(end -> end <= now);
        cover.tick(now);
        marks.removeIf(mark -> {
            var target = mark.target();
            var icon = mark.icon();
            if (now >= mark.end() || icon.isRemoved() || (target instanceof Player p ? !present(p) : !guard.test(target))) {
                if (!icon.isRemoved()) icon.remove();
                return true;
            }
            for (Player p : List.copyOf(icon.getViewers())) if (!present(p)) icon.removeViewer(p);
            if (icon.getViewers().isEmpty()) {
                icon.remove();
                return true;
            }
            if (!icon.getPosition().samePoint(above(target))) icon.refreshPosition(above(target));
            return false;
        });
    }

    public void disconnect(UUID id) {
        for (Mark mark : marks) {
            for (Player player : List.copyOf(mark.icon().getViewers())) {
                if (player.getUuid().equals(id)) mark.icon().removeViewer(player);
            }
        }
    }

    public void remove(UUID id) {
        disconnect(id);
        sprint.remove(id);
    }

    public void close() {
        closed = true;
        tick(Long.MAX_VALUE);
    }
}
