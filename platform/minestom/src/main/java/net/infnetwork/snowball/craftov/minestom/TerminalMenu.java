package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.world.Worlds;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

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
        NORMAL("常规", 0, 0), CONFIDENTIAL("机密", 60000, 32000), SECRET("绝密", 250000, 43000);
        final String label;
        final long minimum, entry;
        Tier(String label, long minimum, long entry) {
            this.label = label;
            this.minimum = minimum;
            this.entry = entry;
        }
    }

    record Quote(long gear, long minimum, long entry, long premium, long balance, boolean insured) {}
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
        var page = new TerminalDialog(loaded.test(p) ? MAIN : null, "战术终端 · " + p.getUsername());
        page.tile("deploy", "开始行动", "normal", "选择地图和难度", () -> deploy(p));
        page.tile("stash", "仓库", "normal", "整理配装", () -> game.command(p, new String[]{"stash"}));
        page.tile("secure", "安全箱", "normal", "", () -> game.command(p, new String[]{"secure"}));
        page.tile("party", "小队", "normal", "组队指令", () -> game.party(p, new String[0]));
        page.tile("help", "操作说明", "normal", "查看指令", () -> game.command(p, new String[]{"help"}));
        page.tile("trader", "商人", "normal", "", () -> game.terminalFeature(p, "trader"));
        page.tile("freekit", "免费补给", "normal", "", () -> game.terminalFeature(p, "kit"));
        page.tile("rank", "排位战绩", "normal", "", () -> game.terminalFeature(p, "rank"));
        page.button("邮件", "", () -> game.terminalFeature(p, "mail"));
        page.button("行动报告", "", () -> game.terminalFeature(p, "report"));
        page.button("暂存箱", "", () -> game.command(p, new String[]{"mailbox"}));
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
        choices.put(p, choice);
        boolean queued = game.queued(p);
        boolean painted = loaded.test(p);
        var page = new TerminalDialog(painted ? DEPLOY : null, (queued ? "匹配中" : "部署行动") + " · "
                + worlds.name(choice.map) + " · " + choice.tier.label + (choice.ranked ? " · 排位" : ""));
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
        int members = game.squadSize(p);
        page.tile(members == 1 ? "solo" : "trio", "小队", "next", "当前小队 · " + members + " 人", null);
        page.tile("ranked", choice.ranked ? "取消排位" : "排位赛", choice.ranked ? "next" : "normal", "排位不影响匹配池",
                queued ? null : () -> deploy(p, new Choice(choice.map, choice.tier, !choice.ranked)));
        Quote quote = game.terminalQuote(p, choice.tier.name());
        page.tile("insure", "装备保险", quote == null ? "dim" : quote.insured ? "next" : "normal",
                quote == null ? "暂未开放" : "保费 ◈" + money(quote.premium), queued || quote == null ? null : () -> {
                    game.terminalFeature(p, "insurance", quote.insured ? "off" : "on");
                    deploy(p, choice);
                });
        page.info(summary(choice, members, quote));
        page.tile("start", queued ? "取消匹配" : "开始匹配", queued ? "cancel" : "normal",
                queued ? "退出当前匹配" : "按当前配装和难度出发", () -> {
                    if (queued) game.command(p, new String[]{"cancel"});
                    else game.command(p, choice.ranked ? new String[]{"queue", choice.map, choice.tier.name(), "ranked"}
                            : new String[]{"queue", choice.map, choice.tier.name()});
                });
        if (queued) show(p, page, "关闭", () -> {});
        else show(p, page, "‹ 返回终端", () -> main(p));
    }

    private static List<Component> summary(Choice choice, int members, @Nullable Quote quote) {
        List<Component> lines = new ArrayList<>();
        if (quote == null) {
            lines.add(Component.text("战备门槛 " + money(choice.tier.minimum), NamedTextColor.WHITE));
            lines.add(Component.text("参考入场费 ◈" + money(choice.tier.entry), NamedTextColor.GOLD));
            lines.add(Component.text("小队 " + members + " 人 · 测试期间不计分", NamedTextColor.GRAY));
        } else {
            lines.add(Component.text("战备 " + money(quote.gear) + " / " + money(quote.minimum),
                    quote.gear < quote.minimum ? NamedTextColor.RED : NamedTextColor.WHITE));
            lines.add(Component.text("入场 ◈" + money(quote.entry) + " · 保费 ◈" + money(quote.premium), NamedTextColor.GOLD));
            lines.add(Component.text("余额 ◈" + money(quote.balance) + " · " + members + " 人", NamedTextColor.WHITE));
        }
        return lines;
    }

    private static String money(long value) { return String.format(Locale.ROOT, "%,d", value); }
}
