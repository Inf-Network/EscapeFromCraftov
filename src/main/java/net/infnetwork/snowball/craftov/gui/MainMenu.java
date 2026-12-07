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
     * The terminal as a dialog (the default for players since 12-07; the chest above stays for
     * {@code /cv menu chest} and the bots): the profile and the guide's checklist written out, then
     * one button per station, grouped as on the chest screen. The guide's next step is marked.
     */
    void dialog() {
        Profile p = plugin.profiles().get(viewer);
        TutorialService.Step next = plugin.tutorial().guided(p) ? TutorialService.current(p) : null;
        DialogMenu menu = new DialogMenu(viewer, "<accent>战术终端");
        menu.row("craftov:ui/icon_profile", "<white><b>" + Text.escape(viewer.getName()) + "</b> <muted>Lv." + p.level
                + " · " + plugin.ranks().tierName(p.rankPoints) + " " + p.rankPoints + " 分"
                + "\n<muted>块币 <accent>◈" + Text.money(p.money) + " <muted>· 点券 <info>" + pointsLine()
                + " <muted>· 战备值 <white>◈" + Text.money(plugin.carry().gearValue(viewer))
                + "\n<muted>撤离 <white>" + p.stat("extracts") + " <muted>/ 出击 <white>" + p.stat("raids")
                + " <muted>· 击败干员 <white>" + p.stat("kills") + " <muted>· 仓库 " + p.stashUsed() + "/" + p.stashCapacity);
        if (plugin.tutorial().active(p)) {
            StringBuilder guide = new StringBuilder("<accent><b>新手指引 " + TutorialService.doneCount(p) + "/"
                    + TutorialService.Step.values().length + "</b> <muted>顺序随意，做完奖励 <accent>◈"
                    + Text.money(plugin.getConfig().getLong("tutorial.reward", 20_000)));
            for (TutorialService.Step step : TutorialService.Step.values()) {
                guide.append(TutorialService.isDone(p, step) ? "\n<ok>✔ <muted>" + step.title
                        : step == next ? "\n<accent>▶ <text>" + step.title : "\n<dim>○ " + step.title);
            }
            if (next != null && !p.guideMuted) {
                guide.append("\n<muted>下一步：").append(plugin.tutorial().hint(viewer, next));
            }
            menu.row("craftov:ui/icon_tasks", guide.toString());
        }
        boolean deployNext = next == TutorialService.Step.DEPLOY || next == TutorialService.Step.EXTRACT;
        boolean rangeNext = next == TutorialService.Step.RANGE || next == TutorialService.Step.GUNSMITH;
        // Operations.
        menu.button(deployNext ? "<accent><b>▶ 开始行动" : "<accent><b>开始行动", "选择地图、难度、单排或三排出发"
                + (plugin.training().offered(viewer) ? "；新手可以先选「训练行动」" : ""), 100, () -> plugin.menus().openDeploy(viewer));
        menu.button(rangeNext ? "<accent>▶ 靶场" : "<text>靶场", "借用任意武器试射，离开时归还；身上的装备会先替你保管", 100,
                () -> plugin.menus().openStation(viewer, "range_rack"));
        menu.button("<text>每日任务", "今日进度 " + plugin.tasks().of(p).stream().filter(t -> t.done).count() + "/"
                + net.infnetwork.snowball.craftov.task.TaskService.COUNT, 100, () -> new TaskMenu(plugin, viewer, false).open());
        menu.button("<text>干员", "当前：" + plugin.operators().of(viewer).name() + "；潜行+F 释放技能", 100,
                () -> new OperatorMenu(plugin, viewer).open());
        // Preparation.
        menu.button("<text>仓库", "存取物资、整理配装 · 已用 " + p.stashUsed() + "/" + p.stashCapacity, 100, () -> plugin.menus().openStash(viewer));
        menu.button("<text>商人", "购买武器、弹药、护甲、医疗品；维修护甲、升级安全箱", 100, () -> plugin.menus().openTrader(viewer));
        menu.button("<text>交易行", "寄售物资给其他玩家", 100, () -> plugin.menus().openMarket(viewer));
        menu.button("<text>安全箱", "阵亡也不会丢失 · 容量 " + plugin.traders().secureSlots(p) + " 格", 100, () -> plugin.menus().openSecure(viewer));
        menu.button("<text>配装方案", "保存当前配装，下次一键补齐", 100, () -> new PresetMenu(plugin, viewer).open());
        menu.button("<text>改枪台", "给身上的枪安装 / 拆下瞄准镜和配件", 100, () -> plugin.menus().openGunsmith(viewer));
        menu.button("<text>一键维修", "维修身上所有护甲", 100, () -> {
            plugin.traders().repairAll(viewer);
            dialog();
        });
        menu.button("<text>免费补给", "战备值低于 ◈" + Text.money(plugin.getConfig().getLong("free-kit.max-value", 15000))
                + " 且总资产不超过 ◈" + Text.money(plugin.traders().freeKitMaxAssets()) + " 时可领，冷却 "
                + plugin.getConfig().getInt("free-kit.cooldown-minutes", 20) + " 分钟", 100, () -> {
            plugin.traders().claimFreeKit(viewer);
            dialog();
        });
        // Progress and social.
        menu.button("<text>藏身处", "制作弹药药品，挂机产出块币", 100, () -> new HideoutMenu(plugin, viewer).open());
        menu.button("<text>收藏室", "完成度 " + plugin.collection().percent(p) + "%", 100, () -> new CollectionMenu(plugin, viewer).open());
        menu.button("<text>赛季通行证", "行动经验解锁 40 级奖励", 100, () -> new SeasonMenu(plugin, viewer).open());
        menu.button("<text>排位 · 战绩", "排行榜与最近行动报告", 100, () -> new RankMenu(plugin, viewer).open());
        menu.button("<text>护航大厅", "发布或接取护航委托", 100, () -> new EscortMenu(plugin, viewer).open());
        menu.button("<text>悬赏榜", "给其他玩家的人头挂上赏金", 100, () -> new BountyMenu(plugin, viewer).open());
        menu.button("<text>外观", "换刀、刀具皮肤 · 点券 " + pointsLine(), 100, () -> plugin.menus().openSkins(viewer, null));
        menu.button("<text>小队", "/cv party invite <玩家> 邀请，/cv party leave 离队", 100,
                () -> Text.send(viewer, "<muted>邀请队友：<white>/cv party invite <玩家名></white>，离队：<white>/cv party leave"));
        menu.button("<text>操作说明", "按键说明和新手简报", 100, () -> plugin.tutorial().openBriefing(viewer, 2));
        if (plugin.tutorial().active(p)) {
            menu.button("<accent>新手简报", "重看新手简报", 100, () -> plugin.tutorial().openBriefing(viewer));
        }
        if (plugin.canUseCatalog(viewer)) {
            menu.button("<text>测试军械库", "免费领取任意物品（测试模式）", 100, () -> plugin.menus().openCatalog(viewer));
        }
        menu.columns(4).open();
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
