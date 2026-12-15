package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.operator.Operator;
import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.infnetwork.snowball.craftov.profile.Profile;
import java.util.ArrayList;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.dialog.Dialog;
import net.minestom.server.dialog.DialogBody;
import net.minestom.server.dialog.DialogMetadata;
import net.minestom.server.entity.Player;
import net.minestom.server.event.EventListener;
import net.minestom.server.event.inventory.InventoryOpenEvent;
import net.minestom.server.instance.Instance;
import net.minestom.server.timer.TaskSchedule;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** The lobby terminal and deployment preview. Every action is local to one rendering and connection. */
final class TerminalMenu {
    private static final PanelLayout RAID = new PanelLayout("raid");
    private static final PanelLayout MAIN = new PanelLayout("terminal");
    private static final PanelLayout OPERATORS = new PanelLayout("operator");
    private static final PanelLayout DEPLOY = new PanelLayout("deploy");
    private static final List<String> CARDS = List.of("rustport", "chiyuan", "proving");
    private final Game game;
    private final Worlds worlds;
    private final Predicate<Player> loaded;
    private final TradeMenu trades;
    private record Page(TerminalDialog dialog, Instance instance, BooleanSupplier valid, @Nullable WindowWatch watch) {}

    // InventoryOpenEvent can be followed by a close before the next refresh. Latch the event on
    // the live page itself, without touching tick-owned maps or closing the replacement window.
    private static final class WindowWatch {
        private volatile boolean replaced;
        private final EventListener<InventoryOpenEvent> listener = EventListener.of(InventoryOpenEvent.class, event -> {
            if (!event.isCancelled()) replaced = true;
        });
    }

    // The preference survives reconnects. Open pages are always connection-local.
    private final Map<UUID, TerminalLayout> layouts = new HashMap<>();
    private final Map<Player, Page> visible = new IdentityHashMap<>();
    private final Map<Player, Choice> choices = new IdentityHashMap<>();
    private final Map<Player, Choice> signups = new IdentityHashMap<>();

    enum Tier {
        NORMAL("常规"), CONFIDENTIAL("机密"), SECRET("绝密");
        final String label;
        Tier(String label) { this.label = label; }
    }

    record Choice(String map, Tier tier, QueueOptions options) {
        Choice mode(boolean trio, boolean fill) {
            return new Choice(map, tier, new QueueOptions(trio, options.ranked(), fill));
        }
    }

    TerminalMenu(Game game, Worlds worlds, Predicate<Player> loaded, TradeMenu trades) {
        this.game = game;
        this.worlds = worlds;
        this.loaded = loaded;
        this.trades = trades;
    }

    void layout(Player p, TerminalLayout layout) {
        if (layout == TerminalLayout.AUTO) {
            layouts.remove(p.getUuid());
            StashPage.autoRows(p);
            MarketMenu.autoRows(p);
            return;
        }
        // An explicit dialog choice must survive an INF reconnect on a short screen.
        layouts.put(p.getUuid(), layout);
        if (layout != TerminalLayout.DIALOG) applyRows(p, layout);
    }

    void restoreRows(Player p) {
        var layout = layouts.get(p.getUuid());
        if (layout != null && layout != TerminalLayout.DIALOG) applyRows(p, layout);
    }

    // Only an explicit choice or a new connection should reset per-window overrides.
    private static void applyRows(Player p, TerminalLayout layout) {
        boolean compact = layout == TerminalLayout.COMPACT;
        StashPage.compact(p, compact);
        MarketMenu.compact(p, compact);
    }

    // A replaced page has no remaining right to send a close packet or execute its buttons.
    private @Nullable Page removePage(Player p) {
        var page = visible.remove(p);
        if (page != null && page.watch() != null) {
            p.eventNode().removeListener(page.watch().listener);
            if (page.watch().replaced) return null;
        }
        return page;
    }

    void close(Player p) {
        ChestTerminal.close(p);
        if (removePage(p) != null && p.isOnline()) p.closeDialog();
    }

    void forget(Player p) {
        removePage(p);
        choices.remove(p);
        signups.remove(p);
    }

    void press(Player p, String token) {
        var page = visible.get(p);
        if (page == null) return;
        Runnable action = page.dialog().action(token);
        if (action == null || removePage(p) != page) return;
        if (p.isOnline()) p.closeDialog();
        if (p.getInstance() == page.instance() && page.valid().getAsBoolean()) action.run();
    }

    private void show(Player p, TerminalDialog page, String exit, Runnable back) {
        show(p, page, exit, back, () -> game.canUseTerminal(p));
    }

    void show(Player p, TerminalDialog page, String exit, Runnable back, BooleanSupplier valid) {
        if (page.chest() != null) {
            close(p);
            boolean queued = game.queued(p);
            page.chest().open(p, page, exit, back, () -> valid.getAsBoolean() && game.queued(p) == queued);
            return;
        }
        removePage(p);
        if (p.getOpenInventory() != null) p.closeInventory();
        visible.put(p, new Page(page, p.getInstance(), valid, null));
        p.showDialog(page.build(exit, back));
    }

    void showLive(Player p, TerminalDialog page, Dialog dialog, BooleanSupplier valid) {
        if (p.getOpenInventory() != null) return;
        removePage(p);
        var watch = new WindowWatch();
        p.eventNode().addListener(watch.listener);
        visible.put(p, new Page(page, p.getInstance(), valid, watch));
        p.showDialog(dialog);
    }

    /** Update the single text block of a live page. Navigation always consumes the whole page,
     * but a clock change must not invalidate a click already on its way from the client. */
    void showLiveText(Player player, TerminalDialog page, String exit, Runnable back, BooleanSupplier valid,
                      Supplier<String> text) {
        if (player.getOpenInventory() != null) return;
        var dialog = (Dialog.MultiAction) page.build(exit, back);
        var base = dialog.metadata();
        var initial = (DialogBody.PlainMessage) base.body().getFirst();
        showLive(player, page, dialog, valid);
        var interval = TaskSchedule.tick(5);
        MinecraftServer.getSchedulerManager().scheduleTask(new Supplier<>() {
            private Component previous = initial.contents();

            @Override public TaskSchedule get() {
                if (!showing(player, page)) return TaskSchedule.stop();
                var current = Component.text(text.get());
                if (!current.equals(previous)) {
                    var updated = new DialogMetadata(base.title(), base.externalTitle(), base.canCloseWithEscape(),
                            base.pause(), base.afterAction(), List.of(new DialogBody.PlainMessage(current, initial.width())), base.inputs());
                    player.showDialog(new Dialog.MultiAction(updated, dialog.actions(), dialog.exitAction(), dialog.columns()));
                    previous = current;
                }
                return interval;
            }
        }, interval);
    }

    boolean showing(Player p, TerminalDialog expected) {
        var page = visible.get(p);
        if (page == null || page.dialog() != expected) return false;
        if (page.watch() != null && !page.watch().replaced && p.getInstance() == page.instance()
                && p.getOpenInventory() == null && page.valid().getAsBoolean()) return true;
        removePage(p);
        return false;
    }

    void raid(Player p, @Nullable Operator op, int left, boolean down, String health,
              List<String> squad, String location) {
        var page = new TerminalDialog(loaded.test(p) ? RAID : null, "行动终端");
        String skill = op == null ? "暂无可用干员" : op.label + " · " + op.skill;
        String state = down ? "倒地时无法释放" : left > 0 ? "冷却 " + left + " 秒" : "就绪";
        page.rows("wounds", List.of(health, skill, op == null ? "" : state));
        page.rows("squad", squad);
        page.rows("extracts", List.of(location, "查看撤离点情报"));
        page.tile("health", "生命状态", "normal", health, () -> game.condition(p));
        page.tile("secure", "安全箱", down ? "dim" : "normal", "", () -> game.command(p, new String[]{"secure"}));
        page.tile("skill", "释放技能", down || left > 0 || op == null ? "dim" : "normal", skill + " · " + state,
                () -> game.command(p, new String[]{"skill"}));
        page.tile("extracts", "撤离点情报", "normal", "查看本局状态、方位与撤离条件", () -> game.raidInfo(p));
        page.tile("tasks", "每日任务", down ? "dim" : "normal", down ? "倒地时无法更换任务" : "查看进度和更换任务",
                down ? null : () -> game.command(p, new String[]{"tasks"}));
        page.tile("surrender", "放弃行动", down ? "dim" : "normal", down ? "倒地时请等待救援" : "查看放弃后果，不会立即退出",
                down ? null : () -> confirmSurrender(p));
        page.button("行动背包", "", () -> game.command(p, new String[]{"bag"}));
        show(p, page, "关闭", () -> {}, () -> game.canUseRaidTerminal(p));
    }

    void confirmSurrender(Player p) {
        var page = new TerminalDialog(null, "放弃行动？");
        page.rows("warning", List.of("本次行动将按阵亡结算。", "未受保护的配装和战利品会丢失，安全箱内物品保留。"));
        // Keep confirmation on a new page. Returning (including Escape) consumes its action
        // and re-reads the current squad and raid state instead of restoring a stale snapshot.
        page.button("确认放弃", "立即结束本次行动", () -> game.command(p, new String[]{"leave", "confirm"}));
        show(p, page, "‹ 返回终端", () -> game.command(p, new String[]{"menu"}), () -> game.canUseRaidTerminal(p));
    }

    void main(Player p) {
        if (game.queued(p)) {
            deploy(p);
            return;
        }
        game.progress(p, Guide.Step.TERMINAL);
        var next = game.nextStep(p);
        boolean painted = loaded.test(p);
        var layout = layouts.getOrDefault(p.getUuid(), TerminalLayout.automatic(p));
        var page = new TerminalDialog(painted ? MAIN : null, "战术终端 · " + game.terminalName(p.getUuid()),
                layout == TerminalLayout.DIALOG ? null : new ChestTerminal("main", painted, layout, () -> {
                    layout(p, layout.toggleRows());
                    main(p);
                }, -1, null));
        page.tile("deploy", "开始行动", painted && (next == Guide.Step.DEPLOY || next == Guide.Step.EXTRACT) ? "next" : "normal",
                layout == TerminalLayout.DIALOG ? "选择地图和难度\n短屏可用 /cv menu compact" : "选择地图和难度", () -> deploy(p));
        page.tile("range", "个人靶场", painted && (next == Guide.Step.RANGE || next == Guide.Step.MODULE) ? "next" : "normal", "单人练习，免费借用", () -> game.command(p, new String[]{"range"}));
        if (next != null) page.roster("新手指引 · " + next.hint, false);
        page.tile("briefing", "新手指引", "normal", "简报与进度", () -> game.command(p, new String[]{"guide"}));
        page.tile("stash", "仓库", "normal", "整理配装", () -> game.command(p, new String[]{"stash"}));
        page.tile("secure", "安全箱", "normal", "", () -> game.command(p, new String[]{"secure"}));
        page.tile("party", "小队", "normal", "查看队员、邀请玩家与接受邀请", () -> game.party(p, new String[0]));
        trades.repairTile(p, page, () -> main(p));
        page.tile("help", "操作说明", "normal", "查看指令", () -> game.command(p, new String[]{"help"}));
        // Plain mode places the shortcuts on the third row, even below a guide hint.
        page.shortcut("mail", "邮件", "查看系统邮件和附件", () -> game.command(p, new String[]{"mail"}));
        page.shortcut("report", "个人战报", "查看最近 20 场行动", () -> game.rankPanel().reports(p));
        page.shortcut("mailbox", "暂存箱", "", () -> game.command(p, new String[]{"mailbox"}));
        page.tile("trader", "商人", "normal", "军需处", () -> game.command(p, new String[]{"trader"}));
        page.tile("hideout", "藏身处", "normal", "设施、生产、情报与扩容", () -> game.command(p, new String[]{"hideout"}));
        page.tile("escort", "护航大厅", "normal", "发布委托或入队护航", () -> game.command(p, new String[]{"escort"}));
        page.tile("bounty", "悬赏榜", "normal", "查看并追加悬赏", () -> game.command(p, new String[]{"bounty"}));
        page.tile("market", "交易行", "normal", "查询、寄售和撤单", () -> game.command(p, new String[]{"market"}));
        page.tile("freekit", "免费补给", "normal", "领取一份免费补给", () -> game.command(p, new String[]{"kit"}));
        page.tile("tasks", "每日任务", "normal", "每日 04:00 刷新", () -> game.command(p, new String[]{"tasks"}));
        page.tile("season", "赛季通行证", "normal", "查看进度和领取奖励", () -> game.command(p, new String[]{"season"}));
        page.tile("collection", "收藏室", "normal", "查看藏品和里程碑", () -> game.command(p, new String[]{"collection"}));
        page.tile("rank", "排位战绩", "normal", "个人战绩、排位分与累计带出榜", () -> game.rankPanel().open(p));
        page.tile("preset", "配装方案", "normal", "保存与补齐配装", () -> game.command(p, new String[]{"presets"}));
        page.tile("skins", "外观", "normal", "切换外观和皮肤", () -> game.command(p, new String[]{"skins"}));
        page.tile("operator", "干员", "normal", "选择干员与查看技能", () -> game.operator(p, null, true));
        show(p, page, "关闭", () -> {});
    }

    void guide(Player p, Profile profile, int index) {
        var page = new TerminalDialog(null, "新手指引 · " + (index + 1) + "/3");
        List<Component> lines = new ArrayList<>();
        lines.add(Component.text(switch (index) {
            case 0 -> "行动目标 · 搜索物资，在倒计时结束前撤离。单人训练和个人靶场会归还原配装，不计战绩。";
            case 1 -> "行动规则 · 普通行动撤离才可带回战利品。阵亡或放弃只保留安全箱。训练行动可随时退出。";
            default -> "游戏操作 · 第 9 格右键打开终端。右键搜索物资箱或拉闸。建议在辅助功能中把 FOV 特效调到 100%，用 /cv fov ok 确认。";
        }));
        for (var step : Guide.Step.values()) {
            boolean done = (profile.tutorialMask & step.bit) != 0;
            lines.add(Component.text((done ? "✔ " : "· ") + step.hint, done ? NamedTextColor.GREEN : NamedTextColor.GRAY));
        }
        lines.add(Component.text(profile.tutorialDone ? "指引已结束" : "完成奖励 ◈" + money(Guide.RULES.reward)));
        page.info(lines, "", null);
        if (index > 0) page.button("上一页", "", () -> guide(p, profile, index - 1));
        if (index < 2) page.button("下一页", "", () -> guide(p, profile, index + 1));
        if (Guide.RULES.active(profile)) {
            page.button("开始指引", "开启提示", () -> game.command(p, new String[]{"guide", "start"}));
            page.button("跳过指引", "关闭提示，进度仍会记录", () -> game.command(p, new String[]{"guide", "skip"}));
        }
        show(p, page, "关闭", () -> {});
    }

    void operators(Player p, Profile profile) {
        var page = new TerminalDialog(loaded.test(p) ? OPERATORS : null, "干员 · 潜行 + F 释放技能");
        var current = Operator.chosen(profile);
        for (Operator op : Operator.values()) {
            boolean unlocked = profile.unlockedOperators.contains(op.id);
            String title = op.label + " · " + op.role;
            String hint = title + "\n" + op.summary() + "\n被动：" + op.passive;
            page.tile(op.id, title, !unlocked ? "dim" : current == op ? "next" : "normal",
                    unlocked ? hint : "未解锁 · " + hint, unlocked ? () -> game.operator(p, op.id, true) : null);
        }
        page.info(current == null ? List.of(Component.text("暂无可用干员")) : List.of(
                Component.text(current.skill + " · 冷却 " + current.seconds + " 秒", NamedTextColor.GOLD),
                Component.text(current.effect), Component.text("被动 " + current.passive)), "", null);
        show(p, page, "返回终端", () -> main(p));
    }

    void queued(Player p, String map, String tier, QueueOptions options, boolean leader) {
        close(p);
        Choice choice = new Choice(map, Tier.valueOf(tier), options);
        signups.put(p, choice);
        if (leader) {
            // Even a compact command may select a new map and tier. Keep those fields, but
            // do not turn a party-imposed trio into the leader's personal mode.
            Choice previous = choices.get(p);
            boolean forced = previous != null && !previous.options.trio() && game.terminalRoster(p).size() > 1;
            choices.put(p, forced ? choice.mode(false, false) : choice);
        }
    }

    private Tier allowed(String map, Tier preferred) {
        if (worlds.allows(map, preferred.name())) return preferred;
        for (Tier tier : Tier.values()) if (worlds.allows(map, tier.name())) return tier;
        throw new IllegalArgumentException("No playable tier for " + map);
    }

    void deploy(Player p) {
        deploy(p, game.queued(p) ? signups.get(p) : choices.get(p), false);
    }

    private void deploy(Player p, Choice choice) {
        deploy(p, choice, false);
    }

    private void deploy(Player p, @Nullable Choice previous, boolean changed) {
        deploy(p, previous, changed, -1);
    }

    private void deploy(Player p, @Nullable Choice previous, boolean changed, int offset) {
        boolean queued = game.queued(p);
        var cards = game.queueCards(p);
        Choice requested;
        if (previous == null || !cards.containsKey(previous.map)) {
            if (queued || cards.isEmpty()) {
                p.sendMessage(queued ? "当前匹配地图不可用，可用 /cv cancel 取消匹配。" : "暂无可报名的地图。");
                return;
            }
            String first = CARDS.stream().filter(cards::containsKey).findFirst().orElseGet(() -> cards.keySet().iterator().next());
            requested = new Choice(first, allowed(first, Tier.NORMAL), new QueueOptions(true, false, true));
        } else requested = previous;
        var current = cards.get(requested.map);
        var party = game.terminalParty(p);
        List<UUID> roster = party.members();
        int members = roster.size();
        // A party can force a trio for display and signup. Unrelated edits keep the personal mode.
        Choice choice = members > 1 && !requested.options.trio() ? requested.mode(true, false) : requested;
        QueueOptions options = choice.options;
        if (!queued) choices.put(p, requested);
        boolean painted = loaded.test(p);
        var layout = layouts.getOrDefault(p.getUuid(), TerminalLayout.automatic(p));
        boolean chest = layout != TerminalLayout.DIALOG;
        boolean compactQueue = queued && layout == TerminalLayout.COMPACT;
        String mode = !options.trio() ? "单人" : options.fill() ? "三人 · 自动补位" : "三人 · 不补位";
        var page = new TerminalDialog(painted ? DEPLOY : null, (queued ? "匹配中" : "部署行动") + " · "
                + current.name() + " · " + choice.tier.label + (options.ranked() ? " · 排位" : "")
                + (queued || chest ? "" : " · " + current.summary(choice.tier))
                + (queued && !painted && !compactQueue ? " · " + mode : ""),
                chest ? new ChestTerminal(queued ? "deploy_queued" : "deploy", painted, layout, () -> {
                    layout(p, layout.toggleRows());
                    deploy(p, requested, changed || !party.equals(game.terminalParty(p)), offset);
                }, offset,
                        next -> deploy(p, requested, !party.equals(game.terminalParty(p)), next)) : null);
        boolean training = !queued && game.trainingOffered(p);
        page.tile("training", "训练行动", training ? "normal" : "dim", training ? "单人训练，装备原样归还" : "暂不可选",
                training ? () -> game.command(p, new String[]{"training"}) : null);
        if (painted && page.chest() == null) {
            // A dim tile still paints its baked-in name. Hide every unavailable map glyph.
            for (String card : CARDS) if (!cards.containsKey(card)) page.tile(card, "", "hidden", "", null);
        }
        for (var entry : cards.entrySet()) {
            String id = entry.getKey();
            var card = entry.getValue();
            Tier target = allowed(id, choice.tier);
            String hint = card.mapHint(target);
            Runnable select = () -> deploy(p, new Choice(id, target, requested.options));
            boolean selected = choice.map.equals(id);
            if (chest || CARDS.contains(id)) {
                page.tile(chest ? "map/" + id : id, card.name(), selected ? "next" : queued ? "dim" : "normal",
                        hint, queued ? null : select);
            } else if (!queued) page.button((selected ? "✔ " : "") + card.name(), hint, select);
        }
        for (Tier tier : Tier.values()) {
            boolean enabled = current.waiting().containsKey(tier);
            String variant = choice.tier == tier ? "next" : !enabled || queued ? "dim" : "normal";
            page.tile(tier.name(), tier.label, variant, current.tierHint(tier),
                    !enabled || queued ? null : () -> deploy(p, new Choice(choice.map, tier, requested.options)));
        }
        if (members > 1 || changed) {
            String names = roster.stream().map(game::terminalName).collect(Collectors.joining("、"));
            page.roster((changed ? "小队已变化，请队长重新确认 · " : "小队 " + members + " 人 · ") + names, changed);
            if (changed && page.chest() != null) p.sendMessage("小队已变化，请队长重新确认 · " + names);
        }
        page.tile("solo", "单人行动", !options.trio() ? "next" : members > 1 ? "dim" : "normal",
                members > 1 ? "单人行动需要先离开小队" : "独自出发，不补位",
                queued || members > 1 ? null : () -> deploy(p, choice.mode(false, false)));
        page.tile("trio", "三人小队", options.trio() ? "next" : "normal", "小队上限 3 人",
                queued ? null : () -> deploy(p, choice.mode(true, !options.trio() || options.fill())));
        page.tile("fill", "自动补位", options.fill() ? "next" : !options.trio() ? "dim" : "normal",
                options.trio() ? "仅与同意补位的玩家组队" : "仅三人小队可选",
                queued || !options.trio() ? null : () -> deploy(p, choice.mode(true, !options.fill())));
        page.tile("ranked", options.ranked() ? "取消排位" : "排位赛", options.ranked() ? "next" : "normal", "排位不影响匹配池",
                queued ? null : () -> deploy(p, new Choice(choice.map, choice.tier,
                        new QueueOptions(requested.options.trio(), !options.ranked(), requested.options.fill()))));
        var quote = game.terminalQuote(p, choice.tier.name());
        String toggle = quote.insured() ? "关闭自动投保" : "开启自动投保";
        page.tile("insure", toggle, quote.insured() ? "next" : queued ? "dim" : "normal",
                (queued ? "匹配中不可更改" : toggle) + " · 预计保费 ◈" + money(quote.premium())
                        + "\n" + game.insuranceTerms(), queued ? null : () -> {
                    // The command updates the profile before queuing the save. Re-read it for this exact map and tier.
                    game.command(p, new String[]{"insurance", quote.insured() ? "off" : "on"});
                    deploy(p, requested);
                });
        var check = queued || members == 1 ? null : game.readiness(p.getUuid(), roster, choice.map, choice.tier.name(), options.ranked());
        String hint = check == null ? quote.summary() : check.details() + "\n" + quote.summary();
        page.info(summary(members, quote, check), hint, queued ? null : () -> {
            game.command(p, new String[]{"quote", choice.tier.name()});
            if (check != null && !game.queued(p)) {
                var own = game.readiness(p.getUuid(), List.of(p.getUuid()), choice.map, choice.tier.name(), options.ranked());
                p.sendMessage(choice.tier.label + (options.ranked() ? " · 排位" : " · 普通") + " · " + own.details());
            }
        });
        String start = queued ? "退出当前匹配" : "按当前配装和难度出发";
        if (compactQueue) start += "\n" + mode;
        if (check != null) start = (check.leader() ? check.status() : "由队长报名") + " · 点击报价查看本人条件";
        page.tile("start", queued ? "取消匹配" : "开始匹配", queued ? "cancel" : "normal", start, () -> {
            if (queued) {
                game.command(p, new String[]{"cancel"});
            } else if (!party.equals(game.terminalParty(p))) {
                // A departure and rejoin can restore the same ordered UUIDs.
                deploy(p, requested, true);
            } else {
                game.command(p, new String[]{"queue", choice.map, choice.tier.name(), options.trio() ? "trio" : "solo",
                        options.ranked() ? "ranked" : "casual", options.fill() ? "fill" : "nofill"});
            }
        });
        if (queued) show(p, page, "关闭", () -> {});
        else show(p, page, "‹ 返回终端", () -> main(p));
    }

    static List<Component> summary(int members, DeploymentPolicy.Quote quote, @Nullable PartyReadiness check) {
        String balance = "余额 ◈" + money(quote.balance());
        // Keep the status before the variable-width balance so it survives clipping on the 153 px card.
        Component last = check == null ? Component.text(balance + " · 小队 " + members + " 人", NamedTextColor.WHITE)
                : Component.text(check.status(),
                        check.missing() == 0 ? NamedTextColor.GREEN : NamedTextColor.RED)
                        .append(Component.text(" · " + balance, NamedTextColor.WHITE));
        boolean shortOnEntry = quote.balance() < quote.entry();
        boolean shortOnPremium = quote.insured() && quote.charged() < quote.premium();
        String coverage = !quote.insured() ? "未投保" : shortOnPremium ? "保费不足" : "自动投保";
        return List.of(
                Component.text("战备 " + money(quote.gear()) + " / " + money(quote.minimum()),
                        quote.gear() < quote.minimum() ? NamedTextColor.RED : NamedTextColor.WHITE),
                Component.text("入场 ◈" + money(quote.entry()) + " · " + coverage
                        + (quote.insured() && !shortOnPremium ? " ◈" + money(quote.charged()) : ""),
                        shortOnEntry || shortOnPremium ? NamedTextColor.RED : NamedTextColor.GOLD),
                last);
    }

    private static String money(long value) { return String.format(Locale.ROOT, "%,d", value); }
}
