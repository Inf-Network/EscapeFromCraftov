package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.minestom.world.Worlds.CratePoint;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.entity.metadata.other.InteractionMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;

/** One raid's physical search points and their lazily rolled contents. Terrain is never modified. */
public final class Crates {
    // Only explicit moves can change a marker. Minestom still integrates velocity for
    // no-gravity entities with physics disabled. Keep its viewer, scheduler and interaction paths.
    private static final class Marker extends Entity {
        Marker(EntityType type) {
            super(type);
            setNoGravity(true);
            setHasPhysics(false);
            // New viewers always get the spawn position. Keep the first correction but do not
            // resend identical position and velocity every second for the rest of this raid.
            setSynchronizationTicks(Integer.MAX_VALUE);
        }

        @Override protected void movementTick() {}
    }

    private record Search(String name, CratePoint point, Crate crate) {}
    private final Consumer<UUID> firstSearch;
    private final Map<Entity, Search> points = new HashMap<>();
    private final List<Drop> targets = new ArrayList<>();
    private final Instance instance;
    private final Map<Entity, Entity> salvage = new HashMap<>();
    private final String tier;
    private final CrateMenu menu;
    private final LootCatalog catalog;
    private record Pending(Entity hit, SearchClock clock, @Nullable Operator operator, BooleanSupplier active, Runnable open) {}
    private final Map<Player, Pending> pending = new LinkedHashMap<>();

    public Crates(Instance instance, List<CratePoint> locations, String tier, LootCatalog catalog, CrateMenu menu,
                  Consumer<UUID> firstSearch) {
        this.instance = instance;
        this.tier = tier;
        this.firstSearch = firstSearch;
        this.catalog = catalog;
        this.menu = menu;
        for (CratePoint point : locations) add(point, ThreadLocalRandom.current());
    }

    /** Event crates enter the same first-display, luck and transfer paths as map crates. */
    public void drop(Pos pos) { drop(pos, ThreadLocalRandom.current()); }

    public @Nullable Drop drop(Pos pos, RandomGenerator random) {
        if (!instance.isRegistered() || !instance.isChunkLoaded(pos)) return null;
        return add(new CratePoint("airdrop", pos, 1), random);
    }

    /** Only map and event crates enter this raid's route. Looking never generates contents. */
    public @Nullable Drop nearest(Instance world, Pos from, Set<Drop> visited) {
        if (world != instance || !world.isRegistered()) return null;
        Drop nearest = null;
        double best = 96 * 96;
        for (Drop candidate : targets) {
            double distance = from.distanceSquared(candidate.position());
            if (distance < best && !visited.contains(candidate) && candidate.available(world)) {
                best = distance;
                nearest = candidate;
            }
        }
        return nearest;
    }

    /** Move the original pair so pending searches, private offers and the shared revision stay intact. */
    public final class Drop {
        private final Entity hit;
        private final @Nullable Entity model;

        private Drop(Entity hit, @Nullable Entity model) {
            this.hit = hit;
            this.model = model;
        }

        public Pos position() { return hit.getPosition(); }

        public boolean available(Instance world) {
            return world == instance && instance.isRegistered() && !hit.isRemoved() && hit.getInstance() == instance
                    && points.containsKey(hit) && !points.get(hit).crate().depleted();
        }

        public List<ItemRecord> collect(Instance world, Pos from) {
            if (!available(world) || from.distanceSquared(position()) > 2.8 * 2.8) return List.of();
            return points.get(hit).crate().takeBest(catalog);
        }

        public void relocate(@Nullable Pos next, Collection<Player> players) {
            if (next == null) {
                targets.remove(this);
                points.remove(hit);
                hit.remove();
                if (model != null) model.remove();
            } else {
                hit.refreshPosition(next);
                if (model != null) model.refreshPosition(next.add(0, .5, 0));
            }
            pending.entrySet().removeIf(e -> e.getValue().hit() == hit
                    && (!nearby(e.getKey(), hit) || !e.getValue().active().getAsBoolean()));
            for (Player viewer : players) menu.recheck(viewer, hit);
        }
    }

    private @Nullable Drop add(CratePoint point, RandomGenerator random) {
        var def = catalog.container(point.type());
        if (def == null) return null;
        var drop = add(point, def, def.name(), new Crate(() -> catalog.roll(point.type(), tier, point.zone(), random)), false);
        if (!point.type().equals("body_bag")) targets.add(drop);
        return drop;
    }

    /** A prefilled body is shared and never rolls a second reward or a search objective. */
    public void leave(Pos pos, String name, List<ItemRecord> contents) {
        var def = catalog.container("body_bag");
        if (def == null || contents.isEmpty()) return;
        add(new CratePoint("body_bag", pos.withView(0, 0), 0), def, name, new Crate(() -> contents), true);
    }

    private Drop add(CratePoint point, LootCatalog.Container def, String name, Crate crate, boolean body) {
        Entity hit = new Marker(EntityType.INTERACTION);
        var meta = (InteractionMeta) hit.getEntityMeta();
        meta.setWidth(def.width());
        meta.setHeight(def.height());
        hit.setBoundingBox(def.width(), def.height(), def.width());
        hit.setInstance(instance, point.pos());
        points.put(hit, new Search(name, point, crate));
        if (!body && (def.model().isBlank() || def.model().equals("none"))) return new Drop(hit, null);
        Entity model = new Marker(EntityType.ITEM_DISPLAY);
        var visual = (ItemDisplayMeta) model.getEntityMeta();
        visual.setItemStack(body ? ItemStack.of(Material.CHEST) : ItemStack.of(Material.CHEST).with(DataComponents.ITEM_MODEL, def.model()));
        visual.setDisplayContext(ItemDisplayMeta.DisplayContext.FIXED);
        visual.setScale(new Vec(body ? 0.65 : def.scale()));
        visual.setViewRange(1.2f);
        model.setInstance(instance, point.pos().add(0, body ? 0.25 : 0.5, 0));
        if (body) salvage.put(hit, model);
        return new Drop(hit, model);
    }

    private boolean nearby(Player p, Entity hit) {
        return !hit.isRemoved() && hit.getInstance() == instance && p.getInstance() == instance
                && p.getPosition().distanceSquared(hit.getPosition()) <= 20.25;
    }

    public void cancel(Player player) { pending.remove(player); }

    public void tick(long now) {
        var it = pending.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            var player = entry.getKey();
            var job = entry.getValue();
            if (player.getOpenInventory() != null || !job.active().getAsBoolean() || !nearby(player, job.hit())) {
                it.remove();
            } else if (job.clock().advance(now, job.operator())) {
                it.remove();
                job.open().run();
            } else if (now % 5 == 0) player.sendActionBar(Component.text(job.clock().status()));
        }
    }

    public void search(Player p, Entity hit, Cargo bag, @Nullable PersonalLuck luck, @Nullable Operator operator,
                       BooleanSupplier active, Runnable refresh) {
        Search search = points.get(hit);
        if (search == null || !active.getAsBoolean() || !nearby(p, hit)) return;
        var clock = search.crate().clock(catalog, search.point().type());
        Runnable open = () -> show(p, hit, search, bag, luck, active, refresh);
        pending.remove(p);
        if (clock.ready()) open.run();
        else {
            menu.close(p);
            pending.put(p, new Pending(hit, clock, operator, active, open));
            p.sendActionBar(Component.text(clock.status()));
        }
    }

    private void show(Player p, Entity hit, Search search, Cargo bag, @Nullable PersonalLuck luck,
                      BooleanSupplier active, Runnable refresh) {
        var opened = search.crate().open(luck, search.point().type(), search.point().zone(),
                ThreadLocalRandom.current(), System.currentTimeMillis(),
                view -> display(p, hit, search, bag, luck, active, refresh, view));
        if (opened != null && opened.firstDisplay() && !salvage.containsKey(hit)) firstSearch.accept(p.getUuid());
    }

    private boolean display(Player p, Entity hit, Search search, Cargo bag, @Nullable PersonalLuck luck,
                            BooleanSupplier active, Runnable refresh, Crate.View view) {
        var contents = view.items();
        if (contents.isEmpty()) {
            menu.close(p);
            Entity model = salvage.remove(hit);
            if (model != null) {
                points.remove(hit);
                hit.remove();
                model.remove();
            }
            p.sendMessage("箱子已空。");
            return true;
        }
        return menu.show(p, search.name(), contents, hit, () -> nearby(p, hit) && active.getAsBoolean(), index -> {
            if (view.stale()) {
                p.sendMessage("箱内物品已变化，请重新选择。");
            } else if (view.transfer(index, item -> bag.accept(item, p.getHeldSlot()))) {
                refresh.run();
                p.sendMessage("已放入行动背包，已用 " + bag.used() + "/" + bag.capacity() + " 格。");
            } else p.sendMessage("没有合适的空位，物资仍在箱内。");
            show(p, hit, search, bag, luck, active, refresh);
        });
    }
}
