package net.infnetwork.snowball.craftov.minestom;

import net.infnetwork.snowball.craftov.minestom.loot.LootCatalog;
import net.infnetwork.snowball.craftov.minestom.rewards.CollectionBook;
import net.infnetwork.snowball.craftov.minestom.rewards.DailyTasks;
import net.infnetwork.snowball.craftov.minestom.rewards.SeasonPass;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

import static net.kyori.adventure.text.format.NamedTextColor.*;

/** Reward cards and their compact vanilla equivalents. Only the menu owns the transactions. */
final class RewardPages {
    static final int PAGE = 8;
    private static final PanelLayout TASKS = new PanelLayout("tasks");
    private static final PanelLayout SEASON = new PanelLayout("season");
    private static final PanelLayout COLLECTION = new PanelLayout("collection");

    private RewardPages() {}

    // One text widget keeps vanilla from inserting another margin between every pair of lines.
    private static void plain(TerminalDialog page, List<Component> lines) {
        page.info(List.of(Component.join(JoinConfiguration.newlines(), lines)), "", null);
    }

    static TerminalDialog tasks(boolean painted, List<Profile.TaskState> list, BiConsumer<Integer, String> swap) {
        long done = list.stream().filter(task -> task.done).count();
        var page = new TerminalDialog(painted ? TASKS : null, "每日任务 · " + done + "/" + list.size());
        var lines = new ArrayList<Component>();
        for (int i = 0; i < list.size(); i++) {
            var task = list.get(i);
            int slot = i;
            String kind = task.kind;
            String goal = DailyTasks.describe(task) + (task.done ? " · 已完成" : "");
            var reward = Component.text("奖励 ◈" + task.reward + " · " + task.xp + " 经验", GOLD);
            var color = task.done ? GREEN : WHITE;
            if (painted) page.card("task" + i, task.done ? "ok" : "normal", goal, Component.text(goal, color), reward);
            else {
                lines.add(Component.text((i + 1) + "  " + goal, color));
                lines.add(reward);
            }
            page.tile("swap" + i, "更换任务 " + (i + 1), task.done ? "dim" : "normal",
                    task.done ? "已完成，不可更换" : "花费 ◈" + DailyTasks.COST,
                    task.done ? null : () -> swap.accept(slot, kind));
        }
        var info = Component.text("04:00 刷新 · 全部完成额外 ◈" + DailyTasks.BONUS + " · 每次更换 ◈" + DailyTasks.COST, WHITE);
        if (painted) page.card("info", "normal", "", info);
        else {
            lines.add(info);
            plain(page, lines);
        }
        return page;
    }

    static TerminalDialog season(boolean painted, Profile p, LootCatalog catalog, int index,
                                 IntConsumer claim, IntConsumer turn) {
        int unlocked = SeasonPass.tier(p);
        var page = new TerminalDialog(painted ? SEASON : null,
                "赛季通行证 · " + SeasonPass.NAME + " · " + unlocked + "/" + SeasonPass.TIERS);
        var lines = new ArrayList<Component>();
        var info = Component.text("第 " + (index + 1) + "/" + Math.ceilDiv(SeasonPass.TIERS, PAGE) + " 页 · 赛季经验 "
                + p.seasonXp + " · 每级 " + SeasonPass.STEP + " · 物品发至暂存箱", WHITE);
        if (painted) page.card("info", "normal", "", info);
        else lines.add(info);
        for (int i = 0; i < PAGE; i++) {
            int tier = index * PAGE + i + 1;
            if (tier > SeasonPass.TIERS) break;
            String reward = "第 " + tier + " 级 · " + SeasonPass.reward(tier).description(catalog);
            boolean claimed = p.seasonClaimed.contains(tier);
            boolean ready = tier <= unlocked && !claimed;
            String hint = reward + " · " + (claimed ? "已领取" : ready ? "可领取" : "未解锁");
            var color = claimed ? GREEN : ready ? YELLOW : WHITE;
            Runnable take = () -> claim.accept(tier);
            if (painted) {
                page.card("tier" + i, claimed ? "ok" : ready ? "next" : "normal", hint,
                        ready ? take : null, Component.text(reward, color));
            } else {
                lines.add(Component.text(hint, color));
                if (ready) page.button("领取第 " + tier + " 级", hint, take);
            }
        }
        if (!painted) plain(page, lines);
        if (index > 0) page.button("上一页", "", () -> turn.accept(index - 1));
        if ((index + 1) * PAGE < SeasonPass.TIERS) page.button("下一页", "", () -> turn.accept(index + 1));
        return page;
    }

    static TerminalDialog collection(boolean painted, Profile p, LootCatalog catalog, CollectionBook book) {
        // A different catalogue size must not silently hide items or leave phantom cards.
        boolean cards = painted && book.ids().size() == 13;
        var page = new TerminalDialog(cards ? COLLECTION : null, "收藏室 · " + book.percent(p) + "%");
        var lines = new ArrayList<Component>();
        long count = book.ids().stream().filter(p.collected::contains).count();
        var info = Component.text(count + "/" + book.ids().size() + " · 成功撤离后自动收录并发放奖励", WHITE);
        if (cards) page.card("info", "normal", "", info);
        else lines.add(info);
        for (int i = 0; i < book.ids().size(); i++) {
            String id = book.ids().get(i);
            String name = catalog.name(id);
            boolean known = p.collected.contains(id);
            String hint = (known ? "★ 已收录" : "◇ 未收录") + " · " + name;
            var color = known ? GREEN : WHITE;
            if (cards) {
                String variant = known ? "found_" + id : id;
                if (!COLLECTION.hasVariant("item" + i, variant)) variant = known ? "ok" : "normal";
                page.card("item" + i, variant, hint, Component.text(name, color));
            } else lines.add(Component.text(hint, color));
        }
        for (int i = 0; i < CollectionBook.REWARDS.size(); i++) {
            int threshold = (i + 1) * 25;
            boolean claimed = p.collectionRewards.contains(threshold);
            String money = "◈" + CollectionBook.REWARDS.get(i);
            String hint = threshold + "% · " + money + (claimed ? " · 已领取" : "");
            var color = claimed ? GREEN : GOLD;
            if (cards) page.card("goal" + i, claimed ? "ok" : "normal", hint, Component.text(money, color));
            else lines.add(Component.text(hint, color));
        }
        if (!cards) plain(page, lines);
        return page;
    }
}
