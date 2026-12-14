package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.Cargo;
import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rewards.SeasonPass;
import net.infnetwork.snowball.craftov.minestom.trader.Trade;
import net.infnetwork.snowball.craftov.minestom.trader.Trader.Result;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.minestom.server.entity.Player;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/** Private contract, season and collection pages. Each action expires with the page and cargo. */
final class RewardsMenu {
    private final Accounts accounts;
    private final LootCatalog catalog;
    private final TerminalMenu terminal;
    private final Predicate<Player> painted;
    private final Function<Player, @Nullable Cargo> editable;
    private final TradeMenu.Submit submit;

    RewardsMenu(Accounts accounts, LootCatalog catalog, TerminalMenu terminal, Predicate<Player> painted,
                Function<Player, @Nullable Cargo> editable, TradeMenu.Submit submit) {
        this.accounts = accounts;
        this.catalog = catalog;
        this.terminal = terminal;
        this.painted = painted;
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
        else if (args.length == 1) season(player, cargo, p, Math.max(0, SeasonPass.tier(p) - 1) / RewardPages.PAGE);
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
        show(player, cargo, RewardPages.tasks(painted.test(player), list, (slot, kind) -> {
            if (cargo.inRaid()) {
                var result = accounts.rerollInRaid(id, slot, day, kind);
                player.sendMessage(result.message());
                redraw.run();
            } else if (p != null) commit(player, p, draft -> rules.reroll(draft, slot, day, kind), redraw);
        }));
    }

    private void claim(Player player, Profile p, int tier) {
        commit(player, p, draft -> SeasonPass.claim(draft, catalog, tier), () -> {
            Cargo cargo = editable.apply(player);
            if (cargo != null && !cargo.inRaid()) season(player, cargo, p, (tier - 1) / RewardPages.PAGE);
        });
    }

    private void season(Player player, Cargo cargo, Profile p, int index) {
        show(player, cargo, RewardPages.season(painted.test(player), p, catalog, index,
                tier -> claim(player, p, tier), next -> season(player, cargo, p, next)));
    }

    private void collection(Player player, Cargo cargo, Profile p) {
        show(player, cargo, RewardPages.collection(painted.test(player), p, catalog, accounts.collection()));
    }
}
