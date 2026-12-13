package net.infnetwork.snowball.craftov.economy;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.item.ItemDef;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.List;
import java.util.Map;

import static net.infnetwork.snowball.craftov.economy.HideoutTable.*;

/**
 * The hideout: facilities built and upgraded with money and salvage. The generator gates the rest;
 * the workbench turns parts into ammunition, the med station turns supplies into medicine, both in
 * real time (it keeps running while offline), and the intel centre earns money by the hour.
 * Materials come from the stash first, then from what the player carries; products go to the mailbox.
 */
public final class HideoutService {

    private final CraftovPlugin plugin;

    public HideoutService(CraftovPlugin plugin) {
        this.plugin = plugin;
    }

    public int level(Profile profile, String facility) {
        return profile.hideout.getOrDefault(facility, 0);
    }

    // ------------------------------------------------------------------ materials

    /** How many of an item the player has in the stash and on them. */
    public int have(Player player, String id) {
        Profile profile = plugin.profiles().get(player);
        int n = 0;
        for (ItemRecord record : profile.stash) {
            if (id.equals(record.id)) {
                n += record.amount;
            }
        }
        for (org.bukkit.inventory.ItemStack stack : player.getInventory().getStorageContents()) {
            ItemDef def = plugin.items().defOf(stack);
            if (def != null && def.id().equals(id)) {
                n += stack.getAmount();
            }
        }
        return n;
    }

    public boolean affordable(Player player, Cost cost) {
        if (plugin.profiles().get(player).money < cost.money()) {
            return false;
        }
        for (Map.Entry<String, Integer> e : cost.items().entrySet()) {
            if (have(player, e.getKey()) < e.getValue()) {
                return false;
            }
        }
        return true;
    }

    private void pay(Player player, Cost cost) {
        Profile profile = plugin.profiles().get(player);
        profile.money -= cost.money();
        for (Map.Entry<String, Integer> e : cost.items().entrySet()) {
            int need = e.getValue();
            for (Iterator<ItemRecord> it = profile.stash.iterator(); it.hasNext() && need > 0; ) {
                ItemRecord record = it.next();
                if (!e.getKey().equals(record.id)) {
                    continue;
                }
                int take = Math.min(need, record.amount);
                record.amount -= take;
                need -= take;
                if (record.amount <= 0) {
                    it.remove();
                }
            }
            if (need > 0) {
                plugin.carry().takeItem(player, e.getKey(), need);
            }
        }
        plugin.profiles().markDirty(player.getUniqueId());
    }

    /** "◈20,000 · 一号电池 ×3 (2/3)" with red for what is missing. */
    public String describe(Player player, Cost cost) {
        Profile profile = plugin.profiles().get(player);
        StringBuilder out = new StringBuilder((profile.money >= cost.money() ? "<accent>" : "<danger>") + "◈" + Text.money(cost.money()));
        for (Map.Entry<String, Integer> e : cost.items().entrySet()) {
            ItemDef def = plugin.registry().get(e.getKey());
            int has = have(player, e.getKey());
            out.append(" <muted>· ").append(has >= e.getValue() ? "<text>" : "<danger>")
                    .append(def == null ? e.getKey() : Text.escape(def.name())).append(" ×").append(e.getValue())
                    .append(" <muted>(").append(has).append(")");
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ actions

    /** Null on success, otherwise why not. */
    public @Nullable String upgrade(Player player, Facility facility) {
        Profile profile = plugin.profiles().get(player);
        int level = level(profile, facility.id());
        if (level >= facility.maxLevel()) {
            return "已经满级";
        }
        if (!facility.id().equals("generator") && level(profile, "generator") < level + 1) {
            return "需要发电机 Lv." + (level + 1);
        }
        Cost cost = facility.upgrades().get(level);
        if (!affordable(player, cost)) {
            return "材料或块币不足";
        }
        pay(player, cost);
        if (facility.id().equals("intel") && level == 0) {
            profile.intelSince = System.currentTimeMillis();
        } else if (facility.id().equals("intel")) {
            claimIntel(player); // bank what the old level earned before the rate changes
        }
        profile.hideout.put(facility.id(), level + 1);
        plugin.profiles().markDirty(player.getUniqueId());
        return null;
    }

    public @Nullable String start(Player player, Facility facility, Recipe recipe) {
        Profile profile = plugin.profiles().get(player);
        if (level(profile, facility.id()) < recipe.level()) {
            return "需要" + facility.name() + " Lv." + recipe.level();
        }
        if (profile.crafts.containsKey(facility.id())) {
            return "正在制作中";
        }
        if (!affordable(player, recipe.cost())) {
            return "材料或块币不足";
        }
        pay(player, recipe.cost());
        Profile.Craft craft = new Profile.Craft();
        craft.recipe = recipe.id();
        craft.endsAt = System.currentTimeMillis() + recipe.minutes() * 60_000L;
        profile.crafts.put(facility.id(), craft);
        plugin.profiles().markDirty(player.getUniqueId());
        return null;
    }

    /** Collects a finished product into the mailbox; false if nothing is ready. */
    public boolean collect(Player player, Facility facility) {
        Profile profile = plugin.profiles().get(player);
        Profile.Craft craft = profile.crafts.get(facility.id());
        if (craft == null || System.currentTimeMillis() < craft.endsAt) {
            return false;
        }
        Recipe recipe = recipe(facility, craft.recipe);
        profile.crafts.remove(facility.id());
        if (recipe != null) {
            mail(profile, recipe.output(), recipe.amount());
        }
        plugin.profiles().markDirty(player.getUniqueId());
        return true;
    }

    private void mail(Profile profile, String id, int amount) {
        ItemDef def = plugin.registry().get(id);
        int stack = def == null ? amount : Math.max(1, def.maxStack());
        while (amount > 0) {
            int n = Math.min(stack, amount);
            ItemRecord record = new ItemRecord(id, n);
            profile.mailbox.add(record);
            amount -= n;
        }
    }

    /** Money the intel centre has earned since it was last emptied (capped at a day). */
    public long intelPending(Profile profile) {
        int level = level(profile, "intel");
        if (level <= 0 || profile.intelSince <= 0) {
            return 0;
        }
        double hours = Math.min(24, (System.currentTimeMillis() - profile.intelSince) / 3_600_000.0);
        return Math.round(income(level) * hours);
    }

    public long intelRate(Profile profile) {
        return income(level(profile, "intel"));
    }

    /**
     * Intel centre income per hour at {@code level} (hideout.intel-income, level 0 first). At most
     * a day's worth adds up: 96,000 at level 3, about two thirds of a median 常规 raid in
     * tools/econ/ev.py, as the old 240,000 a day was of the old one (three fifths).
     */
    private long income(int level) {
        List<Long> rates = plugin.getConfig().getLongList("hideout.intel-income");
        if (rates.isEmpty()) {
            rates = INCOME;
        }
        return rates.get(Math.max(0, Math.min(level, rates.size() - 1)));
    }

    public long claimIntel(Player player) {
        Profile profile = plugin.profiles().get(player);
        long amount = intelPending(profile);
        profile.money += amount;
        profile.intelSince = System.currentTimeMillis();
        plugin.profiles().markDirty(player.getUniqueId());
        return amount;
    }
}
