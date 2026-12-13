package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.infnetwork.snowball.craftov.profile.Profile;
import java.util.ArrayList;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.entity.Player;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** The lobby terminal and deployment preview. Every action is local to one rendering and connection. */
final class TerminalMenu {
    private static final PanelLayout MAIN = new PanelLayout("terminal");
    private static final PanelLayout DEPLOY = new PanelLayout("deploy");
    private static final List<String> CARDS = List.of("rustport", "chiyuan", "proving");
    private final Game game;
    private final Worlds worlds;
    private final Predicate<Player> loaded;
    private final Map<Player, TerminalDialog> visible = new IdentityHashMap<>();
    private final Map<Player, Choice> choices = new IdentityHashMap<>();

    enum Tier {
        NORMAL("常规"), CONFIDENTIAL("机密"), SECRET("绝密");
        final String label;
        Tier(String label) { this.label = label; }
    }

    record Choice(String map, Tier tier, boolean ranked) {}

    TerminalMenu(Game game, Worlds worlds, Predicate<Player> loaded) {
        this.game = game;
        this.worlds = worlds;
        this.loaded = loaded;
    }

    void close(Player p) {
        if (visible.remove(p) != null && p.isOnline()) p.closeDialog();
    }

    void forget(Player p) {
        visible.remove(p);
        choices.remove(p);
    }

    void press(Player p, String token) {
        var page = visible.get(p);
        if (page == null) return;
        Runnable action = page.action(token);
        if (action == null) return;
        close(p);
        if (game.canUseTerminal(p)) action.run();
    }

    private void show(Player p, TerminalDialog page, String exit, Runnable back) {
        if (p.getOpenInventory() != null) p.closeInventory();
        visible.put(p, page);
        p.showDialog(page.build(exit, back));
    }

    void main(Player p) {
        if (game.queued(p)) {
            deploy(p);
            return;
        }
        game.progress(p, Guide.Step.TERMINAL);
        var next = game.nextStep(p);
        boolean painted = loaded.test(p);
        var page = new TerminalDialog(painted ? MAIN : null, "战术终端 · " + game.terminalName(p.getUuid()));
        page.tile("deploy", "开始行动", painted && (next == Guide.Step.DEPLOY || next == Guide.Step.EXTRACT) ? "next" : "normal", "选择地图和难度", () -> deploy(p));
        page.tile("range", "个人靶场", painted && (next == Guide.Step.RANGE || next == Guide.Step.MODULE) ? "next" : "normal", "单人练习，免费借用", () -> game.command(p, new String[]{"range"}));
        if (next != null) page.roster("新手指引 · " + next.hint, false);
        page.tile("briefing", "新手指引", "normal", "简报与进度", () -> game.command(p, new String[]{"guide"}));
        page.tile("stash", "仓库", "normal", "整理配装", () -> game.command(p, new String[]{"stash"}));
        page.tile("secure", "安全箱", "normal", "", () -> game.command(p, new String[]{"secure"}));
        page.tile("party", "小队", "normal", "组队指令", () -> game.party(p, new String[0]));
        page.tile("help", "操作说明", "normal", "查看指令", () -> game.command(p, new String[]{"help"}));
        page.tile("trader", "商人", "normal", "军需处", () -> game.command(p, new String[]{"trader"}));
        page.tile("freekit", "免费补给", "normal", "领取一份免费补给", () -> game.command(p, new String[]{"kit"}));
        page.tile("rank", "排位战绩", "normal", "", () -> game.command(p, new String[]{"rank"}));
        page.button("邮件", "查看系统邮件和附件", () -> game.command(p, new String[]{"mail"}));
        page.button("个人战报", "最近一次行动", () -> game.command(p, new String[]{"report"}));
        page.button("暂存箱", "", () -> game.command(p, new String[]{"mailbox"}));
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

    void queued(Player p, String map, String tier, boolean ranked) {
        close(p);
        choices.put(p, new Choice(map, Tier.valueOf(tier), ranked));
    }

    private Tier allowed(String map, Tier preferred) {
        if (worlds.allows(map, preferred.name())) return preferred;
        for (Tier tier : Tier.values()) if (worlds.allows(map, tier.name())) return tier;
        throw new IllegalArgumentException("No playable tier for " + map);
    }

    void deploy(Player p) {
        Choice previous = choices.get(p);
        if (previous == null) {
            String first = CARDS.stream().filter(worlds.maps()::contains).findFirst().orElseGet(() -> worlds.maps().iterator().next());
            previous = new Choice(first, allowed(first, Tier.NORMAL), false);
        }
        deploy(p, previous);
    }

    private void deploy(Player p, Choice choice) {
        deploy(p, choice, false);
    }

    private void deploy(Player p, Choice choice, boolean changed) {
        choices.put(p, choice);
        boolean queued = game.queued(p);
        boolean painted = loaded.test(p);
        var page = new TerminalDialog(painted ? DEPLOY : null, (queued ? "匹配中" : "部署行动") + " · "
                + worlds.name(choice.map) + " · " + choice.tier.label + (choice.ranked ? " · 排位" : ""));
        boolean training = !queued && game.trainingOffered(p);
        page.tile("training", "训练行动", training ? "normal" : "dim", training ? "单人训练，装备原样归还" : "暂不可选",
                training ? () -> game.command(p, new String[]{"training"}) : null);
        for (String id : worlds.maps().stream().sorted().toList()) {
            String name = worlds.name(id);
            Runnable select = () -> deploy(p, new Choice(id, allowed(id, choice.tier), choice.ranked));
            boolean selected = choice.map.equals(id);
            if (CARDS.contains(id)) {
                page.tile(id, name, selected ? "next" : queued ? "dim" : "normal", name + " · " + worlds.duration(id) / 60 + " 分钟",
                        queued ? null : select);
            } else if (!queued) page.button((selected ? "✔ " : "") + name, "", select);
        }
        for (Tier tier : Tier.values()) {
            boolean enabled = worlds.allows(choice.map, tier.name());
            String variant = choice.tier == tier ? "next" : !enabled || queued ? "dim" : "normal";
            page.tile(tier.name(), tier.label, variant, enabled ? tier.label : "这张地图不开放该难度",
                    !enabled || queued ? null : () -> deploy(p, new Choice(choice.map, tier, choice.ranked)));
        }
        List<UUID> roster = game.terminalRoster(p);
        int members = roster.size();
        if (members > 1 || changed) {
            String names = roster.stream().map(game::terminalName).collect(Collectors.joining("、"));
            page.roster((changed ? "小队已变化，请队长重新确认 · " : "小队 · ") + names, changed);
        }
        page.tile(members == 1 ? "solo" : "trio", "小队", "next", "当前小队 · " + members + " 人", null);
        page.tile("ranked", choice.ranked ? "取消排位" : "排位赛", choice.ranked ? "next" : "normal", "排位不影响匹配池",
                queued ? null : () -> deploy(p, new Choice(choice.map, choice.tier, !choice.ranked)));
        var quote = game.terminalQuote(p, choice.tier.name());
        String toggle = quote.insured() ? "关闭自动投保" : "开启自动投保";
        page.tile("insure", toggle, quote.insured() ? "next" : queued ? "dim" : "normal",
                (queued ? "匹配中不可更改" : toggle) + " · 预计保费 ◈" + money(quote.premium()), queued ? null : () -> {
                    // The command updates the profile before queuing the save. Re-read it for this exact map and tier.
                    game.command(p, new String[]{"insurance", quote.insured() ? "off" : "on"});
                    deploy(p, choice);
                });
        page.info(summary(members, quote), quote.summary(), queued ? null
                : () -> game.command(p, new String[]{"quote", choice.tier.name()}));
        page.tile("start", queued ? "取消匹配" : "开始匹配", queued ? "cancel" : "normal",
                queued ? "退出当前匹配" : "按当前配装和难度出发", () -> {
                    if (queued) {
                        game.command(p, new String[]{"cancel"});
                    } else if (!roster.equals(game.terminalRoster(p))) {
                        // Membership and leadership can both change while this page is on screen.
                        deploy(p, choice, true);
                    } else {
                        game.command(p, choice.ranked ? new String[]{"queue", choice.map, choice.tier.name(), "ranked"}
                                : new String[]{"queue", choice.map, choice.tier.name()});
                    }
                });
        if (queued) show(p, page, "关闭", () -> {});
        else show(p, page, "‹ 返回终端", () -> main(p));
    }

    static List<Component> summary(int members, DeploymentPolicy.Quote quote) {
        boolean shortOnEntry = quote.balance() < quote.entry();
        boolean shortOnPremium = quote.insured() && quote.charged() < quote.premium();
        String coverage = !quote.insured() ? "未投保" : shortOnPremium ? "保费不足" : "自动投保";
        return List.of(
                Component.text("战备 " + money(quote.gear()) + " / " + money(quote.minimum()),
                        quote.gear() < quote.minimum() ? NamedTextColor.RED : NamedTextColor.WHITE),
                Component.text("入场 ◈" + money(quote.entry()) + " · " + coverage
                        + (quote.insured() && !shortOnPremium ? " ◈" + money(quote.charged()) : ""),
                        shortOnEntry || shortOnPremium ? NamedTextColor.RED : NamedTextColor.GOLD),
                Component.text("余额 ◈" + money(quote.balance()) + " · 小队 " + members + " 人", NamedTextColor.WHITE));
    }

    private static String money(long value) { return String.format(Locale.ROOT, "%,d", value); }
}
