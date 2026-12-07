package net.infnetwork.snowball.craftov.gui;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.map.MapDef;
import net.infnetwork.snowball.craftov.match.Party;
import net.infnetwork.snowball.craftov.match.QueueEntry;
import net.infnetwork.snowball.craftov.raid.RaidMode;
import net.infnetwork.snowball.craftov.raid.Tier;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Deploy screen: map, difficulty, solo or squad, ranked, fill and insurance, then queue. Test maps are
 * listed only for players who may enter them, and are never picked for anyone else, not even from the
 * choice remembered from their last deploy. Unpublished editor drafts are not listed at all; a map
 * whose template is being edited in place is listed as under maintenance and cannot be queued for.
 * A map played only at some difficulties (MapDef#tiers) shows only their cards, each in its usual
 * place, and moves the chosen difficulty up to its easiest one. While a player's new-player guide runs, the first card is the training raid (TrainingService),
 * which starts at once, alone and with nothing at stake.
 */
final class DeployMenu extends Menu {

    /** The cells of the start button drawn by the "deploy" screen. */
    private static final int[] START = {39, 40, 41};

    /** Last choice per player (map, tier, mode, ranked), until the server restarts. */
    private static final Map<UUID, String[]> LAST = new HashMap<>();
    /** Built-in maps with their own card picture (craftov:ui/map_<id>); the rest show icon_map. */
    private static final java.util.Set<String> MAP_ICONS = java.util.Set.of("rustport", "chiyuan", "proving", "training");

    private final CraftovPlugin plugin;
    private String map;
    private String tier;
    private RaidMode mode;
    private boolean ranked;
    private boolean fill = true;

    DeployMenu(CraftovPlugin plugin, Player viewer) {
        super(viewer, 5, "deploy", Text.mm("部署行动"));
        this.plugin = plugin;
        String[] last = LAST.get(viewer.getUniqueId());
        this.map = validMap(last != null ? last[0] : null);
        this.tier = last != null && plugin.tier(last[1]) != null ? last[1] : plugin.tiers().keySet().iterator().next();
        Party party = plugin.match().partyOf(viewer.getUniqueId());
        this.mode = party != null && party.size() > 1 ? RaidMode.TRIO : last != null ? RaidMode.valueOf(last[2]) : RaidMode.TRIO;
        this.ranked = last != null && Boolean.parseBoolean(last[3]);
    }

    /** Maps this player may queue for, in registry order. */
    private List<MapDef> playable() {
        List<MapDef> out = new ArrayList<>();
        for (MapDef def : plugin.maps().all()) {
            if (plugin.canPlay(viewer, def)) {
                out.add(def);
            }
        }
        // Maps open at every difficulty first (in registry order, by file name), the hard maps after
        // them: 赤渊地热站 sorts before 锈港 by name, and a new player's first card, chosen by default,
        // must not be the hardest map.
        out.sort(java.util.Comparator.comparing(def -> !def.tiers().isEmpty()));
        return out;
    }

    /**
     * The wanted map if this player may still queue for it (test access can be lost, a map can be
     * deleted), otherwise the first playable map that is not a test map, then any playable map.
     */
    private String validMap(@Nullable String wanted) {
        List<MapDef> maps = playable();
        for (MapDef def : maps) {
            if (def.id().equals(wanted)) {
                return def.id();
            }
        }
        for (MapDef def : maps) {
            if (!def.test()) {
                return def.id();
            }
        }
        return maps.isEmpty() ? "" : maps.get(0).id();
    }

    /**
     * The chosen difficulty if the chosen map is played at it, otherwise the map's easiest one: a
     * hard map has no 常规 card, so a choice carried over from another map moves up to 机密.
     */
    private String validTier(String wanted) {
        MapDef chosen = plugin.maps().get(map);
        if (chosen == null || chosen.allows(wanted)) {
            return wanted;
        }
        List<Tier> open = plugin.tiersOf(chosen);
        return open.isEmpty() ? wanted : open.get(0).id();
    }

    @Override
    protected void draw() {
        long value = plugin.carry().gearValue(viewer);
        map = validMap(map);
        tier = validTier(tier);
        int slot = 10;
        if (plugin.training().offered(viewer)) {
            ItemStack card = UiItems.button("craftov:ui/icon_start", "<accent><b>训练行动</b> <muted>· 推荐新手", List.of(
                    "<muted>单人，约 3 分钟，不用带任何装备",
                    "<muted>搜箱子、开镜打靶、换弹、处理伤势、拉闸撤离",
                    "<muted>你的装备先替你保管，结束后原样归还",
                    "<muted>不计战绩；完成算作新手指引的「出发」和「撤离」",
                    "<accent>点击直接开始"));
            card.setData(io.papermc.paper.datacomponent.DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);
            button(slot++, card, e -> {
                String why = plugin.training().start(viewer);
                if (why != null) {
                    net.infnetwork.snowball.craftov.util.Notify.error(viewer, why);
                }
            });
        }
        for (MapDef def : playable()) {
            boolean selected = def.id().equals(map);
            int waiting = plugin.match().queuedCount(def.id(), tier);
            List<String> mapLore = new ArrayList<>(List.of("<muted>" + Text.escape(def.description()),
                    "<muted>时长 " + def.raidSeconds() / 60 + " 分钟 · 撤离点 " + def.extracts().size() + " · 物资点 " + def.containers().size(),
                    "<muted>每局最多 " + plugin.match().capacity(def) + " 支小队"
                            + (waiting > 0 ? " · <accent>当前难度匹配中 " + waiting + " 人" : "")));
            if (def.test()) {
                mapLore.add("<accent>测试图 · 只对测试模式和管理员开放");
            }
            if (!def.tiers().isEmpty()) {
                mapLore.add("<accent>高难度地图 · 只开放 " + plugin.tierNames(def));
            }
            boolean maintenance = plugin.editor().underMaintenance(def);
            if (maintenance) {
                mapLore.add("<danger>维护中 · 地图正在编辑，暂时不能匹配");
            }
            mapLore.add(selected ? "<ok>已选择" : "<muted>点击选择");
            ItemStack mapCard = UiItems.button(MAP_ICONS.contains(def.id()) ? "craftov:ui/map_" + def.id() : "craftov:ui/icon_map",
                    (selected ? "<accent>▶ " : "<white>") + "<b>" + Text.escape(def.name()) + (maintenance ? " <danger>[维护中]" : ""), mapLore);
            if (selected) {
                mapCard.setData(io.papermc.paper.datacomponent.DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);
            }
            button(slot++, mapCard,
                    e -> {
                        map = def.id();
                        redraw();
                    });
            if (slot > 16) {
                break;
            }
        }
        int[] tierSlots = {20, 22, 24};
        MapDef chosen = plugin.maps().get(map);
        int i = 0;
        for (Tier t : plugin.tiers().values()) {
            if (i >= tierSlots.length) {
                break;
            }
            if (chosen != null && !chosen.allows(t.id())) {
                // Not played on this map: no card, and the others keep their places.
                i++;
                continue;
            }
            boolean selected = t.id().equals(tier);
            boolean ok = value >= t.minValue();
            List<String> lore = new ArrayList<>();
            lore.add("<muted>战备要求 " + (ok ? "<ok>" : "<danger>") + "◈" + Text.money(t.minValue()));
            lore.add("<muted>物资品质 <white>" + "★".repeat(t.lootShift() + 1) + "<dim>" + "★".repeat(2 - t.lootShift()));
            lore.add("<muted>敌兵强度 <white>" + Math.round(t.aiAccuracy() * 100) + "%" + (t.boss() ? " <danger>· 首领出没" : ""));
            if (t.entryFee() > 0) {
                lore.add("<muted>入场费 ◈" + Text.money(t.entryFee()));
            }
            lore.add(selected ? "<ok>已选择" : "<muted>点击选择");
            ItemStack tierCard = UiItems.button("craftov:ui/tier_" + t.id().toLowerCase(), (selected ? "▶ " : "") + t.tag(), lore);
            if (selected) {
                tierCard.setData(io.papermc.paper.datacomponent.DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);
            }
            button(tierSlots[i++], tierCard, e -> {
                tier = t.id();
                redraw();
            });
        }
        button(29, UiItems.button("craftov:ui/icon_solo", (mode == RaidMode.SOLO ? "<accent>▶ " : "<white>") + "单人行动",
                List.of("<muted>独自潜入，致命伤直接阵亡", "<muted>带着自救注射器时会倒地，可自己救起")), e -> {
            mode = RaidMode.SOLO;
            redraw();
        });
        button(30, UiItems.button("craftov:ui/icon_party", (mode == RaidMode.TRIO ? "<accent>▶ " : "<white>") + "三人小队",
                List.of("<muted>可倒地并由队友救援", "<muted>开启自动补位时，不足 3 人会与其他玩家组队")), e -> {
            mode = RaidMode.TRIO;
            redraw();
        });
        button(32, UiItems.button("craftov:ui/icon_rank", (ranked ? "<accent>● 排位赛" : "<muted>○ 排位赛"),
                List.of("<muted>撤离按净收益加减排位分（亏损最多扣 20）", "<muted>击败干员加分，阵亡扣分", "<muted>只影响排位分，不影响匹配",
                        "<muted>需要 Lv." + plugin.getConfig().getInt("rank.min-level", 3))),
                e -> {
                    ranked = !ranked;
                    redraw();
                });
        button(33, UiItems.button("craftov:ui/icon_fill", (fill ? "<ok>● 自动补位" : "<muted>○ 自动补位"),
                List.of("<muted>三人模式下与其他玩家组成小队")), e -> {
            fill = !fill;
            redraw();
        });
        var profile = plugin.profiles().get(viewer);
        var insurance = plugin.insurance();
        long fee = insurance.quote(viewer);
        long minutes = insurance.returnMinutes();
        button(34, UiItems.button("craftov:ui/icon_secure", (profile.autoInsure ? "<ok>● 装备保险" : "<muted>○ 装备保险"),
                List.of("<muted>出发时为枪械、护甲、胸挂和背包投保",
                        "<muted>费用为装备价值的 " + percent(insurance.rate()) + "（" + net.infnetwork.snowball.craftov.item.Rarity.GOLD.tag() + "金色<muted> "
                                + percent(insurance.rate(net.infnetwork.snowball.craftov.item.Rarity.GOLD)) + "、" + net.infnetwork.snowball.craftov.item.Rarity.RED.tag() + "红色<muted> "
                                + percent(insurance.rate(net.infnetwork.snowball.craftov.item.Rarity.RED)) + "），本次约 <accent>◈" + Text.money(fee),
                        "<muted>阵亡后没被别人带出的投保装备，对局结束时",
                        "<muted>每件有 " + percent(1 - insurance.lossChance()) + " 的机会找回，"
                                + (minutes > 0 ? minutes + " 分钟后退回仓库邮箱" : "退回仓库邮箱"))), e -> {
            profile.autoInsure = !profile.autoInsure;
            plugin.profiles().markDirty(viewer.getUniqueId());
            redraw();
        });
        Party party = plugin.match().partyOf(viewer.getUniqueId());
        List<String> partyLore = new ArrayList<>();
        if (party == null) {
            partyLore.add("<muted>单人");
        } else {
            for (UUID uuid : party.members) {
                partyLore.add((uuid.equals(party.leader) ? "<accent>★ " : "<white>· ") + Text.escape(party.name(uuid))
                        + (Bukkit.getPlayer(uuid) == null ? " <muted>(离线)" : ""));
            }
        }
        set(38, UiItems.button("craftov:ui/icon_party", "<white>小队成员", partyLore));
        set(42, UiItems.button("craftov:ui/icon_value", "<white>战备值 <accent>◈" + Text.money(value),
                List.of("<muted>身上装备与物资的总价值", "<muted>近战武器不计入（死亡不会丢失）", "<muted>在仓库中调整配装后再出发")));
        QueueEntry queued = plugin.match().queued(viewer.getUniqueId());
        backButton(36, () -> plugin.menus().openMain(viewer));
        // The start button spans 39-41 on the screen; 40 is the slot players and bots have always used.
        // While queued the screen shows the cancel button in its place.
        Tier chosenTier = plugin.tiers().get(tier);
        String choice = (chosen == null ? "" : " <muted>· <white>" + Text.escape(chosen.name()))
                + (chosenTier == null ? "" : " <muted>· " + chosenTier.tag());
        restyle(queued != null ? "deploy_queued" : "deploy", Text.mm(queued != null ? "部署行动 <muted>· 匹配中" : "部署行动" + choice));
        if (queued != null) {
            bigButton(START, "<danger><b>取消匹配", List.of("<muted>正在匹配 " + queued.map() + " · " + queued.tier()),
                    e -> {
                        plugin.match().cancelQueue(viewer.getUniqueId(), "");
                        redraw();
                    });
        } else {
            bigButton(START, "<accent><b>开始匹配", List.of("<muted>出发前请确认配装与弹药"), e -> {
                LAST.put(viewer.getUniqueId(), new String[]{map, tier, mode.name(), Boolean.toString(ranked)});
                if (plugin.match().enqueue(viewer, map, tier, mode, ranked, fill)) {
                    viewer.closeInventory();
                }
            });
        }
    }

    /**
     * The deploy screen as a dialog (the default for players since 12-07; the chest above stays for
     * {@code /cv deploy chest} and the bots). The same choices: every map and difficulty written out
     * with what it means, a button for each, mode, ranked, fill and insurance as toggles, then start
     * (or cancel while queued). Each button changes the choice and shows the dialog again.
     */
    void dialog() {
        long value = plugin.carry().gearValue(viewer);
        map = validMap(map);
        tier = validTier(tier);
        MapDef chosen = plugin.maps().get(map);
        Tier chosenTier = plugin.tiers().get(tier);
        QueueEntry queued = plugin.match().queued(viewer.getUniqueId());
        DialogMenu menu = new DialogMenu(viewer, queued != null ? "<accent>部署行动 <muted>· 匹配中"
                : "<accent>部署行动" + (chosen == null ? "" : " <muted>· <white>" + Text.escape(chosen.name()))
                + (chosenTier == null ? "" : " <muted>· " + chosenTier.tag()));
        if (queued != null) {
            menu.text("<accent>正在匹配 " + Text.escape(queued.map()) + " · " + queued.tier() + "<muted>，人齐后自动出发。");
            menu.button("<danger><b>取消匹配", null, 160, () -> {
                plugin.match().cancelQueue(viewer.getUniqueId(), "");
                dialog();
            });
            menu.exit("<muted>‹ 返回终端", () -> plugin.menus().openMain(viewer));
            menu.columns(1).open();
            return;
        }
        boolean training = plugin.training().offered(viewer);
        if (training) {
            menu.row("craftov:ui/icon_start", "<accent><b>训练行动</b> <muted>· 推荐新手\n<muted>单人，约 3 分钟，不用带装备："
                    + "搜箱子、开镜打靶、换弹、处理伤势、拉闸撤离。装备先替你保管，结束后原样归还；不计战绩。");
        }
        for (MapDef def : playable()) {
            boolean selected = def.id().equals(map);
            int waiting = plugin.match().queuedCount(def.id(), tier);
            boolean maintenance = plugin.editor().underMaintenance(def);
            menu.row(MAP_ICONS.contains(def.id()) ? "craftov:ui/map_" + def.id() : "craftov:ui/icon_map",
                    (selected ? "<accent>▶ <b>" : "<white><b>") + Text.escape(def.name()) + "</b>"
                            + (maintenance ? " <danger>维护中" : "") + (def.test() ? " <accent>测试图" : "")
                            + (!def.tiers().isEmpty() ? " <accent>只开放 " + plugin.tierNames(def) : "")
                            + "\n<muted>" + Text.escape(def.description())
                            + "\n<muted>" + def.raidSeconds() / 60 + " 分钟 · 撤离点 " + def.extracts().size() + " · 物资点 "
                            + def.containers().size() + " · 最多 " + plugin.match().capacity(def) + " 支小队"
                            + (waiting > 0 ? " · <accent>匹配中 " + waiting + " 人" : ""));
        }
        StringBuilder tiers = new StringBuilder("<white><b>难度</b>");
        for (Tier t : plugin.tiers().values()) {
            if (chosen != null && !chosen.allows(t.id())) {
                continue;
            }
            boolean ok = value >= t.minValue();
            tiers.append("\n").append(t.id().equals(tier) ? "<accent>▶ " : "").append(t.tag()).append(" <muted>战备 ")
                    .append(ok ? "<ok>" : "<danger>").append("◈").append(Text.money(t.minValue()))
                    .append(" <muted>· 物资 <white>").append("★".repeat(t.lootShift() + 1)).append("<dim>").append("★".repeat(2 - t.lootShift()))
                    .append(" <muted>· 敌兵 <white>").append(Math.round(t.aiAccuracy() * 100)).append("%")
                    .append(t.boss() ? " <danger>首领" : "")
                    .append(t.entryFee() > 0 ? " <muted>· 入场费 ◈" + Text.money(t.entryFee()) : "");
        }
        menu.text(tiers.toString(), 340);
        var profile = plugin.profiles().get(viewer);
        long fee = plugin.insurance().quote(viewer);
        Party party = plugin.match().partyOf(viewer.getUniqueId());
        StringBuilder squad = new StringBuilder();
        if (party != null) {
            for (UUID uuid : party.members) {
                squad.append(squad.isEmpty() ? "" : "、").append(uuid.equals(party.leader) ? "★" : "").append(Text.escape(party.name(uuid)));
            }
        }
        menu.text("<muted>战备值 <accent>◈" + Text.money(value) + " <muted>（近战武器不计入）"
                + (party != null ? " · 小队 <white>" + squad : "")
                + "\n<muted>保险：为枪械、护甲、胸挂和背包投保，本次约 <accent>◈" + Text.money(fee)
                + " <muted>，阵亡后没被带出的投保装备有 " + percent(1 - plugin.insurance().lossChance()) + " 的机会退回邮箱", 340);
        if (training) {
            menu.button("<accent><b>开始训练行动", "直接开始，单人，不计战绩", 100, () -> {
                String why = plugin.training().start(viewer);
                if (why != null) {
                    net.infnetwork.snowball.craftov.util.Notify.error(viewer, why);
                }
            });
        }
        for (MapDef def : playable()) {
            boolean selected = def.id().equals(map);
            menu.button(selected ? "<accent>✔ " + Text.escape(def.name()) : "<white>" + Text.escape(def.name()),
                    plugin.editor().underMaintenance(def) ? "维护中，暂时不能匹配" : "选择这张地图", 100, () -> {
                        map = def.id();
                        dialog();
                    });
        }
        for (Tier t : plugin.tiers().values()) {
            if (chosen != null && !chosen.allows(t.id())) {
                continue;
            }
            menu.button((t.id().equals(tier) ? "<accent>✔ " : "") + t.tag(), "选择这个难度", 100, () -> {
                tier = t.id();
                dialog();
            });
        }
        menu.button(mode == RaidMode.SOLO ? "<accent>✔ 单人行动" : "<white>单人行动", "独自潜入，致命伤直接阵亡（带自救注射器时会倒地）", 100, () -> {
            mode = RaidMode.SOLO;
            dialog();
        });
        menu.button(mode == RaidMode.TRIO ? "<accent>✔ 三人小队" : "<white>三人小队", "可倒地并由队友救援", 100, () -> {
            mode = RaidMode.TRIO;
            dialog();
        });
        menu.button(ranked ? "<accent>● 排位赛" : "<muted>○ 排位赛", "按净收益加减排位分，只影响排位分，不影响匹配；需要 Lv."
                + plugin.getConfig().getInt("rank.min-level", 3), 100, () -> {
            ranked = !ranked;
            dialog();
        });
        menu.button(fill ? "<ok>● 自动补位" : "<muted>○ 自动补位", "三人模式下不足 3 人时与其他玩家组队", 100, () -> {
            fill = !fill;
            dialog();
        });
        menu.button(profile.autoInsure ? "<ok>● 装备保险" : "<muted>○ 装备保险", "出发时自动投保，本次约 ◈" + Text.money(fee), 100, () -> {
            profile.autoInsure = !profile.autoInsure;
            plugin.profiles().markDirty(viewer.getUniqueId());
            dialog();
        });
        menu.button("<accent><b>开始匹配", "出发前请确认配装与弹药", 100, () -> {
            LAST.put(viewer.getUniqueId(), new String[]{map, tier, mode.name(), Boolean.toString(ranked)});
            if (!plugin.match().enqueue(viewer, map, tier, mode, ranked, fill)) {
                dialog();
            }
        });
        menu.exit("<muted>‹ 返回终端", () -> plugin.menus().openMain(viewer));
        menu.columns(4).open();
    }

    private static String percent(double share) {
        return Math.round(share * 100) + "%";
    }
}
