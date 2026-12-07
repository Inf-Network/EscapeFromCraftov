package net.infnetwork.snowball.craftov.gui;

import net.infnetwork.snowball.craftov.CraftovPlugin;
import net.infnetwork.snowball.craftov.profile.Profile;
import net.infnetwork.snowball.craftov.task.TaskService;
import net.infnetwork.snowball.craftov.util.Text;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/** Daily contracts, as a dialog: progress and rewards written out, a button to swap each unfinished one. */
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
        menu.text("<muted>每天 04:00 刷新（还有 " + left.toHours() + " 小时 " + left.toMinutesPart() + " 分），完成即发放奖励；"
                + "全部完成额外奖励 <accent>◈" + Text.money(plugin.getConfig().getLong("tasks.all-done-bonus", 20000)) + "<muted>。");
        for (int i = 0; i < tasks.size(); i++) {
            Profile.TaskState task = tasks.get(i);
            menu.row(task.done ? "craftov:ui/report_ok" : "craftov:ui/icon_tasks",
                    (task.done ? "<ok><b>✔ " : "<white><b>") + Text.escape(TaskService.describe(task)) + "</b>"
                            + "\n" + (task.done ? "<ok>已完成" : "<accent>进度 " + TaskService.progressText(task))
                            + " <muted>· 奖励 <accent>◈" + Text.money(task.reward) + " <muted>· " + task.xp + " 经验");
            if (!task.done) {
                int index = i;
                menu.button("<muted>更换第 " + (i + 1) + " 个", "花 ◈" + Text.money(plugin.tasks().rerollCost()) + " 换一个新任务", 100, () -> {
                    plugin.tasks().reroll(viewer, index);
                    open();
                });
            }
        }
        menu.columns(3);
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
