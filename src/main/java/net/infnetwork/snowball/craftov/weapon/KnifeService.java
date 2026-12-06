package net.infnetwork.snowball.craftov.weapon;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.inventory.CarryService;
import net.infnetwork.snowball.craftov.item.ItemDef;
import net.infnetwork.snowball.craftov.item.ItemFactory;
import net.infnetwork.snowball.craftov.item.ItemRecord;
import net.infnetwork.snowball.craftov.item.Keys;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.util.Notify;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Knives (#214). A knife is never an item: the profile keeps which knives the player has unlocked
 * (the starter knife is everyone's) and which one they use ({@link Profile#knives},
 * {@link Profile#knife}), and hotbar key 3 always holds that one, built from the profile and marked
 * so that it has no stored form ({@link ItemFactory#isOwnedKnife}: no record, no value). So it never
 * goes into the stash, a rig or backpack, a pocket, the secure container, a crate, the mailbox, a
 * letter, the market or a body, is never thrown, never counts as gear value, and dying cannot take
 * it, since it was never carried into the raid as an item in the first place.
 * <p>
 * Knives are unlocked at the trader, once and for good ({@link #unlock}), and the knife in use is
 * changed in 外观, or by clicking key 3 in the inventory, outside a raid ({@link #use}). A knife item
 * that still turns up anywhere on a player (an old save, /cv give, the test catalogue) unlocks itself,
 * goes on key 3 and is gone as an item ({@link #claim}). Saves from before all this keep their
 * knives the same way: on login every knife in the loadout, stash, mailbox, letters, secure
 * container and an unfinished raid's snapshot is unlocked and taken out (the one on key 3 of the
 * loadout becomes the knife in use) and presets forget theirs ({@link #migrate}); the market hands
 * listed knives back as unlocks with the listing fee refunded (MarketService).
 * <p>
 * A sweep every other tick keeps it so whatever happened to the inventory: key 3 holds the knife in
 * use (in the player's skin for it, SkinService) and nothing else on the player is a knife.
 */
public final class KnifeService implements Listener {

    public static final String STARTER = "knife_starter";

    private final CraftovPlugin plugin;

    public KnifeService(CraftovPlugin plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                fix(player);
            }
        }, 2L, 2L);
    }

    // ------------------------------------------------------------------ catalogue and ownership

    /** Every knife items.yml has, in its order (the starter first). */
    public List<ItemDef> knives() {
        List<ItemDef> out = new ArrayList<>();
        for (ItemDef def : plugin.registry().all()) {
            if (def.isMelee()) {
                out.add(def);
            }
        }
        return out;
    }

    public boolean isKnife(@Nullable String id) {
        ItemDef def = id == null ? null : plugin.registry().get(id);
        return def != null && def.isMelee();
    }

    public boolean owns(Profile profile, String id) {
        return STARTER.equals(id) || profile.knives.contains(id);
    }

    /** The knife the player uses: their choice when they own it, else the starter knife (null only without one in items.yml). */
    public @Nullable ItemDef selected(Profile profile) {
        ItemDef def = plugin.registry().get(profile.knife);
        if (def != null && def.isMelee() && owns(profile, def.id())) {
            return def;
        }
        ItemDef starter = plugin.registry().get(STARTER);
        if (starter != null && starter.isMelee()) {
            return starter;
        }
        List<ItemDef> all = knives();
        return all.isEmpty() ? null : all.get(0);
    }

    /** What unlocking a knife costs in 块币: knives.prices.&lt;id&gt;, else what the trader charges for its value. */
    public long price(ItemDef def) {
        return Math.max(0, plugin.getConfig().getLong("knives.prices." + def.id(), plugin.traders().buyPrice(def)));
    }

    /** Unlocks a knife for 块币 at the trader. Null when unlocked, otherwise why not. */
    public @Nullable String unlock(Player player, ItemDef def) {
        if (!def.isMelee()) {
            return "这不是刀";
        }
        Profile profile = plugin.profiles().get(player);
        if (owns(profile, def.id())) {
            return "已经拥有" + def.name();
        }
        long price = price(def);
        if (profile.money < price) {
            return "块币不足，需要 ◈" + Text.money(price);
        }
        profile.money -= price;
        profile.knives.add(def.id());
        plugin.profiles().markDirty(player.getUniqueId());
        plugin.profiles().saveNow(player.getUniqueId());
        plugin.getLogger().info(player.getName() + " unlocked the knife " + def.id() + " for " + price);
        player.playSound(player.getLocation(), "craftov:ui.buy", 1f, 1f);
        return null;
    }

    /** Puts an owned knife on key 3, outside a raid. Null when done, otherwise why not. */
    public @Nullable String use(Player player, String id) {
        ItemDef def = plugin.registry().get(id);
        if (def == null || !def.isMelee()) {
            return "没有这把刀";
        }
        Profile profile = plugin.profiles().get(player);
        if (!owns(profile, id)) {
            return "还没有解锁" + def.name();
        }
        if (plugin.raids().raidOf(player) != null || plugin.raids().isSpectating(player)) {
            return "行动中不能换刀，回到大厅再换";
        }
        ItemDef current = selected(profile);
        if (current != null && current.id().equals(id)) {
            return "已经在用" + def.name();
        }
        profile.knife = id;
        plugin.profiles().markDirty(player.getUniqueId());
        fix(player);
        return null;
    }

    /** The knife for key 3 as the profile has it (its skin comes on with SkinService#apply). */
    public @Nullable ItemStack stack(Profile profile) {
        ItemDef def = selected(profile);
        return def == null ? null : plugin.items().markOwnedKnife(plugin.items().create(def, 1));
    }

    // ------------------------------------------------------------------ the slot

    /**
     * Key 3 holds the knife in use and nothing else on the player is a knife: any other knife on
     * them (a cell, the cursor, key 3 itself holding the wrong one) is taken off, a real one
     * unlocked ({@link #claim}). Whatever else sat on key 3 goes where it belongs. Players in
     * creative or spectator mode are left alone.
     */
    public void fix(Player player) {
        if (!CarryService.manages(player) || plugin.registry().isEmpty()) {
            return;
        }
        Profile profile = plugin.profiles().get(player);
        ItemDef want = selected(profile);
        if (want == null) {
            return;
        }
        PlayerInventory inv = player.getInventory();
        for (int slot = 0; slot <= CarryService.OFFHAND; slot++) {
            ItemStack stack = inv.getItem(slot);
            ItemDef def = plugin.items().defOf(stack);
            if (def == null || !def.isMelee() || slot == CarryService.MELEE_SLOT && current(stack, want)) {
                continue;
            }
            inv.setItem(slot, null);
            claim(player, profile, stack);
        }
        ItemStack cursor = player.getItemOnCursor();
        ItemDef held = plugin.items().defOf(cursor);
        if (held != null && held.isMelee()) {
            player.setItemOnCursor(null);
            claim(player, profile, cursor);
        }
        want = selected(profile); // a knife just claimed is the one in use now
        if (want == null) {
            return;
        }
        ItemStack there = inv.getItem(CarryService.MELEE_SLOT);
        if (current(there, want)) {
            return;
        }
        ItemStack knife = stack(profile);
        if (knife == null) {
            return;
        }
        inv.setItem(CarryService.MELEE_SLOT, knife);
        plugin.skins().apply(player);
        if (there != null && !there.isEmpty() && !ItemFactory.isUi(there) && !plugin.carry().isMelee(there)) {
            plugin.carry().give(player, there, true);
        }
    }

    /** Whether {@code stack} is the knife key 3 should hold: {@code want}, built from the profile, and current. */
    private static boolean current(@Nullable ItemStack stack, ItemDef want) {
        if (!ItemFactory.isOwnedKnife(stack) || !want.id().equals(ItemFactory.idOf(stack))) {
            return false;
        }
        Integer version = stack.getPersistentDataContainer().get(Keys.VERSION, PersistentDataType.INTEGER);
        return version != null && version >= ItemFactory.VERSION;
    }

    /**
     * A knife item that turned up on the player: a real one (not the key 3 knife, a range loaner or an
     * armory item) unlocks that knife for them and becomes the knife in use (the way /cv give hands a
     * knife over, in a raid too); either way it is gone as an item. True for a real one.
     */
    public boolean claim(Player player, @Nullable ItemStack stack) {
        return claim(player, plugin.profiles().get(player), stack);
    }

    private boolean claim(Player player, Profile profile, @Nullable ItemStack stack) {
        ItemDef def = plugin.items().defOf(stack);
        if (def == null || !def.isMelee() || plugin.items().toRecord(stack) == null) {
            return false;
        }
        boolean fresh = !owns(profile, def.id());
        if (fresh) {
            profile.knives.add(def.id());
            plugin.getLogger().info(player.getName() + " unlocked the knife " + def.id() + " from an item");
        }
        profile.knife = def.id();
        plugin.profiles().markDirty(player.getUniqueId());
        Notify.ok(player, (fresh ? "已解锁并换上 " : "已换上 ") + def.coloredName() + " <muted>· 刀不是物品，在「外观」里换刀");
        return true;
    }

    // ------------------------------------------------------------------ saves from before #214

    /**
     * Turns the knives a save still holds as items into unlocks: every knife record in the loadout,
     * stash, mailbox, letters and secure container, and in the snapshot of a raid the server went
     * down in, is taken out and its knife unlocked; the knife on key 3 of the loadout (or of that
     * snapshot) becomes the knife in use if none is chosen yet. Presets forget their knife (a preset
     * holds ids, not items). Returns the knives it unlocked (empty when it had only ones the player
     * owned already), or null when the save held no knife at all and nothing changed.
     */
    public @Nullable Set<String> migrate(Profile profile) {
        List<String> found = new ArrayList<>();
        String equipped = takeKnives(profile.loadout, found);
        strip(profile.stash, found);
        strip(profile.mailbox, found);
        strip(profile.secure, found);
        for (Profile.Mail mail : profile.mail) {
            strip(mail.items, found);
        }
        boolean presets = false;
        for (Profile.Preset preset : profile.presets) {
            for (Iterator<Map.Entry<Integer, String>> it = preset.slots.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<Integer, String> entry = it.next();
                if (isKnife(entry.getValue())) {
                    it.remove();
                    preset.amounts.remove(entry.getKey());
                    presets = true;
                }
            }
        }
        Profile.Deployment deployment = profile.deployment;
        if (deployment != null) {
            String carried = takeKnives(deployment.loadout, found);
            equipped = equipped != null ? equipped : carried;
            strip(deployment.secure, found);
            strip(deployment.mailed, found);
        }
        Set<String> unlocked = new LinkedHashSet<>();
        for (String id : found) {
            if (!owns(profile, id)) {
                profile.knives.add(id);
                unlocked.add(id);
            }
        }
        if (profile.knife == null && equipped != null && isKnife(equipped)) {
            profile.knife = equipped;
        }
        return found.isEmpty() && !presets ? null : unlocked;
    }

    /** Takes the knives out of a loadout into {@code found}; returns the one on key 3, or null. */
    private @Nullable String takeKnives(Map<Integer, ItemRecord> loadout, List<String> found) {
        String equipped = null;
        for (Iterator<Map.Entry<Integer, ItemRecord>> it = loadout.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, ItemRecord> entry = it.next();
            ItemRecord record = entry.getValue();
            if (record != null && isKnife(record.id)) {
                found.add(record.id);
                if (entry.getKey() == CarryService.MELEE_SLOT) {
                    equipped = record.id;
                }
                it.remove();
            } else if (record != null && record.contents != null) {
                strip(record.contents, found);
            }
        }
        return equipped;
    }

    /** Takes every knife out of {@code records} (and out of what they hold) into {@code found}. */
    private void strip(@Nullable List<ItemRecord> records, List<String> found) {
        if (records == null) {
            return;
        }
        for (Iterator<ItemRecord> it = records.iterator(); it.hasNext(); ) {
            ItemRecord record = it.next();
            if (record == null) {
                continue;
            }
            if (isKnife(record.id)) {
                found.add(record.id);
                it.remove();
            } else if (record.contents != null) {
                strip(record.contents, found);
                if (record.contents.isEmpty()) {
                    record.contents = null;
                }
            }
        }
    }

    /** Before the lobby (HIGH) puts the loadout on the player or voids a raid the server went down in. */
    @EventHandler(priority = EventPriority.LOW)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Profile profile = plugin.profiles().get(player);
        Set<String> unlocked = migrate(profile);
        if (unlocked == null) {
            return;
        }
        plugin.profiles().markDirty(player.getUniqueId());
        plugin.profiles().saveNow(player.getUniqueId());
        plugin.getLogger().info(player.getName() + ": knives in the save are unlocks now: " + unlocked + ", in use " + profile.knife);
        if (unlocked.isEmpty()) {
            return;
        }
        List<String> names = new ArrayList<>();
        for (String id : unlocked) {
            ItemDef def = plugin.registry().get(id);
            names.add(def == null ? Text.escape(id) : def.coloredName());
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                Text.send(player, "<accent>刀不再是物品了：<white>" + String.join("<muted>、", names)
                        + " <accent>已解锁，记在你的档案里，原来的刀已从仓库、邮箱和配装里移除。"
                        + "<muted>快捷栏第 3 格永远是你选的刀，在「外观」里或点第 3 格换刀。");
            }
        }, 80L);
    }
}
