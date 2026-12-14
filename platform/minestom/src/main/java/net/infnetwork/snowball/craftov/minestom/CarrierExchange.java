package net.infnetwork.snowball.craftov.minestom;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader;
import net.infnetwork.snowball.craftov.profile.Profile;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** A packed replacement changes both the stash and a whole zone of the displayed loadout. */
final class CarrierExchange {
    private static final Gson SNAPSHOT = new GsonBuilder().excludeFieldsWithModifiers(Modifier.STATIC).create();
    private record Offer(int slot, @Nullable ItemRecord original, JsonElement contents) {}

    private final @Nullable Profile owner;
    private final Map<Integer, ItemRecord> equipment;
    private final Map<Integer, Offer> offers = new HashMap<>();
    private final LootCatalog catalog;

    CarrierExchange(@Nullable Profile owner, LootCatalog catalog, List<ItemRecord> displayed, Iterable<Integer> visible) {
        this.owner = owner;
        this.catalog = catalog;
        equipment = owner == null ? Map.of() : Map.copyOf(owner.loadout);
        for (int index : visible) {
            var item = displayed.get(index);
            int slot = slotFor(item);
            if (slot >= 0) {
                var original = owner != null && index < owner.stash.size() ? owner.stash.get(index) : null;
                offers.put(index, new Offer(slot, original, SNAPSHOT.toJsonTree(item)));
            }
        }
    }

    private int slotFor(ItemRecord item) {
        return switch (catalog.category(item.id)) {
            case BACKPACK -> Cargo.PACK;
            case RIG -> Cargo.RIG;
            default -> -1;
        };
    }

    int slot(int index, ItemRecord current) {
        var offer = offers.get(index);
        return offer == null ? slotFor(current) : offer.slot;
    }

    boolean matches(@Nullable Profile current, Cargo cargo, CarrySnapshot carry, int index) {
        if (owner == null || current != owner || cargo.inRaid() || owner.activeRaid != null || owner.deployment != null
                || cargo.stashLimit() != owner.stashCapacity || !equipment.equals(owner.loadout)
                || !carry.matches(cargo) || !carry.matches(owner.loadout)) return false;
        if (cargo.stash().size() != owner.stash.size()) return false;
        if (index < 0) return true;
        var offer = offers.get(index);
        return offer != null && offer.original != null && index < owner.stash.size() && owner.stash.get(index) == offer.original
                && offer.contents.equals(SNAPSHOT.toJsonTree(offer.original))
                && offer.contents.equals(SNAPSHOT.toJsonTree(cargo.stash().get(index)));
    }

    Trade order(int index, int slot, boolean equip) {
        return plan(bag -> index < 0 ? bag.deposit(slot) : bag.withdraw(index, equip),
                index < 0 ? "容器和内容已入库。" : "已取出容器，配装已保存。");
    }

    Trade move(int from, int to) {
        return plan(bag -> bag.move(from, to), "已更换容器，配装已保存。");
    }

    private Trade plan(Predicate<Cargo> change, String success) {
        // Work only on detached item trees. Trade publishes the loadout and stash in the
        // same profile write and restores both original references if that write fails.
        return new Trade(java.util.Objects.requireNonNull(owner), draft -> {
            var plan = new Cargo(catalog, draft, false);
            if (!SNAPSHOT.toJsonTree(plan.stash()).equals(SNAPSHOT.toJsonTree(draft.stash))) {
                return new Trader.Result(false, "仓库记录已变化，请重新打开仓库。");
            }
            if (!change.test(plan)) return new Trader.Result(false, "无法移动，请检查容器内容、物品编号和仓库容量。");
            // Keep the plan's exact ordering and leave unrelated profile stores untouched.
            draft.stash = new ArrayList<>(plan.stash());
            draft.loadout.clear();
            for (int cell = 0; cell <= Cargo.HEAD; cell++) {
                if (plan.at(cell) != null) draft.loadout.put(cell, plan.at(cell));
            }
            return new Trader.Result(true, success);
        });
    }
}
