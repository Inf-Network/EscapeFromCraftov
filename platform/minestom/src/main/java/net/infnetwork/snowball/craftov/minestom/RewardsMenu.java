package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rewards.CollectionBook;
import net.infnetwork.snowball.craftov.minestom.rewards.DailyTasks;
import net.infnetwork.snowball.craftov.minestom.rewards.SeasonPass;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Private contract, season and collection pages. Each action expires with the page and cargo. */
final class RewardsMenu {
    private static final int PAGE = 8;
    private final Accounts accounts;
    private final LootCatalog catalog;
    private final TerminalMenu terminal;
    private final Function<Player, @Nullable Cargo> editable;
    private final TradeMenu.Submit submit;

    RewardsMenu(Accounts accounts, LootCatalog catalog, TerminalMenu terminal,
                Function<Player, @Nullable Cargo> editable, TradeMenu.Submit submit) {
        this.accounts = accounts;
        this.catalog = catalog;
        this.terminal = terminal;
        this.editable = editable;
        this.submit = submit;
    }

    void command(Player player, String action, String[] args) {
        Cargo cargo = editable.apply(player);
        if (cargo == null || cargo.inRaid() && !action.equals("tasks")) {
            player.sendMessage("请回到大厅并等待当前操作结束。");
            return;
        }
        if (action.equals("tasks")) {
            tasks(player, cargo);
            return;
        }
        Profile p = accounts.lobbyProfile(player.getUuid());
        if (p == null) return;
        if (action.equals("collection")) collection(player, cargo, p);
        else if (args.length == 1) season(player, cargo, p, Math.max(0, SeasonPass.tier(p) - 1) / PAGE);
        else if (args.length == 3 && args[1].equalsIgnoreCase("claim") && args[2].matches("[0-9]{1,2}")) {
            claim(player, p, Integer.parseInt(args[2]));
        } else player.sendMessage("用法 /cv season 或 /cv season claim <1–40>");
    }

    private void show(Player player, Cargo cargo, TerminalDialog page) {
        terminal.show(player, page, cargo.inRaid() ? "关闭" : "‹ 返回终端", () -> {
            if (!cargo.inRaid()) terminal.main(player);
        }, () -> editable.apply(player) == cargo && player.getOpenInventory() == null);
    }

    private void commit(Player player, Profile p, Function<Profile, Result> edit, Runnable redraw) {
        if (accounts.lobbyProfile(player.getUuid()) != p) return;
        try {
            var trade = new Trade(p, edit);
            if (!trade.result().changed()) player.sendMessage(trade.result().message());
            else submit.save(player, trade, redraw);
        } catch (ArithmeticException error) {
            player.sendMessage("奖励金额超出范围，操作已取消。");
        }
    }

    private void tasks(Player player, Cargo cargo) {
        var id = player.getUuid();
        var rules = accounts.tasks();
        long day = rules.today();
        Profile p = accounts.lobbyProfile(id);
        Runnable redraw = () -> command(player, "tasks", new String[]{"tasks"});
        List<Profile.TaskState> list;
        if (cargo.inRaid()) list = accounts.raidTasks(id);
        else {
            if (p == null) return;
            if (p.taskDay != day) {
                commit(player, p, draft -> new Result(rules.refresh(draft), "每日任务已刷新。"), redraw);
                return;
            }
            list = p.tasks;
        }
        long done = list.stream().filter(task -> task.done).count();
        var page = new TerminalDialog(null, "每日任务 · " + done + "/3");
        var lines = new ArrayList<Component>();
        for (int i = 0; i < list.size(); i++) {
            var task = list.get(i);
            int slot = i;
            String kind = task.kind;
            lines.add(Component.text((i + 1) + "  " + DailyTasks.describe(task) + (task.done ? " · 已完成" : ""),
                    task.done ? NamedTextColor.GREEN : NamedTextColor.WHITE));
            lines.add(Component.text("奖励 ◈" + task.reward + " · " + task.xp + " 经验", NamedTextColor.GOLD));
            if (task.done) continue;
            page.button("更换任务 " + (i + 1), "花费 ◈" + DailyTasks.COST, () -> {
                if (cargo.inRaid()) {
                    var result = accounts.rerollInRaid(id, slot, day, kind);
                    player.sendMessage(result.message());
                    redraw.run();
                } else if (p != null) commit(player, p, draft -> rules.reroll(draft, slot, day, kind), redraw);
            });
        }
        lines.add(Component.text("04:00 刷新 · 全部完成额外 ◈" + DailyTasks.BONUS + " · 每次更换 ◈" + DailyTasks.COST,
                NamedTextColor.GRAY));
        page.info(lines, "", null);
        show(player, cargo, page);
    }

    private void claim(Player player, Profile p, int tier) {
        commit(player, p, draft -> SeasonPass.claim(draft, catalog, tier), () -> {
            Cargo cargo = editable.apply(player);
            if (cargo != null && !cargo.inRaid()) season(player, cargo, p, (tier - 1) / PAGE);
        });
    }

    private void season(Player player, Cargo cargo, Profile p, int index) {
        int unlocked = SeasonPass.tier(p);
        var page = new TerminalDialog(null, "赛季通行证 · " + SeasonPass.NAME + " · " + unlocked + "/" + SeasonPass.TIERS);
        var lines = new ArrayList<Component>();
        lines.add(Component.text("赛季经验 " + p.seasonXp + " · 每级 " + SeasonPass.STEP + " · 物品发至暂存箱", NamedTextColor.GRAY));
        for (int i = index * PAGE + 1; i <= Math.min((index + 1) * PAGE, SeasonPass.TIERS); i++) {
            int tier = i;
            String text = SeasonPass.reward(tier).description(catalog);
            boolean claimed = p.seasonClaimed.contains(tier);
            boolean ready = tier <= unlocked && !claimed;
            lines.add(Component.text("第 " + tier + " 级 · " + text + " · " + (claimed ? "已领取" : ready ? "可领取" : "未解锁"),
                    ready ? NamedTextColor.GREEN : NamedTextColor.GRAY));
            if (ready) page.button("领取第 " + tier + " 级", text, () -> claim(player, p, tier));
        }
        if (index > 0) page.button("上一页", "", () -> season(player, cargo, p, index - 1));
        if ((index + 1) * PAGE < SeasonPass.TIERS) page.button("下一页", "", () -> season(player, cargo, p, index + 1));
        page.info(lines, "", null);
        show(player, cargo, page);
    }

    private void collection(Player player, Cargo cargo, Profile p) {
        var book = accounts.collection();
        var page = new TerminalDialog(null, "收藏室 · " + book.percent(p) + "%");
        var lines = new ArrayList<Component>();
        lines.add(Component.text("成功撤离后自动收录并发放奖励", NamedTextColor.GRAY));
        for (String id : book.ids()) {
            boolean known = p.collected.contains(id);
            lines.add(Component.text(known ? "★ " + catalog.name(id) : "◇ 未收录", known ? NamedTextColor.GOLD : NamedTextColor.GRAY));
        }
        for (int i = 0; i < CollectionBook.REWARDS.size(); i++) {
            int threshold = (i + 1) * 25;
            boolean claimed = p.collectionRewards.contains(threshold);
            lines.add(Component.text(threshold + "% · ◈" + CollectionBook.REWARDS.get(i) + (claimed ? " · 已领取" : ""),
                    claimed ? NamedTextColor.GREEN : NamedTextColor.WHITE));
        }
        page.info(lines, "", null);
        show(player, cargo, page);
    }
}
