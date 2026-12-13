package net.infnetwork.snowball.craftov.minestom.loot;

import net.infnetwork.snowball.craftov.minestom.world.Worlds.CratePoint;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.entity.metadata.other.InteractionMeta;
import net.minestom.server.instance.Instance;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One raid's physical search points and their lazily rolled contents. Terrain is never modified. */
public final class Crates {
    // Both parts are fixed for the lifetime of the raid. Minestom still integrates velocity for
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
    private final CrateMenu menu;

    public Crates(Instance instance, List<CratePoint> locations, String tier, LootCatalog catalog, CrateMenu menu,
                  Consumer<UUID> firstSearch) {
        this.firstSearch = firstSearch;
        this.menu = menu;
        for (CratePoint point : locations) {
            var def = catalog.container(point.type());
            if (def == null) continue;
            Entity hit = new Marker(EntityType.INTERACTION);
            var meta = (InteractionMeta) hit.getEntityMeta();
            meta.setWidth(def.width());
            meta.setHeight(def.height());
            hit.setBoundingBox(def.width(), def.height(), def.width());
            hit.setInstance(instance, point.pos());
            points.put(hit, new Search(def.name(), point, new Crate(() -> catalog.roll(point.type(), tier, point.zone(),
                    ThreadLocalRandom.current()))));
            if (def.model().isBlank() || def.model().equals("none")) continue;
            Entity model = new Marker(EntityType.ITEM_DISPLAY);
            var visual = (ItemDisplayMeta) model.getEntityMeta();
            visual.setItemStack(ItemStack.of(Material.CHEST).with(DataComponents.ITEM_MODEL, def.model()));
            visual.setDisplayContext(ItemDisplayMeta.DisplayContext.FIXED);
            visual.setScale(new Vec(def.scale(), def.scale(), def.scale()));
            visual.setViewRange(1.2f);
            model.setInstance(instance, point.pos().add(0, 0.5, 0));
        }
    }

    private boolean nearby(Player p, Entity hit) {
        return !hit.isRemoved() && hit.getInstance() == p.getInstance() && p.getPosition().distanceSquared(hit.getPosition()) <= 20.25;
    }

    public void search(Player p, Entity hit, Cargo bag, @Nullable PersonalLuck luck, BooleanSupplier active, Runnable refresh) {
        Search search = points.get(hit);
        if (search == null || !active.getAsBoolean() || !nearby(p, hit)) return;
        var view = search.crate().view(luck, search.point().type(), search.point().zone(),
                ThreadLocalRandom.current(), System.currentTimeMillis());
        var contents = view.items();
        if (contents.isEmpty()) {
            menu.close(p);
            p.sendMessage("箱子已空。");
        } else if (!menu.show(p, search.name(), contents, index -> {
            if (!active.getAsBoolean() || !nearby(p, hit)) {
                menu.close(p);
                return;
            }
            if (view.stale()) {
                p.sendMessage("箱内物品已变化，请重新选择。");
            } else if (view.transfer(index, item -> bag.accept(item, p.getHeldSlot()))) {
                refresh.run();
                p.sendMessage("已放入行动背包，已用 " + bag.used() + "/" + bag.capacity() + " 格。");
            } else p.sendMessage("没有合适的空位，物资仍在箱内。");
            search(p, hit, bag, luck, active, refresh);
        })) return;
        if (search.crate().firstDisplay()) firstSearch.accept(p.getUuid());
    }
}
