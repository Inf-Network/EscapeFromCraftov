package net.infnetwork.snowball.craftov.minestom.encounter;

import net.infnetwork.snowball.craftov.minestom.hud.HandProgress;
import net.infnetwork.snowball.craftov.minestom.hud.Reticle;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.PersonalLuck;
import net.infnetwork.snowball.craftov.minestom.operator.Cooldowns;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.minestom.operator.Skills;
import net.infnetwork.snowball.craftov.minestom.encounter.ai.GuardLayout;
import net.infnetwork.snowball.craftov.minestom.encounter.ai.Guards;
import net.infnetwork.snowball.craftov.minestom.encounter.items.ItemActions;
import net.infnetwork.snowball.craftov.minestom.encounter.movement.Endurance;
import net.infnetwork.snowball.craftov.minestom.encounter.movement.Locomotion;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.InjuryRecap;
import net.infnetwork.snowball.craftov.minestom.encounter.vitals.Vitals;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** A single instance's simulation, persistent across a short disconnect and discarded at settlement. */
public final class Actions {
    private final RaidAccess access;
    private final Vitals vitals;
    private final Skills skills;
    private final Guards guards;
    private final Endurance endurance;
    private final Locomotion locomotion;
    private final ItemActions items;
    private final Map<UUID, Long> lastAction = new HashMap<>();

    public Actions(RaidAccess access, GuardLayout layout, Cooldowns cooldowns) {
        this.access = access;
        vitals = new Vitals(access);
        endurance = new Endurance(access);
        items = new ItemActions(access);
        locomotion = new Locomotion(access, endurance, p -> items.focusing(p) || vitals.blocksSlide(p.getUuid()));
        guards = new Guards(access, layout);
        guards.hearing(locomotion::heardAt);
        skills = new Skills(access, cooldowns, vitals, guards::owns);
    }

    public void motion(Player player, Locomotion.Input input) { locomotion.input(player, input); }

    public Guards guards() { return guards; }

    public void tick(long now) {
        skills.tick(now);
        vitals.tick(now);
        items.tick(now);
        locomotion.tick(now);
        endurance.tick(now);
        guards.tick(now);
    }

    public boolean rushing(UUID id, long now) { return skills.sprinting(id, now); }
    public boolean blocked(Entity from, Entity to) { return skills.blocked(from, to); }
    public void skill(Player player, long now) { skills.use(player, now); }

    public HandProgress progress(Player player) { return items.progress(player); }
    public Reticle reticle(Player player) { return items.reticle(player); }
    public int health(UUID id) { return vitals.health(id); }
    public int stamina(UUID id) { return endurance.percent(id); }
    public boolean exhausted(UUID id) { return endurance.exhausted(id); }
    public boolean overloaded(UUID id) { return endurance.overloaded(id); }
    public boolean boosted(UUID id) { return vitals.boosted(id); }
    public boolean downed(UUID id) { return vitals.downed(id); }
    public @Nullable UUID downedBy(UUID id) { return vitals.downedBy(id); }
    public Vitals.@Nullable Progress personalProgress(UUID id) { return vitals.progress(id); }
    public Vitals.Condition condition(UUID id) { return vitals.condition(id); }
    public InjuryRecap recap(UUID id) { return vitals.recap(id); }
    public String status(Player player) { return vitals.status(player); }

    public boolean hit(Player victim, @Nullable UUID source, double points, String cause) {
        if (!access.active(victim) || access.rejoinBlocksHit(victim.getUuid(), source)
                || points <= 0 || !Double.isFinite(points)) return false;
        if (source != null && access.allies(source, victim.getUuid())) return false;
        // Use only direct encounter hits, never the periodic effects managed inside Vitals.
        UUID id = victim.getUuid();
        if (!downed(id) && !cause.equals("坠落")) wear(id, points);
        boolean accepted = vitals.hit(victim, source, points, cause);
        if (vitals.downed(id)) locomotion.interrupt(id);
        return accepted;
    }

    private void wear(UUID id, double points) {
        var bag = access.inventory(id);
        if (bag != null) bag.wearArmor(points, access.operator(id) == Operator.ENGINEER ? .75 : 1);
    }

    /** Called on the raid tick after the current model and its owner were checked together. */
    public boolean detachedHit(UUID id, @Nullable UUID source, double points) {
        if (source != null && (id.equals(source) || access.allies(id, source))) return false;
        if (access.rejoinBlocksHit(id, source) || !Double.isFinite(points) || points <= 0) return false;
        wear(id, points);
        return vitals.detachedHit(id, source, points);
    }

    private boolean ready(Player user) {
        return access.active(user) && !downed(user.getUuid()) && user.getOpenInventory() == null;
    }

    public void cast(Player player, double points, double range) {
        if (!ready(player) || access.rejoinProtected(player.getUuid())
                || !Double.isFinite(points) || !Double.isFinite(range) || points <= 0 || range <= 0) return;
        items.presentCast(player);
        var blocks = access.blocks();
        java.util.function.Predicate<Entity> valid = e -> e instanceof Player p
                ? access.active(p) && !access.rejoinProtected(p.getUuid())
                : guards.owns(e) || access.detachedOwner(e) != null;
        Entity target;
        if (blocks == null) {
            target = player.getLineOfSightEntity(range, valid);
            if (target != null && blocked(player, target)) return;
        } else {
            var eye = player.getPosition().add(0, player.getEyeHeight(), 0);
            var direction = eye.direction();
            target = access.world().getNearbyEntities(eye, range).stream()
                    .filter(e -> e != player && valid.test(e)
                            && e.getBoundingBox().boundingBoxRayIntersectionCheck(eye.asVec(), direction, e.getPosition()))
                    .min(java.util.Comparator.comparingDouble(e -> eye.distanceSquared(e.getPosition()))).orElse(null);
            double distance = target == null ? range : eye.distance(target.getPosition().add(0, target.getEyeHeight(), 0));
            // A virtual cast can open a pane, but never change the shared template or a cover cell.
            if (blocks.breakFirst(player, distance) || target == null || !blocks.clear(player, target)) return;
        }
        if (target instanceof Player other) access.hit(other, player.getUuid(), points, "交战");
        else if (target != null && guards.owns(target)) {
            if (guards.hit(player, target, points)) ActionCues.hit(access, player);
        } else if (target != null) access.detachedHit(target, player, points);
    }

    public void primary(Player player, long tick) {
        // One physical click can produce both a hand animation and an entity attack.
        // Check before accepting the input so it spends neither resources nor cooldown.
        if (!ready(player) || access.rejoinProtected(player.getUuid())
                || lastAction.getOrDefault(player.getUuid(), -1L) == tick) return;
        lastAction.put(player.getUuid(), tick);
        if (player.getHeldSlot() == Cargo.KNIFE && access.blocks() != null) {
            access.blocks().breakFirst(player, 4.5);
        } else items.primary(player);
    }

    public void secondary(Player player) {
        // Self-recovery is the one use action available while downed. Vitals owns that rule.
        if (access.active(player) && player.getOpenInventory() == null && !vitals.use(player)
                && !downed(player.getUuid())) items.secondary(player);
    }

    public void switched(Player player) {
        items.switched(player);
        vitals.switched(player);
    }

    public boolean selfRevive(Player player) {
        return access.active(player) && downed(player.getUuid()) && vitals.selfRevive(player);
    }

    /** An advisory label only. The actual right click rechecks the live target independently. */
    public String prompt(Player viewer, @Nullable PersonalLuck luck) {
        var blocks = access.blocks();
        if (blocks == null || !ready(viewer) || Locomotion.riding(viewer)) return "";
        var eye = viewer.getPosition().add(0, viewer.getEyeHeight(), 0);
        var ray = new InteractionView(eye);
        Entity hit = null;
        double nearest = Double.POSITIVE_INFINITY;
        // Include the feet of tall entities whose upper edge can be within interaction range.
        for (var other : access.world().getNearbyEntities(eye, 5)) {
            if (other == viewer || other.isRemoved() || other.getInstance() != access.world()) continue;
            boolean body = other instanceof Player || guards.owns(other) || access.detachedOwner(other) != null;
            if (!body && other.getEntityType() != EntityType.INTERACTION) continue;
            double entry = ray.entry(other.getPosition(), other.getBoundingBox());
            // Overlapping spawns can put another player's box around the viewer's eyes.
            if (entry == 0 && body || entry >= nearest) continue;
            hit = other;
            nearest = entry;
        }
        // The shared template still has the original doors and glass. Only the raid knows
        // which blocks are solid for this player. Never use the template to pre-filter hits.
        if (hit == null || blocks.first(eye, eye.direction().mul(nearest)) != null) return "";
        if (hit instanceof Player mate) {
            return vitals.canAssist(viewer, mate) ? "[右键] 救援 " + access.name(mate) : "";
        }
        var crates = access.crates();
        if (crates == null || hit.getEntityType() != EntityType.INTERACTION || !blocks.reachable(eye,
                hit.getPosition().add(0, hit.getBoundingBox().height() / 2, 0))) return "";
        return crates.prompt(viewer, hit, luck);
    }

    public void assist(Player player, Player target) {
        if (Locomotion.riding(player) || !ready(player) || !access.active(target) || !access.allies(player.getUuid(), target.getUuid())) return;
        vitals.assist(player, target);
    }

    public void drop(Player player) { if (ready(player)) items.dropKey(player); }
    public void release(Player player) { items.release(player); }

    public void disconnect(UUID id) {
        locomotion.disconnect(id);
        lastAction.remove(id);
        items.remove(id);
        endurance.disconnect(id);
        skills.disconnect(id);
        vitals.disconnect(id);
    }

    public void remove(UUID id) {
        locomotion.remove(id);
        lastAction.remove(id);
        items.remove(id);
        endurance.remove(id);
        skills.remove(id);
        vitals.remove(id);
    }

    public void close() {
        locomotion.close();
        skills.close();
        guards.close();
        vitals.close();
        endurance.close();
        items.close();
        lastAction.clear();
    }
}
