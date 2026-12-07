package net.infnetwork.snowball.craftov.gui;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemLore;
import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.lobby.TutorialService;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.util.Text;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The lobby tactical terminal, on the "main" screen (tools/art/screens.py): four labelled sections.
 * Operations is the big deploy button (six slots, one action) with daily tasks and the range;
 * preparation holds the stash, trader, market, secure container, presets, gunsmith, repair and free
 * kit; progress the operator, hideout, collection, season pass and rankings; social the squad,
 * escort hall, bounty board and appearance (knife skins). The bottom bar keeps help, the profile and
 * close in fixed places, and while the new-player guide runs, its checklist next to help; the
 * button for the guide's next step shines.
 */
final class MainMenu extends Menu {

    /** The deploy button's cells: two columns by three rows. */
    static final int[] DEPLOY = {9, 10, 18, 19, 27, 28};

    private final CraftovPlugin plugin;

    MainMenu(CraftovPlugin plugin, Player viewer) {
        super(viewer, 6, "main", Text.mm("战术终端"));
        this.plugin = plugin;
    }

    @Override
    protected void draw() {
        Profile p = plugin.profiles().get(viewer);
        long value = plugin.carry().gearValue(viewer);
        // The new-player guide's next step: its button shines and says so.
        TutorialService.Step next = plugin.tutorial().guided(p) ? TutorialService.current(p) : null;
        // Operations.
        List<String> deployLore = new ArrayList<>(List.of("<muted>选择地图、难度、单排或三排", "<muted>支持排位赛与自动补位"));
        if (next == TutorialService.Step.DEPLOY || next == TutorialService.Step.EXTRACT) {
            deployLore.add(NEXT);
        }
        if (plugin.training().offered(viewer)) {
            deployLore.add("<muted>新手可以先选「训练行动」：单人，不计战绩");
        }
        bigButton(DEPLOY, "<accent><b>开始行动", deployLore, e -> plugin.menus().openDeploy(viewer));
        if (plugin.canUseCatalog(viewer)) {
            button(36, UiItems.button("craftov:ui/icon_catalog", "<text><b>测试军械库", List.of("<muted>免费领取任意物品（测试模式）",
                    "<muted>也可以输入 <white>/cv items")), e -> plugin.menus().openCatalog(viewer));
        }
        button(37, guideMark(UiItems.button("craftov:ui/tab_weapon", "<text><b>靶场", List.of("<muted>借用任意武器试射，离开时归还",
                "<muted>身上的装备会先替你保管")), next == TutorialService.Step.RANGE || next == TutorialService.Step.GUNSMITH),
                e -> plugin.menus().openStation(viewer, "range_rack"));
        // Preparation.
        button(11, UiItems.button("craftov:ui/icon_stash", "<text><b>仓库", List.of("<muted>存取物资、整理配装", "<muted>已用 " + p.stashUsed() + "/" + p.stashCapacity)),
                e -> plugin.menus().openStash(viewer));
        button(12, UiItems.button("craftov:ui/icon_trader", "<text><b>商人", List.of("<muted>购买武器、弹药、护甲、医疗品", "<muted>维修护甲 · 升级安全箱")),
                e -> plugin.menus().openTrader(viewer));
        button(13, UiItems.button("craftov:ui/icon_market", "<text><b>交易行", List.of("<muted>寄售物资给其他玩家", "<muted>定价合理时系统买家也会收购")),
                e -> plugin.menus().openMarket(viewer));
        button(20, UiItems.button("craftov:ui/icon_secure", "<text><b>安全箱", List.of("<muted>放入安全箱的物品阵亡也不会丢失",
                "<muted>容量 " + plugin.traders().secureSlots(p) + " 格")), e -> plugin.menus().openSecure(viewer));
        button(21, UiItems.button("craftov:ui/icon_preset", "<text><b>配装方案", List.of("<muted>保存当前配装，下次一键补齐")),
                e -> new PresetMenu(plugin, viewer).open());
        button(22, UiItems.button("craftov:ui/icon_gunsmith", "<text><b>改枪台", List.of("<muted>给身上的枪安装 / 拆下瞄准镜和配件")),
                e -> plugin.menus().openGunsmith(viewer));
        button(29, UiItems.button("craftov:ui/icon_repair", "<text><b>一键维修", List.of("<muted>维修身上所有护甲")),
                e -> {
                    plugin.traders().repairAll(viewer);
                    redraw();
                });
        button(30, UiItems.button("craftov:ui/icon_freekit", "<text><b>免费补给", List.of("<muted>战备值低于 ◈" + Text.money(plugin.getConfig().getLong("free-kit.max-value", 15000))
                , "<muted>且总资产不超过 ◈" + Text.money(plugin.traders().freeKitMaxAssets()) + " 时可领取",
                "<dim>总资产：块币、仓库、邮箱、理赔途中的装备、",
                "<dim>携带、安全箱、交易行上架、托管中的护航赏金",
                "<muted>冷却 " + plugin.getConfig().getInt("free-kit.cooldown-minutes", 20) + " 分钟")), e -> {
            plugin.traders().claimFreeKit(viewer);
            redraw();
        });
        // Progress.
        button(14, UiItems.button("craftov:ui/icon_operator", "<text><b>干员", List.of("<muted>当前：" + plugin.operators().of(viewer).name(), "<muted>潜行+F 释放技能")),
                e -> new OperatorMenu(plugin, viewer).open());
        button(15, UiItems.button("craftov:ui/icon_hideout", "<text><b>藏身处", List.of("<muted>发电机 · 工作台 · 医疗站 · 情报中心",
                "<muted>制作弹药药品，挂机产出块币")), e -> new HideoutMenu(plugin, viewer).open());
        button(23, UiItems.button("craftov:ui/icon_collection", "<text><b>收藏室", List.of("<muted>完成度 " + plugin.collection().percent(p) + "%")),
                e -> new CollectionMenu(plugin, viewer).open());
        button(24, UiItems.button("craftov:ui/icon_season", "<text><b>赛季通行证", List.of("<muted>行动经验解锁 40 级奖励",
                "<muted>块币 · 药品 · 配件 · 每 10 级一把枪")), e -> new SeasonMenu(plugin, viewer).open());
        button(32, UiItems.button("craftov:ui/icon_rank", "<text><b>排位 · 战绩", List.of("<muted>排行榜与最近行动报告")),
                e -> new RankMenu(plugin, viewer).open());
        long tasksDone = plugin.tasks().of(p).stream().filter(t -> t.done).count();
        button(33, UiItems.button("craftov:ui/icon_tasks", "<text><b>每日任务", List.of("<muted>今日进度 " + tasksDone + "/"
                + net.infnetwork.snowball.craftov.task.TaskService.COUNT, "<muted>完成即得块币与经验，每天 04:00 刷新")),
                e -> new TaskMenu(plugin, viewer, false).open());
        // Social. The escort hall stays on slot 16, where the bots look for it.
        button(16, UiItems.button("craftov:ui/icon_escort", "<text><b>护航大厅", List.of("<muted>发布或接取护航委托")),
                e -> new EscortMenu(plugin, viewer).open());
        button(17, UiItems.button("craftov:ui/icon_party", "<text><b>小队", List.of("<muted>/cv party invite <玩家>", "<muted>/cv party leave")),
                e -> {
                    viewer.closeInventory();
                    Text.send(viewer, "<muted>邀请队友：<white>/cv party invite <玩家名></white>，离队：<white>/cv party leave");
                });
        button(25, UiItems.button("craftov:ui/icon_bounty", "<text><b>悬赏榜", List.of("<muted>给其他玩家的人头挂上赏金",
                "<muted>在行动中击杀被悬赏者领取全部赏金")), e -> new BountyMenu(plugin, viewer).open());
        button(26, UiItems.button("craftov:ui/icon_skins", "<text><b>外观", List.of("<muted>换刀、刀具皮肤：都记在档案里，不是物品",
                "<muted>预览检视动作 · 点券 <info>" + pointsLine())), e -> plugin.menus().openSkins(viewer, null));
        // Bottom bar: help, the guide, profile, close. The keys are the player's own bindings.
        button(45, UiItems.button("craftov:ui/icon_help", "<text><b>操作说明", List.of(
                "<white><key:key.attack> <muted>开火（按住连发）",
                "<white><key:key.use> <muted>按住开镜瞄准，松开即腰射",
                "<white><key:key.drop> <muted>换弹  <white><key:key.sneak>+<key:key.drop> <muted>切换弹种",
                "<white><key:key.swapOffhand> <muted>切换射击模式（拿刀时检视）",
                "<white><key:key.sneak>+<key:key.swapOffhand> <muted>干员技能  <white><key:key.pickItem> <muted>战术手电",
                "<white><key:key.use> <muted>物资箱：搜索  对准倒地队友按住 <white><key:key.use> <muted>救援",
                "<muted>医疗品拿在手上按住 <white><key:key.use> <muted>使用，终端里可查看伤势",
                "<muted>物品栏第 2 行是胸挂格，第 3、4 行是背包格",
                "<accent>点击打开新手简报")), e -> {
            viewer.closeInventory();
            plugin.tutorial().openBriefing(viewer, 2);
        });
        set(49, UiItems.button("craftov:ui/icon_profile", "<text><b>" + Text.escape(viewer.getName()),
                List.of("<muted>块币 <accent>◈ " + Text.money(p.money),
                        "<muted>点券 <info>" + pointsLine(),
                        "<muted>等级 <white>Lv." + p.level + " <muted>(" + p.xp + "/" + plugin.ranks().xpForLevel(p.level) + ")",
                        "<muted>排位 " + plugin.ranks().tierName(p.rankPoints) + " <muted>" + p.rankPoints + " 分",
                        "<muted>当前战备值 <white>◈ " + Text.money(value),
                        "<muted>撤离 <white>" + p.stat("extracts") + " <muted>/ 出击 <white>" + p.stat("raids")
                                + " <muted>· 击败干员 <white>" + p.stat("kills"))));
        guide(p, next);
        closeButton(53);
    }

    /**
     * The terminal as a dialog with a drawn panel (the default for players since 12-07; the chest
     * above stays for {@code /cv menu chest} and the bots): a big deploy tile and one tile per
     * station (tools/art/panel.py, PanelLayout), each with what it holds in its tooltip; the
     * guide's next step has an amber frame, the test armory is dimmed outside test mode.
     */
    void dialog() {
        Profile p = plugin.profiles().get(viewer);
        TutorialService.Step next = plugin.tutorial().guided(p) ? TutorialService.current(p) : null;
        PanelLayout layout = PanelLayout.get(plugin, "terminal");
        DialogMenu menu = new DialogMenu(viewer, "<accent>战术终端 <muted>· <white>" + Text.escape(viewer.getName())
                + " <muted>Lv." + p.level + " · <accent>◈" + Text.money(p.money));
        if (layout == null) {
            new MainMenu(plugin, viewer).open();
            return;
        }
        java.util.Map<String, PanelLayout.Tile> tiles = new java.util.HashMap<>();
        boolean deployNext = next == TutorialService.Step.DEPLOY || next == TutorialService.Step.EXTRACT;
        boolean rangeNext = next == TutorialService.Step.RANGE || next == TutorialService.Step.GUNSMITH;
        long value = plugin.carry().gearValue(viewer);
        put(tiles, menu, "deploy", deployNext ? "next" : "normal", "<accent><b>开始行动</b>\n<muted>选择地图、难度、单排或三排"
                + (plugin.training().offered(viewer) ? "\n<muted>新手可以先选「训练行动」：单人，不计战绩" : "")
                + (deployNext ? "\n" + NEXT : ""), () -> plugin.menus().openDeploy(viewer));
        put(tiles, menu, "stash", "normal", "<white><b>仓库</b>\n<muted>存取物资、整理配装\n<muted>已用 " + p.stashUsed() + "/" + p.stashCapacity,
                () -> plugin.menus().openStash(viewer));
        put(tiles, menu, "trader", "normal", "<white><b>商人</b>\n<muted>购买武器、弹药、护甲、医疗品\n<muted>维修护甲 · 升级安全箱",
                () -> plugin.menus().openTrader(viewer));
        put(tiles, menu, "market", "normal", "<white><b>交易行</b>\n<muted>寄售物资给其他玩家\n<muted>定价合理时系统买家也会收购",
                () -> plugin.menus().openMarket(viewer));
        put(tiles, menu, "secure", "normal", "<white><b>安全箱</b>\n<muted>放入的物品阵亡也不会丢失\n<muted>容量 " + plugin.traders().secureSlots(p) + " 格",
                () -> plugin.menus().openSecure(viewer));
        put(tiles, menu, "range", rangeNext ? "next" : "normal", "<white><b>靶场</b>\n<muted>借用任意武器试射，离开时归还\n<muted>身上的装备会先替你保管"
                + (rangeNext ? "\n" + NEXT : ""), () -> plugin.menus().openStation(viewer, "range_rack"));
        put(tiles, menu, "gunsmith", "normal", "<white><b>改枪台</b>\n<muted>给身上的枪安装 / 拆下瞄准镜和配件",
                () -> plugin.menus().openGunsmith(viewer));
        put(tiles, menu, "preset", "normal", "<white><b>配装方案</b>\n<muted>保存当前配装，下次一键补齐", () -> new PresetMenu(plugin, viewer).open());
        put(tiles, menu, "operator", "normal", "<white><b>干员</b>\n<muted>当前：" + plugin.operators().of(viewer).name() + "\n<muted>潜行+F 释放技能",
                () -> new OperatorMenu(plugin, viewer).open());
        long tasksDone = plugin.tasks().of(p).stream().filter(t -> t.done).count();
        put(tiles, menu, "tasks", "normal", "<white><b>每日任务</b>\n<muted>今日进度 " + tasksDone + "/" + net.infnetwork.snowball.craftov.task.TaskService.COUNT
                + "\n<muted>每天 04:00 刷新", () -> new TaskMenu(plugin, viewer, false).open());
        put(tiles, menu, "season", "normal", "<white><b>赛季通行证</b>\n<muted>行动经验解锁 40 级奖励\n<muted>块币 · 药品 · 配件 · 每 10 级一把枪",
                () -> new SeasonMenu(plugin, viewer).open());
        put(tiles, menu, "rank", "normal", "<white><b>排位 · 战绩</b>\n<muted>" + plugin.ranks().tierName(p.rankPoints) + " " + p.rankPoints + " 分"
                + "\n<muted>撤离 " + p.stat("extracts") + " / 出击 " + p.stat("raids") + " · 击败干员 " + p.stat("kills"),
                () -> new RankMenu(plugin, viewer).open());
        put(tiles, menu, "collection", "normal", "<white><b>收藏室</b>\n<muted>完成度 " + plugin.collection().percent(p) + "%",
                () -> new CollectionMenu(plugin, viewer).open());
        put(tiles, menu, "hideout", "normal", "<white><b>藏身处</b>\n<muted>发电机 · 工作台 · 医疗站 · 情报中心\n<muted>制作弹药药品，挂机产出块币",
                () -> new HideoutMenu(plugin, viewer).open());
        put(tiles, menu, "escort", "normal", "<white><b>护航大厅</b>\n<muted>发布或接取护航委托", () -> new EscortMenu(plugin, viewer).open());
        put(tiles, menu, "bounty", "normal", "<white><b>悬赏榜</b>\n<muted>给其他玩家的人头挂上赏金\n<muted>在行动中击杀被悬赏者领取全部赏金",
                () -> new BountyMenu(plugin, viewer).open());
        put(tiles, menu, "skins", "normal", "<white><b>外观</b>\n<muted>换刀、刀具皮肤：记在档案里，不是物品\n<muted>点券 <info>" + pointsLine(),
                () -> plugin.menus().openSkins(viewer, null));
        put(tiles, menu, "party", "normal", "<white><b>小队</b>\n<muted>/cv party invite <玩家> 邀请\n<muted>/cv party leave 离队",
                () -> Text.send(viewer, "<muted>邀请队友：<white>/cv party invite <玩家名></white>，离队：<white>/cv party leave"));
        put(tiles, menu, "repair", "normal", "<white><b>一键维修</b>\n<muted>维修身上所有护甲", () -> {
            plugin.traders().repairAll(viewer);
            dialog();
        });
        put(tiles, menu, "freekit", "normal", "<white><b>免费补给</b>\n<muted>战备值低于 ◈" + Text.money(plugin.getConfig().getLong("free-kit.max-value", 15000))
                + "\n<muted>且总资产不超过 ◈" + Text.money(plugin.traders().freeKitMaxAssets()) + " 时可领取\n<muted>冷却 "
                + plugin.getConfig().getInt("free-kit.cooldown-minutes", 20) + " 分钟 · 当前战备值 ◈" + Text.money(value), () -> {
            plugin.traders().claimFreeKit(viewer);
            dialog();
        });
        put(tiles, menu, "help", "normal", "<white><b>操作说明</b>\n<muted>按键说明（新手简报第 3 页）", () -> plugin.tutorial().openBriefing(viewer, 2));
        StringBuilder guide = new StringBuilder("<white><b>新手简报</b>");
        if (plugin.tutorial().active(p)) {
            guide.append("\n<accent>新手指引 ").append(TutorialService.doneCount(p)).append("/").append(TutorialService.Step.values().length);
            for (TutorialService.Step step : TutorialService.Step.values()) {
                guide.append(TutorialService.isDone(p, step) ? "\n<ok>✔ <muted>" + step.title
                        : step == next ? "\n<accent>▶ <text>" + step.title : "\n<dim>○ " + step.title);
            }
            if (next != null && !p.guideMuted) {
                guide.append("\n<muted>下一步：").append(plugin.tutorial().hint(viewer, next));
            }
        } else {
            guide.append("\n<muted>重看游戏目标、规则和操作");
        }
        put(tiles, menu, "briefing", "normal", guide.toString(), () -> plugin.tutorial().openBriefing(viewer));
        boolean catalog = plugin.canUseCatalog(viewer);
        put(tiles, menu, "catalog", catalog ? "normal" : "dim", catalog ? "<white><b>测试军械库</b>\n<muted>免费领取任意物品（测试模式）"
                : "<dim>测试军械库\n<dim>只在测试模式开放", catalog ? () -> plugin.menus().openCatalog(viewer) : null);
        menu.component(layout.render(tiles), layout.width() + 60); // room to spare: a line as wide as the widget wraps
        menu.open();
    }

    private static void put(java.util.Map<String, PanelLayout.Tile> tiles, DialogMenu menu, String id, String variant, String hover,
                            @Nullable Runnable action) {
        tiles.put(id, new PanelLayout.Tile(variant, action == null ? null : menu.click(action), Text.mm(hover)));
    }

    /** The viewer's 点券 balance (the server's premium currency, #106), or a dash when it cannot be read. */
    private String pointsLine() {
        long points = plugin.points().balance(viewer.getUniqueId());
        return points < 0 ? "—" : Text.money(points);
    }

    private static final String NEXT = "<accent>▶ 新手指引的下一步";

    /** The guide's next step on a button: a shine, and a line saying so. */
    private static ItemStack guideMark(ItemStack stack, boolean next) {
        if (next) {
            stack.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);
            List<Component> lore = new ArrayList<>(stack.getData(DataComponentTypes.LORE) == null ? List.of()
                    : stack.getData(DataComponentTypes.LORE).lines());
            lore.add(Text.mm(NEXT));
            stack.setData(DataComponentTypes.LORE, ItemLore.lore(lore));
        }
        return stack;
    }

    /**
     * The guide's checklist next to the help button while the guide runs: every step, ticked once
     * done, the next one marked with what to do, in any order.
     */
    private void guide(Profile p, TutorialService.@Nullable Step next) {
        if (!plugin.tutorial().active(p)) {
            return;
        }
        TutorialService.Step current = TutorialService.current(p);
        List<String> lore = new ArrayList<>();
        for (TutorialService.Step step : TutorialService.Step.values()) {
            lore.add(TutorialService.isDone(p, step) ? "<ok>✔ <muted>" + step.title
                    : step == current ? "<accent>▶ <text>" + step.title : "<dim>○ " + step.title);
        }
        lore.add("<muted>步骤顺序随意，六步做完奖励 <accent>◈" + Text.money(plugin.getConfig().getLong("tutorial.reward", 20_000)));
        if (p.guideMuted) {
            lore.add("<dim>目标栏和指引箭头已关闭，在简报里可以重新开启");
        } else if (next != null) {
            lore.addAll(Text.wrap("<muted>下一步：" + plugin.tutorial().hint(viewer, next), 40));
        }
        lore.add("<accent>点击重看新手简报");
        ItemStack stack = UiItems.button("craftov:ui/icon_tasks", "<accent><b>新手指引 " + TutorialService.doneCount(p) + "/"
                + TutorialService.Step.values().length, lore);
        button(46, stack, e -> {
            viewer.closeInventory();
            plugin.tutorial().openBriefing(viewer);
        });
    }
}
