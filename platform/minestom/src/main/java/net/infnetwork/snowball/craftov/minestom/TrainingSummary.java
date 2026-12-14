package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.entity.Player;

import java.util.List;
import java.util.UUID;

/** A single private course's checklist. Keep no borrowed items, world or previous connection. */
record TrainingSummary(UUID owner, Outcome outcome, long seconds, int attempts, int hits,
                       boolean looted, boolean refilled, boolean bandage, boolean splint, boolean powered) {
    enum Outcome {
        COMPLETED("训练完成"), LEFT("主动退出"), TIMEOUT("训练超时");
        final String label;
        Outcome(String label) { this.label = label; }
    }

    private static final List<String> LESSONS = List.of("搜索物资箱", "点亮虚拟目标", "补充物资", "处理模拟伤势", "拉下电闸", "撤离");

    // Paper credits the completed prefix. An early refill counts once all targets are lit,
    // and a missed departure returns the player to the lever lesson.
    int completed() {
        if (outcome == Outcome.COMPLETED) return LESSONS.size();
        if (!looted) return 0;
        if (hits < 3) return 1;
        if (!refilled) return 2;
        if (!bandage || !splint) return 3;
        return powered ? 5 : 4;
    }

    TerminalDialog page(Runnable stash, Runnable guide, Runnable deploy) {
        var page = new TerminalDialog(null, "训练结算 · " + outcome.label);
        int done = completed();
        var lines = Component.text();
        for (int i = 0; i < LESSONS.size(); i++) {
            if (i > 0) lines.append(Component.newline());
            String progress = switch (i) {
                case 1 -> " " + hits + "/3";
                case 3 -> " " + ((bandage ? 1 : 0) + (splint ? 1 : 0)) + "/2";
                default -> "";
            };
            lines.append(Component.text((i < done ? "已完成  " : "未完成  ") + (i + 1) + ". " + LESSONS.get(i) + progress,
                    i < done ? NamedTextColor.GREEN : NamedTextColor.GRAY));
        }
        page.rows("time", List.of("完成 " + done + "/6 · 用时 " + seconds / 60 + "分" + seconds % 60 + "秒 · 目标尝试 " + attempts + " 次"));
        page.card("lessons", "normal", "", lines.build());
        String next = done == LESSONS.size() ? "下一步 · 整理仓库，选择地图开始正式行动" : "下次训练重点 · " + LESSONS.get(done);
        page.rows("next", List.of(next + "\n训练不计战绩，试用物资已收回，原配装已恢复。\n正式行动中，阵亡仅保留安全箱内的物资。"));
        page.button("打开仓库", "整理出发配装", stash);
        page.button("新手指引", "查看指引进度", guide);
        page.button("开始行动", "选择地图与难度", deploy);
        return page;
    }

    void show(Game game, TerminalMenu terminal, Player player) {
        var profile = game.lobbyEditor(player);
        if (profile == null || !owner.equals(player.getUuid()) || !owner.equals(profile.uuid)
                || player.getOpenInventory() != null) return;
        var page = page(() -> game.command(player, new String[]{"stash"}),
                () -> game.command(player, new String[]{"guide"}), () -> terminal.deploy(player));
        terminal.show(player, page, "返回大厅", () -> {}, () -> game.lobbyEditor(player) == profile
                && player.getOpenInventory() == null);
    }
}
