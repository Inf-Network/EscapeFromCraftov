package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.minestom.world.Worlds.CratePoint;
import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.kyori.adventure.text.Component;
import net.minestom.server.coordinate.Pos;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.other.InteractionMeta;
import net.minestom.server.instance.Instance;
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
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.random.RandomGenerator;

/** One raid's physical search points and their lazily rolled contents. Terrain is never modified. */
public final class Crates {
    // Only explicit moves can change a marker. Minestom still integrates velocity for
    // no-gravity entities with physics disabled. Keep its viewer, scheduler and interaction paths.
    static class Marker extends Entity {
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
    private final LootPickups pickups = new LootPickups();
    private final BiConsumer<Player, List<LootPickups.Find>> found;
    private final Map<Entity, Search> points = new HashMap<>();
    private final List<Drop> targets = new ArrayList<>();
    private final Instance instance;
    private final Map<Entity, Entity> salvage = new HashMap<>();
    private final String tier;
    private final CrateMenu menu;
    private final LootCatalog catalog;
    private final Predicate<Player> loaded;
    private static final class Pending {
        final Entity hit;
        final SearchClock clock;
        final Crate crate;
        final @Nullable Operator operator;
        final BooleanSupplier active;
        final BooleanSupplier redraw;
        boolean emptyHandoff;
        int displayed = -1;
        int revision = -1;

        Pending(Entity hit, SearchClock clock, Crate crate, @Nullable Operator operator,
                BooleanSupplier active, BooleanSupplier redraw) {
            this.hit = hit;
            this.clock = clock;
            this.crate = crate;
            this.operator = operator;
            this.active = active;
            this.redraw = redraw;
        }
    }
    private final Map<Player, Pending> pending = new LinkedHashMap<>();

    public Crates(Instance instance, List<CratePoint> locations, String tier, LootCatalog catalog, CrateMenu menu,
                  Consumer<UUID> firstSearch) {
        this(instance, locations, tier, catalog, menu, firstSearch, (player, items) -> {});
    }

    public Crates(Instance instance, List<CratePoint> locations, String tier, LootCatalog catalog, CrateMenu menu,
                  Consumer<UUID> firstSearch, BiConsumer<Player, List<LootPickups.Find>> found) {
        this(instance, locations, tier, catalog, menu, firstSearch, found, player -> false);
    }

    public Crates(Instance instance, List<CratePoint> locations, String tier, LootCatalog catalog, CrateMenu menu,
                  Consumer<UUID> firstSearch, BiConsumer<Player, List<LootPickups.Find>> found, Predicate<Player> loaded) {
        this.instance = instance;
        this.loaded = loaded;
        this.found = found;
        this.tier = tier;
        this.firstSearch = firstSearch;
        this.catalog = catalog;
        this.menu = menu;
        for (CratePoint point : locations) add(point, ThreadLocalRandom.current());
    }

    /** Only on a pack reply. The instance owns display lifetime, including relocated drops. */
    public void packChanged(Player viewer) {
        if (!viewer.isOnline() || viewer.getInstance() != instance || !instance.isRegistered()) return;
        for (Entity entity : instance.getEntities()) {
            if (entity instanceof CrateVisual visual) visual.refresh(viewer);
        }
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
            return points.get(hit).crate().takeBest(catalog, pickups);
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
            pending.entrySet().removeIf(e -> e.getValue().hit == hit
                    && (!nearby(e.getKey(), hit) || !e.getValue().active.getAsBoolean()));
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

    public void leavePlayer(Pos pos, String name, List<ItemRecord> contents) {
        pickups.playerRemains(contents);
        leave(pos, name, contents);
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
        var model = new CrateVisual(body ? null : def.model(), body ? 0.65 : def.scale(), loaded);
        model.setInstance(instance, point.pos().add(0, body ? 0.25 : 0.5, 0));
        if (body) salvage.put(hit, model);
        return new Drop(hit, model);
    }

    public String prompt(Player viewer, Entity hit, @Nullable PersonalLuck luck) {
        Search search = points.get(hit);
        if (search == null || !nearby(viewer, hit)) return "";
        return hint(search.crate(), search.name(), catalog.rolled(search.point().type()), luck);
    }

    static String hint(Crate crate, String name, boolean timed, @Nullable PersonalLuck luck) {
        // A resident may take every stack before a player ever starts a search clock.
        if (crate.depleted()) {
            if (luck != null && luck.offered(crate)) return "[右键] 打开 " + name;
            return timed ? "箱子已空 · [潜行+右键] 寄放" : "";
        }
        return (timed && !crate.searched() ? "[右键] 搜索 " : "[右键] 打开 ") + name;
    }

    private boolean nearby(Player p, Entity hit) {
        return !hit.isRemoved() && hit.getInstance() == instance && p.getInstance() == instance
                && p.getPosition().distanceSquared(hit.getPosition()) <= 20.25;
    }

    public void cancel(Player player) {
        var job = pending.remove(player);
        if (job != null && menu.viewing(player, job.hit)) menu.close(player);
    }

    public void tick(long now) {
        var it = pending.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            var player = entry.getKey();
            var job = entry.getValue();
            boolean looking = menu.viewing(player, job.hit);
            if (!job.active.getAsBoolean() || !nearby(player, job.hit)) {
                it.remove();
                if (looking) menu.close(player);
                continue;
            }
            if (!looking && (job.displayed >= 0 || player.getOpenInventory() != null)) {
                it.remove();
                continue;
            }
            boolean ready = job.clock.advance(now, job.operator);
            int revealed = job.clock.revealed();
            // Compare the viewer's last render, not just this call to advance. Another
            // viewer may already have advanced the shared clock during the same tick.
            if ((ready || revealed > 0 || looking) && (revealed != job.displayed || job.revision != job.crate.revision())
                    && !job.redraw.getAsBoolean()) {
                it.remove();
                continue;
            }
            if (!ready && now % 5 == 0) player.sendActionBar(Component.text(job.clock.status()));
        }
    }

    public void search(Player p, Entity hit, Cargo bag, @Nullable PersonalLuck luck, @Nullable Operator operator,
                       BooleanSupplier active, Runnable refresh) {
        Search search = points.get(hit);
        if (search == null || !active.getAsBoolean() || !nearby(p, hit)) return;
        var clock = search.crate().clock(catalog, search.point().type());
        cancel(p);
        menu.close(p);
        var job = new Pending(hit, clock, search.crate(), operator, active,
                () -> show(p, hit, search, bag, luck, active, refresh, true, null));
        job.emptyHandoff = p.isSneaking() && clock.ready() && search.crate().depleted() && catalog.rolled(search.point().type());
        pending.put(p, job);
        // A zero-item preview contains only search controls. It must be the first frame even
        // for a single-item roll, so the client can animate the transition into the result.
        if (!show(p, hit, search, bag, luck, active, refresh, false, null)) pending.remove(p);
        else if (!clock.ready()) p.sendActionBar(Component.text(clock.status()));
    }

    private boolean show(Player p, Entity hit, Search search, Cargo bag, @Nullable PersonalLuck luck,
                         BooleanSupplier active, Runnable refresh, boolean reveal, CrateCursor.@Nullable Choice resume) {
        var job = pending.get(p);
        if (job == null || job.hit != hit) return false;
        var crate = search.crate();
        java.util.function.Predicate<Crate.View> display = view -> {
            if (!view.items().isEmpty()) job.emptyHandoff = false;
            if (view.items().isEmpty() && view.hidden() == 0 && !job.emptyHandoff) {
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
            CrateMenu.Transfer select = (slot, mode) -> {
                if (view.stale()) {
                    p.sendMessage("箱内物品已变化，请重新选择。");
                } else {
                    boolean secure = mode == CrateMenu.Pickup.SECURE;
                    int moved = pickups.collect(crate, view, slot, mode == CrateMenu.Pickup.ALL,
                            secure ? bag::protectFromCrate : item -> bag.pickUp(item, p.getHeldSlot()),
                            items -> found.accept(p, items));
                    if (moved > 0) {
                        refresh.run();
                        if (secure) p.sendMessage("已放入安全箱，已用 " + bag.secureUsed() + "/" + bag.secureLimit() + " 格。");
                        else p.sendMessage("已放入行动背包，已用 " + bag.used() + "/" + bag.capacity() + " 格。");
                    } else if (secure) p.sendMessage("无法存入安全箱，请检查物品类型和剩余容量。");
                    else if (view.items().isEmpty()) p.sendMessage("还没有发现物资。");
                    else p.sendMessage("没有合适的空位，物资仍在箱内。");
                }
                show(p, hit, search, bag, luck, active, refresh, false, null);
            };
            java.util.function.IntConsumer deposit = null;
            String type = search.point().type();
            var handoff = catalog.rolled(type) && !salvage.containsKey(hit)
                    ? new SharedDeposit(crate, catalog.cells(type)).snapshot(bag) : null;
            if (handoff != null) {
                deposit = from -> {
                    if (!view.stale() && crate.deposit(handoff, bag, from)) {
                        refresh.run();
                        p.sendMessage("已放入共享箱，其他玩家可以取走。");
                    } else p.sendMessage("无法放入共享箱，请检查物品来源和箱内空位。");
                    show(p, hit, search, bag, luck, active, refresh, false, null);
                };
            }
            var keys = new CrateKeys(bag, handoff);
            CrateMenu.NumberKey number = (slot, key, bottom) -> {
                if (view.stale()) p.sendMessage("箱内物品已变化，请重新选择。");
                else if (bottom) {
                    if (keys.swap(view, slot, key)) {
                        refresh.run();
                        p.sendMessage("已调整随身物资位置。");
                    } else p.sendMessage("无法换位，请检查格位类型和随身物资。");
                } else {
                    int moved = keys.take(crate, view, slot, key, pickups, items -> found.accept(p, items));
                    if (moved > 0) {
                        refresh.run();
                        p.sendMessage("已放入快捷栏第 " + (key + 1) + " 格，共 " + moved + " 件。");
                    } else p.sendMessage("无法放入该快捷栏，物品类型不符或原物品不可转交。");
                }
                show(p, hit, search, bag, luck, active, refresh, false, null);
            };
            var cursor = new CrateCursor(crate, view, bag, keys, handoff, pickups, items -> found.accept(p, items), catalog);
            var placement = new CrateMenu.CursorActions(cursor, resume, result -> {
                var remaining = result.remaining();
                if (result.moved()) {
                    refresh.run();
                    p.sendMessage(remaining == null ? "已放置物资，余量保留在原格。"
                            : "已放置物资，还可分放 " + remaining.amount() + " 件，点原格取消。");
                } else p.sendMessage("无法放置，请检查格位、来源和剩余容量。寄放请选空格或可合并的寄放物。");
                show(p, hit, search, bag, luck, active, refresh, false, remaining);
            });
            return menu.loot(p, search.name(), view, hit, () -> nearby(p, hit) && active.getAsBoolean(),
                    select, reveal, deposit, number, placement);
        };
        var opened = job.clock.ready()
                ? crate.open(luck, search.point().type(), search.point().zone(),
                        ThreadLocalRandom.current(), System.currentTimeMillis(), display)
                : crate.preview(luck, display);
        if (opened == null) return false;
        job.displayed = job.clock.revealed();
        job.revision = crate.revision();
        if (opened.firstDisplay() && !salvage.containsKey(hit)) firstSearch.accept(p.getUuid());
        return menu.viewing(p, hit);
    }
}
