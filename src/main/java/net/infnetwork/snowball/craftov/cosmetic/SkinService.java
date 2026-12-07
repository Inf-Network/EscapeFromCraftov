package net.infnetwork.snowball.craftov.cosmetic;

import io.papermc.paper.datacomponent.DataComponentTypes;
import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.inventory.CarryService;
import net.infnetwork.snowball.craftov.item.ItemDef;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.util.Text;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.jspecify.annotations.Nullable;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Knife skins (#106): another look for a kind of knife, three for each of the four knives. A skin
 * is never an item. The profile keeps which skins the player owns ({@link Profile#skins}, or all of
 * them while {@code skins.own-all} is on) and which one each kind of knife wears
 * ({@link Profile#knifeSkins}); the knife itself stays the plain item it always was, so a skin can
 * never be stored, sold, listed, put in the secure container, left in a body or lost, and changing
 * knives, dying or logging out leaves the choice where it was.
 * <p>
 * The look is the knife's item model and nothing else: whatever knife is in the melee slot gets the
 * model of its skin ({@code craftov:knife_skin/<id>}, which the resource pack has for every skin:
 * first and third person, the inspect frames, the icon and the knife on the ground) and the skin's
 * name after its own. Records keep neither, so the same knife taken out of the stash, rebuilt from
 * the loadout or handed to someone else shows its own look until it is in a melee slot again, then
 * that player's choice. A sweep every other tick puts it right, so every path a knife can take
 * into the slot is covered without each one having to know about skins. The few paths that copy
 * a stack out of the inventory as it is, rather than through its record (a crate in a raid, a
 * body), take the skin off with {@link #undress}.
 * <p>
 * Skins are priced in 点券 ({@link net.infnetwork.snowball.craftov.economy.PointsBank}), never in
 * 块币. Buying stays closed ({@code skins.shop-open}) until the server's global 点券 is plugged in.
 * <p>
 * The 外观 menu can preview any skin's inspect: the menu closes, the knife in the melee slot takes
 * the skin's look and is inspected once, and the menu comes back when the inspect has run its
 * course (anything that cuts it short ends the preview there, and F starting it over does not
 * make the preview last longer; a raid that starts meanwhile ends it too).
 */
public final class SkinService implements Listener {

    /** Item definitions of the skins in the resource pack: craftov:knife_skin/&lt;id&gt;. */
    public static final String MODEL_PREFIX = "craftov:knife_skin/";
    /** Ticks between the menu closing for a preview and the inspect starting: the knife comes up first. */
    private static final int PREVIEW_DELAY = 3;

    private final CraftovPlugin plugin;
    /** Every skin, in skins.yml order (the menu's). */
    private final Map<String, SkinDef> skins = new LinkedHashMap<>();
    private final Map<UUID, Preview> previews = new HashMap<>();
    /** Knife names as MiniMessage -> parsed, for the sweep (it compares every melee knife every other tick). */
    private final Map<String, Component> names = new HashMap<>();

    /**
     * A preview of {@code skin} (null: the knife's own look) on {@code knife}: its inspect started
     * at tick {@code start} (-1 while the knife is still coming up); {@code back} reopens the menu
     * once it has run its course.
     */
    private record Preview(String knife, @Nullable String skin, long start, Runnable back) {
    }

    public SkinService(CraftovPlugin plugin) {
        this.plugin = plugin;
        load();
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 2L, 2L);
    }

    /** Reads the catalogue from the jar; a skin of a knife items.yml does not have is left out. */
    private void load() {
        try (InputStream in = plugin.getResource("skins.yml")) {
            if (in == null) {
                plugin.getLogger().warning("skins.yml is missing from the jar: there are no knife skins.");
                return;
            }
            ConfigurationSection root = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getConfigurationSection("skins");
            if (root == null) {
                return;
            }
            for (String id : root.getKeys(false)) {
                ConfigurationSection s = root.getConfigurationSection(id);
                if (s == null) {
                    continue;
                }
                skins.put(id, new SkinDef(id, s.getString("knife", ""), s.getString("name", id), s.getString("lore", ""),
                        Math.max(0, s.getLong("price", 0)), Math.max(0, s.getLong("coins", 0))));
            }
        } catch (java.io.IOException ex) {
            plugin.getLogger().warning("Could not read skins.yml: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ catalogue

    public Collection<SkinDef> all() {
        return skins.values();
    }

    public @Nullable SkinDef get(@Nullable String id) {
        return id == null ? null : skins.get(id);
    }

    /** The skins of one kind of knife, in menu order. */
    public List<SkinDef> forKnife(String knife) {
        List<SkinDef> out = new ArrayList<>();
        for (SkinDef skin : skins.values()) {
            if (skin.knife().equals(knife)) {
                out.add(skin);
            }
        }
        return out;
    }

    /** The knives that have skins, in menu order (only those items.yml knows as melee weapons). */
    public List<ItemDef> knives() {
        List<ItemDef> out = new ArrayList<>();
        for (SkinDef skin : skins.values()) {
            ItemDef def = plugin.registry().get(skin.knife());
            if (def != null && def.isMelee() && !out.contains(def)) {
                out.add(def);
            }
        }
        return out;
    }

    public long price(SkinDef skin) {
        return Math.max(0, plugin.getConfig().getLong("skins.prices." + skin.id(), skin.price()));
    }

    /** What the skin costs in 块币 (skins.coin-prices.&lt;id&gt;, else skins.yml coins), 0 when it is sold for 点券. */
    public long coins(SkinDef skin) {
        return Math.max(0, plugin.getConfig().getLong("skins.coin-prices." + skin.id(), skin.coins()));
    }

    /** The price as the menus show it: 块币 or 点券. */
    public String priceText(SkinDef skin) {
        long coins = coins(skin);
        return coins > 0 ? "<accent>◈" + net.infnetwork.snowball.craftov.util.Text.money(coins) : "<info>点券 " + net.infnetwork.snowball.craftov.util.Text.money(price(skin));
    }

    public boolean ownAll() {
        return plugin.getConfig().getBoolean("skins.own-all", false);
    }

    public boolean shopOpen() {
        return plugin.getConfig().getBoolean("skins.shop-open", false);
    }

    public boolean owns(Profile profile, SkinDef skin) {
        return ownAll() || profile.skins.contains(skin.id());
    }

    /** The skin this kind of knife wears for the player, or null for its own look (also when no longer owned). */
    public @Nullable SkinDef selected(Profile profile, String knife) {
        SkinDef skin = get(profile.knifeSkins.get(knife));
        return skin != null && skin.knife().equals(knife) && owns(profile, skin) ? skin : null;
    }

    // ------------------------------------------------------------------ choosing and buying

    /**
     * Puts {@code skin} (null: the knife's own look) on every knife of the kind {@code knife} the
     * player will carry. Null when done, otherwise why not.
     */
    public @Nullable String equip(Player player, String knife, @Nullable SkinDef skin) {
        ItemDef def = plugin.registry().get(knife);
        if (def == null || !def.isMelee()) {
            return "没有这把刀";
        }
        Profile profile = plugin.profiles().get(player);
        if (skin != null) {
            if (!skin.knife().equals(knife)) {
                return "这个皮肤不属于" + def.name();
            }
            if (!owns(profile, skin)) {
                return "还没有拥有这个皮肤";
            }
            profile.knifeSkins.put(knife, skin.id());
        } else {
            profile.knifeSkins.remove(knife);
        }
        plugin.profiles().markDirty(player.getUniqueId());
        apply(player);
        return null;
    }

    /**
     * Buys a skin: for 块币 when it has a coin price (the starter knife's, owner 12-07), otherwise for
     * 点券 while the shop is open. Only for a knife the player has. Null when bought, otherwise why not.
     */
    public @Nullable String buy(Player player, SkinDef skin) {
        Profile profile = plugin.profiles().get(player);
        if (owns(profile, skin)) {
            return "已经拥有这个皮肤";
        }
        if (!plugin.knives().owns(profile, skin.knife())) {
            return "先解锁这把刀";
        }
        long coins = coins(skin);
        if (coins > 0) {
            if (profile.money < coins) {
                return "块币不足，需要 ◈" + net.infnetwork.snowball.craftov.util.Text.money(coins);
            }
            profile.money -= coins;
            profile.skins.add(skin.id());
            plugin.profiles().markDirty(player.getUniqueId());
            plugin.profiles().saveNow(player.getUniqueId());
            plugin.getLogger().info(player.getName() + " bought the knife skin " + skin.id() + " for " + coins + " coins");
            return null;
        }
        if (!shopOpen()) {
            return "点券商店暂未开放";
        }
        long price = price(skin);
        String error = plugin.points().take(player.getUniqueId(), price, "knife skin " + skin.id());
        if (error != null) {
            return error;
        }
        profile.skins.add(skin.id());
        plugin.profiles().markDirty(player.getUniqueId());
        plugin.getLogger().info(player.getName() + " bought the knife skin " + skin.id() + " for " + price + " points");
        return null;
    }

    // ------------------------------------------------------------------ the look

    /**
     * Gives the knife in the player's melee slot the look it should have now: the previewed one,
     * else the player's skin for that knife, else its own. Changes the stack only when it is wrong,
     * since every change makes the client lower and raise a knife in hand.
     */
    public void apply(Player player) {
        PlayerInventory inv = player.getInventory();
        ItemStack knife = inv.getItem(CarryService.MELEE_SLOT);
        ItemDef def = plugin.items().defOf(knife);
        if (knife == null || def == null || !def.isMelee()) {
            return;
        }
        SkinDef worn = selected(plugin.profiles().get(player), def.id());
        Preview preview = previews.get(player.getUniqueId());
        Key model;
        if (preview != null) {
            SkinDef skin = get(preview.skin);
            ItemDef previewed = plugin.registry().get(preview.knife);
            model = Key.key(skin != null ? skin.model() : (previewed != null ? previewed : def).model());
        } else {
            model = Key.key(worn != null ? worn.model() : def.model());
        }
        // The name says which knife this is and the skin it wears (not the one a preview shows).
        String label = def.coloredName() + (worn != null ? " <muted>· " + Text.escape(worn.name()) : "");
        Component name = names.computeIfAbsent(label, Text::mm);
        if (model.equals(knife.getData(DataComponentTypes.ITEM_MODEL)) && name.equals(knife.getData(DataComponentTypes.ITEM_NAME))) {
            return;
        }
        ItemStack copy = knife.clone();
        copy.setData(DataComponentTypes.ITEM_MODEL, model);
        copy.setData(DataComponentTypes.ITEM_NAME, name);
        inv.setItem(CarryService.MELEE_SLOT, copy);
    }

    /**
     * The knife as it is without a skin, for a stack copied out of a player's inventory rather than
     * rebuilt from its record: the knife they put into a crate, or one that goes into their body.
     * The skin is the owner's look, never the knife's, so whoever picks it up must not see it.
     * Anything else, and a knife that already looks its own, comes back as it is.
     */
    public @Nullable ItemStack undress(@Nullable ItemStack stack) {
        ItemDef def = plugin.items().defOf(stack);
        if (stack == null || def == null || !def.isMelee()) {
            return stack;
        }
        Key model = Key.key(def.model());
        Component name = names.computeIfAbsent(def.coloredName(), Text::mm);
        if (model.equals(stack.getData(DataComponentTypes.ITEM_MODEL)) && name.equals(stack.getData(DataComponentTypes.ITEM_NAME))) {
            return stack;
        }
        ItemStack plain = stack.clone();
        plain.setData(DataComponentTypes.ITEM_MODEL, model);
        plain.setData(DataComponentTypes.ITEM_NAME, name);
        return plain;
    }

    // ------------------------------------------------------------------ preview

    /**
     * Shows {@code skin} (null: the knife's own look) of {@code knife} on the player's melee knife
     * and inspects it once; {@code back} runs when the inspect has run its course. Null when it
     * starts, otherwise why not.
     */
    public @Nullable String preview(Player player, String knife, @Nullable SkinDef skin, Runnable back) {
        if (plugin.raids().raidOf(player) != null) {
            return "行动中无法预览";
        }
        if (!plugin.carry().isMelee(player.getInventory().getItem(CarryService.MELEE_SLOT))) {
            return "近战格里没有刀";
        }
        ItemDef def = plugin.registry().get(knife);
        if (def == null || !def.isMelee() || skin != null && !skin.knife().equals(knife)) {
            return "没有这把刀";
        }
        player.closeInventory();
        int from = player.getInventory().getHeldItemSlot();
        if (from != CarryService.MELEE_SLOT) {
            // As if the player pressed 3: a gun in hand is put away and its light goes off, a med in
            // use stops (the listeners of the event), and only then is the knife taken out.
            if (!new PlayerItemHeldEvent(player, from, CarryService.MELEE_SLOT).callEvent()) {
                return "现在不能切换到刀";
            }
            player.getInventory().setHeldItemSlot(CarryService.MELEE_SLOT);
        }
        Preview preview = new Preview(knife, skin == null ? null : skin.id(), -1, back);
        previews.put(player.getUniqueId(), preview);
        apply(player);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (previews.get(player.getUniqueId()) != preview || !player.isOnline()) {
                return;
            }
            if (player.getInventory().getHeldItemSlot() != CarryService.MELEE_SLOT || plugin.raids().raidOf(player) != null
                    || plugin.inspect().inspectNow(player) != null) {
                end(player);
                return;
            }
            // The tick the inspect started, the same one InspectService counts its end from.
            previews.put(player.getUniqueId(), new Preview(knife, preview.skin, Bukkit.getCurrentTick(), back));
        }, PREVIEW_DELAY);
        return null;
    }

    /** Ends a preview: the knife takes its own look (or the player's skin) again. */
    private void end(Player player) {
        if (previews.remove(player.getUniqueId()) != null) {
            apply(player);
        }
    }

    private void tick() {
        long now = Bukkit.getCurrentTick();
        int inspectTicks = Math.max(1, plugin.getConfig().getInt("combat.melee.inspect-ticks", 50));
        for (Iterator<Map.Entry<UUID, Preview>> it = previews.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Preview> entry = it.next();
            Preview preview = entry.getValue();
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null) {
                it.remove();
                continue;
            }
            // A raid that starts during a preview (the player was queued) gets the knife as they wear it.
            if (plugin.raids().raidOf(player) != null) {
                it.remove();
                apply(player);
                continue;
            }
            if (preview.start < 0) {
                continue; // the knife is still coming up
            }
            // A preview lasts one inspect: over when that has run its course (the menu comes back) or
            // was cut short. F starts the inspect over but not the preview, which then ends at the
            // same tick, so tapping F cannot keep a skin (one the player may not own) on for good.
            boolean running = plugin.inspect().inspecting(player);
            boolean ranOut = now >= preview.start + inspectTicks;
            if (running && !ranOut) {
                continue;
            }
            it.remove();
            apply(player);
            if (!running && ranOut
                    && player.getOpenInventory().getTopInventory().getType() == org.bukkit.event.inventory.InventoryType.CRAFTING) {
                preview.back.run();
            }
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            apply(player);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        previews.remove(event.getPlayer().getUniqueId());
    }
}
