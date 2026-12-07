package net.infnetwork.snowball.craftov.gui;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.task.TaskService;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Daily contracts, as a drawn panel (tools/art/panel.py "tasks"): a card per task with what to do,
 * the progress and the reward (a green frame once done), a button beside each to swap an unfinished
 * one, and when they refresh.
 */
final class TaskMenu {

    private final CraftovPlugin plugin;
    private final Player viewer;
    private final boolean fromTerminal;

    TaskMenu(CraftovPlugin plugin, Player viewer, boolean fromTerminal) {
        this.plugin = plugin;
        this.viewer = viewer;
        this.fromTerminal = fromTerminal;
    }

    void open() {
        Profile profile = plugin.profiles().get(viewer);
        List<Profile.TaskState> tasks = plugin.tasks().of(profile);
        LocalDateTime now = LocalDateTime.now();
        Duration left = Duration.between(now, now.minusHours(4).toLocalDate().plusDays(1).atTime(4, 0));
        long done = tasks.stream().filter(t -> t.done).count();
        DialogMenu menu = new DialogMenu(viewer, "<accent>每日任务 <muted>" + done + "/" + tasks.size());
        Map<String, PanelLayout.Tile> tiles = new HashMap<>();
        Map<String, List<net.kyori.adventure.text.Component>> slots = new HashMap<>();
        for (int i = 0; i < tasks.size() && i < 3; i++) {
            Profile.TaskState task = tasks.get(i);
            String what = Text.escape(TaskService.describe(task));
            tiles.put("task" + i, menu.tile(task.done ? "ok" : "normal", "<white>" + what, null));
            slots.put("task" + i, DialogMenu.rows((task.done ? "<ok>✔ " : "<white>") + what,
                    (task.done ? "<ok>已完成" : "<accent>进度 " + TaskService.progressText(task))
                            + " <muted>· 奖励 <accent>◈" + Text.money(task.reward) + " <muted>· " + task.xp + " 经验"));
            int index = i;
            tiles.put("swap" + i, task.done ? menu.tile("dim", "<muted>已完成的任务不能更换", null)
                    : menu.tile("normal", "<white>更换这个任务\n<muted>花费 <accent>◈" + Text.money(plugin.tasks().rerollCost()), () -> {
                        plugin.tasks().reroll(viewer, index);
                        open();
                    }));
        }
        slots.put("info", DialogMenu.rows("<muted>每天 04:00 刷新（还有 " + left.toHours() + " 小时 " + left.toMinutesPart()
                + " 分）· 全部完成额外奖励 <accent>◈" + Text.money(plugin.getConfig().getLong("tasks.all-done-bonus", 20000))));
        menu.panel(PanelLayout.get(plugin, "tasks"), tiles, slots);
        menu.exit("<muted>‹ 返回", () -> {
            if (fromTerminal) {
                plugin.menus().openTerminal(viewer);
            } else {
                plugin.menus().openMain(viewer);
            }
        });
        menu.open();
    }
}
