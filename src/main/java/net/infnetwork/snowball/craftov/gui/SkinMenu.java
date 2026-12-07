package net.infnetwork.snowball.craftov.gui;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.cosmetic.SkinDef;
import net.infnetwork.snowball.craftov.cosmetic.SkinService;
import net.infnetwork.snowball.craftov.inventory.CarryService;
import net.infnetwork.snowball.craftov.item.ItemDef;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 外观 (#106), on the "skins_&lt;knife&gt;" screens (tools/art/screens.py, skin_screen): the knives with
 * skins as tabs down the left, and a card for each look of the chosen knife, its own first. The
 * background draws each look at twice an item's size with its name; the card's cells are one
 * button (left click wears it, right click previews its inspect), and under it are a well for its
 * state (worn, ready to wear, or locked with its 点券 price) and one for the preview. At the right
 * end of the top band are the knife's own button (use it on key 3, or unlock it: knives are the
 * profile's, #214, KnifeService), the 点券 shop and the balance.
 */
final class SkinMenu extends Menu {

    /** First column of each card (cards are two columns wide, rows 1 to 3, state and preview in row 4). */
    private static final int[] CARD_COLUMNS = {1, 3, 5, 7};

    private final CraftovPlugin plugin;
    private String knife;
    /** When the first click on a locked knife's button runs out: a second one unlocks it. */
    private long confirmUntil;
    private String confirmKnife = "";

    SkinMenu(CraftovPlugin plugin, Player viewer, @Nullable String knife) {
        super(viewer, 6, Text.mm("外观"));
        this.plugin = plugin;
        List<ItemDef> knives = plugin.skins().knives();
        String start = knife;
        if (start == null || knives.stream().noneMatch(d -> d.id().equals(knife))) {
            // The knife in use, when it has skins; the first knife otherwise.
            ItemDef held = plugin.knives().selected(plugin.profiles().get(viewer));
            start = held != null && knives.contains(held) ? held.id() : knives.isEmpty() ? "" : knives.get(0).id();
        }
        this.knife = start;
    }

    @Override
    protected void draw() {
        SkinService skins = plugin.skins();
        Profile profile = plugin.profiles().get(viewer);
        ItemDef def = plugin.registry().get(knife);
        restyle("skins_" + knife, Text.mm("外观 <muted>· " + (def == null ? "" : Text.escape(def.name()))));
        if (def == null) {
            closeButton(53);
            return;
        }
        // Tabs.
        ItemDef carried = plugin.knives().selected(profile);
        List<ItemDef> knives = skins.knives();
        for (int i = 0; i < knives.size() && i < 4; i++) {
            ItemDef k = knives.get(i);
            SkinDef worn = skins.selected(profile, k.id());
            List<String> lore = new ArrayList<>();
            lore.add("<muted>当前外观 <white>" + (worn == null ? "默认" : Text.escape(worn.name())));
            if (carried != null && carried.id().equals(k.id())) {
                lore.add("<ok>正在使用：快捷栏第 3 格就是这把刀");
            } else if (plugin.knives().owns(profile, k.id())) {
                lore.add("<ok>已拥有 <muted>· 右上角按钮换上它");
            } else {
                lore.add("<dim>未解锁 <muted>· " + plugin.knives().priceText(k));
            }
            lore.add(k.id().equals(knife) ? "<accent>正在查看" : "<muted>点击查看它的皮肤");
            // The tab shows the knife as the player wears it.
            String model = worn != null ? worn.model() : k.model();
            tabButton(9 + 9 * i, UiItems.button(model, k.coloredName(), lore), e -> {
                knife = k.id();
                redraw();
            });
        }
        // Cards: the knife's own look, then its skins.
        List<SkinDef> looks = new ArrayList<>();
        looks.add(null);
        looks.addAll(skins.forKnife(knife));
        SkinDef worn = skins.selected(profile, knife);
        for (int i = 0; i < looks.size() && i < CARD_COLUMNS.length; i++) {
            card(CARD_COLUMNS[i], def, looks.get(i), profile, worn);
        }
        knifeButton(def, profile, carried);
        // 点券 shop and balance.
        button(7, UiItems.button("craftov:ui/icon_points_shop", "<text><b>点券商店", skins.shopOpen()
                ? List.of("<muted>点锁购买", "<muted>点券不能用块币兑换")
                : List.of("<danger>点券商店暂未开放", "<muted>点券不能用块币兑换")), e -> {
            if (skins.shopOpen()) {
                flash("<muted>点皮肤下方的锁购买", null);
            } else {
                flash("<danger>点券商店暂未开放", false);
            }
        });
        long points = plugin.points().balance(viewer.getUniqueId());
        List<String> balance = new ArrayList<>(List.of("<muted>不能用块币兑换"));
        set(8, UiItems.button("craftov:ui/icon_points", "<info><b>点券 " + (points < 0 ? "—" : Text.money(points)), balance));
        // Bottom bar.
        backButton(45, () -> plugin.menus().openMain(viewer));
        set(49, UiItems.button("craftov:ui/icon_help", "<text><b>关于外观", List.of(
                "<muted>刀和皮肤记在档案里，阵亡不丢",
                "<muted>快捷栏第 3 格是你选的刀",
                "<muted>皮肤只改外观和检视动作",
                "<muted>左键卡片装备 · 右键卡片或点眼睛预览检视")));
        closeButton(53);
    }

    /**
     * The knife's own button (#214): in use, use it (it goes on key 3 at once, outside a raid), or
     * unlock it for 块币, once and for good.
     */
    private void knifeButton(ItemDef def, Profile profile, @Nullable ItemDef carried) {
        SkinDef worn = plugin.skins().selected(profile, def.id());
        String model = worn != null ? worn.model() : def.model();
        String stats = def.melee() == null ? "" : "<muted>伤害 " + Math.round(def.melee().damage()) + " · 穿透 "
                + def.melee().penetration() + " · 出手间隔 " + Text.decimal(def.melee().cooldownTicks() / 20.0) + " 秒";
        if (carried != null && carried.id().equals(def.id())) {
            set(6, UiItems.button(model, "<accent><b>正在使用 " + def.coloredName(), List.of(stats, "<muted>快捷栏第 3 格就是这把刀")));
            return;
        }
        boolean owned = plugin.knives().owns(profile, def.id());
        long price = plugin.knives().price(def);
        boolean confirming = def.id().equals(confirmKnife) && System.currentTimeMillis() < confirmUntil;
        ItemStack button = owned
                ? UiItems.button(model, "<ok><b>使用这把刀 " + def.coloredName(), List.of(stats, "<muted>点击换上（行动中不能换）"))
                : UiItems.button("craftov:ui/locked", "<muted>未解锁 " + def.coloredName() + " " + plugin.knives().priceText(def),
                List.of(stats, confirming ? "<accent>再点一次确认解锁（不能退）" : "<muted>点两次解锁",
                        "<muted>永久拥有"));
        button(6, button, e -> {
            if (!owned && !(def.id().equals(confirmKnife) && System.currentTimeMillis() < confirmUntil)) {
                confirmKnife = def.id();
                confirmUntil = System.currentTimeMillis() + net.infnetwork.snowball.craftov.weapon.KnifeService.CONFIRM_MILLIS;
                redraw();
                flash("<accent>再点一次确认解锁 " + plugin.knives().priceText(def) + "（5 秒内）", null);
                return;
            }
            if (!owned) {
                confirmKnife = "";
                String error = plugin.knives().unlock(viewer, def);
                redraw();
                flash(error == null ? "<ok>已解锁 " + Text.escape(def.name()) + "，再点一次换上它" : "<danger>" + Text.escape(error), error == null);
                return;
            }
            String error = plugin.knives().use(viewer, def.id());
            redraw();
            flash(error == null ? "<ok>已换上 " + Text.escape(def.name()) : "<danger>" + Text.escape(error), error == null);
        });
    }

    /** One look's card: the art (background) under an invisible button, its state and its preview below. */
    private void card(int column, ItemDef def, @Nullable SkinDef skin, Profile profile, @Nullable SkinDef worn) {
        SkinService skins = plugin.skins();
        boolean owned = skin == null || skins.owns(profile, skin);
        boolean wearing = skin == null ? worn == null : worn != null && worn.id().equals(skin.id());
        String name = skin == null ? "默认" : skin.name();
        List<String> lore = new ArrayList<>();
        if (skin == null) {
            lore.add("<muted>" + Text.escape(def.name()) + "本来的样子");
        } else {
            lore.addAll(wrap(skin.lore()));
            lore.add("<muted>价格 " + skins.priceText(skin));
        }
        lore.add(wearing ? "<accent>正在使用" : owned ? "<ok>已拥有" : "<dim>未拥有");
        lore.add("<muted>左键" + (wearing ? "（已装备）" : owned ? "装备" : "购买") + " · 右键预览检视");
        String title = "<text><b>" + Text.escape(name) + "</b> <muted>" + Text.escape(def.name());
        int[] cells = {9 + column, 10 + column, 18 + column, 19 + column, 27 + column, 28 + column};
        for (int slot : cells) {
            button(slot, UiItems.button("craftov:ui/blank", title, lore), e -> {
                if (e.isRightClick()) {
                    preview(skin);
                } else {
                    choose(skin, owned, wearing);
                }
            });
        }
        ItemStack state;
        if (wearing) {
            state = UiItems.button("craftov:ui/skin_on", "<accent><b>使用中", List.of("<muted>" + Text.escape(def.name()) + "现在的外观"));
        } else if (owned) {
            state = UiItems.button("craftov:ui/skin_off", "<text><b>装备", List.of("<muted>点击换上" + Text.escape(name)));
        } else {
            boolean forCoins = skins.coins(skin) > 0;
            state = UiItems.button("craftov:ui/locked", "<muted>未拥有 · " + skins.priceText(skin),
                    List.of(!plugin.knives().owns(profile, def.id()) ? "<danger>先解锁这把刀"
                            : forCoins ? "<muted>点击用块币购买" : skins.shopOpen() ? "<muted>点击用点券购买" : "<danger>点券商店暂未开放"));
        }
        button(36 + column, state, e -> choose(skin, owned, wearing));
        button(37 + column, UiItems.button("craftov:ui/icon_inspect", "<text><b>预览检视", List.of(
                "<muted>第一人称预览" + Text.escape(name) + "的检视动作",
                "<muted>切换快捷栏或冲刺会结束预览")), e -> preview(skin));
    }

    /** A skin's line of lore for the tooltip, a full stop never on a line of its own. */
    private static List<String> wrap(String text) {
        List<String> lines = new ArrayList<>(Text.wrap("<muted>" + Text.escape(text), 44));
        int last = lines.size() - 1;
        if (last > 0 && Text.plain(Text.mm(lines.get(last))).trim().length() <= 1) {
            lines.set(last - 1, lines.get(last - 1) + lines.remove(last).replace("<muted>", ""));
        }
        return lines;
    }

    /** The coin skin whose buy was clicked once, and when that click runs out. */
    private String confirmSkin = "";
    private long confirmSkinUntil;

    private void choose(@Nullable SkinDef skin, boolean owned, boolean wearing) {
        if (wearing) {
            flash("<muted>已经在使用", null);
            return;
        }
        boolean bought = false;
        if (!owned && plugin.skins().coins(skin) > 0
                && !(skin.id().equals(confirmSkin) && System.currentTimeMillis() < confirmSkinUntil)) {
            // A coin skin costs tens of millions: a second click within 5 seconds buys it.
            confirmSkin = skin.id();
            confirmSkinUntil = System.currentTimeMillis() + net.infnetwork.snowball.craftov.weapon.KnifeService.CONFIRM_MILLIS;
            flash("<accent>再点一次确认购买 " + plugin.skins().priceText(skin) + " <muted>（5 秒内）", null);
            return;
        }
        if (!owned) {
            confirmSkin = "";
            String error = plugin.skins().buy(viewer, skin);
            if (error != null) {
                flash("<danger>" + Text.escape(error), false);
                return;
            }
            bought = true;
        }
        String error = plugin.skins().equip(viewer, knife, skin);
        if (error != null) {
            flash("<danger>" + Text.escape(error), false);
            return;
        }
        redraw();
        flash("<ok>" + (bought ? "已购买并装备 " : "已装备 ") + (skin == null ? "默认外观" : Text.escape(skin.name())), true);
    }

    private void preview(@Nullable SkinDef skin) {
        String shown = knife;
        String error = plugin.skins().preview(viewer, shown, skin, () -> new SkinMenu(plugin, viewer, shown).open());
        if (error != null && !flash("<danger>" + Text.escape(error), false)) {
            // The menu is closed already when the knife cannot be taken out.
            net.infnetwork.snowball.craftov.util.Notify.error(viewer, Text.escape(error));
        }
    }

    @Override
    protected void onBottomClick(InventoryClickEvent event) {
        // The player's own items stay where they are: a skin is not an item to drop in here.
    }
}
